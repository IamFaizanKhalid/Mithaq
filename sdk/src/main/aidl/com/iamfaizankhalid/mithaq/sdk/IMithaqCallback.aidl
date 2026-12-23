// Mithaq SDK, API version 1. Frozen for Mithaq v1; see docs/V1.md.
package com.iamfaizankhalid.mithaq.sdk;

/** Events delivered from Mithaq to a registered application. */
oneway interface IMithaqCallback {
    /** 0 = registered, 1 = unavailable, 2 = pending approval, 3 = suspended. */
    void onServiceStateChanged(int state);

    /** A peer opened a virtual stream for this application. */
    void onIncomingStream(int streamId, String appId, String contactId, String streamName);

    void onStreamClosed(int streamId, String reason);

    /** 0 = unknown, 1 = unreachable, 2 = connecting, 3 = reachable. */
    void onContactChanged(String contactId, int reachability);

    /** 0 = no live connection, 1 = direct, 2 = relayed. The type can change mid-session. */
    void onConnectionTypeChanged(String contactId, int type);
}
