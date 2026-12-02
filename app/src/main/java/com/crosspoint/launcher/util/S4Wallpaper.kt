package com.crosspoint.launcher.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal object S4Wallpaper {
    enum class Result(val message: String) {
        APPLIED("Sleep and power-off images set"),
        DENIED("Root access unavailable. Check your root manager or use device wallpaper settings."),
        TIMEOUT("Root request timed out. Check your root manager and try again."),
        IMAGE_ERROR("Could not read this image. Try another file."),
        WRITE_ERROR("Could not update both S4 wallpapers. Check device wallpaper settings.")
    }

    // Merely displaying Settings must never start su or prompt for a grant.
    val isS4: Boolean get() = Build.MANUFACTURER.equals("XTEINK", true) && Build.MODEL.equals("S4", true)

    private fun rootBinary(context: Context): File? {
        if (!isS4 ||
            SleepScreen.deviceSettings(context) == null) return null
        return listOf("/vendor/bin/su", "/system/bin/su", "/system/xbin/su", "/sbin/su")
            .map(::File).firstOrNull { it.canExecute() }
    }

    fun requestAccess(context: Context): Result = run(context, "test \"$(id -u)\" = 0", null)

    fun apply(context: Context, uri: Uri): Result {
        val jpeg = try { File.createTempFile("s4-wallpaper-", ".jpg", context.cacheDir) }
            catch (_: IOException) { return Result.WRITE_ERROR }
        try {
            val portrait = try {
                SleepScreen.render(ImageDecoder.createSource(context.contentResolver, uri), 480, 800)
            } catch (_: Exception) { return Result.IMAGE_ERROR }
            // The stock app stores an 800 × 480 JPEG. The E Ink driver turns it back to portrait.
            val bitmap = try {
                Bitmap.createBitmap(portrait, 0, 0, portrait.width, portrait.height,
                    Matrix().apply { setRotate(90f) }, false)
            } finally { portrait.recycle() }
            try {
                val saved = jpeg.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                if (!saved) return Result.WRITE_ERROR
            } finally { bitmap.recycle() }
            val script = context.assets.open("s4-wallpaper.sh").bufferedReader().use { it.readText() }
            return run(context, script, jpeg)
        } catch (_: IOException) {
            return Result.WRITE_ERROR
        } finally { jpeg.delete() }
    }

    // Only packaged commands reach the privileged shell. The selected image travels over stdin.
    private fun run(context: Context, command: String, input: File?): Result {
        val su = rootBinary(context) ?: return Result.DENIED
        val devNull = File("/dev/null")
        val process = try {
            ProcessBuilder(su.path, "-c", command).redirectInput(input ?: devNull)
                .redirectOutput(devNull).redirectError(devNull).start()
        } catch (_: IOException) { return Result.DENIED }
        return try {
            if (!process.waitFor(60, TimeUnit.SECONDS)) Result.TIMEOUT
            else when (process.exitValue()) {
                0 -> Result.APPLIED
                20 -> Result.WRITE_ERROR
                else -> Result.DENIED
            }
        } finally {
            if (process.isAlive) process.destroy()
        }
    }
}
