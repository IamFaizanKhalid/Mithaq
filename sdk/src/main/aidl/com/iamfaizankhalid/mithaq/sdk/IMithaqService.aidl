// Mithaq SDK, API version 3.
package com.iamfaizankhalid.mithaq.sdk;

import com.iamfaizankhalid.mithaq.sdk.IMithaqCallback;

/**
 * Control-plane contract between a registered application and Mithaq.
 *
 * Streams carry opaque bytes. Mithaq never parses application payloads. Lists
 * are returned as JSON arrays so the AIDL surface stays stable while entries
 * gain fields.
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

    /**
     * 0 = approved, 1 = access revoked, 2 = waiting for the user to allow it
     * in Mithaq. Contacts and streams are unavailable until approved.
     */
    int getApplicationState(String appId);

    // Identity and contacts.
    String getContactId();
    String getDisplayName();
    void setDisplayName(String displayName);
    String getInviteCode();

    /** 0 = added, 1 = already present, 2 = invalid/self. */
    int addContact(String inviteCode);
    void removeContact(String contactId);
    void setContactBlocked(String contactId, boolean blocked);
    /** Allows a pending contact request. */
    void approveContact(String contactId);
    /** Denies a pending contact request and keeps the identity blocked. */
    void denyContact(String contactId);
    String listContacts();

    // On-demand discovery. There is no background polling.
    void scan(long timeoutMs);
    String listDiscovered();

    // Nearby discovery. A visible device answers probes from unknown peers.
    boolean isDiscoverable();
    void setDiscoverable(boolean visible);
    /**
     * Adds a peer from the current [listDiscovered] cache by pinning its key.
     * Returns "ADDED", "EXISTS", "UNKNOWN", "SELF" or "INVALID".
     */
    String addContactFromNearby(String contactId);

    // Reachability.
    int requestReachability(String contactId);
    int getReachability(String contactId);

    // Virtual streams. openStream and readStream may block; call them off the UI thread.
    int openStream(String appId, String contactId, String streamName);
    int writeStream(int streamId, in byte[] data);
    byte[] readStream(int streamId, int maxBytes, long timeoutMs);
    void closeStream(int streamId);
}
