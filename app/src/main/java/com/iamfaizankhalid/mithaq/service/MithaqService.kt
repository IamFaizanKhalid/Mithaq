package com.iamfaizankhalid.mithaq.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.iamfaizankhalid.mithaq.sdk.IMithaqCallback
import com.iamfaizankhalid.mithaq.sdk.IMithaqService
import com.iamfaizankhalid.mithaq.sdk.MithaqSdk

/**
 * M0 boundary stub. It validates the exported AIDL service and permission
 * model; no identity, discovery, transport or routing logic exists yet.
 */
class MithaqService : Service() {

    private val binder = object : IMithaqService.Stub() {
        override fun getApiVersion(): Int = MithaqSdk.API_VERSION

        override fun registerApplication(
            appId: String?,
            protocolVersion: Int,
            discoverable: Boolean,
            callback: IMithaqCallback?,
        ) {
            callback?.onServiceStateChanged(STATE_REGISTERED)
        }

        override fun unregisterApplication(appId: String?) = Unit
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private companion object {
        const val STATE_REGISTERED = 0
    }
}
