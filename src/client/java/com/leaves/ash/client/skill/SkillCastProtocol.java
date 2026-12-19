package com.leaves.ash.client.skill;

/**
 * Byte level builder for the skill cast channel.
 *
 * <p>The server stopped acting on skill presses sent as cloudpick:main type=10. A real
 * client that still casts sends a three byte frame on hskill:cast instead, in the Forge
 * SimpleChannel shape:
 *
 * <pre>
 *   varint message id   0 = SkillCastPacket
 *   byte   version      1
 *   byte   slot         1-6
 * </pre>
 *
 * <p>Message id 0 fits in one varint byte, so the frame is exactly {@code 00 01 <slot>} -
 * slot 1 is 00 01 01, slot 3 is 00 01 03. Nothing else is added: no length prefix, no
 * string, no trailing padding.
 */
public final class SkillCastProtocol {

    public static final String CHANNEL = "hskill:cast";

    public static final int MESSAGE_ID = 0;
    public static final int PACKET_VERSION = 1;

    public static final int MIN_SLOT = 1;
    public static final int MAX_SLOT = 6;

    private SkillCastProtocol() {
    }

    /** The complete payload for one skill cast. */
    public static byte[] castFrame(int slot) {
        return new byte[]{(byte) MESSAGE_ID, (byte) PACKET_VERSION, (byte) slot};
    }

    /** Debug helper, so a frame can be compared against a capture byte for byte. */
    public static String hex(byte[] data) {
        if (data == null) {
            return "(null)";
        }
        StringBuilder sb = new StringBuilder(data.length * 3);
        for (byte b : data) {
            sb.append(String.format("%02X ", b));
        }
        return sb.toString().trim();
    }
}
