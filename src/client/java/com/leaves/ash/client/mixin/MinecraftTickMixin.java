package com.leaves.ash.client.mixin;

import com.leaves.ash.client.cloudpick.CloudPickController;
import com.leaves.ash.client.command.ClientCommands;
import com.leaves.ash.client.combat.CombatEngine;
import com.leaves.ash.client.fish.FishingController;
import com.leaves.ash.client.hunt.HuntController;
import com.leaves.ash.client.nav.MovementController;
import com.leaves.ash.client.player.AutoEatController;
import com.leaves.ash.client.player.LookController;
import com.leaves.ash.client.player.RespawnHandler;
import com.leaves.ash.client.skill.SkillCastController;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Runs at the head of the game tick, before Minecraft#handleKeybinds and before the
 * player entity is ticked. That ordering matters for both subsystems:
 *   - rotation written here is picked up by the vanilla position packet of this same
 *     tick, so a swing issued on the next tick is always preceded on the wire by the
 *     rotation that explains it
 *   - movement keys set here are read by LocalPlayer#aiStep -> Input#tick later in the
 *     same tick, which is exactly where a real key press would be read
 */
@Mixin(Minecraft.class)
public class MinecraftTickMixin {

    @Inject(method = "tick", at = @At("HEAD"))
    private void ash$onTick(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        // before the combat engine, so its suppression flag is set for this tick's decision
        // rather than one tick late: a swing must never be issued with food already in hand
        AutoEatController.INSTANCE.tick(mc);
        CombatEngine.INSTANCE.onTick(mc);
        MovementController.INSTANCE.tick(mc);
        // after both owners of the camera have had their say for this tick, so there is never
        // a fight over who wrote rotation last: either they are idle and this runs, or it
        // cancels itself the moment one of them is not
        LookController.INSTANCE.tick(mc);
        FishingController.INSTANCE.tick(mc);
        RespawnHandler.INSTANCE.tick(mc);
        CloudPickController.INSTANCE.tick(mc);
        SkillCastController.INSTANCE.tick(mc);
        // after the combat engine, so a target that appeared or died this tick is already
        // reflected in what it reports; the loop never decides against a stale answer
        HuntController.INSTANCE.tick(mc);
        ClientCommands.INSTANCE.tick();
    }
}
