// Mithaq SDK, API version 1. Pre-release; see docs/V1.md.
package com.iamfaizankhalid.mithaq.sdk;

import com.iamfaizankhalid.mithaq.sdk.IMithaqCallback;
import com.iamfaizankhalid.mithaq.sdk.MithaqResult;

/**
 * Control-plane contract between an application and Mithaq.
 *
 * The calling package is the application's identity and its implicit port.
 * Device IDs are addressed like an IP address. Virtual connections carry an
 * ordered byte stream with half-close and receiver-window backpressure; this
 * interface exposes handles and primitive results so the public SDK can map
 * them onto standard Java socket semantics.
 */
interface IMithaqService {
    int getApiVersion();

    /**
     * Registers the calling package for callbacks and opens its port for new
     * incoming connections. Access still requires the user to allow the app
     * in Mithaq; registration alone grants nothing.
     */
    void registerApplication(IMithaqCallback callback);

    /** Removes the callback, closes the port and resets live connections. */
    void unregisterApplication();

    /**
     * 0 = registered, 1 = unavailable, 2 = waiting for the user to allow it
     * in Mithaq, 3 = suspended by Mithaq's universal shutdown switch.
     */
    int getApplicationState();

    /** Read-only Mithaq identity. */
    String getContactId();
    String getDisplayName();

    /**
     * Approved contacts as a JSON array of
     * {id, name, devices: [{id, name, kind?, available}]}.
     */
    String listContacts();

    // Reachability.
    int requestReachability(String deviceId);
    int getReachability(String deviceId);

    // Listener control. Existing connections survive stopListening.
    void startListening();
    void stopListening();

    // Virtual connections. May block; call them off the UI thread.
    /** Result status is ok or a MithaqConnectError code; handle is valid on ok. */
    MithaqResult connect(String deviceId, long timeoutMs);
    /** Result status is ConnectionIo; data holds bytes when ok. */
    MithaqResult readConnection(int handle, int maxBytes, long timeoutMs);
    /** Result status is ConnectionIo; may block while the receive window is full. */
    int writeConnection(int handle, in byte[] data);
    int shutdownOutput(int handle);
    int shutdownInput(int handle);
    void closeConnection(int handle);
    int available(int handle);
}
