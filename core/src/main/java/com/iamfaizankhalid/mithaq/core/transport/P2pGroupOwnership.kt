package com.iamfaizankhalid.mithaq.core.transport

/**
 * Exact Wi-Fi Direct group identity that Mithaq created.
 *
 * `WifiP2pManager.removeGroup()` is device-scoped: it removes whichever group
 * is current, including one owned by Cast, Android Auto, Quick Share, or
 * another app. A group is therefore removable only while its exact name and
 * owner role still match the group Mithaq recorded forming.
 */
internal data class OwnedP2pGroup(
    val networkName: String,
    val isGroupOwner: Boolean,
)

/** A snapshot of the framework's current group. */
internal data class P2pGroupSnapshot(
    val networkName: String?,
    val isGroupOwner: Boolean,
)

internal object WifiP2pGroupOwnership {
    /**
     * Records a group only when it appeared while Mithaq's own connect attempt
     * was in flight and no group was present before that attempt started. A
     * group merely joined or observed is never claimed.
     */
    fun claim(
        snapshot: P2pGroupSnapshot?,
        ownConnectAttemptActive: Boolean,
    ): OwnedP2pGroup? {
        if (!ownConnectAttemptActive) return null
        val name = snapshot?.networkName?.takeIf { it.isNotBlank() } ?: return null
        return OwnedP2pGroup(name, snapshot.isGroupOwner)
    }

    /** True only when the live framework snapshot is the exact recorded group. */
    fun matches(snapshot: P2pGroupSnapshot?, owned: OwnedP2pGroup?): Boolean {
        if (snapshot == null || owned == null) return false
        return snapshot.networkName == owned.networkName &&
            snapshot.isGroupOwner == owned.isGroupOwner
    }

    /** A stale teardown must not erase the marker for a newer group. */
    fun shouldClear(stored: OwnedP2pGroup?, removed: OwnedP2pGroup?): Boolean =
        stored != null && removed != null && stored == removed
}
