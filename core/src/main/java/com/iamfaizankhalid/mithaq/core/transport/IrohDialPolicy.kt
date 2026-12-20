package com.iamfaizankhalid.mithaq.core.transport

import com.iamfaizankhalid.mithaq.core.ConnectionOptions

/**
 * Chooses how an Iroh dial may use relays.
 *
 * Relay traffic and Relay signaling are separate switches. With Relay off,
 * direct addresses from saved tickets and DHT still get dialled; signaling
 * only lets a selected relay introduce the peers for hole punching. A relay
 * path is never accepted as the final path while Relay traffic is off.
 */
internal object IrohDialPolicy {
    /** No relay may be contacted, even to introduce a direct path. */
    fun directOnly(options: ConnectionOptions): Boolean =
        !options.relay && !options.signaling

    /** The dial must end with a direct IP path selected. */
    fun requireDirect(options: ConnectionOptions): Boolean = !options.relay

    /** Selected relays may introduce a path or carry traffic. */
    fun usesRelays(options: ConnectionOptions): Boolean =
        options.relay || options.signaling
}
