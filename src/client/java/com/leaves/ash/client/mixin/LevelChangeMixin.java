package com.leaves.ash.client.mixin;

import com.leaves.ash.client.fish.FishingController;
import com.leaves.ash.client.hunt.HuntController;
import com.leaves.ash.client.nav.MovementController;
import com.leaves.ash.client.player.AutoEatController;
import com.leaves.ash.client.player.LookController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Drops all movement state when the world is swapped.
 *
 * This used to reload the properties file too; that is gone. Config is read at startup and
 * on #reload, nowhere else. What remains is the part that is not optional: a goal and an A*
 * path computed in the previous world are meaningless in the new one, and replaying them
 * would drive the player into blocks that may not even exist here.
 *
 * The CloudPick module has nothing left to do here and that is deliberate. Hanging the
 * handshake off this hook meant re-declaring ourselves on every dimension change and every
 * death - a respawn arrives as ClientboundRespawnPacket and rebuilds the level exactly the
 * way a real switch does, and nothing in this hook can tell the difference. Since the
 * declaration is sent on demand with #cp handshake, whatever the client thinks happened to
 * the world is no longer something the module has to guess at.
 */
@Mixin(Minecraft.class)
public class LevelChangeMixin {

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void ash$onSetLevel(ClientLevel level, CallbackInfo ci) {
        MovementController.INSTANCE.hardReset();
        FishingController.INSTANCE.hardReset();
        AutoEatController.INSTANCE.hardReset();
        LookController.INSTANCE.cancel();
        HuntController.INSTANCE.hardReset();
    }

    @Inject(method = "clearLevel(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"))
    private void ash$onClearLevel(Screen screen, CallbackInfo ci) {
        MovementController.INSTANCE.hardReset();
        FishingController.INSTANCE.hardReset();
        AutoEatController.INSTANCE.hardReset();
        LookController.INSTANCE.cancel();
        HuntController.INSTANCE.hardReset();
    }
}
