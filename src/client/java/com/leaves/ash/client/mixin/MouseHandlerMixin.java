package com.leaves.ash.client.mixin;

import com.leaves.ash.client.hunt.HuntController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The second half of the takeover check: a real mouse click in game means the player has
 * their hands on the controls, and whatever the loop was doing is abandoned.
 *
 * <p>Only presses are of interest, and only while no screen is open - clicking a button in
 * a menu is not the player reaching for the controls.
 *
 * @see KeyboardHandlerMixin
 */
@Mixin(MouseHandler.class)
public class MouseHandlerMixin {

    @Inject(method = "onPress", at = @At("HEAD"))
    private void ash$onPress(long window, int button, int action, int modifiers, CallbackInfo ci) {
        if (action != GLFW.GLFW_PRESS) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.screen != null) {
            return;
        }
        HuntController.INSTANCE.onManualInput(mc, "mouse click");
    }
}
