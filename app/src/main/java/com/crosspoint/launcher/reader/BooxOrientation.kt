package com.crosspoint.launcher.reader

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.widget.Toast
import com.onyx.android.sdk.api.device.eac.SimpleEACManage

/** BOOX can force an app to follow the system even when the reader requests a fixed orientation. */
internal object BooxOrientation {
    private const val BOOK = "boox_restart_book"
    private const val REQUESTED_AT = "boox_restart_at"
    private const val RESTART_WINDOW_MS = 15_000L
    private const val CHECK_DELAY_MS = 3_000L

    val isBoox = Build.MANUFACTURER.equals("ONYX", true) || Build.MANUFACTURER.equals("BOOX", true)

    private fun SharedPreferences.clearRestart() = edit().remove(BOOK).remove(REQUESTED_AT).apply()

    /** Only an explicit fixed orientation selection should change the per-app BOOX setting. */
    fun releaseOverride(context: Context, path: String, saveReading: () -> Boolean) {
        if (!isBoox) return
        val sdk = runCatching {
            SimpleEACManage.getInstance().takeIf { it.isFollowSystemRotation(context.packageName) }
        }.getOrNull() ?: return

        val app = context.applicationContext
        val prefs = app.getSharedPreferences("reader", Context.MODE_PRIVATE)
        val requestedAt = SystemClock.elapsedRealtime()
        // BOOX kills the process without onPause. Commit also flushes the pending reader settings and position.
        if (!saveReading() || !prefs.edit().putString(BOOK, path).putLong(REQUESTED_AT, requestedAt).commit()) {
            prefs.clearRestart()
            Toast.makeText(app, "Could not save reading progress. Try rotating again.", Toast.LENGTH_LONG).show()
            return
        }
        // The SDK can fail silently, but reading back immediately can also return the old setting.
        val failed = runCatching { sdk.setFollowSystemRotation(context, false) }.isFailure
        Handler(Looper.getMainLooper()).postDelayed({
            if (prefs.getLong(REQUESTED_AT, -1) != requestedAt) return@postDelayed
            prefs.clearRestart()
            if (prefs.getInt(ReaderSettings.ORIENTATION.key, 0) != 0 &&
                runCatching { sdk.isFollowSystemRotation(app.packageName) }.getOrDefault(failed)) {
                Toast.makeText(app, "Turn off Force to follow system orientation in BOOX App Optimization.", Toast.LENGTH_LONG).show()
            }
        }, if (failed) 0L else CHECK_DELAY_MS)
    }

    /** BOOX relaunches the launcher. Never reopen on a normal return from the reader or a later launch. */
    fun takeRestartBook(context: Context): String? {
        if (!isBoox) return null
        val prefs = context.getSharedPreferences("reader", Context.MODE_PRIVATE)
        val path = prefs.getString(BOOK, null) ?: return null
        val requestedAt = prefs.getLong(REQUESTED_AT, 0)
        prefs.clearRestart()
        return path.takeIf {
            Process.getStartElapsedRealtime() >= requestedAt &&
                SystemClock.elapsedRealtime() - requestedAt in 0..RESTART_WINDOW_MS
        }
    }
}
