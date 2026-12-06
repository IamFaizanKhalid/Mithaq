package com.iamfaizankhalid.mithaq.core.device

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Coarse device class used for the icon shown next to a Mithaq identity.
 *
 * This is informational only. It is never used to authenticate a peer or to
 * decide what a contact may do; the identity is always the public key.
 */
enum class DeviceKind(val id: String, val label: String) {
    PHONE("phone", "Phone"),
    TABLET("tablet", "Tablet"),
    LAPTOP("laptop", "Laptop"),
    TV("tv", "TV"),
    WATCH("watch", "Watch"),
    CAR("car", "Car"),
    UNKNOWN("unknown", "Device");

    companion object {
        fun parse(value: String?): DeviceKind? =
            entries.firstOrNull { it.id.equals(value?.trim(), ignoreCase = true) }

        /**
         * Best available kind for a contact: the kind the peer advertised, its
         * old saved value, or a guess from a human-readable device name.
         */
        fun from(value: String?, name: String? = null): DeviceKind =
            parse(value) ?: inferFromName(name) ?: UNKNOWN

        /** Detects the kind of the device this process is running on. */
        fun detect(context: Context): DeviceKind {
            val pm = context.packageManager
            fun has(feature: String): Boolean = runCatching {
                pm.hasSystemFeature(feature)
            }.getOrDefault(false)

            if (has(PackageManager.FEATURE_LEANBACK) ||
                has(PackageManager.FEATURE_TELEVISION) ||
                has("android.hardware.type.television")
            ) {
                return TV
            }
            if (has(PackageManager.FEATURE_WATCH) ||
                has("android.hardware.type.watch")
            ) {
                return WATCH
            }
            if (has(PackageManager.FEATURE_AUTOMOTIVE) ||
                has("android.hardware.type.automotive")
            ) {
                return CAR
            }
            if (has("android.hardware.type.pc")) return LAPTOP

            val byName = inferFromName(listOf(Build.MODEL, Build.DEVICE, Build.PRODUCT)
                .filterNotNull()
                .joinToString(" "))
            if (byName == TABLET || byName == LAPTOP || byName == TV) return byName

            val smallestWidth = context.resources.configuration.smallestScreenWidthDp
            if (smallestWidth >= 600) return TABLET
            return PHONE
        }

        /**
         * Guesses a kind from a device name. Used for contacts added before
         * device kinds were exchanged, and as a fallback when a peer does not
         * advertise one.
         */
        fun inferFromName(name: String?): DeviceKind? {
            val value = name?.trim()?.lowercase() ?: return null
            if (value.isEmpty()) return null
            return when {
                value.contains("watch") -> WATCH
                value.contains(" tv") || value.startsWith("tv") ||
                    value.contains("bravia") || value.contains("chromecast") ||
                    value.contains("fire tv") || value.contains("firetv") ||
                    value.contains("android tv") || value.contains("google tv") ||
                    value.contains("apple tv") || value.contains("nvidia shield") ||
                    value.contains("mi box") -> TV
                value.contains("car") || value.contains("automotive") ||
                    value.contains("head unit") -> CAR
                value.contains("laptop") || value.contains("notebook") ||
                    value.contains("macbook") || value.contains("thinkpad") ||
                    value.contains("surface") || value.contains("galaxy book") ||
                    value.contains("redmi book") || value.contains("matebook") ||
                    value.contains("chromebook") -> LAPTOP
                value.contains("tab") || value.contains("tablet") ||
                    value.contains("ipad") -> TABLET
                value.contains("iphone") || value.contains("pixel") ||
                    value.contains("galaxy") || value.contains("sm-") ||
                    value.contains("redmi") || value.contains("poco") ||
                    value.contains("oneplus") || value.contains("oppo") ||
                    value.contains("vivo") || value.contains("realme") ||
                    value.contains("moto") || value.contains("huawei") ||
                    value.contains("honor") || value.contains("nothing phone") ||
                    value.contains("phone") -> PHONE
                else -> null
            }
        }
    }
}
