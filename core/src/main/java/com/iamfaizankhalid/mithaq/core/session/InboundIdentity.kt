package com.iamfaizankhalid.mithaq.core.session

import com.iamfaizankhalid.mithaq.core.contacts.Device
import com.iamfaizankhalid.mithaq.core.contacts.DeviceStore
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityHandshake

/** Outcome of checking an inbound handshake against a known device. */
internal data class InboundIdentityDecision(
    val accepted: Boolean,
    val contactId: String,
    val signingKey: ByteArray?,
    /** The offered key is an old key this device has already replaced. */
    val retiredKey: Boolean = false,
)

/**
 * Identity checks shared by the Iroh/TCP and Bluetooth inbound handshake
 * paths. Keeping one implementation ensures an old key can never be accepted
 * by one transport while rejected by another.
 */
internal object InboundIdentity {
    fun acceptKnownDevice(
        devices: DeviceStore,
        device: Device,
        initiatorId: String,
        remoteKey: ByteArray,
        handshake: IdentityHandshake?,
        log: (String) -> Unit = {},
    ): InboundIdentityDecision {
        val offeredPublicKey = handshake?.publicKey
        val offeredSigningKey = handshake?.signingKey
        val currentId = device.contactId
        val currentSigning = device.signingKey

        if (remoteKey.contentEquals(device.publicKey)) {
            // A restored device dials once with the key we already saved and
            // announces its new key in the handshake payload. The connection
            // authenticated with the trusted old key is what lets us accept it.
            if (offeredPublicKey != null &&
                !offeredPublicKey.contentEquals(device.publicKey)
            ) {
                if (offeredSigningKey == null || offeredSigningKey.size != 32) {
                    log("identity: ${device.displayName} announced a new key without a signing key")
                    return InboundIdentityDecision(
                        accepted = false,
                        contactId = currentId,
                        signingKey = currentSigning,
                    )
                }
                val updated = devices.applyKeyChange(
                    knownContactId = device.contactId,
                    newPublicKey = offeredPublicKey,
                    newSigningKey = offeredSigningKey,
                )
                if (updated == null) {
                    log("identity: could not apply a new key for ${device.displayName}")
                    return InboundIdentityDecision(
                        accepted = false,
                        contactId = currentId,
                        signingKey = currentSigning,
                    )
                }
                log("identity: ${device.displayName} announced a new key over the old key")
                return InboundIdentityDecision(
                    accepted = true,
                    contactId = updated.contactId,
                    signingKey = updated.signingKey,
                )
            }
            return when {
                offeredSigningKey == null -> InboundIdentityDecision(
                    accepted = true,
                    contactId = currentId,
                    signingKey = currentSigning,
                )
                currentSigning == null -> {
                    devices.setSigningKey(device.contactId, offeredSigningKey)
                    InboundIdentityDecision(
                        accepted = true,
                        contactId = currentId,
                        signingKey = offeredSigningKey,
                    )
                }
                currentSigning.contentEquals(offeredSigningKey) -> InboundIdentityDecision(
                    accepted = true,
                    contactId = currentId,
                    signingKey = offeredSigningKey,
                )
                else -> InboundIdentityDecision(
                    accepted = false,
                    contactId = currentId,
                    signingKey = currentSigning,
                )
            }
        }

        if (device.previousKeys.any { it.publicKey.contentEquals(remoteKey) }) {
            log("identity: rejected old key for ${device.displayName}")
            return InboundIdentityDecision(
                accepted = false,
                contactId = currentId,
                signingKey = currentSigning,
                retiredKey = true,
            )
        }

        return InboundIdentityDecision(
            accepted = false,
            contactId = currentId,
            signingKey = currentSigning,
        )
    }

    /**
     * Builds the responder's Noise payload: our current Noise and signing
     * public keys. If the initiator authenticated with an old key, receiving
     * this payload over that trusted connection lets it adopt our new key.
     */
    fun responderPayload(identity: Identity): ByteArray =
        IdentityHandshake.encode(identity.publicKey, identity.signingPublicKey)
}
