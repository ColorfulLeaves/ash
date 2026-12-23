package com.leaves.ash.client.skill;

import net.fabricmc.loader.api.FabricLoader;

/**
 * Presence check for the HeiyaHUD mod.
 *
 * <p>When HeiyaHUD is installed it owns the physical skill keys: it registers its own six key
 * bindings (slot 1-6, default R/F/G/Z/X/C) in the vanilla controls screen and sends
 * {@code hskill:cast} from there. ash then must not forward the same physical keys a second
 * time, or one press would cast twice - once from ash's GLFW hook, once from HeiyaHUD's
 * key-binding poll.</p>
 *
 * <p>What stays in ash when HeiyaHUD is present: the automatic burst inside {@code #hunt}
 * (the hunt sequence itself is ash's, and it calls {@code SkillCastController} directly,
 * not through a key), and the {@code #skill cast <slot>} command probe. Only the
 * physical-key path is handed over.</p>
 */
public final class HeyahudBridge {
    private HeyahudBridge() {
    }

    /** The Fabric mod id of HeiyaHUD, matching its fabric.mod.json. */
    public static final String MOD_ID = "heiyahud";

    /** True when the HeiyaHUD mod is loaded in this client. Result is stable for the session. */
    public static boolean isLoaded() {
        return FabricLoader.getInstance().isModLoaded(MOD_ID);
    }
}
