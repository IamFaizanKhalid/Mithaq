// Mithaq SDK, API version 1.
package com.iamfaizankhalid.mithaq.sdk;

import com.iamfaizankhalid.mithaq.sdk.IMithaqCallback;

/**
 * Control-plane contract between a registered application and Mithaq.
 *
 * M0 contains only the version/registration skeleton. Stream and contact
 * methods are added in later milestones without changing the service identity.
 */
interface IMithaqService {
    int getApiVersion();

    void registerApplication(
        String appId,
        int protocolVersion,
        boolean discoverable,
        IMithaqCallback callback
    );

    void unregisterApplication(String appId);
}
