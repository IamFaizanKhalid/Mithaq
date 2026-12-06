package com.iamfaizankhalid.mithaq

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

/** Copies a picked image into app storage and returns its path. */
object Avatars {
    private const val MAX = 512

    fun save(context: Context, uri: Uri, key: String): String? = runCatching {
        val bitmap = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it)
        } ?: return null
        val side = minOf(bitmap.width, bitmap.height)
        val square = Bitmap.createBitmap(
            bitmap,
            (bitmap.width - side) / 2,
            (bitmap.height - side) / 2,
            side,
            side,
        )
        val scaled = if (side > MAX) {
            Bitmap.createScaledBitmap(square, MAX, MAX, true)
        } else {
            square
        }
        val dir = File(context.filesDir, "avatars").apply { mkdirs() }
        val file = File(dir, "${key.replace(Regex("[^A-Za-z0-9._-]"), "_")}.jpg")
        FileOutputStream(file).use { scaled.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        if (scaled !== square) scaled.recycle()
        if (square !== bitmap) square.recycle()
        bitmap.recycle()
        file.absolutePath
    }.getOrNull()
}
