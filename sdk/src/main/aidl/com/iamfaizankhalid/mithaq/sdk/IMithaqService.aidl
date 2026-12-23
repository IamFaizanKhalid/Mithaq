// Mithaq SDK, API version 1. Frozen for Mithaq v1; see docs/V1.md.
// New methods go at the end only; incompatible changes bump API_VERSION.
package com.iamfaizankhalid.mithaq.sdk;

import com.iamfaizankhalid.mithaq.sdk.IMithaqCallback;

/**
 * Control-plane contract between a registered application and Mithaq.
 *
 * The calling package identifies the application; Mithaq never trusts an ID
 * supplied by the caller. Streams carry opaque bytes and Mithaq never parses
 * application payloads. Lists are returned as JSON arrays so the AIDL surface
 * stays stable while entries gain fields.
 */
interface IMithaqService {
    int getApiVersion();

    /**
     * Binds the calling package for callbacks. Access still requires the user
     * to allow the app in Mithaq; registration alone grants nothing.
     */
    void registerApplication(
        int protocolVersion,
        boolean discoverable,
        IMithaqCallback callback
    );

    void unregisterApplication();

    /**
     * 0 = registered, 1 = unavailable, 2 = waiting for the user to allow it
     * in Mithaq, 3 = suspended by Mithaq's universal shutdown switch. Contacts
     * and streams are unavailable until approved.
     */
    int getApplicationState();

    /** Read-only Mithaq identity. */
    String getContactId();
    String getDisplayName();

    /** Contacts known to Mithaq, as a JSON array. */
    String listContacts();

    // Reachability.
    int requestReachability(String contactId);
    int getReachability(String contactId);

    // Virtual streams. openStream and readStream may block; call them off the UI thread.
    int openStream(String contactId, String streamName);
    int writeStream(int streamId, in byte[] data);
    byte[] readStream(int streamId, int maxBytes, long timeoutMs);
    void closeStream(int streamId);

    // New methods go at the end. Binder transaction codes follow declaration
    // order, so inserting a method earlier silently reroutes calls from
    // already-installed apps (for example writeStream landing in openStream).

    /** 0 = no live connection, 1 = direct, 2 = relayed, for the current session. */
    int getConnectionType(String contactId);
}
