package com.iamfaizankhalid.mithaq.core.wake

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Optional, manifest-only wake declaration for an approved application.
 *
 * An application that wants Mithaq to wake it when an incoming stream arrives
 * while it is not running declares an exported service guarded by Mithaq's
 * access permission, with an intent filter for [ACTION] and [PORTS_METADATA]
 * listing the ports it accepts as a comma-separated integer list. No SDK or
 * AIDL change is required: Mithaq only binds the service so the application can
 * register and open its ports, then releases the paused stream.
 */
object AppWakeManifest {
    const val ACTION = "com.iamfaizankhalid.mithaq.action.WAKE"
    const val PORTS_METADATA = "com.iamfaizankhalid.mithaq.WAKE_PORTS"

    /**
     * Standard binder transaction Mithaq sends after binding so the service
     * can verify its caller UID before doing any work. No AIDL is involved.
     */
    const val VERIFY_TRANSACTION = android.os.IBinder.FIRST_CALL_TRANSACTION + 0x57
    const val MAX_PORTS = 64
    const val MAX_DECLARATIONS = 16

    data class Declaration(
        val packageName: String,
        val serviceClass: String,
        val ports: Set<Int>,
    )

    /** Returns the declared ports, or null when the value is absent or invalid. */
    fun parsePorts(raw: String?): Set<Int>? {
        if (raw.isNullOrBlank()) return null
        val ports = LinkedHashSet<Int>()
        for (part in raw.split(',')) {
            val token = part.trim()
            if (token.isEmpty()) return null
            val port = token.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            ports += port
            if (ports.size > MAX_PORTS) return null
        }
        return ports.takeIf { it.isNotEmpty() }
    }

    /**
     * Reads valid wake declarations from exactly [appId]. Every service must be
     * exported, enabled, guarded by Mithaq's own access permission, and carry a
     * valid port list; anything else is ignored rather than trusted.
     */
    fun declarations(
        context: Context,
        appId: String,
        requiredPermission: String,
    ): List<Declaration> {
        if (appId.isBlank()) return emptyList()
        val pm = context.packageManager
        val intent = Intent(ACTION).setPackage(appId)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
            }
        }.getOrDefault(emptyList())
        val out = LinkedHashMap<String, Declaration>()
        for (info in resolved.asSequence().mapNotNull { it.serviceInfo }.take(MAX_DECLARATIONS)) {
            if (info.packageName != appId) continue
            if (!info.exported || !info.enabled) continue
            if (info.applicationInfo?.enabled != true) continue
            if (info.permission != requiredPermission) continue
            val className = info.name ?: continue
            val ports = parsePorts(info.metaData?.getString(PORTS_METADATA)) ?: continue
            out[className] = Declaration(appId, className, ports)
        }
        return out.values.toList()
    }

    /** Finds the first valid declaration for [appId] that includes [port]. */
    fun find(
        context: Context,
        appId: String,
        port: Int,
        requiredPermission: String,
    ): Declaration? =
        declarations(context, appId, requiredPermission).firstOrNull { port in it.ports }
}
