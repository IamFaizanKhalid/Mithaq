package com.iamfaizankhalid.mithaq

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas

/** Real launcher icons for the Apps list, cached per package. */
object AppIcons {
    private val cache = HashMap<String, Bitmap?>()

    fun load(context: Context, packageName: String): Bitmap? = synchronized(cache) {
        cache.getOrPut(packageName) {
            runCatching {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                val side = 96
                val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, side, side)
                drawable.draw(canvas)
                bitmap
            }.getOrNull()
        }
    }
}
