package com.crosspoint.launcher.util

import android.app.WallpaperManager
import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import java.io.File
import java.security.MessageDigest
import kotlin.math.ceil

object SleepScreen {
    // The S4 firmware renders a private standby JPEG. Its system app owns the picker and the file.
    fun deviceSettings(context: Context): Intent? {
        val intent = Intent(Intent.ACTION_MAIN).setClassName("com.wetao.wallpaper", "com.wetao.wallpaper.MainActivity")
        val activity = context.packageManager.resolveActivity(intent, 0)?.activityInfo
        return intent.takeIf { activity?.exported == true && activity.enabled }
    }

    fun applyCover(context: Context, coverPath: String): Boolean =
        apply(context, ImageDecoder.createSource(File(coverPath)))

    fun applyUri(context: Context, uri: Uri): Boolean =
        apply(context, ImageDecoder.createSource(context.contentResolver, uri))

    /** The stock S4 picker indexes images directly inside Pictures. Publish each distinct cover once. */
    internal fun saveBookCover(context: Context, title: String, cover: File): Boolean {
        val resolver = context.contentResolver
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        var pending: Uri? = null
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            cover.inputStream().buffered().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var count = input.read(buffer)
                while (count != -1) {
                    digest.update(buffer, 0, count)
                    count = input.read(buffer)
                }
            }
            val token = digest.digest().take(6).joinToString("") { "%02x".format(it) }
            val label = title.replace(Regex("[^\\p{L}\\p{N} -]+"), " ").trim().take(44).ifBlank { "Book" }
            val name = "CrossPoint - $label - $token.jpg"
            val folder = Environment.DIRECTORY_PICTURES + "/"
            val found = resolver.query(images, arrayOf(MediaStore.Images.Media._ID),
                "${MediaColumns.DISPLAY_NAME}=? AND ${MediaColumns.RELATIVE_PATH}=? AND ${MediaColumns.SIZE}>0 AND ${MediaColumns.IS_PENDING}=0",
                arrayOf(name, folder), null)?.use { it.moveToFirst() } == true
            if (found) return true

            val values = ContentValues().apply {
                put(MediaColumns.DISPLAY_NAME, name)
                put(MediaColumns.RELATIVE_PATH, folder)
                put(MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(images, values) ?: return false
            pending = uri
            val bitmap = render(ImageDecoder.createSource(cover), 480, 800)
            try {
                val wrote = resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                if (wrote != true) return false
            } finally { bitmap.recycle() }
            values.clear()
            values.put(MediaColumns.IS_PENDING, 0)
            if (resolver.update(uri, values, null, null) != 1) return false
            pending = null
            true
        } catch (_: Exception) {
            false
        } finally {
            pending?.let { runCatching { resolver.delete(it, null, null) } }
        }
    }

    private fun apply(context: Context, source: ImageDecoder.Source): Boolean = try {
        val m = context.resources.displayMetrics
        val out = render(source, m.widthPixels, m.heightPixels)
        try {
            WallpaperManager.getInstance(context).setBitmap(out, null, true, WallpaperManager.FLAG_LOCK) > 0
        } finally { out.recycle() }
    } catch (_: Exception) {
        false
    }

    internal fun render(source: ImageDecoder.Source, width: Int, height: Int): Bitmap {
        val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val maxSide = maxOf(width, height) * 2
            val sample = ceil(maxOf(info.size.width, info.size.height).toDouble() / maxSide).toInt()
            decoder.setTargetSampleSize(sample.coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val cropped = try { fillCrop(decoded, width, height) } finally { decoded.recycle() }
        return try { Dither.toEink(cropped) } finally { cropped.recycle() }
    }

    /** Centre-crops [source] to the w:h panel aspect, then scales to fill it exactly (no stretch, no bars). */
    private fun fillCrop(source: Bitmap, w: Int, h: Int): Bitmap {
        val targetAspect = w.toFloat() / h
        val src = if (source.width.toFloat() / source.height > targetAspect) {
            val cropW = (source.height * targetAspect).toInt().coerceAtLeast(1)
            val left = (source.width - cropW) / 2
            Rect(left, 0, left + cropW, source.height)
        } else {
            val cropH = (source.width / targetAspect).toInt().coerceAtLeast(1)
            val top = (source.height - cropH) / 2
            Rect(0, top, source.width, top + cropH)
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                drawColor(android.graphics.Color.WHITE)
                drawBitmap(source, src, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
            }
        }
    }
}
