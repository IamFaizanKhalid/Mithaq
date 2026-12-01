// Mithaq SDK, API version 1.
package com.iamfaizankhalid.mithaq.sdk;

/** Events delivered from Mithaq to a registered application. */
oneway interface IMithaqCallback {
    /** M0: 0 = registered, 1 = service unavailable. */
    void onServiceStateChanged(int state);

    /** Reserved for the virtual-stream milestone. */
    void onIncomingStream(int streamId, String appId, String contactId);
}
