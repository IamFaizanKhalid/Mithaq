// Mithaq SDK, API version 1. Pre-release; see docs/V1.md.
package com.iamfaizankhalid.mithaq.sdk;

/** Events delivered from Mithaq to a registered application. */
oneway interface IMithaqCallback {
    /** 0 = registered, 1 = unavailable, 2 = pending approval, 3 = suspended. */
    void onServiceStateChanged(int state);

    /** A peer opened a connection to a port this application is listening on. */
    void onIncomingConnection(int handle, String deviceId, int port);

    /** A live connection was reset; buffered bytes are gone. */
    void onConnectionReset(int handle);

    /** 0 = unknown, 1 = unreachable, 2 = connecting, 3 = reachable. */
    void onContactChanged(String deviceId, int reachability);
}
