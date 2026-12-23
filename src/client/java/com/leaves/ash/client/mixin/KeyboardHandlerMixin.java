package com.leaves.ash.client.mixin;

import com.leaves.ash.client.AshClient;
import com.leaves.ash.client.cloudpick.CloudPickController;
import com.leaves.ash.client.combat.CombatEngine;
import com.leaves.ash.client.config.AshConfig;
import com.leaves.ash.client.hunt.HuntController;
import com.leaves.ash.client.skill.SkillCastController;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Edge triggered hooks into the GLFW key callback, so they fire on the exact frame a key
 * goes down - polling inside the tick would drop short taps, since a tick is 50ms and a
 * quick tap can be shorter than that.
 *
 * Four independent things hang off it: the combat toggle key, forwarding presses of the keys
 * named in cloudPickKeys to the CloudPick channel, forwarding presses of the keys named in
 * skillKeys to hskill:cast, and letting #hunt notice a real movement key so the loop can hand
 * the controls back.
 *
 * <p>All four are skipped while a screen is open. This callback is raw GLFW and does not know
 * the difference between playing and typing, so without the check a hunt ends while its own
 * status is being typed and the toggle answers a period in any command.
 */
@Mixin(KeyboardHandler.class)
public class KeyboardHandlerMixin {

    @Inject(method = "keyPress", at = @At("HEAD"))
    private void ash$onKeyPress(long window, int key, int scanCode, int action, int modifiers, CallbackInfo ci) {
        if (action != GLFW.GLFW_PRESS) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        AshConfig config = AshClient.CONFIG;
        if (mc == null || config == null || !config.enabled) {
            return;
        }
        // Keys typed into a text field are text, not input. This callback is the raw GLFW one
        // and fires for a chat box or an inventory exactly as it does in game, so without this
        // a hunt ends while its own status is being typed: "hunt status" contains two movement
        // keys, and the combat toggle would answer a period typed into any command.
        if (mc.screen != null) {
            return;
        }
        // forward physical presses of the configured CloudPick keys; everything inside it is
        // filtered (module off, key not in the list) and it only queues
        CloudPickController.INSTANCE.onPhysicalKeyPressed(mc, key);
        // the same physical key can also be a skill binding; the two lists are independent
        // (no-op when HeiyaHUD is loaded: it owns the physical skill keys there)
        SkillCastController.INSTANCE.onPhysicalKeyPressed(mc, key);
        // a real movement key is the player taking the controls back, so the loop stops
        // before it can fight them for the keyboard
        HuntController.INSTANCE.onPhysicalKeyPressed(mc, key);
        if (key != config.keyCode) {
            return;
        }
        CombatEngine.INSTANCE.requestToggle();
    }
}
