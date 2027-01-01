// Mithaq SDK, API version 1. Pre-release; see docs/SDK.md.
package com.iamfaizankhalid.mithaq.sdk;

/** Events delivered from Mithaq to a registered application. */
oneway interface IMithaqCallback {
    /** 0 = registered, 1 = unavailable, 2 = pending approval, 3 = suspended. */
    void onServiceStateChanged(int state);

    /** A peer opened a connection to a port this application is listening on. */
    void onIncomingConnection(int handle, String deviceId, int port);

    /** A live connection was reset; buffered bytes are gone. */
    void onConnectionReset(int handle);

    /** A device's reachability changed: 0 = unknown, 1 = unreachable, 2 = connecting, 3 = reachable. */
    void onDeviceReachabilityChanged(String deviceId, int reachability);

    /** An approved contact in the public contact book was added, changed or removed. */
    void onContactChanged(String contactId);
}
