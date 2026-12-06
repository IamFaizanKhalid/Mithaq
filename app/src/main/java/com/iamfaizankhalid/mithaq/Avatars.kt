package com.iamfaizankhalid.mithaq

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream

/** Loads picked images upright and saves square avatars into app storage. */
object Avatars {
    private const val MAX_INPUT = 2048
    private const val OUTPUT = 512

    /** Decodes [uri] at a sane size, applying its EXIF rotation. */
    fun load(context: Context, uri: Uri): Bitmap? = runCatching {
        // Read once: photo-picker URIs are not always safe to reopen, and EXIF
        // plus both decode passes are cheap from memory.
        val bytes = context.contentResolver.openInputStream(uri)
            ?.use { it.readBytes() }
            ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_INPUT) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        upright(decoded, orientation)
    }.getOrNull()

    /** Saves a square [bitmap] as the JPEG avatar for [key]. */
    fun save(context: Context, bitmap: Bitmap, key: String): String? = runCatching {
        val side = minOf(bitmap.width, bitmap.height)
        val square = if (bitmap.width != bitmap.height) {
            Bitmap.createBitmap(
                bitmap,
                (bitmap.width - side) / 2,
                (bitmap.height - side) / 2,
                side,
                side,
            )
        } else {
            bitmap
        }
        val scaled = if (side > OUTPUT) {
            Bitmap.createScaledBitmap(square, OUTPUT, OUTPUT, true)
        } else {
            square
        }
        val dir = File(context.filesDir, "avatars").apply { mkdirs() }
        val base = key.replace(Regex("[^A-Za-z0-9._-]"), "_")
        // A fresh file name per pick makes the new image visible immediately:
        // an unchanged path would compare equal and skip recomposition.
        dir.listFiles()
            ?.filter { it.name == "$base.jpg" || it.name.startsWith("${base}_") }
            ?.forEach { it.delete() }
        val file = File(dir, "${base}_${System.currentTimeMillis()}.jpg")
        FileOutputStream(file).use { scaled.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        if (scaled !== square) scaled.recycle()
        if (square !== bitmap) square.recycle()
        bitmap.recycle()
        file.absolutePath
    }.getOrNull()

    private fun upright(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
        }
        if (matrix.isIdentity) return bitmap
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }
}
