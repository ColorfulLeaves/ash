package com.leaves.ash.client.hunt;

import com.leaves.ash.client.combat.CombatEngine;
import com.leaves.ash.client.config.AshConfig;
import com.leaves.ash.client.nav.MovementController;
import com.leaves.ash.client.player.LookController;
import com.leaves.ash.client.skill.SkillCastController;
import com.leaves.ash.client.util.Names;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * A stationary hunt loop: stand where you were told to stand, wait for the spawn, burst it
 * down, collect what it dropped, walk back, repeat.
 *
 * <p>The loop is deliberately built out of the pieces that already exist rather than as a
 * second driver alongside them:
 *   <li>waiting is the combat engine sitting armed with no target - it is already scanning
 *       every tick, so a spawn is noticed without a second scan</li>
 *   <li>the burst is {@link SkillCastController#castSlot}, which puts a three byte frame on
 *       hskill:cast - the channel the server still accepts for skills; huntBurstKeys names
 *       skill slots 1-6, not key names</li>
 *   <li>walking to drops and back is {@link MovementController}'s manual goal, which drives
 *       the vanilla keys and never sends a position packet</li>
 *   <li>facing the spawn point is {@link LookController}, so there is still one writer of
 *       rotation per tick</li>
 *
 * <p>Only one of those owns the camera at a time. The engine is armed while waiting and
 * while fighting, and disarmed for the walk to the drops and the walk home - otherwise the
 * aim controller and the walker would both write yaw every tick, which is the one thing
 * this mod never does.
 *
 * <p>The loop ends on three things: death, a manual key, or the command. Death is checked
 * here rather than delegated, because the walker's own abort conditions fire for reasons
 * that should not end a hunt - a drop that cannot be walked to is skipped, but being killed
 * on the way home is not something to walk away from.
 *
 * <p>An open screen is neither of those: it pauses the loop instead. Commands are intercepted
 * inside ClientPacketListener#sendChat while the chat box is still up, so treating a screen
 * as the player taking over would make the loop impossible to start from the place it is
 * started from. Every deadline is shifted by the paused time, so a walk home is not "timed
 * out" by a minute spent sorting loot.
 *
 * <p>Whether it pauses depends on the phase: walking always does, waiting and fighting follow
 * combatWhileScreenOpen, the same flag that decides whether the engine swings with an
 * inventory open. One rule for the whole mod rather than two.
 */
public final class HuntController {

    public static final HuntController INSTANCE = new HuntController();

    private enum Phase {
        OFF, IDLE, ENGAGE, LOOT, RETURN
    }

    /**
     * The keys whose real press counts as the player taking the controls back.
     *
     * <p>These are the vanilla movement bindings at their defaults, hardcoded because
     * KeyMapping exposes no getter for its current key in this mapping. Rebinding forward
     * or jump in the controls menu is therefore not followed here.
     */
    private static final Set<Integer> MANUAL_MOVE_CODES = Set.of(
            GLFW.GLFW_KEY_W, GLFW.GLFW_KEY_A, GLFW.GLFW_KEY_S, GLFW.GLFW_KEY_D,
            GLFW.GLFW_KEY_SPACE, GLFW.GLFW_KEY_LEFT_SHIFT, GLFW.GLFW_KEY_LEFT_CONTROL);

    private final Random random = new Random();
    private final List<Entity> drops = new ArrayList<>();

    private AshConfig config;
    private Phase phase = Phase.OFF;

    /** where the loop was started from, and the facing it was started with */
    private Vec3 origin;
    private float originYaw;
    private float originPitch;
    /** the spot being watched; identical to origin when no point was given */
    private Vec3 center;
    /** last place the current target was seen alive, i.e. where its drops are */
    private Vec3 lastSeen;

    private Entity currentDrop;
    private long dropDeadline;
    private long returnDeadline;

    private int burstIndex;
    private long nextBurstAt;
    private long engageDeadline;

    /** wall clock of the last tick, so the time spent paused on a screen can be given back */
    private long lastTickAt;

    private int cycles;

    private HuntController() {
    }

    public void setConfig(AshConfig config) {
        this.config = config;
    }

    public boolean isActive() {
        return phase != Phase.OFF;
    }

    /**
     * One line, for #hunt status. The burst count is shown because it is the part that can
     * stall silently: if a key is refused by the whitelist, the counter still advances and the
     * line above it in the log says why.
     */
    public String status() {
        List<Integer> slots = config == null ? Collections.<Integer>emptyList() : config.huntBurstSlots();
        if (phase == Phase.OFF) {
            return "off  (burst = " + slots + ")";
        }
        StringBuilder line = new StringBuilder(phase.name().toLowerCase(Locale.ROOT));
        line.append("  cycle ").append(cycles + 1);
        if (phase == Phase.ENGAGE) {
            line.append("  burst ").append(burstIndex).append('/').append(slots.size());
        } else if (phase == Phase.LOOT) {
            line.append("  drops left ").append(drops.size() + (currentDrop == null ? 0 : 1));
        }
        return line.toString();
    }

    /**
     * Arms the loop.
     *
     * @param watch the point to keep the crosshair on while waiting, or null to hold the
     *              facing the command was issued with
     * @return null when it started, otherwise the reason it did not
     */
    public String start(Minecraft mc, Vec3 watch) {
        if (config == null || !config.enabled) {
            return "ash disabled (enabled=false in " + AshConfig.PATH + ")";
        }
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || mc.getConnection() == null) {
            return "not in game";
        }
        if (player.isDeadOrDying() || player.isSpectator()) {
            return "not alive";
        }
        // Deliberately no screen check. Commands are intercepted inside
        // ClientPacketListener#sendChat, which runs while the chat box is still open, so
        // refusing to start with a screen up would make #hunt impossible to start at all.
        // An open inventory is not the player taking the controls back either: it pauses the
        // walk for as long as it is open and the loop carries on afterwards.
        // No cloudPick check here: the burst goes out on hskill:cast now, not cloudpick:main.
        if (!config.isTargetingConfigured()) {
            return "nameFilters is empty - nothing would be attacked";
        }
        if (config.huntBurstSlots().isEmpty()) {
            return "huntBurstKeys has no slots 1-6 - nothing would be cast";
        }

        origin = player.position();
        originYaw = player.getYRot();
        originPitch = player.getXRot();
        center = watch == null ? origin : watch;
        cycles = 0;
        lastTickAt = 0L;
        enterIdle(mc);
        return null;
    }

    /**
     * Called when the world is swapped or dropped, and on #reload.
     *
     * <p>A hunt is anchored to a place in a world - the spot it returns to between cycles - so
     * a new world leaves it with nothing to go home to. It stops rather than trying to carry
     * over, the same way the walker and the fishing line do.
     */
    public void hardReset() {
        stop(null, "world changed");
    }

    /** Ends the loop for good, whoever asked. */
    public void stop(Minecraft mc, String reason) {
        if (phase == Phase.OFF) {
            return;
        }
        phase = Phase.OFF;
        currentDrop = null;
        drops.clear();
        lastTickAt = 0L;
        MovementController.INSTANCE.clearManualGoal();
        CombatEngine.INSTANCE.setEngaged(false);
        note(mc, "hunt stopped: " + reason);
    }

    /**
     * A physical key went down, straight from the GLFW callback.
     *
     * <p>Only movement keys end a hunt. The burst keys are excluded on purpose: they are the
     * keys a cycle sends by itself, and pressing one by hand is not the player reaching for
     * the controls.
     */
    public void onPhysicalKeyPressed(Minecraft mc, int glfwCode) {
        if (phase == Phase.OFF || config == null) {
            return;
        }
        if (config.cloudPickKeyName(glfwCode) != null) {
            return;
        }
        if (!MANUAL_MOVE_CODES.contains(glfwCode)) {
            return;
        }
        stop(mc, "you pressed " + label(glfwCode));
    }

    /** A mouse button went down in game. Same conclusion as a movement key. */
    public void onManualInput(Minecraft mc, String what) {
        if (phase == Phase.OFF) {
            return;
        }
        stop(mc, "manual input: " + what);
    }

    public void tick(Minecraft mc) {
        if (phase == Phase.OFF) {
            return;
        }
        LocalPlayer player = mc.player;
        if (config == null || !config.enabled) {
            stop(mc, "ash was switched off");
            return;
        }
        if (player == null || mc.level == null || mc.getConnection() == null) {
            stop(mc, "left the game");
            return;
        }
        if (player.isDeadOrDying() || player.isSpectator()) {
            stop(mc, player.isSpectator() ? "entered spectator" : "you died");
            return;
        }
        long now = System.currentTimeMillis();
        if (pausedByScreen(mc)) {
            // A screen pauses the loop rather than ending it. The chat box is where these
            // commands come from and an inventory is not the player reaching for the controls,
            // so stopping here would mean #hunt dies the moment it is asked for a status.
            //
            // Nothing can make progress while it is paused, so every deadline is pushed
            // forward by exactly the time spent paused. Without that, sorting loot for a
            // minute during the walk home reads as "gave up walking back" and ends the hunt.
            if (lastTickAt != 0L) {
                shiftDeadlines(now - lastTickAt);
            }
            lastTickAt = now;
            return;
        }
        lastTickAt = 0L;
        switch (phase) {
            case IDLE -> tickIdle(mc, player);
            case ENGAGE -> tickEngage(mc, player);
            case LOOT -> tickLoot(mc, player);
            case RETURN -> tickReturn(mc, player);
            default -> {
            }
        }
    }

    // ---- waiting ----

    private void enterIdle(Minecraft mc) {
        phase = Phase.IDLE;
        MovementController.INSTANCE.clearManualGoal();
        // armed with nothing in reach yet: the engine keeps scanning, so the spawn is
        // picked up within a tick of appearing and there is no second scan to keep in sync
        CombatEngine.INSTANCE.setEngaged(true);
        aimAtCenter(mc);
    }

    private void tickIdle(Minecraft mc, LocalPlayer player) {
        if (!CombatEngine.INSTANCE.isActive()) {
            stop(mc, "attack was switched off");
            return;
        }
        Entity found = CombatEngine.INSTANCE.target();
        if (found == null) {
            // knocked back or nudged off the spot: come back to facing the spawn point,
            // otherwise a mob can materialise outside the view cone and be ignored
            if (!LookController.INSTANCE.isTurning() && offCenter(player) > 5.0D) {
                aimAtCenter(mc);
            }
            return;
        }
        burstIndex = 0;
        long now = System.currentTimeMillis();
        nextBurstAt = now + gap();
        engageDeadline = now + Math.max(1000, config.huntEngageTimeoutMs);
        phase = Phase.ENGAGE;
        note(mc, "target up: " + Names.plain(found));
    }

    // ---- fighting ----

    private void tickEngage(Minecraft mc, LocalPlayer player) {
        long now = System.currentTimeMillis();
        List<Integer> slots = config.huntBurstSlots();
        if (burstIndex < slots.size() && now >= nextBurstAt) {
            SkillCastController.INSTANCE.castSlot(mc, slots.get(burstIndex));
            burstIndex++;
            nextBurstAt = now + gap();
            return;
        }
        Entity target = CombatEngine.INSTANCE.target();
        if (target != null) {
            lastSeen = target.position();
            if (now >= engageDeadline) {
                note(mc, "burst over, target still up after "
                        + (Math.max(1000, config.huntEngageTimeoutMs) / 1000) + "s - going home");
                enterReturn(mc);
            }
            return;
        }
        cycles++;
        note(mc, "target down (cycle " + cycles + ")");
        finishCycle(mc);
    }

    private void finishCycle(Minecraft mc) {
        // camera handover: the walker yaws toward whatever it is walking to, and the aim
        // controller would keep writing its own yaw over the top of that every tick
        CombatEngine.INSTANCE.setEngaged(false);
        MovementController.INSTANCE.clearManualGoal();

        Vec3 around = lastSeen == null ? origin : lastSeen;
        collect(scanDrops(mc, around));
        if (drops.isEmpty()) {
            note(mc, "nothing dropped within " + config.huntLootRadius + " blocks");
            enterReturn(mc);
        }
    }

    // ---- collecting ----

    private void collect(List<Entity> found) {
        drops.clear();
        drops.addAll(found);
        currentDrop = null;
        phase = Phase.LOOT;
    }

    private void tickLoot(Minecraft mc, LocalPlayer player) {
        long now = System.currentTimeMillis();
        if (currentDrop != null) {
            if (currentDrop.isRemoved() || !currentDrop.isAlive()) {
                currentDrop = null;
            } else if (MovementController.INSTANCE.isBlocked()) {
                note(mc, "a drop cannot be walked to, skipping it");
                currentDrop = null;
            } else if (now >= dropDeadline) {
                note(mc, "a drop never came to hand, skipping it");
                currentDrop = null;
            } else {
                return;
            }
        }
        while (!drops.isEmpty()) {
            Entity next = drops.remove(0);
            if (next == null || next.isRemoved() || !next.isAlive()) {
                continue;
            }
            currentDrop = next;
            dropDeadline = now + Math.max(500, config.huntLootTimeoutMs);
            // vanilla only picks a drop up once the player's box overlaps the item's, which
            // is far closer than the distance combat is happy to stop at
            MovementController.INSTANCE.setManualGoal(next.position(), config.huntLootStopDistance);
            return;
        }
        enterReturn(mc);
    }

    // ---- going home ----

    private void enterReturn(Minecraft mc) {
        phase = Phase.RETURN;
        currentDrop = null;
        drops.clear();
        returnDeadline = System.currentTimeMillis() + Math.max(2000, config.huntReturnTimeoutMs);
        MovementController.INSTANCE.setManualGoal(origin);
    }

    private void tickReturn(Minecraft mc, LocalPlayer player) {
        if (MovementController.INSTANCE.isBlocked()) {
            // failing to get back to the spot is worth stopping for; unlike a missed drop,
            // it means the ground between here and there has changed
            stop(mc, "cannot walk back to the hunt origin");
            return;
        }
        if (MovementController.INSTANCE.isNavigating()) {
            if (System.currentTimeMillis() < returnDeadline) {
                return;
            }
            // the walker never gave up and never arrived, which after this long means the goal
            // is being held open by something that will not resolve on its own
            stop(mc, "gave up walking back to the hunt origin");
            return;
        }
        LookController.INSTANCE.look(player, originYaw, originPitch);
        enterIdle(mc);
    }

    // ---- helpers ----

    private void aimAtCenter(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null) {
            return;
        }
        if (center == origin) {
            // no point was given, so the facing the command was issued with is the point
            LookController.INSTANCE.look(player, originYaw, originPitch);
            return;
        }
        Vec3 delta = center.subtract(player.getEyePosition());
        double yaw = Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90.0D;
        double pitch = -Math.toDegrees(Math.atan2(delta.y, Math.hypot(delta.x, delta.z)));
        LookController.INSTANCE.look(player, yaw, pitch);
    }

    /** Degrees between where we are looking and where the spawn point is. */
    private double offCenter(LocalPlayer player) {
        Vec3 delta = center.subtract(player.getEyePosition());
        if (delta.lengthSqr() < 1.0E-6D) {
            return 0.0D;
        }
        double cos = player.getViewVector(1.0F).dot(delta.normalize());
        return Math.toDegrees(Math.acos(Mth.clamp(cos, -1.0D, 1.0D)));
    }

    /**
     * Whether an open screen holds the loop up, which is decided by what the current phase
     * actually needs to make progress.
     *
     * <p>Walking phases always stop: MovementController releases its keys and drops its path
     * whenever a screen is up, and there is no option to change that, so waiting is the only
     * thing to do.
     *
     * <p>Waiting and fighting only need the combat engine, and whether that keeps swinging
     * with an inventory open is the player's own call - combatWhileScreenOpen, on by default.
     * Following it means one rule for "does an open screen stop me hitting things" instead of
     * two: a hunt that freezes while the engine underneath it would happily keep swinging is
     * a hunt that misses spawns for no reason the player asked for.
     */
    private boolean pausedByScreen(Minecraft mc) {
        if (mc.screen == null) {
            return false;
        }
        if (phase == Phase.LOOT || phase == Phase.RETURN) {
            return true;
        }
        return !config.combatWhileScreenOpen;
    }

    /** Gives back the time a screen was open, so a paused hunt does not time out. */
    private void shiftDeadlines(long delta) {
        if (delta <= 0L) {
            return;
        }
        if (dropDeadline != 0L) {
            dropDeadline += delta;
        }
        if (returnDeadline != 0L) {
            returnDeadline += delta;
        }
        if (engageDeadline != 0L) {
            engageDeadline += delta;
        }
        if (nextBurstAt != 0L) {
            nextBurstAt += delta;
        }
    }

    private long gap() {
        int lo = Math.max(0, config.huntBurstGapMinMs);
        int hi = Math.max(lo, config.huntBurstGapMaxMs);
        return lo + random.nextInt(Math.max(1, hi - lo));
    }

    /** Drops near a point, nearest first, so the walk is a route rather than a shuffle. */
    private List<Entity> scanDrops(Minecraft mc, Vec3 around) {
        List<Entity> found = new ArrayList<>();
        if (mc.level == null) {
            return found;
        }
        double radius = Math.max(1.0D, config.huntLootRadius);
        AABB area = new AABB(around.x - radius, around.y - radius, around.z - radius,
                around.x + radius, around.y + radius, around.z + radius);
        for (ItemEntity item : mc.level.getEntitiesOfClass(ItemEntity.class, area, e -> e.isAlive())) {
            found.add(item);
        }
        found.sort(Comparator.comparingDouble(e -> e.position().distanceToSqr(around)));
        return found;
    }

    private static String label(int glfwCode) {
        String name = GLFW.glfwGetKeyName(glfwCode, 0);
        return name == null ? "key " + glfwCode : name.toUpperCase(Locale.ROOT);
    }

    private static void note(Minecraft mc, String message) {
        if (mc != null && mc.player != null) {
            mc.player.displayClientMessage(Component.literal("[ash] " + message), true);
        }
        System.out.println("[ash] " + message);
    }
}
