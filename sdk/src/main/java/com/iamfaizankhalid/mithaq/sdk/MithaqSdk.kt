package com.iamfaizankhalid.mithaq.sdk

/**
 * Stable, application-facing entry points into Mithaq.
 *
 * Only this module is part of the public Mithaq contract. Applications never
 * link against Mithaq's internal `:core` module.
 */
object MithaqSdk {
    /** Bumped only when the AIDL contract changes incompatibly. */
    const val API_VERSION: Int = 1

    const val SERVICE_ACTION: String = "com.iamfaizankhalid.mithaq.SERVICE"

    const val PERMISSION: String = "com.iamfaizankhalid.mithaq.permission.ACCESS_SERVICE"
}
