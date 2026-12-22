package com.iamfaizankhalid.mithaq.core.session

import com.iamfaizankhalid.mithaq.core.contacts.Contact
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityHandshake
import com.iamfaizankhalid.mithaq.core.identity.KeyRotation

/** Outcome of checking an inbound handshake against a known contact. */
internal data class InboundIdentityDecision(
    val accepted: Boolean,
    val contactId: String,
    val signingKey: ByteArray?,
    /**
     * The offered Noise key is already retired for this contact. The
     * handshake may finish only so msg2 can deliver the signed proof of the
     * move; the caller must close the channel instead of adopting a session.
     */
    val retiredKey: Boolean = false,
    /** A competing successor was seen and stored for the user to review. */
    val conflict: Boolean = false,
)

/**
 * Identity checks shared by the Iroh/TCP and Bluetooth inbound handshake
 * paths. Keeping one implementation ensures a retired key or a competing
 * restore can never be accepted by one transport while rejected by another.
 */
internal object InboundIdentity {
    fun acceptKnownContact(
        contacts: ContactStore,
        contact: Contact,
        initiatorId: String,
        remoteKey: ByteArray,
        handshake: IdentityHandshake?,
        log: (String) -> Unit = {},
    ): InboundIdentityDecision {
        val offeredSigningKey = handshake?.signingKey
        val currentId = contact.contactId
        val currentSigning = contact.signingKey

        if (remoteKey.contentEquals(contact.publicKey)) {
            // A restored device dials once with the key we already saved. Its
            // payload proves the signed move to the new key, so save that key
            // now and use it for every later connection.
            val chain = handshake?.chain
            if (!chain.isNullOrEmpty()) {
                val rotated = contacts.applyRotationChain(
                    contact.contactId,
                    chain.last().toPublicKey,
                    chain,
                )
                val expectedSigning = rotated?.signingKey
                if (rotated != null &&
                    expectedSigning != null &&
                    (offeredSigningKey == null ||
                        expectedSigning.contentEquals(offeredSigningKey))
                ) {
                    return InboundIdentityDecision(
                        accepted = true,
                        contactId = rotated.contactId,
                        signingKey = expectedSigning,
                    )
                }
                val conflicted = contacts.get(currentId)?.rotationConflict == true
                if (conflicted) logCompeting(contact, log)
                return InboundIdentityDecision(
                    accepted = false,
                    contactId = currentId,
                    signingKey = currentSigning,
                    conflict = conflicted,
                )
            }
            val stored = contact.signingKey
            return when {
                offeredSigningKey == null -> InboundIdentityDecision(
                    accepted = true,
                    contactId = currentId,
                    signingKey = stored,
                )
                stored == null -> {
                    contacts.setSigningKey(contact.contactId, offeredSigningKey)
                    InboundIdentityDecision(
                        accepted = true,
                        contactId = currentId,
                        signingKey = offeredSigningKey,
                    )
                }
                stored.contentEquals(offeredSigningKey) -> InboundIdentityDecision(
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

        if (contacts.resolvedRetiredKey(initiatorId, remoteKey) != null) {
            val chain = handshake?.chain
            // A restored backup offering a move chain with a retired key is
            // either repeating an accepted move or presenting a competing
            // successor. Apply the check only to surface conflicts; a retired
            // key is never adopted, even if the chain is valid.
            if (!chain.isNullOrEmpty()) {
                contacts.applyRotationChain(contact.contactId, remoteKey, chain)
            }
            val conflicted = contacts.get(currentId)?.rotationConflict == true
            if (conflicted) {
                logCompeting(contact, log)
                return InboundIdentityDecision(
                    accepted = false,
                    contactId = currentId,
                    signingKey = currentSigning,
                    conflict = true,
                )
            }
            // A true old device still gets msg2 with the signed chain so it
            // can lock itself, but the caller closes the channel immediately
            // afterwards instead of adopting a session.
            log("identity: retired key rejected for ${contact.displayName}; sending move proof only")
            return InboundIdentityDecision(
                accepted = true,
                contactId = currentId,
                signingKey = currentSigning,
                retiredKey = true,
            )
        }

        val chain = handshake?.chain
        val rotated = if (!chain.isNullOrEmpty()) {
            contacts.applyRotationChain(contact.contactId, remoteKey, chain)
                ?: contacts.applyRotationChain(remoteKey, chain)
        } else {
            null
        }
        val expectedSigning = rotated?.signingKey
        if (rotated != null &&
            (offeredSigningKey == null ||
                expectedSigning == null ||
                expectedSigning.contentEquals(offeredSigningKey))
        ) {
            return InboundIdentityDecision(
                accepted = true,
                contactId = rotated.contactId,
                signingKey = expectedSigning,
            )
        }
        val conflicted = contacts.get(currentId)?.rotationConflict == true ||
            rotated?.rotationConflict == true
        if (conflicted) logCompeting(contact, log)
        return InboundIdentityDecision(
            accepted = false,
            contactId = currentId,
            signingKey = currentSigning,
            conflict = conflicted,
        )
    }

    /**
     * Builds the responder's Noise payload. When the incoming peer used a
     * retired key, first carries the contact's move chain so the old device
     * can verify it was superseded and lock itself. The local identity's own
     * move chain is appended when it fits, so a peer still waiting for our
     * restore proof receives it in the same message. If both chains are too
     * long for one payload, the old-device proof wins because the handshake
     * already authenticated our current static key.
     */
    fun responderPayload(identity: Identity, retiredContact: Contact?): ByteArray {
        val retiredChain = retiredContact?.rotationChain.orEmpty()
        val ownChain = identity.rotationChain
        val chain = when {
            retiredChain.isEmpty() -> ownChain
            ownChain.isEmpty() -> retiredChain
            retiredChain.size + ownChain.size <= KeyRotation.MAX_CHAIN ->
                retiredChain + ownChain
            else -> retiredChain.takeLast(KeyRotation.MAX_CHAIN)
        }
        return IdentityHandshake.encode(identity.signingPublicKey, chain)
    }

    /** Finds a stored contact whose history includes a record in [chain]. */
    fun contactForChain(
        contacts: ContactStore,
        chain: List<com.iamfaizankhalid.mithaq.core.identity.KeyRotation>,
    ): Contact? = chain.firstNotNullOfOrNull { record ->
        contacts.resolve(record.from) ?: contacts.resolve(record.to)
    }

    fun logCompeting(contact: Contact, log: (String) -> Unit) {
        log("identity: competing device change for ${contact.displayName}; conflict flagged")
    }
}
