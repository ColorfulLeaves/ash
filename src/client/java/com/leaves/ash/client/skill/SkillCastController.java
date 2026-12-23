package com.leaves.ash.client.skill;

import com.leaves.ash.client.config.AshConfig;
import io.netty.buffer.Unpooled;
import net.minecraft.ResourceLocationException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Sends skill casts on hskill:cast.
 *
 * <p>This is a different channel from CloudPick, with a different frame and a different
 * purpose. Skills used to go out as cloudpick:main type=10 presses alongside the functional
 * keys; the server changed and those packets are ignored now. A cast is three bytes
 * ({@link SkillCastProtocol}) and nothing else.
 *
 * <p>The CloudPick master switch deliberately does NOT gate this channel. It exists to keep
 * an unsolicited plugin message off a server that does not run CloudPick; this channel is a
 * different plugin, so the only gates here are the global enabled flag, a live connection
 * and a slot in 1-6.
 *
 * <p>As everywhere else in ash, a physical key press only queues a slot. Writing to the
 * connection from the GLFW callback would put a packet outside the tick, so the queue is
 * drained once per tick. Commands and #hunt call {@link #castSlot} directly, which is safe
 * because they are themselves executed from a tick.
 */
public final class SkillCastController {

    public static final SkillCastController INSTANCE = new SkillCastController();

    private static final ResourceLocation CHANNEL = channel(SkillCastProtocol.CHANNEL);

    /** how many casts may wait for the next tick before the rest are dropped */
    private static final int MAX_PENDING = 8;

    /** slots queued by the GLFW callback, drained once per tick */
    private final Deque<Integer> pending = new ArrayDeque<>();

    private AshConfig config;

    private SkillCastController() {
    }

    public void setConfig(AshConfig config) {
        this.config = config;
    }

    public void hardReset() {
        pending.clear();
    }

    public void tick(Minecraft mc) {
        if (config == null || !config.enabled) {
            return;
        }
        if (mc.getConnection() == null || mc.player == null) {
            return;
        }
        while (!pending.isEmpty()) {
            castSlot(mc, pending.poll());
        }
    }

    /**
     * Cast one skill slot now.
     *
     * @return true when a frame actually went out
     */
    public boolean castSlot(Minecraft mc, int slot) {
        if (slot < SkillCastProtocol.MIN_SLOT || slot > SkillCastProtocol.MAX_SLOT) {
            note(mc, "hskill: refusing slot " + slot + " - only 1-" + SkillCastProtocol.MAX_SLOT
                    + " are valid");
            return false;
        }
        return send(mc, SkillCastProtocol.castFrame(slot));
    }

    /**
     * Called from the GLFW key callback: a physical key went down. Queues a slot; it only
     * queues, so nothing is written to the connection outside the tick.
     *
     * <p>Keys typed into a text field are not casts - chat alone makes that mandatory, since
     * typing a bound letter would otherwise fire a skill for every character. The caller in
     * KeyboardHandlerMixin already checks the screen, and it is checked again here so this
     * entry point cannot be misused from elsewhere.
     */
    public void onPhysicalKeyPressed(Minecraft mc, int glfwCode) {
        // When HeiyaHUD is loaded it owns the physical skill keys (six key bindings in the
        // vanilla controls screen, default R/F/G/Z/X/C) and sends hskill:cast from there.
        // Forwarding the same press here too would cast every skill twice.
        if (HeyahudBridge.isLoaded()) {
            return;
        }
        if (config == null || !config.enabled) {
            return;
        }
        if (mc.screen != null) {
            return;
        }
        Integer slot = config.skillSlot(glfwCode);
        if (slot == null) {
            return;
        }
        if (pending.size() >= MAX_PENDING) {
            // several casts inside one tick is a burst no hand produces; drop the tail
            return;
        }
        pending.add(slot);
    }

    /** The only outbound path. Nothing is sent without a live connection. */
    private boolean send(Minecraft mc, byte[] frame) {
        if (frame == null || frame.length == 0) {
            return false;
        }
        if (config == null || !config.enabled) {
            return false;
        }
        ClientPacketListener connection = mc.getConnection();
        if (connection == null) {
            note(mc, "hskill: not connected");
            return false;
        }
        if (config.debug) {
            System.out.println("[ash] hskill -> " + CHANNEL + " : " + SkillCastProtocol.hex(frame));
        }
        connection.send(new ServerboundCustomPayloadPacket(CHANNEL,
                new FriendlyByteBuf(Unpooled.wrappedBuffer(frame))));
        return true;
    }

    private static ResourceLocation channel(String id) {
        try {
            return new ResourceLocation(id);
        } catch (ResourceLocationException e) {
            throw new IllegalStateException("bad hskill channel: " + id, e);
        }
    }

    private void note(Minecraft mc, String message) {
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal("[ash] " + message), true);
        }
        System.out.println("[ash] " + message);
    }
}
