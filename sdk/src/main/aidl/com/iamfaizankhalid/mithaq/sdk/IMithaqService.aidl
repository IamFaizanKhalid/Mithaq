// Mithaq SDK, API version 1. Pre-release; see docs/SDK.md.
package com.iamfaizankhalid.mithaq.sdk;

import com.iamfaizankhalid.mithaq.sdk.IMithaqCallback;
import com.iamfaizankhalid.mithaq.sdk.MithaqResult;

/**
 * Control-plane contract between an application and Mithaq.
 *
 * The calling package is the application's identity and its own routing
 * namespace. Device IDs are addressed like host names; numeric ports 1..65535
 * select an endpoint inside the peer application. A virtual connection carries
 * an ordered byte stream with half-close and receiver-window backpressure; this
 * interface exposes handles and primitive results so the public SDK can map
 * them onto standard Java socket semantics.
 */
interface IMithaqService {
    int getApiVersion();

    /**
     * Registers the calling package for callbacks and state events. No port is
     * opened by registration itself. Access still requires the user to allow
     * the app in Mithaq; registration alone grants nothing.
     */
    void registerApplication(IMithaqCallback callback);

    /** Removes the callback, closes every port and resets live connections. */
    void unregisterApplication();

    /**
     * 0 = registered, 1 = unavailable, 2 = waiting for the user to allow it
     * in Mithaq, 3 = suspended by Mithaq's universal shutdown switch.
     */
    int getApplicationState();

    /** This device's Mithaq device ID and display name. */
    String getDeviceId();
    String getDisplayName();

    /**
     * Approved contacts as a JSON array of
     * {id, name, devices: [{id, name, kind?, available}]}.
     */
    String listContacts();

    // Reachability.
    int requestReachability(String deviceId);
    int getReachability(String deviceId);

    // Port listeners. Existing connections survive closePort.
    /** Opens a port for incoming connections; false if not registered or invalid. */
    boolean listen(int port);
    /** Stops accepting new connections on a port; existing connections stay. */
    void closePort(int port);

    // Virtual connections. May block; call them off the UI thread.
    /** Result status is ok or a MithaqConnectError code; handle is valid on ok. */
    MithaqResult connect(String deviceId, int port, long timeoutMs);
    /** Result status is ConnectionIo; data holds bytes when ok. */
    MithaqResult readConnection(int handle, int maxBytes, long timeoutMs);
    /** Result status is ConnectionIo; may block while the receive window is full. */
    int writeConnection(int handle, in byte[] data);
    int shutdownOutput(int handle);
    int shutdownInput(int handle);
    void closeConnection(int handle);
    int available(int handle);

    /** The approved contact that owns [deviceId], or empty if it is not public. */
    String getContactId(String deviceId);
}
