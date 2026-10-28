package com.leaves.ash.client.player;

import com.leaves.ash.client.combat.CombatEngine;
import com.leaves.ash.client.config.AshConfig;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;

/**
 * Eats from one fixed hotbar slot before starvation can happen.
 *
 * An unattended session does not die to a mob, it dies to the hunger bar: stand on a pillar
 * where nothing can reach you and the combat engine will happily hold the line for hours
 * while the food level walks down to zero. This is the other half of "unattended".
 *
 * Everything about the slot is fixed on purpose. There is no search for food, no check that
 * the stack is edible and no inventory scanning: one configurable hotbar slot, and if it is
 * empty the answer is "there is no food", reported once and then left alone. Guessing which
 * stack is food is how a client ends up eating a potion or dropping a sword.
 *
 * How the eating itself works, verified against 1.20.1:
 *
 *   - Hotbar switch: writing Inventory#selected is enough. MultiPlayerGameMode#tick and
 *     MultiPlayerGameMode#useItem both start with ensureHasSentCarriedItem(), which compares
 *     the field against its own cached index and sends ServerboundSetCarriedItemPacket when
 *     they differ. Nothing here builds that packet by hand, and the packet order on the wire
 *     is the vanilla one: carried item first, then use item.
 *
 *   - The bite: Minecraft#handleKeybinds calls startUseItem() whenever
 *     keyUse.isDown() && rightClickDelay == 0 && !player.isUsingItem(), and calls
 *     gameMode.releaseUsingItem(player) the moment keyUse.isDown() goes false. So the key
 *     has to be held for the whole meal, not clicked - exactly like a real right button.
 *
 *   - "Is using item" is not local: LocalPlayer#onSyncedDataUpdated starts and stops the
 *     client side state from the entity flags the server syncs, so it lags the key press by
 *     a tick. Keeping the key down covers that gap; releasing it mid-meal cancels the food.
 *
 * The combat engine is suppressed for the duration. It would have stopped on its own as soon
 * as isUsingItem() turned true, but the tick or two before that sync arrives is exactly the
 * window in which a swing would go out with food in hand, and a swing while eating is not
 * something a player produces.
 */
public final class AutoEatController {

    public static final AutoEatController INSTANCE = new AutoEatController();

    /** the food level the hunger bar tops out at; FoodData does not expose the cap */
    private static final int FULL_FOOD = 20;
    /** how long to wait before looking at the food slot again after finding it empty */
    private static final long NO_FOOD_RECHECK_MS = 30000L;
    /** KeyMapping#releaseAll runs whenever a screen opens, so the held key is re-asserted */
    private static final long REASSERT_MS = 400L;
    /** quiet period after a meal, so a half eaten stack does not immediately re-trigger */
    private static final long COOLDOWN_MS = 1000L;

    private AshConfig config;

    private boolean eating;
    /** the slot to go back to once the meal is over */
    private int restoreSlot;
    private long startedAt;
    private long nextCheckAt;

    private boolean useHeld;
    /** false when the player was already holding the button, so we never steal their release */
    private boolean useOwned;
    private long reassertAt;

    private AutoEatController() {
    }

    public void setConfig(AshConfig config) {
        this.config = config;
    }

    public boolean isEating() {
        return eating;
    }

    /**
     * #eat, or any other caller that wants a meal right now. Ignores the food level: the
     * point is to have a way to test the whole path without waiting to be starving.
     *
     * @return false when there was nothing to start eating
     */
    public boolean startNow(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || mc.getConnection() == null) {
            reply(mc, "no player");
            return false;
        }
        if (player.isDeadOrDying() || player.isSpectator()) {
            reply(mc, "not alive");
            return false;
        }
        int slot = slotIndex();
        if (player.getInventory().getItem(slot).isEmpty()) {
            reply(mc, "hotbar slot " + (slot + 1) + " is empty - nothing to eat");
            return false;
        }
        if (eating) {
            reply(mc, "already eating");
            return true;
        }
        begin(mc, player, player.getInventory(), slot);
        return true;
    }

    /** Called once per game tick from the head of Minecraft#tick. */
    public void tick(Minecraft mc) {
        if (config == null || !config.enabled || !config.autoEat) {
            if (eating) {
                finish(mc);
            }
            CombatEngine.INSTANCE.setSuppressed(false);
            return;
        }

        LocalPlayer player = mc.player;
        // A dead player keeps ticking until the respawn lands, so these two are not one-off
        // events - they repeat every tick. Only tear down when there is a meal to tear down.
        if (player == null || mc.level == null || mc.getConnection() == null) {
            if (eating) {
                abort(mc);
            }
            return;
        }
        if (player.isDeadOrDying() || player.isSpectator()) {
            if (eating) {
                abort(mc);
            }
            return;
        }

        Inventory inventory = player.getInventory();
        int slot = slotIndex();
        long now = System.currentTimeMillis();

        if (eating) {
            // A screen opening clears every key and stops vanilla from acting on them, so the
            // meal is paused rather than abandoned: the slot stays switched, the button comes
            // back the moment the screen closes and the food is still in hand.
            if (mc.screen != null) {
                releaseUse(mc);
                return;
            }
            if (inventory.selected != slot) {
                // the player took the hotbar back; get out of the way instead of fighting them.
                // Restoring to what they just picked is a no-op, which is the point: their
                // choice survives and the meal is over.
                restoreSlot = inventory.selected;
                finish(mc);
                return;
            }
            if (player.getFoodData().getFoodLevel() >= FULL_FOOD) {
                finish(mc);
                return;
            }
            if (inventory.getItem(slot).isEmpty()) {
                reply(mc, "out of food in hotbar slot " + (slot + 1));
                nextCheckAt = now + NO_FOOD_RECHECK_MS;
                finish(mc);
                return;
            }
            if (now - startedAt > config.autoEatTimeoutMs) {
                reply(mc, "eating timed out after " + (config.autoEatTimeoutMs / 1000)
                        + "s - is hotbar slot " + (slot + 1) + " really food?");
                nextCheckAt = now + NO_FOOD_RECHECK_MS;
                finish(mc);
                return;
            }
            CombatEngine.INSTANCE.setSuppressed(true);
            holdUse(mc);
            return;
        }

        if (now < nextCheckAt || mc.screen != null) {
            return;
        }
        if (player.getFoodData().getFoodLevel() > config.autoEatBelowFood) {
            return;
        }
        if (inventory.getItem(slot).isEmpty()) {
            // Nothing to do about it. Starvation is the expected outcome and no amount of
            // scanning would change that - say so once and go quiet for a while.
            nextCheckAt = now + NO_FOOD_RECHECK_MS;
            reply(mc, "food level " + player.getFoodData().getFoodLevel()
                    + " but hotbar slot " + (slot + 1) + " is empty - starving");
            return;
        }
        begin(mc, player, inventory, slot);
    }

    /** Drops the meal without touching the hotbar: the world, and the player, are gone. */
    public void hardReset() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            releaseUse(mc);
        }
        eating = false;
        restoreSlot = 0;
        startedAt = 0L;
        CombatEngine.INSTANCE.setSuppressed(false);
    }

    /** Full stop with the hotbar put back: the meal ended on our terms. */
    public void abort(Minecraft mc) {
        finish(mc);
    }

    private void begin(Minecraft mc, LocalPlayer player, Inventory inventory, int slot) {
        restoreSlot = inventory.selected;
        if (inventory.selected != slot) {
            inventory.selected = slot;
        }
        eating = true;
        startedAt = System.currentTimeMillis();
        CombatEngine.INSTANCE.setSuppressed(true);
        if (config != null && config.debug) {
            reply(mc, "eating from hotbar slot " + (slot + 1) + " (food "
                    + player.getFoodData().getFoodLevel() + ")");
        }
    }

    /**
     * Ends the meal: button up, hotbar back where it was, combat released.
     *
     * The carried item packet for the restore is not sent here either - the next
     * MultiPlayerGameMode#tick notices the index changed and sends it, which for an armed
     * engine means it goes out ahead of the next swing.
     */
    private void finish(Minecraft mc) {
        boolean wasEating = eating;
        releaseUse(mc);
        if (wasEating) {
            LocalPlayer player = mc.player;
            if (player != null) {
                player.getInventory().selected = restoreSlot;
            }
        }
        eating = false;
        startedAt = 0L;
        // never shortens a longer wait already set by the caller: running out of food or
        // timing out wants the long re-check, a normal meal only wants the small gap
        nextCheckAt = Math.max(nextCheckAt, System.currentTimeMillis() + COOLDOWN_MS);
        CombatEngine.INSTANCE.setSuppressed(false);
        // Only report a meal that actually happened. finish() is also the "make sure nothing
        // is left running" path - death, world change, #eat off - and those call it on every
        // tick while the player is dead, which is a wall of "eating done" for no reason.
        if (wasEating && config != null && config.debug && mc.player != null) {
            reply(mc, "eating done (food " + mc.player.getFoodData().getFoodLevel() + ")");
        }
    }

    private void holdUse(Minecraft mc) {
        KeyMapping use = mc.options.keyUse;
        long now = System.currentTimeMillis();
        if (!useHeld) {
            useOwned = !use.isDown();
            useHeld = true;
            reassertAt = now + REASSERT_MS;
        } else if (now < reassertAt) {
            return;
        } else {
            reassertAt = now + REASSERT_MS;
        }
        use.setDown(true);
    }

    private void releaseUse(Minecraft mc) {
        if (!useHeld) {
            return;
        }
        if (useOwned && mc.options != null) {
            mc.options.keyUse.setDown(false);
        }
        useHeld = false;
        useOwned = false;
    }

    /**
     * Configured slot is 1-9 the way the hotbar is numbered on screen; the inventory list is
     * 0 based and the first nine entries are exactly the hotbar.
     */
    private int slotIndex() {
        if (config == null) {
            return 0;
        }
        return Mth.clamp(config.autoEatSlot - 1, 0, 8);
    }

    private static void reply(Minecraft mc, String message) {
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal("[ash] " + message), false);
        }
        System.out.println("[ash] " + message);
    }
}
