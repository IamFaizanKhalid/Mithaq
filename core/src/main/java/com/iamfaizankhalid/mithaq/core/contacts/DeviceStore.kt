package com.iamfaizankhalid.mithaq.core.contacts

import android.content.Context
import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.net.isGlobalIpv6Host
import com.iamfaizankhalid.mithaq.core.util.sha256
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Endpoint(val host: String, val port: Int) {
    fun label(): String = if (host.contains(':')) "[$host]:$port" else "$host:$port"
}

/**
 * A key this device used before a key change. It stays on the device only
 * until the user dismisses the key-change notice and is never usable for a
 * connection once it has been replaced.
 */
data class PreviousKey(
    val contactId: String,
    val publicKey: ByteArray,
    val signingKey: ByteArray? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("contactId", contactId)
        .put("publicKey", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        .apply {
            signingKey?.let { put("signingKey", Base64.encodeToString(it, Base64.NO_WRAP)) }
        }

    companion object {
        fun fromJson(json: JSONObject): PreviousKey? = runCatching {
            val contactId = json.getString("contactId")
            if (!ContactId.isWellFormed(contactId)) return null
            val publicKey = Base64.decode(json.getString("publicKey"), Base64.NO_WRAP)
            if (publicKey.size != 32) return null
            if (ContactId.fromPublicKey(publicKey) != contactId) return null
            val signing = json.optString("signingKey")
                .takeIf { it.isNotEmpty() }
                ?.let { Base64.decode(it, Base64.NO_WRAP) }
                ?.takeIf { it.size == 32 }
            PreviousKey(contactId, publicKey, signing)
        }.getOrNull()
    }
}

/** Informational notice shown after a device announced a new identity key. */
data class RotationNotice(
    val oldContactId: String,
    val newContactId: String,
    val oldFingerprint: String,
    val newFingerprint: String,
    val atEpochMs: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("oldId", oldContactId)
        .put("newId", newContactId)
        .put("oldFingerprint", oldFingerprint)
        .put("newFingerprint", newFingerprint)
        .put("at", atEpochMs)

    companion object {
        fun fromJson(json: JSONObject): RotationNotice? = runCatching {
            RotationNotice(
                oldContactId = json.getString("oldId"),
                newContactId = json.getString("newId"),
                oldFingerprint = json.optString("oldFingerprint"),
                newFingerprint = json.optString("newFingerprint"),
                atEpochMs = json.optLong("at", 0L),
            )
        }.getOrNull()
    }
}

data class Device(
    val contactId: String,
    val displayName: String,
    val publicKey: ByteArray,
    /** Ed25519 public key used to verify this device's endpoint records. */
    val signingKey: ByteArray? = null,
    /**
     * Old keys this device used before a key change. Kept only until the
     * user dismisses the key-change notice, then deleted. Never accepted for
     * connections.
     */
    val previousKeys: List<PreviousKey> = emptyList(),
    /** Latest key change, shown once as an informational notice. */
    val rotationNotice: RotationNotice? = null,
    /** The device-change notification was already posted for this notice. */
    val rotationAlerted: Boolean = false,
    /** The notification was dismissed or skipped; show a list pill until reviewed. */
    val rotationPill: Boolean = false,
    /**
     * Local identity key pair this device last knew and connected with.
     * Null means the current identity key. After a restore this can point at
     * an older key pair in [com.iamfaizankhalid.mithaq.core.identity.Identity.previousKeys].
     */
    val knownLocalKeyId: String? = null,
    /**
     * Local marker: this device knew an older identity key pair before a
     * restore, so the next handshake uses that old pair and announces the
     * current key.
     */
    val awaitingMyRotation: Boolean = false,
    /** Consecutive failed attempts to tell this device about our new identity. */
    val myRotationAttempts: Int = 0,
    /** Earliest epoch time for the next sync attempt; 0 means due now. */
    val myRotationNextAttemptAtEpochMs: Long = 0L,
    val addedAtEpochMs: Long,
    val lastEndpoint: Endpoint? = null,
    val blocked: Boolean = false,
    val lastConnectedAtEpochMs: Long = 0L,
    /** Kind of the most recent live path (wifi, p2p, relay, ...). */
    val lastPathKind: String = "",
    /** Address of the most recent live path. */
    val lastPathAddress: String = "",
    /** Transport label of the most recent live path. */
    val lastPathTransport: String = "",
    val approved: Boolean = true,
    val pendingIncoming: Boolean = false,
    val pendingOutgoing: Boolean = false,
    /** The peer declined our request; ask again later without a block. */
    val rejected: Boolean = false,
    /**
     * The user asked to connect again and the request has not reached the
     * peer yet. Retried over whichever path becomes available.
     */
    val requestQueued: Boolean = false,
    /** True after the peer removed this device from its own device book. */
    val removedByPeer: Boolean = false,
    /**
     * The peer explicitly refused our handshake with a key mismatch or
     * "not a device" reason. The record stays visible as Not a device so the
     * user can remove it or pair again, but it is never dialled or shared.
     */
    val keyMismatch: Boolean = false,
    /**
     * Restored from a devices-only backup. The entry is an address-book
     * record, not a trusted device: it is never dialled, never shown as
     * reachable and must be paired fresh before it can connect.
     */
    val unpaired: Boolean = false,
    val requestEndpoint: Endpoint? = null,
    val requestTransport: String? = null,
    val requestedAtEpochMs: Long = 0L,
    /**
     * Which attempt at an outgoing request this is. A fresh "Request again"
     * bumps it so the peer can tell the new request apart from retries of the
     * attempt it already declined.
     */
    val requestAttempt: Long = 0L,
    val irohTicket: String? = null,
    val remoteApps: List<String> = emptyList(),
    val alias: String = "",
    val phoneContactId: Long = 0L,
    val phoneContactName: String = "",
    val avatarPath: String = "",
    /** "app" when set inside Mithaq, "phone" when imported from Contacts. */
    val avatarOrigin: String = "",
    /** Hash of the Mithaq image at the last successful phone sync. */
    val avatarSyncedHash: String = "",
    /** Hash of the phone photo at the last successful phone sync. */
    val avatarPhoneHash: String = "",
    /** True only while the phone photo is one Mithaq wrote. */
    val phonePhotoSetByUs: Boolean = false,
    /** Coarse device class advertised by the peer: phone, tablet, TV, ... */
    val deviceKind: String = "",
    /** Local device this device belongs to. Never shared with the peer. */
    val localContactId: String = "",
    /** Local device name shown in the devices list. */
    val localContactName: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("contactId", contactId)
        .put("displayName", displayName)
        .put("publicKey", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        .put("rotationAlerted", rotationAlerted)
        .put("rotationPill", rotationPill)
        .put("awaitingMyRotation", awaitingMyRotation)
        .put("myRotationAttempts", myRotationAttempts)
        .put("myRotationNextAttemptAt", myRotationNextAttemptAtEpochMs)
        .put("previousKeys", JSONArray().apply { previousKeys.forEach { put(it.toJson()) } })
        .apply {
            signingKey?.let { put("signingKey", Base64.encodeToString(it, Base64.NO_WRAP)) }
            rotationNotice?.let { put("rotationNotice", it.toJson()) }
            knownLocalKeyId?.takeIf { it.isNotBlank() }?.let { put("knownLocalKeyId", it) }
        }
        .put("addedAt", addedAtEpochMs)
        .put("blocked", blocked)
        .put("lastConnectedAt", lastConnectedAtEpochMs)
        .put("lastPathKind", lastPathKind)
        .put("lastPathAddress", lastPathAddress)
        .put("lastPathTransport", lastPathTransport)
        .put("approved", approved)
        .put("pendingIncoming", pendingIncoming)
        .put("pendingOutgoing", pendingOutgoing)
        .put("rejected", rejected)
        .put("requestQueued", requestQueued)
        .put("removedByPeer", removedByPeer)
        .put("keyMismatch", keyMismatch)
        .put("unpaired", unpaired)
        .put("requestedAt", requestedAtEpochMs)
        .put("requestAttempt", requestAttempt)
        .put("remoteApps", JSONArray(remoteApps))
        .put("alias", alias)
        .put("phoneContactId", phoneContactId)
        .put("phoneContactName", phoneContactName)
        .put("avatarPath", avatarPath)
        .put("avatarOrigin", avatarOrigin)
        .put("avatarSyncedHash", avatarSyncedHash)
        .put("avatarPhoneHash", avatarPhoneHash)
        .put("phonePhotoSetByUs", phonePhotoSetByUs)
        .put("deviceKind", deviceKind)
        .put("localContactId", localContactId)
        .put("localContactName", localContactName)
        .apply {
            irohTicket?.let { put("iroh", it) }
            lastEndpoint?.let {
                put("endpointHost", it.host)
                put("endpointPort", it.port)
            }
            requestEndpoint?.let {
                put("requestHost", it.host)
                put("requestPort", it.port)
            }
            requestTransport?.let { put("requestTransport", it) }
        }

    /**
     * Portable device data for a backup: identity keys and labels only.
     * Endpoints, tickets, grants, pending requests and connection history are
     * deliberately left out so a restored entry never inherits stale state.
     */
    fun toBackupJson(): JSONObject = Device(
        contactId = contactId,
        displayName = displayName,
        publicKey = publicKey,
        signingKey = signingKey,
        knownLocalKeyId = knownLocalKeyId,
        awaitingMyRotation = awaitingMyRotation,
        addedAtEpochMs = addedAtEpochMs,
        blocked = blocked,
        alias = alias,
        phoneContactId = phoneContactId,
        phoneContactName = phoneContactName,
        deviceKind = deviceKind,
        localContactId = localContactId,
        localContactName = localContactName,
    ).toJson()

    companion object {
        fun fromJson(json: JSONObject): Device {
            val host = json.optString("endpointHost").takeIf { it.isNotEmpty() }
            val port = json.optInt("endpointPort", 0)
            val requestHost = json.optString("requestHost").takeIf { it.isNotEmpty() }
            val requestPort = json.optInt("requestPort", 0)
            return Device(
                contactId = json.getString("contactId"),
                displayName = json.optString("displayName", "").ifEmpty { json.getString("contactId") },
                publicKey = Base64.decode(json.getString("publicKey"), Base64.NO_WRAP),
                signingKey = json.optString("signingKey")
                    .takeIf { it.isNotEmpty() }
                    ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
                    ?.takeIf { it.size == 32 },
                previousKeys = runCatching {
                    val array = json.optJSONArray("previousKeys") ?: JSONArray()
                    (0 until array.length()).mapNotNull { index ->
                        array.optJSONObject(index)?.let(PreviousKey::fromJson)
                    }
                }.getOrDefault(emptyList()),
                rotationNotice = json.optJSONObject("rotationNotice")
                    ?.let(RotationNotice::fromJson),
                rotationAlerted = json.optBoolean("rotationAlerted", false),
                rotationPill = json.optBoolean("rotationPill", false),
                knownLocalKeyId = json.optString("knownLocalKeyId")
                    .takeIf { it.isNotBlank() },
                awaitingMyRotation = json.optBoolean("awaitingMyRotation", false),
                myRotationAttempts = json.optInt("myRotationAttempts", 0),
                myRotationNextAttemptAtEpochMs = json.optLong("myRotationNextAttemptAt", 0L),
                addedAtEpochMs = json.optLong("addedAt", 0L),
                lastEndpoint = if (host != null && port > 0) Endpoint(host, port) else null,
                blocked = json.optBoolean("blocked", false),
                lastConnectedAtEpochMs = json.optLong("lastConnectedAt", 0L),
                lastPathKind = json.optString("lastPathKind"),
                lastPathAddress = json.optString("lastPathAddress"),
                lastPathTransport = json.optString("lastPathTransport"),
                approved = json.optBoolean("approved", true),
                pendingIncoming = json.optBoolean("pendingIncoming", false),
                pendingOutgoing = json.optBoolean("pendingOutgoing", false),
                rejected = json.optBoolean("rejected", false),
                requestQueued = json.optBoolean("requestQueued", false),
                removedByPeer = json.optBoolean("removedByPeer", false),
                keyMismatch = json.optBoolean("keyMismatch", false),
                unpaired = json.optBoolean("unpaired", false),
                requestEndpoint = if (requestHost != null && requestPort > 0) {
                    Endpoint(requestHost, requestPort)
                } else {
                    null
                },
                requestTransport = json.optString("requestTransport").takeIf { it.isNotEmpty() },
                requestedAtEpochMs = json.optLong("requestedAt", 0L),
                requestAttempt = json.optLong("requestAttempt", 0L),
                irohTicket = json.optString("iroh").takeIf { it.isNotEmpty() },
                remoteApps = runCatching {
                    val array = json.optJSONArray("remoteApps") ?: JSONArray()
                    (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) }
                }.getOrDefault(emptyList()),
                alias = json.optString("alias"),
                phoneContactId = json.optLong("phoneContactId", 0L),
                phoneContactName = json.optString("phoneContactName"),
                avatarPath = json.optString("avatarPath"),
                avatarOrigin = json.optString("avatarOrigin"),
                avatarSyncedHash = json.optString("avatarSyncedHash"),
                avatarPhoneHash = json.optString("avatarPhoneHash"),
                phonePhotoSetByUs = json.optBoolean("phonePhotoSetByUs", false),
                deviceKind = json.optString("deviceKind"),
                localContactId = json.optString("localContactId"),
                localContactName = json.optString("localContactName"),
            )
        }
    }
}

/** Durable device book. Devices are keyed by the 16-byte Mithaq ContactID. */
class DeviceStore private constructor(
    directory: File,
    private val onChange: () -> Unit,
) {
    constructor(context: Context, onChange: () -> Unit = {}) : this(context.filesDir, onChange)

    /** JVM-only entry point used by unit tests with a temporary directory. */
    internal constructor(directory: File) : this(directory, {})

    private val file = File(directory, "devices.json")
    private val removedFile = File(directory, "removed.json")
    private val lock = Any()
    private val devices = LinkedHashMap<String, Device>()

    /**
     * Devices the user removed locally. A fresh request from one of them is
     * still shown, so the peer can ask to connect again instead of being
     * silently dropped; answering the request replaces the removal.
     */
    private val removed = LinkedHashSet<String>()

    init {
        load()
    }

    private fun load() {
        if (!file.exists()) return
        var migrated = false
        runCatching {
            val array = JSONArray(file.readText())
            for (i in 0 until array.length()) {
                val stored = Device.fromJson(array.getJSONObject(i))
                val device = normalizeDevice(stored)
                if (device != stored) migrated = true
                devices[device.contactId] = device
            }
        }
        if (migrated) runCatching { persist() }
        runCatching {
            if (!removedFile.exists()) return@runCatching
            val array = JSONArray(removedFile.readText())
            for (i in 0 until array.length()) {
                removed += array.getString(i)
            }
        }
    }

    /**
     * Every device belongs to a local device. Older installs had no device
     * layer, so each device becomes its own device until the user merges them.
     */
    private fun normalizeDevice(device: Device): Device {
        val linked = device.phoneContactId != 0L
        val fallbackName = device.phoneContactName.ifBlank {
            device.alias.ifBlank { device.displayName }
        }
        val legacyName = device.localContactName.isBlank() ||
            (device.localContactId.isBlank() || device.localContactId == device.contactId) &&
            (device.localContactName == device.displayName || device.localContactName == device.alias)
        val localContactId = if (linked) {
            "phone:${device.phoneContactId}"
        } else {
            device.localContactId.ifBlank { device.contactId }
        }
        val name = if (legacyName) fallbackName else device.localContactName
        if (localContactId == device.localContactId && name == device.localContactName) return device
        return device.copy(localContactId = localContactId, localContactName = name)
    }

    fun isRemoved(contactId: String): Boolean = synchronized(lock) { contactId in removed }

    private fun rememberRemoved(contactId: String) {
        removed += contactId
        runCatching { removedFile.writeText(JSONArray(removed.toList()).toString()) }
    }

    private fun forgetRemoved(contactId: String) {
        if (removed.remove(contactId)) {
            runCatching { removedFile.writeText(JSONArray(removed.toList()).toString()) }
        }
    }

    fun all(): List<Device> = synchronized(lock) { devices.values.toList() }

    fun get(contactId: String): Device? = synchronized(lock) { devices[contactId] }

    fun upsert(device: Device) {
        val normalized = normalizeDevice(device)
        synchronized(lock) {
            devices[normalized.contactId] = normalized
            persist()
        }
        onChange()
    }

    fun remove(contactId: String) {
        synchronized(lock) {
            devices.remove(contactId)
            rememberRemoved(contactId)
            persist()
        }
        onChange()
    }

    /** Removes every device and every local-removal record. */
    fun clearAll() {
        synchronized(lock) {
            devices.clear()
            removed.clear()
            runCatching { if (removedFile.exists()) removedFile.delete() }
            persist()
        }
        onChange()
    }

    fun updateEndpoint(contactId: String, endpoint: Endpoint) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (existing.lastEndpoint == endpoint) return
            devices[contactId] = existing.copy(lastEndpoint = endpoint)
            persist()
        }
        onChange()
    }

    fun setAlias(contactId: String, alias: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            val cleaned = alias.trim().take(40)
            if (existing.alias == cleaned) return
            devices[contactId] = existing.copy(alias = cleaned)
            persist()
        }
        onChange()
    }

    /** Records the device class a peer advertised, once it is known. */
    /** Stores a previously unknown signing key without touching other state. */
    /**
     * Learns a device's Ed25519 signing key when none is stored yet. An
     * existing key is never overwritten here: changing identity goes through
     * [applyKeyChange] after the old key authenticated the connection. Returns
     * false when the offered key conflicts with the stored one.
     */
    fun setSigningKey(contactId: String, signingKey: ByteArray?): Boolean {
        if (signingKey == null || signingKey.size != 32) return true
        var changed = false
        var accepted = true
        synchronized(lock) {
            val existing = devices[contactId] ?: return true
            val stored = existing.signingKey
            if (stored != null) {
                accepted = stored.contentEquals(signingKey)
                return@synchronized
            }
            if (existing.unpaired) return@synchronized
            devices[contactId] = existing.copy(signingKey = signingKey.copyOf())
            changed = true
            persist()
        }
        if (accepted && changed) onChange()
        return accepted
    }

    fun setDeviceKind(contactId: String, deviceKind: String) {
        val kind = deviceKind.trim()
        if (kind.isEmpty()) return
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (existing.deviceKind == kind) return
            devices[contactId] = existing.copy(deviceKind = kind)
            persist()
        }
        onChange()
    }

    /** Renames a local device and every device that belongs to it. */
    fun setLocalContactName(localContactId: String, name: String) {
        val cleaned = name.trim().take(40)
        if (cleaned.isEmpty()) return
        var changed = false
        synchronized(lock) {
            devices.entries.forEach { (contactId, device) ->
                if (device.localContactId == localContactId && device.localContactName != cleaned) {
                    devices[contactId] = device.copy(localContactName = cleaned)
                    changed = true
                }
            }
            if (changed) persist()
        }
        if (changed) onChange()
    }

    /** Moves one device under another local device. */
    fun assignContact(contactId: String, localContactId: String, localContactName: String = "") {
        val targetId = localContactId.trim()
        if (targetId.isEmpty()) return
        var changed = false
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            val targetName = localContactName.trim().ifBlank {
                devices.values.firstOrNull { it.localContactId == targetId }?.localContactName.orEmpty()
            }.ifBlank { existing.localContactName }
            if (existing.localContactId == targetId && existing.localContactName == targetName) return
            devices[contactId] = existing.copy(
                localContactId = targetId,
                localContactName = targetName,
            )
            changed = true
            persist()
        }
        if (changed) onChange()
    }

    fun setPhoneContact(contactId: String, phoneContactId: Long, phoneContactName: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            val name = phoneContactName.trim()
            if (existing.phoneContactId == phoneContactId && existing.phoneContactName == name) return
            // A phone device is the local device. Every device that is linked
            // to the same phone device collapses into that device.
            val localContactId = if (phoneContactId != 0L) "phone:$phoneContactId" else existing.localContactId
            val localContactName = name.ifBlank { existing.localContactName }
            devices[contactId] = existing.copy(
                phoneContactId = phoneContactId,
                phoneContactName = name,
                localContactId = localContactId,
                localContactName = localContactName,
            )
            if (phoneContactId != 0L) {
                devices.entries.forEach { (id, device) ->
                    if (id != contactId && device.phoneContactId == phoneContactId) {
                        devices[id] = device.copy(localContactId = localContactId, localContactName = localContactName)
                    }
                }
            }
            persist()
        }
        onChange()
    }

    /**
     * Contact-owned data lives in [ContactStore]. When a device moves to a
     * different device, drop any legacy per-device copy so it cannot leak into
     * the new device.
     */
    fun clearContactMetadata(contactId: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            val cleared = existing.copy(
                phoneContactId = 0L,
                phoneContactName = "",
                avatarPath = "",
                avatarOrigin = "",
                avatarSyncedHash = "",
                avatarPhoneHash = "",
                phonePhotoSetByUs = false,
            )
            if (cleared == existing) return
            devices[contactId] = cleared
            persist()
        }
        onChange()
    }

    fun setAvatar(contactId: String, path: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (existing.avatarPath == path && existing.avatarOrigin == "app") return
            devices[contactId] = existing.copy(avatarPath = path, avatarOrigin = "app")
            persist()
        }
        onChange()
    }

    /** Clears the Mithaq avatar and stops the phone photo being re-imported. */
    fun clearAvatar(contactId: String, phoneHash: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            devices[contactId] = existing.copy(
                avatarPath = "",
                avatarOrigin = "removed",
                avatarSyncedHash = "",
                avatarPhoneHash = phoneHash,
                phonePhotoSetByUs = false,
            )
            persist()
        }
        onChange()
    }

    fun applyPhotoSync(
        contactId: String,
        path: String,
        origin: String,
        syncedHash: String,
        phoneHash: String,
        setByUs: Boolean,
    ) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            val updated = existing.copy(
                avatarPath = path,
                avatarOrigin = origin,
                avatarSyncedHash = syncedHash,
                avatarPhoneHash = phoneHash,
                phonePhotoSetByUs = setByUs,
            )
            if (updated == existing) return
            devices[contactId] = updated
            persist()
        }
        onChange()
    }

    fun setRemoteApps(contactId: String, apps: List<String>) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (existing.remoteApps == apps) return
            devices[contactId] = existing.copy(remoteApps = apps)
            persist()
        }
        onChange()
    }

    fun setIroh(contactId: String, ticket: String?) {
        if (ticket.isNullOrBlank()) return
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (existing.irohTicket == ticket) return
            devices[contactId] = existing.copy(irohTicket = ticket)
            persist()
        }
        onChange()
    }

    fun markConnected(contactId: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            devices[contactId] = existing.copy(lastConnectedAtEpochMs = System.currentTimeMillis())
            persist()
        }
        onChange()
    }

    /**
     * Remembers the last path a device actually connected over. Called while
     * building snapshots, so it deliberately never invokes [onChange].
     */
    fun rememberLastPath(
        contactId: String,
        kind: String,
        address: String,
        transport: String,
    ) {
        val cleanKind = kind.trim()
        val cleanAddress = address.trim()
        val cleanTransport = transport.trim()
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (existing.lastPathKind == cleanKind &&
                existing.lastPathAddress == cleanAddress &&
                existing.lastPathTransport == cleanTransport
            ) {
                return
            }
            devices[contactId] = existing.copy(
                lastPathKind = cleanKind,
                lastPathAddress = cleanAddress,
                lastPathTransport = cleanTransport,
            )
            persist()
        }
    }

    fun setBlocked(contactId: String, blocked: Boolean) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            devices[contactId] = existing.copy(blocked = blocked)
            persist()
        }
        onChange()
    }

    /** Marks an outgoing request as waiting for the peer's decision. */
    fun markPendingOutgoing(contactId: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (existing.approved) return
            devices[contactId] = existing.copy(
                pendingOutgoing = true,
                rejected = false,
                requestQueued = false,
                removedByPeer = false,
            )
            persist()
        }
        onChange()
    }

    /**
     * Queues a fresh outgoing request. The connection manager keeps trying
     * every path until the request reaches the peer or the user changes state.
     */
    fun queueRequest(contactId: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (existing.approved || existing.blocked || existing.keyMismatch) return
            devices[contactId] = existing.copy(
                pendingOutgoing = true,
                pendingIncoming = false,
                rejected = false,
                requestQueued = true,
                requestAttempt = maxOf(System.currentTimeMillis(), existing.requestAttempt + 1),
                removedByPeer = false,
            )
            persist()
        }
        onChange()
    }

    /** Remembers the newest attempt seen for a pending request. */
    fun noteRequestAttempt(contactId: String, attempt: Long) {
        if (attempt <= 0L) return
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (attempt <= existing.requestAttempt) return
            devices[contactId] = existing.copy(requestAttempt = attempt)
            persist()
        }
        onChange()
    }

    /** Arrived: stop retrying; the peer has the request now. */
    fun markRequestDelivered(contactId: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (!existing.requestQueued) return
            devices[contactId] = existing.copy(requestQueued = false)
            persist()
        }
        onChange()
    }

    /** The peer removed this device; keep the record but stop sharing with it. */
    fun markRemovedByPeer(contactId: String): Device? {
        val result = synchronized(lock) {
            val existing = devices[contactId] ?: return null
            val updated = existing.copy(
                approved = false,
                // Keep an explicit local block, but a pending request is
                // stored as blocked only until the user answers it.
                blocked = existing.blocked && !existing.pendingIncoming,
                pendingIncoming = false,
                pendingOutgoing = false,
                rejected = false,
                requestQueued = false,
                removedByPeer = true,
                remoteApps = emptyList(),
            )
            devices[contactId] = updated
            persist()
            updated
        }
        onChange()
        return result
    }

    /**
     * The peer explicitly refused our handshake with a permanent key reason.
     * Keep the record as "not a device" so the UI stops showing it as merely
     * unavailable, drop all connection/share state, and stop dialling it.
     */
    fun markKeyMismatch(contactId: String): Device? {
        val result = synchronized(lock) {
            val existing = devices[contactId] ?: return null
            if (existing.keyMismatch) return null
            val updated = existing.copy(
                approved = false,
                pendingIncoming = false,
                pendingOutgoing = false,
                rejected = false,
                requestQueued = false,
                removedByPeer = false,
                keyMismatch = true,
                awaitingMyRotation = false,
                myRotationAttempts = 0,
                myRotationNextAttemptAtEpochMs = 0L,
                knownLocalKeyId = null,
                previousKeys = emptyList(),
                rotationNotice = null,
                rotationAlerted = false,
                rotationPill = false,
                lastEndpoint = null,
                irohTicket = null,
                requestEndpoint = null,
                requestTransport = null,
                requestedAtEpochMs = 0L,
                remoteApps = emptyList(),
            )
            devices[contactId] = updated
            persist()
            updated
        }
        onChange()
        return result
    }

    /** Clears a previous "Not a device" mismatch after a fresh pairing succeeds. */
    fun clearKeyMismatch(contactId: String): Device? {
        val result = synchronized(lock) {
            val existing = devices[contactId] ?: return null
            if (!existing.keyMismatch) return existing
            val updated = existing.copy(keyMismatch = false)
            devices[contactId] = updated
            persist()
            updated
        }
        onChange()
        return result
    }

    /**
     * Stores an authenticated inbound request. The device stays blocked and
     * unapproved until the user explicitly allows it.
     */
    fun addPendingIncoming(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
        endpoint: Endpoint?,
        transport: String,
        deviceKind: String = "",
        attempt: Long = 0L,
        signingKey: ByteArray? = null,
    ): Device? {
        if (ContactId.fromPublicKey(publicKey) != contactId) return null
        val validSigningKey = signingKey?.takeIf { it.size == 32 }?.copyOf()
        val now = System.currentTimeMillis()
        val result = synchronized(lock) {
            // A request replaces a previous local removal: the user is being
            // asked again, so they can allow or block instead of the request
            // disappearing without a trace.
            forgetRemoved(contactId)
            val existing = devices[contactId]
            if (existing != null) {
                if (!existing.publicKey.contentEquals(publicKey)) return null
                if (existing.approved) return existing
                val updated = existing.copy(
                    displayName = displayName.ifBlank { existing.displayName },
                    pendingIncoming = true,
                    pendingOutgoing = false,
                    rejected = false,
                    requestQueued = false,
                    blocked = true,
                    removedByPeer = false,
                    keyMismatch = false,
                    unpaired = false,
                    requestEndpoint = endpoint,
                    requestTransport = transport,
                    requestedAtEpochMs = now,
                    requestAttempt = if (attempt > 0L) {
                        maxOf(attempt, existing.requestAttempt)
                    } else {
                        existing.requestAttempt
                    },
                    deviceKind = deviceKind.ifBlank { existing.deviceKind },
                    signingKey = validSigningKey ?: existing.signingKey,
                )
                devices[contactId] = updated
                persist()
                updated
            } else {
                val device = Device(
                    contactId = contactId,
                    displayName = displayName.ifBlank { contactId },
                    publicKey = publicKey,
                    signingKey = validSigningKey,
                    addedAtEpochMs = now,
                    lastEndpoint = endpoint,
                    blocked = true,
                    approved = false,
                    pendingIncoming = true,
                    rejected = false,
                    requestQueued = false,
                    removedByPeer = false,
                    requestEndpoint = endpoint,
                    requestTransport = transport,
                    requestedAtEpochMs = now,
                    requestAttempt = if (attempt > 0L) attempt else now,
                    deviceKind = deviceKind,
                    localContactId = contactId,
                    localContactName = displayName.ifBlank { contactId },
                )
                devices[contactId] = device
                persist()
                device
            }
        }
        onChange()
        return result
    }

    /** Allows a pending device to connect. */
    fun approve(contactId: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            devices[contactId] = existing.copy(
                approved = true,
                blocked = false,
                pendingIncoming = false,
                pendingOutgoing = false,
                rejected = false,
                requestQueued = false,
                removedByPeer = false,
                keyMismatch = false,
                unpaired = false,
            )
            persist()
        }
        onChange()
    }

    /**
     * Declines a request without blocking the peer. The identity stays saved,
     * so the peer may ask again and the user can still allow it later.
     */
    fun reject(contactId: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            devices[contactId] = existing.copy(
                approved = false,
                blocked = false,
                pendingIncoming = false,
                pendingOutgoing = false,
                rejected = false,
                requestQueued = false,
            )
            persist()
        }
        onChange()
    }

    /** The peer declined our request; keep the record and offer a retry. */
    fun markRejected(contactId: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            devices[contactId] = existing.copy(
                approved = false,
                pendingIncoming = false,
                pendingOutgoing = false,
                rejected = true,
                requestQueued = false,
            )
            persist()
        }
        onChange()
    }

    /** Denies a pending request and keeps the identity blocked. */
    fun deny(contactId: String) {
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            devices[contactId] = existing.copy(
                approved = false,
                blocked = true,
                pendingIncoming = false,
                pendingOutgoing = false,
                rejected = false,
                requestQueued = false,
            )
            persist()
        }
        onChange()
    }

    /**
     * Drops stale requests so a script cannot fill the small pending queue
     * forever. Only requests that were never approved are removed.
     */
    fun expirePendingIncoming(maxAgeMs: Long) {
        val now = System.currentTimeMillis()
        var changed = false
        synchronized(lock) {
            val expired = devices.values.filter {
                it.pendingIncoming && !it.pendingOutgoing && !it.approved &&
                    it.requestedAtEpochMs > 0 && now - it.requestedAtEpochMs > maxAgeMs
            }
            if (expired.isEmpty()) return
            expired.forEach { devices.remove(it.contactId) }
            persist()
            changed = true
        }
        if (changed) onChange()
    }

    private fun persist() {
        val array = JSONArray()
        devices.values.forEach { array.put(it.toJson()) }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(array.toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    /**
     * Restores portable device entries from a backup.
     *
     * When [unpaired] is true (the backup did not include identity keys) each
     * entry is stored as an address-book record only: it keeps its labels and
     * keys for reference but is never dialled or trusted until paired fresh.
     * Existing active devices are never downgraded, and a restored active
     * entry upgrades an existing unpaired one.
     *
     * [defaultKnownLocalKeyId] is the backed-up local identity key that a
     * device without an explicit [Device.knownLocalKeyId] last knew.
     */
    fun restoreFromBackup(
        array: JSONArray,
        unpaired: Boolean,
        awaitingMyRotation: Boolean = false,
        defaultKnownLocalKeyId: String? = null,
        legacyAwaitingKnownLocalKeyId: String? = null,
    ): Int {
        var changed = 0
        synchronized(lock) {
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index) ?: continue
                val parsed = runCatching { Device.fromJson(json) }.getOrNull() ?: continue
                if (!ContactId.isWellFormed(parsed.contactId)) continue
                if (parsed.publicKey.size != 32) continue
                if (ContactId.fromPublicKey(parsed.publicKey) != parsed.contactId) continue
                val knownKeyId = if (unpaired) {
                    null
                } else {
                    parsed.knownLocalKeyId ?: if (parsed.awaitingMyRotation) {
                        legacyAwaitingKnownLocalKeyId ?: defaultKnownLocalKeyId
                    } else {
                        defaultKnownLocalKeyId
                    }
                }
                val existing = devices[parsed.contactId]
                if (existing != null) {
                    if (unpaired) continue
                    if (!existing.unpaired) continue
                    devices[parsed.contactId] = normalizeDevice(
                        parsed.copy(
                            unpaired = false,
                            keyMismatch = false,
                            approved = true,
                            previousKeys = emptyList(),
                            rotationNotice = null,
                            rotationAlerted = false,
                            rotationPill = false,
                            knownLocalKeyId = knownKeyId,
                            awaitingMyRotation = awaitingMyRotation,
                            myRotationAttempts = 0,
                            myRotationNextAttemptAtEpochMs = 0L,
                        ),
                    )
                    changed++
                    continue
                }
                val restored = if (unpaired) {
                    parsed.copy(
                        unpaired = true,
                        approved = false,
                        pendingIncoming = false,
                        pendingOutgoing = false,
                        rejected = false,
                        requestQueued = false,
                        removedByPeer = false,
                        keyMismatch = false,
                        signingKey = null,
                        previousKeys = emptyList(),
                        rotationNotice = null,
                        rotationAlerted = false,
                        rotationPill = false,
                        knownLocalKeyId = null,
                        awaitingMyRotation = false,
                        myRotationAttempts = 0,
                        myRotationNextAttemptAtEpochMs = 0L,
                        lastEndpoint = null,
                        irohTicket = null,
                        lastConnectedAtEpochMs = 0L,
                        requestEndpoint = null,
                        requestTransport = null,
                        requestedAtEpochMs = 0L,
                        requestAttempt = 0L,
                        remoteApps = emptyList(),
                    )
                } else {
                    parsed.copy(
                        unpaired = false,
                        keyMismatch = false,
                        approved = true,
                        previousKeys = emptyList(),
                        rotationNotice = null,
                        rotationAlerted = false,
                        rotationPill = false,
                        knownLocalKeyId = knownKeyId,
                        awaitingMyRotation = awaitingMyRotation,
                        myRotationAttempts = 0,
                        myRotationNextAttemptAtEpochMs = 0L,
                    )
                }
                devices[restored.contactId] = normalizeDevice(restored)
                changed++
            }
            if (changed > 0) persist()
        }
        if (changed > 0) onChange()
        return changed
    }

    /** Finds a device by its current ContactID. */
    fun resolve(contactId: String): Device? = synchronized(lock) { devices[contactId] }

    /** Finds the device whose old key matches [publicKey], if any. */
    fun findRetiredKey(publicKey: ByteArray): Device? = synchronized(lock) {
        devices.values.firstOrNull { device ->
            !device.unpaired && !device.keyMismatch &&
                device.previousKeys.any { it.publicKey.contentEquals(publicKey) }
        }
    }

    /** Finds a device that still stores [contactId] as an old, retired key. */
    fun findRetiredContactId(contactId: String): Device? = synchronized(lock) {
        devices.values.firstOrNull { device ->
            !device.unpaired && !device.keyMismatch &&
                device.previousKeys.any { it.contactId == contactId }
        }
    }

    /**
     * Adopts a new identity key announced by a device over a handshake that
     * was authenticated with the key we already trust. The old key is kept
     * only until the user dismisses the key-change notice, then deleted.
     */
    fun applyKeyChange(
        knownContactId: String,
        newPublicKey: ByteArray,
        newSigningKey: ByteArray? = null,
    ): Device? {
        if (newPublicKey.size != 32) return null
        val newId = ContactId.fromPublicKey(newPublicKey)
        var result: Device? = null
        synchronized(lock) {
            val existing = devices[knownContactId] ?: return@synchronized
            if (existing.unpaired) return@synchronized
            if (newId == existing.contactId) {
                result = existing
                return@synchronized
            }
            if (!existing.approved) return@synchronized
            if (devices.containsKey(newId)) return@synchronized
            if (existing.previousKeys.any { it.publicKey.contentEquals(newPublicKey) }) {
                return@synchronized
            }
            // A key that was already retired by any device can never become
            // current again; that would be a rollback to a replaced key.
            if (devices.values.any { device ->
                    device.previousKeys.any {
                        it.contactId == newId || it.publicKey.contentEquals(newPublicKey)
                    }
                }
            ) {
                return@synchronized
            }
            if (devices.values.any { it !== existing && it.contactId == newId }) {
                return@synchronized
            }
            val signing = newSigningKey?.takeIf { it.size == 32 }?.copyOf()
                ?: return@synchronized
            val oldKey = PreviousKey(
                contactId = existing.contactId,
                publicKey = existing.publicKey.copyOf(),
                signingKey = existing.signingKey?.copyOf(),
            )
            val updated = normalizeDevice(
                existing.copy(
                    contactId = newId,
                    publicKey = newPublicKey.copyOf(),
                    signingKey = signing,
                    previousKeys = existing.previousKeys + oldKey,
                    rotationNotice = RotationNotice(
                        oldContactId = existing.contactId,
                        newContactId = newId,
                        oldFingerprint = fingerprintOf(existing.publicKey),
                        newFingerprint = fingerprintOf(newPublicKey),
                        atEpochMs = System.currentTimeMillis(),
                    ),
                    rotationAlerted = false,
                    rotationPill = false,
                    irohTicket = null,
                    lastEndpoint = null,
                    requestEndpoint = null,
                    requestTransport = null,
                ),
            )
            devices.remove(existing.contactId)
            devices[newId] = updated
            persist()
            result = updated
        }
        if (result != null) onChange()
        return result
    }

    /**
     * Dismisses the key-change notice and deletes the device's old key from
     * this device.
     */
    fun dismissRotationNotice(contactId: String) {
        val existing = get(contactId) ?: return
        if (existing.rotationNotice == null && !existing.rotationAlerted &&
            !existing.rotationPill && existing.previousKeys.isEmpty()
        ) return
        synchronized(lock) {
            val current = devices[contactId] ?: return
            devices[contactId] = current.copy(
                previousKeys = emptyList(),
                rotationNotice = null,
                rotationAlerted = false,
                rotationPill = false,
            )
            persist()
        }
        onChange()
    }

    /** Records that the Android device-change notification was posted once. */
    fun markRotationAlerted(contactId: String) {
        var changed = false
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (existing.rotationAlerted) return
            if (existing.rotationNotice == null) return
            devices[contactId] = existing.copy(rotationAlerted = true)
            persist()
            changed = true
        }
        if (changed) onChange()
    }

    /** Shows the persistent "Device changed" pill after the alert is dismissed. */
    fun showRotationPill(contactId: String) {
        var changed = false
        synchronized(lock) {
            val existing = devices[contactId] ?: return
            if (existing.rotationPill) return
            if (existing.rotationNotice == null) return
            devices[contactId] = existing.copy(rotationPill = true)
            persist()
            changed = true
        }
        if (changed) onChange()
    }

    /**
     * Local identity key pairs still needed to connect with a device.
     * A key is needed while any device not yet synced records it as the
     * local key it knows. Legacy awaiting devices without a recorded key
     * fall back to [legacyAwaitingKeyId].
     */
    fun neededLocalKeyIds(legacyAwaitingKeyId: String? = null): Set<String> {
        synchronized(lock) {
            val needed = HashSet<String>()
            var needsLegacyFallback = false
            for (device in devices.values) {
                if (device.unpaired || device.keyMismatch) continue
                val known = device.knownLocalKeyId
                if (!known.isNullOrBlank()) {
                    needed += known
                } else if (device.awaitingMyRotation) {
                    needsLegacyFallback = true
                }
            }
            if (needsLegacyFallback && !legacyAwaitingKeyId.isNullOrBlank()) {
                needed += legacyAwaitingKeyId
            }
            return needed
        }
    }

    /**
     * Marks every known device as still knowing an older local identity key
     * after a restore. Devices that already have a recorded key keep it;
     * the rest last knew [defaultKnownLocalKeyId] (the identity before the
     * restore).
     */
    fun markAllAwaitingMyRotation(
        defaultKnownLocalKeyId: String? = null,
        legacyAwaitingLocalKeyId: String? = null,
    ) {
        var changed = false
        synchronized(lock) {
            for ((id, device) in devices.entries.toList()) {
                if (device.unpaired || device.keyMismatch || !device.approved) continue
                val known = device.knownLocalKeyId ?: if (device.awaitingMyRotation) {
                    legacyAwaitingLocalKeyId ?: defaultKnownLocalKeyId
                } else {
                    defaultKnownLocalKeyId
                }
                val next = device.copy(
                    awaitingMyRotation = true,
                    knownLocalKeyId = known,
                    myRotationAttempts = 0,
                    myRotationNextAttemptAtEpochMs = 0L,
                )
                if (next == device) continue
                devices[id] = next
                changed = true
            }
            if (changed) persist()
        }
        if (changed) onChange()
    }

    /** The device learned our current identity key; stop using the old one. */
    fun markMyRotationDelivered(contactId: String, currentLocalKeyId: String? = null) {
        var changed = false
        synchronized(lock) {
            val current = devices[contactId] ?: return
            val known = currentLocalKeyId ?: current.knownLocalKeyId
            if (!current.awaitingMyRotation &&
                current.myRotationAttempts == 0 &&
                current.myRotationNextAttemptAtEpochMs == 0L &&
                current.knownLocalKeyId == known
            ) {
                return
            }
            devices[contactId] = current.copy(
                awaitingMyRotation = false,
                knownLocalKeyId = known,
                myRotationAttempts = 0,
                myRotationNextAttemptAtEpochMs = 0L,
            )
            persist()
            changed = true
        }
        if (changed) onChange()
    }

    /**
     * Records that a sync attempt could not be confirmed and advances the
     * persisted retry schedule. Returns the updated device, or null when it
     * no longer needs syncing.
     */
    fun markMyRotationAttemptFailed(
        contactId: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Device? {
        val updated = synchronized(lock) {
            val current = devices[contactId] ?: return null
            if (!current.awaitingMyRotation) return null
            val attempts = current.myRotationAttempts + 1
            val next = current.copy(
                myRotationAttempts = attempts,
                myRotationNextAttemptAtEpochMs = RotationSync.nextAttemptAt(nowEpochMs, attempts),
            )
            devices[contactId] = next
            persist()
            next
        }
        onChange()
        return updated
    }

    /** Adds a device only if the key matches its claimed ContactID. */
    fun addFromInvite(invite: InviteCode.Parsed): AddDeviceResult {
        // Prefer a globally routable IPv6 endpoint: an invite usually travels
        // over the internet, where that is the only address without NAT. A
        // ULA or link-local address is not portable, so it stays a fallback.
        val endpoint = invite.endpoints.firstOrNull { isGlobalIpv6Host(it.host) }
            ?: invite.endpoints.firstOrNull()
        val result = add(
            invite.contactId,
            invite.displayName,
            invite.publicKey,
            endpoint,
            approved = false,
            pendingOutgoing = true,
            deviceKind = invite.deviceKind,
            signingKey = invite.signingKey,
        )
        if (result is AddDeviceResult.Added || result is AddDeviceResult.AlreadyExists) {
            invite.irohTicket?.let { setIroh(invite.contactId, it) }
        }
        return result
    }

    /**
     * Adds (or updates) a device whose key was learned from a nearby discovery
     * card. The caller must have validated the key against the device ID.
     *
     * A user-initiated add starts unapproved: the peer is asked to allow the
     * connection and no application stream can open until it does.
     */
    fun add(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
        endpoint: Endpoint?,
        approved: Boolean = true,
        pendingOutgoing: Boolean = false,
        deviceKind: String = "",
        signingKey: ByteArray? = null,
    ): AddDeviceResult {
        val derived = ContactId.fromPublicKey(publicKey)
        if (derived != contactId) return AddDeviceResult.Invalid("device id does not match key")
        val result = synchronized(lock) {
            forgetRemoved(contactId)
            val existing = devices[contactId]
            if (existing != null) {
                if (!existing.publicKey.contentEquals(publicKey)) {
                    AddDeviceResult.Invalid("device id already exists with a different key")
                } else {
                    val updated = existing.copy(
                        displayName = displayName.ifBlank { existing.displayName },
                        signingKey = signingKey ?: existing.signingKey,
                        lastEndpoint = endpoint ?: existing.lastEndpoint,
                        approved = existing.approved || approved,
                        pendingOutgoing = if (existing.approved || approved) {
                            false
                        } else {
                            existing.pendingOutgoing || pendingOutgoing
                        },
                        rejected = if (existing.approved || approved) {
                            false
                        } else {
                            existing.rejected
                        },
                        requestQueued = if (existing.approved || approved) {
                            false
                        } else {
                            existing.requestQueued || pendingOutgoing
                        },
                        requestAttempt = if (existing.approved || approved) {
                            existing.requestAttempt
                        } else if (existing.requestAttempt == 0L && pendingOutgoing) {
                            System.currentTimeMillis()
                        } else {
                            existing.requestAttempt
                        },
                        removedByPeer = false,
                        keyMismatch = false,
                        unpaired = false,
                        deviceKind = deviceKind.ifBlank { existing.deviceKind },
                    )
                    devices[contactId] = updated
                    persist()
                    AddDeviceResult.AlreadyExists(updated)
                }
            } else {
                val device = Device(
                    contactId = contactId,
                    displayName = displayName.ifBlank { contactId },
                    publicKey = publicKey,
                    signingKey = signingKey?.takeIf { it.size == 32 }?.copyOf(),
                    addedAtEpochMs = System.currentTimeMillis(),
                    lastEndpoint = endpoint,
                    approved = approved,
                    pendingOutgoing = pendingOutgoing,
                    requestQueued = !approved && pendingOutgoing,
                    requestAttempt = if (!approved && pendingOutgoing) {
                        System.currentTimeMillis()
                    } else {
                        0L
                    },
                    deviceKind = deviceKind,
                    localContactId = contactId,
                    localContactName = displayName.ifBlank { contactId },
                )
                devices[device.contactId] = device
                persist()
                AddDeviceResult.Added(device)
            }
        }
        onChange()
        return result
    }

    fun safetyFingerprint(contactId: String): String? {
        val device = get(contactId) ?: return null
        return fingerprintOf(device.publicKey)
    }

    private fun fingerprintOf(publicKey: ByteArray): String =
        sha256(publicKey).take(8).joinToString("") { "%02x".format(it) }
}

sealed interface AddDeviceResult {
    data class Added(val device: Device) : AddDeviceResult
    data class AlreadyExists(val device: Device) : AddDeviceResult
    data class Invalid(val reason: String) : AddDeviceResult
}

/**
 * Outcome of adding a device found by address or Bluetooth. [added] is false
 * when the device was already a device, so the UI does not ask where to file
 * an existing device again.
 */
data class AddNearbyDeviceResult(
    val message: String,
    val deviceId: String = "",
    val displayName: String = "",
    val added: Boolean = false,
)

/** A device returned with a pairing code, plus whether it was new. */
data class DeviceAddOutcome(
    val device: Device,
    val added: Boolean,
)

object InviteCode {
    private const val PREFIX = "MTHQ1."
    private const val COMPACT_PREFIX = "MTHQ2."
    private val PAIRING_CODE = Regex("^[2-9A-HJ-NP-Z]{6}$")

    data class Parsed(
        val contactId: String,
        val displayName: String,
        val publicKey: ByteArray,
        val endpoints: List<Endpoint> = emptyList(),
        val irohTicket: String? = null,
        val deviceKind: String = "",
        val signingKey: ByteArray? = null,
        val pairingCode: String? = null,
    )

    fun create(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
        endpoints: List<Endpoint> = emptyList(),
        irohTicket: String? = null,
        deviceKind: String = "",
        signingKey: ByteArray? = null,
    ): String {
        val json = JSONObject()
            .put("v", 1)
            .put("id", contactId)
            .put("name", displayName)
            .put("key", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        signingKey?.takeIf { it.size == 32 }?.let {
            json.put("sign", Base64.encodeToString(it, Base64.NO_WRAP))
        }
        deviceKind.takeIf { it.isNotBlank() }?.let { json.put("kind", it) }
        if (endpoints.isNotEmpty()) {
            json.put("ep", JSONArray().apply {
                endpoints.forEach { endpoint ->
                    put(JSONObject().put("h", endpoint.host).put("p", endpoint.port))
                }
            })
        }
        if (!irohTicket.isNullOrBlank()) json.put("iroh", irohTicket)
        return PREFIX + Base64.encodeToString(
            json.toString().toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
    }

    /**
     * Compact share code: public key, signing key, optional expired-safe
     * pairing code, name and device kind. It is small enough for a QR code
     * scanned by an ordinary phone camera, unlike the full invite card.
     */
    fun createCompact(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
        signingKey: ByteArray? = null,
        pairingCode: String? = null,
        deviceKind: String = "",
    ): String {
        require(publicKey.size == 32) { "invalid public key" }
        require(ContactId.fromPublicKey(publicKey) == contactId) { "device id does not match key" }
        fun part(value: ByteArray): String =
            Base64.encodeToString(value, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        fun textPart(value: String): String = if (value.isBlank()) {
            "-"
        } else {
            part(value.toByteArray(Charsets.UTF_8))
        }
        val code = pairingCode?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        if (code != null) require(PAIRING_CODE.matches(code)) { "invalid pairing code" }
        return COMPACT_PREFIX + listOf(
            part(publicKey),
            signingKey?.takeIf { it.size == 32 }?.let(::part) ?: "-",
            code ?: "-",
            textPart(displayName.trim().take(64)),
            textPart(deviceKind.trim().take(16)),
        ).joinToString(".")
    }

    fun isCompact(code: String): Boolean = code.trim().startsWith(COMPACT_PREFIX)

    private fun parseCompact(trimmed: String): Parsed {
        val parts = trimmed.removePrefix(COMPACT_PREFIX).split('.')
        require(parts.size == 5) { "invalid share code" }
        fun part(value: String): ByteArray = Base64.decode(
            value,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        fun textPart(value: String): String =
            if (value == "-") "" else String(part(value), Charsets.UTF_8).trim()
        val publicKey = part(parts[0])
        require(publicKey.size == 32) { "invalid public key" }
        val signingKey = if (parts[1] == "-") {
            null
        } else {
            part(parts[1]).also { require(it.size == 32) { "invalid signing key" } }
        }
        val pairingCode = if (parts[2] == "-") {
            null
        } else {
            parts[2].uppercase().also { require(PAIRING_CODE.matches(it)) { "invalid pairing code" } }
        }
        val displayName = textPart(parts[3]).take(64)
        val deviceKind = textPart(parts[4]).take(16)
        return Parsed(
            contactId = ContactId.fromPublicKey(publicKey),
            displayName = displayName,
            publicKey = publicKey,
            deviceKind = deviceKind,
            signingKey = signingKey,
            pairingCode = pairingCode,
        )
    }

    fun parse(code: String): Parsed {
        val trimmed = code.trim()
        if (trimmed.startsWith(COMPACT_PREFIX)) return parseCompact(trimmed)
        require(trimmed.startsWith(PREFIX)) { "not a Mithaq invite code" }
        val raw = Base64.decode(
            trimmed.removePrefix(PREFIX),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        val json = runCatching { JSONObject(raw.toString(Charsets.UTF_8)) }.getOrElse {
            // Keep malformed or excessively nested JSON from escaping as an
            // Error through callers that only catch exceptions.
            throw IllegalArgumentException("invalid invite code", it)
        }
        require(json.optInt("v", 0) == 1) { "unsupported invite version" }
        val contactId = json.getString("id")
        require(ContactId.isWellFormed(contactId)) { "invalid device id" }
        val publicKey = Base64.decode(json.getString("key"), Base64.NO_WRAP)
        require(publicKey.size == 32) { "invalid public key" }
        require(ContactId.fromPublicKey(publicKey) == contactId) { "invalid device id" }
        val signingKey = json.optString("sign")
            .takeIf { it.isNotEmpty() }
            ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
            ?.takeIf { it.size == 32 }
        val endpoints = runCatching {
            val array = json.optJSONArray("ep") ?: JSONArray()
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val host = item.optString("h").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val port = item.optInt("p", 0)
                if (port in 1..65535) Endpoint(host, port) else null
            }
        }.getOrDefault(emptyList())
        return Parsed(
            contactId = contactId,
            displayName = json.optString("name", ""),
            publicKey = publicKey,
            endpoints = endpoints,
            irohTicket = json.optString("iroh").takeIf { it.isNotEmpty() },
            deviceKind = json.optString("kind"),
            signingKey = signingKey,
        )
    }
}

class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("mithaq_profile", Context.MODE_PRIVATE)

    var displayName: String
        get() = prefs.getString("displayName", "") ?: ""
        set(value) {
            prefs.edit().putString("displayName", value.trim().take(40)).commit()
        }
}
