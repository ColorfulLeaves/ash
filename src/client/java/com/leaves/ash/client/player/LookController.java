package com.leaves.ash.client.player;

import com.leaves.ash.client.combat.CombatEngine;
import com.leaves.ash.client.config.AshConfig;
import com.leaves.ash.client.nav.MovementController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * Turns the camera toward a requested angle without going anywhere near the mouse.
 *
 * <p>Why it bypasses the mouse entirely: this is used over remote desktop sessions, where
 * the vanilla input path drops the view motion. MouseHandler accumulates pointer movement
 * in accumulatedDX/DY and turnPlayer() then zeroes both and returns whenever the pointer is
 * not grabbed or the window is not active - conditions a remote session violates in ways
 * the game never reports. Any attempt to "repair" the delta would be a guess at which link
 * broke, so nothing here feeds that path. Rotation is written the same way every other
 * controller in ash writes it.
 *
 * <p>What it writes is setYRot/setXRot on the local player, nothing else. Those values are
 * picked up by vanilla's own position packet for this tick, so the server sees a rotation
 * produced by the game, not a packet we assembled. No position or rotation packet is built
 * by hand here, exactly as everywhere else in this mod.
 *
 * <p>The turn is rate limited rather than teleported: it closes on the goal by at most
 * maxYawStepDeg / maxPitchStepDeg per tick - the same caps the combat aim obeys - so on the
 * wire it arrives as a sweep instead of one impossible jump.
 */
public final class LookController {

    public static final LookController INSTANCE = new LookController();

    private AshConfig config;

    private float targetYaw;
    private float targetPitch;
    private boolean turning;

    private LookController() {
    }

    public void setConfig(AshConfig config) {
        this.config = config;
    }

    public boolean isTurning() {
        return turning;
    }

    /** Drop any pending turn. Used by #stop, #reload and world swaps. */
    public void cancel() {
        turning = false;
    }

    /**
     * Starts a turn. Yaw is wrapped into the vanilla -180..180 range, pitch is clamped to
     * plus or minus 90, both the same values vanilla itself accepts.
     *
     * @return null when accepted, otherwise the name of whoever owns the camera right now
     */
    public String look(LocalPlayer player, double yaw, double pitch) {
        String owner = cameraOwner();
        if (owner != null) {
            return owner;
        }
        targetYaw = Mth.wrapDegrees((float) yaw);
        targetPitch = Mth.clamp((float) pitch, -90.0F, 90.0F);
        turning = true;
        note(player, String.format("turning to %.1f / %.1f", targetYaw, targetPitch));
        return null;
    }

    public void tick(Minecraft mc) {
        if (!turning) {
            return;
        }
        LocalPlayer player = mc.player;
        if (config == null || !config.enabled || player == null || mc.getConnection() == null) {
            cancel();
            return;
        }
        String owner = cameraOwner();
        if (owner != null) {
            // whoever took the camera over now owns every tick of rotation; fighting it would
            // just produce two contradicting writes per tick and a visibly jittering aim
            note(player, "turn abandoned: " + owner + " owns the camera");
            cancel();
            return;
        }

        double deltaYaw = Mth.wrapDegrees(targetYaw - player.getYRot());
        double deltaPitch = targetPitch - player.getXRot();

        if (Math.abs(deltaYaw) <= config.maxYawStepDeg && Math.abs(deltaPitch) <= config.maxPitchStepDeg) {
            player.setYRot(targetYaw);
            player.setXRot(targetPitch);
            cancel();
            return;
        }

        player.setYRot(Mth.wrapDegrees(player.getYRot()
                + (float) Mth.clamp(deltaYaw, -config.maxYawStepDeg, config.maxYawStepDeg)));
        player.setXRot(Mth.clamp(player.getXRot()
                + (float) Mth.clamp(deltaPitch, -config.maxPitchStepDeg, config.maxPitchStepDeg),
                -90.0F, 90.0F));
    }

    /** null when nothing else will be writing rotation this tick, otherwise who will. */
    public String cameraOwner() {
        if (CombatEngine.INSTANCE.ownsCamera()) {
            return "combat aim";
        }
        if (MovementController.INSTANCE.isNavigating()) {
            return "#goto";
        }
        return null;
    }

    private static void note(LocalPlayer player, String message) {
        player.displayClientMessage(Component.literal("[ash] " + message), true);
    }
}
