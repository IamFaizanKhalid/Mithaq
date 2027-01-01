package com.iamfaizankhalid.mithaq.core

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import com.iamfaizankhalid.mithaq.core.contacts.AddDeviceResult
import com.iamfaizankhalid.mithaq.core.contacts.Device
import com.iamfaizankhalid.mithaq.core.contacts.DeviceStore
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.contacts.Contact
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.contacts.ProfileStore
import com.iamfaizankhalid.mithaq.core.contacts.RequestNotifier
import com.iamfaizankhalid.mithaq.core.contacts.RotationNotice
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import com.iamfaizankhalid.mithaq.core.discovery.DiscoveredPeer
import com.iamfaizankhalid.mithaq.core.discovery.LanDiscovery
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityBackup
import com.iamfaizankhalid.mithaq.core.net.NatConfidence
import com.iamfaizankhalid.mithaq.core.net.NatDiagnostics
import com.iamfaizankhalid.mithaq.core.net.NatDiagnosticsService
import com.iamfaizankhalid.mithaq.core.net.NatTraversal
import com.iamfaizankhalid.mithaq.core.net.StunServer
import com.iamfaizankhalid.mithaq.core.net.StunStore
import com.iamfaizankhalid.mithaq.core.session.ConnectionManager
import com.iamfaizankhalid.mithaq.core.session.PeerConnection
import com.iamfaizankhalid.mithaq.core.session.PeerConnectionHost
import com.iamfaizankhalid.mithaq.core.session.Reachability
import com.iamfaizankhalid.mithaq.core.rendezvous.PairingTicket
import com.iamfaizankhalid.mithaq.core.rendezvous.RendezvousClient
import com.iamfaizankhalid.mithaq.core.rendezvous.RelayStore
import com.iamfaizankhalid.mithaq.core.rendezvous.ServerStore
import com.iamfaizankhalid.mithaq.core.transport.BleTransport
import com.iamfaizankhalid.mithaq.core.transport.IrohTransport
import com.iamfaizankhalid.mithaq.core.transport.TcpTransport
import com.iamfaizankhalid.mithaq.core.transport.WifiP2pTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

// Application-facing views and snapshots returned by MithaqEngine.


/**
 * How an app's live session is carried. Local links and a direct Iroh path are
 * both "direct"; only a relay hop is "relayed". NONE means there is no live
 * session, so there is no type to report yet.
 */
object AppConnectionType {
    const val NONE = 0
    const val DIRECT = 1
    const val RELAYED = 2
}

/** Application-facing events from the Mithaq engine. */
interface MithaqAppCallback {
    fun onServiceState(state: Int)

    /** A new incoming connection was accepted on one of the application's ports. */
    fun onIncomingConnection(handleId: Int, deviceId: String, port: Int)

    /** A connection ended because of a reset; buffered bytes are gone. */
    fun onConnectionReset(handleId: Int)

    /** A public device's reachability changed. */
    fun onDeviceReachabilityChanged(deviceId: String, reachability: Int)

    /** The public contact book changed for this contact ID. */
    fun onContactChanged(contactId: String)

    /** Internal path change notice; the public SDK does not expose transport type. */
    fun onConnectionTypeChanged(contactId: String, type: Int)
}

/** Connection errors that the service maps onto standard Java socket errors. */
object MithaqConnectError {
    const val UNKNOWN_HOST = 1
    const val REFUSED = 2
    const val NO_ROUTE = 3
    const val TIMEOUT = 4
    const val SECURITY = 5
}

class MithaqConnectException(
    val code: Int,
    message: String? = null,
    cause: Throwable? = null,
) : IOException(message, cause)

data class MithaqReadResult(val status: Int, val data: ByteArray? = null)

data class DeviceView(
    val contactId: String,
    val displayName: String,
    val peerDisplayName: String,
    val reachability: Int,
    val remoteApps: List<String>,
    val endpoint: String?,
    val transport: String?,
    val pathKind: String?,
    val pathAddress: String?,
    val blocked: Boolean,
    val addedAtEpochMs: Long,
    val lastConnectedAtEpochMs: Long,
    val nearby: Boolean = false,
    val approved: Boolean = true,
    val pendingIncoming: Boolean = false,
    val pendingOutgoing: Boolean = false,
    /** A fresh request is being retried until it reaches the peer. */
    val requestQueued: Boolean = false,
    /** The peer declined our request; a fresh request is allowed. */
    val rejected: Boolean = false,
    /** The peer removed this device; it stays visible but is no longer added. */
    val removedByPeer: Boolean = false,
    /** The peer refused the handshake with a key mismatch; no longer added. */
    val keyMismatch: Boolean = false,
    /** Restored from a contacts-only backup; must be paired fresh. */
    val unpaired: Boolean = false,
    /** The device announced a new identity key; dismissible notice. */
    val rotationNotice: RotationNotice? = null,
    /** The Android device-change notification was already posted. */
    val rotationAlerted: Boolean = false,
    /** The notification was dismissed or skipped; show a "Device changed" pill. */
    val rotationPill: Boolean = false,
    /**
     * This device still knows our pre-restore identity. The engine keeps
     * retrying until a handshake confirms the new key; show "Not synced".
     */
    val awaitingMyRotation: Boolean = false,
    val requestedAtEpochMs: Long = 0L,
    val paths: List<PathView> = emptyList(),
    /** The most recent path that carried this device, shown after it closes. */
    val lastPath: PathView? = null,
    val phoneContactId: Long = 0L,
    val phoneContactName: String = "",
    val avatarPath: String = "",
    val avatarOrigin: String = "",
    val avatarSyncedHash: String = "",
    val avatarPhoneHash: String = "",
    val phonePhotoSetByUs: Boolean = false,
    val deviceKind: DeviceKind = DeviceKind.UNKNOWN,
    val localContactId: String = "",
    val localContactName: String = "",
    /** This pending request arrived as a MithaqDrop offer. */
    val dropOffer: Boolean = false,
    /** Stream bytes uploaded to this device and downloaded from it. */
    val bytesSent: Long = 0L,
    val bytesReceived: Long = 0L,
)

/**
 * A local contact: one contact entry with one or more Mithaq devices underneath.
 * The link is local to this device. It is derived from the phonebook link when
 * one exists, and otherwise a device is its own contact.
 */
data class ContactView(
    val localContactId: String,
    val displayName: String,
    val phoneContactId: Long,
    val phoneContactName: String,
    val avatarPath: String,
    val avatarOrigin: String = "",
    val avatarSyncedHash: String = "",
    val avatarPhoneHash: String = "",
    val phonePhotoSetByUs: Boolean = false,
    val devices: List<DeviceView>,
    val reachability: Int,
    val approved: Boolean,
    val blocked: Boolean,
    val pendingIncoming: Boolean,
    val pendingOutgoing: Boolean,
    val requestQueued: Boolean = false,
    val rejected: Boolean = false,
    val removedByPeer: Boolean = false,
    val keyMismatch: Boolean = false,
    val unpaired: Boolean = false,
    /** At least one device in this contact still needs our new identity. */
    val awaitingMyRotation: Boolean = false,
    val nearby: Boolean,
    val addedAtEpochMs: Long = 0L,
    val lastConnectedAtEpochMs: Long = 0L,
    val commonApps: List<String> = emptyList(),
    val dropOffer: Boolean = false,
)

data class BluetoothPeerView(
    val mac: String,
    val displayName: String,
    val psm: Int,
    val tag: String,
    val kind: DeviceKind = DeviceKind.UNKNOWN,
    val knownContactId: String?,
    val rssi: Int = 0,
)

/**
 * A phone held close enough for MithaqDrop. The approval screen shows only
 * the device name and kind, the way NameDrop does.
 */
data class DropCandidateView(
    val tag: String,
    val displayName: String,
    val kind: DeviceKind,
)

data class AppView(
    val appId: String,
    val protocolVersion: Int,
    val lastActiveEpochMs: Long,
    val openStreams: Int,
    val activeContacts: Int,
    val approved: Boolean,
    val revoked: Boolean,
    val approvedAtEpochMs: Long,
    val running: Boolean,
    val streamsOpened: Int = 0,
    val bytesSent: Long = 0L,
    val bytesReceived: Long = 0L,
)

enum class PhotoSyncMode { OFF, PHONE_TO_MITHAQ, MITHAQ_TO_PHONE, BI_DIRECTIONAL }

/** A locally shared hotspot and the QR payload that pairs with it. */
data class HotspotShare(
    val ssid: String,
    val password: String?,
    val code: String,
)

data class ConnectionOptions(
    val bluetooth: Boolean = true,
    val autoBluetooth: Boolean = false,
    /**
     * Listen with a high transmit power and long-range (coded) PHY scanning so
     * nearby devices are found further away. Off by default because it costs
     * battery; it changes discovery range, not transfer speed.
     */
    val bluetoothHighPower: Boolean = false,
    val wifi: Boolean = true,
    val autoWifi: Boolean = false,
    val wifiDirect: Boolean = true,
    /** Optional short-code introduction, on unless the user turns it off. */
    val rendezvous: Boolean = true,
    val iroh: Boolean = true,
    /**
     * Public relays are on by default so peers behind restrictive NATs can
     * still connect. Turning Relay off keeps Iroh on direct paths only (LAN,
     * global IPv6 or a mapped port), but saved tickets and DHT refresh still
     * try direct Iroh addresses. If Relay signaling is on, selected relays may
     * still introduce the peers for hole punching; relay paths are rejected.
     */
    val relay: Boolean = true,
    /**
     * Relay signaling: when Relay traffic is off, a relay may still introduce
     * the two devices so they can try a direct path. Turning this off removes
     * relay device entirely and leaves direct addresses only. This is
     * separate from Iroh's n0 address discovery (`irohDiscovery`).
     */
    val signaling: Boolean = true,
    /**
     * Wi-Fi Aware connects two nearby devices without a shared network or a
     * system invitation. It is a separate radio mode, so it has its own
     * switch rather than riding on the plain Wi-Fi one.
     */
    val wifiAware: Boolean = true,
    /**
     * When Iroh cannot open a path, try the peer's published public address
     * over plain TCP. This is the fallback for networks that block UDP.
     */
    val tcpFallback: Boolean = true,
    /**
     * Signed endpoint records on the public BitTorrent DHT. On by default:
     * this device publishes its current addresses for approved contacts and
     * fetches a device's fresh signed record only when a connection is being
     * requested and its saved ticket did not answer.
     */
    val endpointRefresh: Boolean = true,
    /**
     * Iroh's built-in n0 DNS/pkarr address discovery. Off by default: it
     * continuously publishes and looks up this endpoint through Iroh's public
     * infrastructure, which Mithaq does not need because contacts exchange
     * tickets themselves and Discovery uses the DHT above.
     */
    val irohDiscovery: Boolean = false,
    /** STUN is on by default; turning it off stops all probes immediately. */
    val stun: Boolean = true,
)

/** One physical route to a device, for the device details list. */
data class PathView(
    val transport: String,
    val address: String,
    val active: Boolean,
    val standby: Boolean,
    val mac: String? = null,
    val ip: String? = null,
    val relay: String? = null,
    val note: String? = null,
    /** A remembered path from an earlier connection, not currently open. */
    val closed: Boolean = false,
)

data class AppConnectionView(
    val streamId: Int,
    val appId: String,
    val contactId: String,
    val displayName: String,
    /** Destination port; 0 for a physical link row that is not a connection. */
    val port: Int,
    val incoming: Boolean,
    val transport: String,
    val openForMs: Long,
    val bytes: Long,
    val streamOpen: Boolean = true,
    val activeLink: Boolean = true,
)

data class AppAnalytics(
    val streamsOpened: Int,
    val bytesSent: Long,
    val bytesReceived: Long,
)

data class DiagCheck(
    val group: String,
    val label: String,
    val status: Int,
    val detail: String,
)

object DiagStatus {
    const val PASS = 0
    const val WARN = 1
    const val FAIL = 2
    const val SKIP = 3

    /** The check has not reported yet; the UI shows a spinner. */
    const val RUNNING = 4
}

/** What a selective restore actually changed on this device. */
data class RestoreSummary(
    val identityRestored: Boolean = false,
    val contactsRestored: Int = 0,
    val contactsUnpaired: Boolean = false,
    val settingsRestored: Boolean = false,
    val appSettingsRestored: Int = 0,
)

data class EngineSnapshot(
    val contactId: String,
    val displayName: String,
    val inviteCode: String,
    val tcpPort: Int,
    val devices: List<DeviceView>,
    val contacts: List<ContactView> = emptyList(),
    val discovered: List<DiscoveredPeer>,
    val nearbyVisible: Boolean,
    val registeredApps: List<String>,
    val apps: List<AppView>,
    val bluetoothPeers: List<BluetoothPeerView>,
    val bluetoothEnabled: Boolean,
    val bluetoothSupported: Boolean,
    val bluetoothReady: Boolean,
    val sessions: List<String>,
    val log: List<String>,
    val options: ConnectionOptions = ConnectionOptions(),
    val appConnections: List<AppConnectionView> = emptyList(),
    val photoSync: PhotoSyncMode = PhotoSyncMode.OFF,
    val deviceKind: DeviceKind = DeviceKind.UNKNOWN,
    /** Last explicit NAT/STUN diagnostic snapshot, if a test was run. */
    val nat: NatDiagnostics? = null,
    /** MithaqDrop is on: Mithaq looks for a phone held close while it is open. */
    val mithaqDrop: Boolean = false,
    val dropCandidate: DropCandidateView? = null,
    /**
     * A device that was just added or approved and can still be filed under an
     * existing contact. Dismissing leaves it as its own contact.
     */
    val pendingContactOffer: String? = null,
    /** A device proved this identity moved to a newer device; stop using it. */
    val identityLocked: Boolean = false,
    /** The universal shutdown switch stopped all connection operations. */
    val connectionsSuspended: Boolean = false,
)
