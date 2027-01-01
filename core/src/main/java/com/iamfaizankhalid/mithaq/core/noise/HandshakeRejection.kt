package com.iamfaizankhalid.mithaq.core.noise

/**
 * Machine-readable reason a peer refused a handshake.
 *
 * The responder sends it as a small versioned frame before closing, so the
 * dialer can tell a stale/mismatched key apart from a timeout or a network
 * failure. Only [KEY_MISMATCH] and [NOT_A_CONTACT] let the dialer retire the
 * device as "not a contact"; the rest are reported without changing trust. The
 * wire reason string stays unchanged for protocol compatibility.
 */
enum class HandshakeRejection(val code: Int, val label: String) {
    KEY_MISMATCH(1, "key mismatch"),
    NOT_A_CONTACT(2, "not a contact"),
    /** The dialer used an old key this device already replaced. */
    RETIRED_KEY(3, "retired key"),
    BLOCKED(4, "blocked by peer"),
    RATE_LIMITED(5, "rate limited"),
    REPLAY(6, "replayed handshake"),
    PROTOCOL_ERROR(7, "protocol error");

    companion object {
        fun fromCode(code: Int): HandshakeRejection? =
            values().firstOrNull { it.code == code }
    }
}
