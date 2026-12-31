package com.crosspoint.launcher.reader

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.onyx.android.sdk.api.device.eac.SimpleEACManage

/** BOOX can force an app to follow the system even when the reader requests a fixed orientation. */
internal object BooxOrientation {
    private const val BOOK = "boox_restart_book"
    private const val REQUESTED_AT = "boox_restart_at"
    private const val RESTART_WINDOW_MS = 15_000L

    private val isBoox = Build.MANUFACTURER.equals("ONYX", true) || Build.MANUFACTURER.equals("BOOX", true)

    /** Only an explicit fixed orientation selection should change the per-app BOOX setting. */
    fun releaseOverride(context: Context, path: String, saveReading: () -> Unit) {
        if (!isBoox) return
        val sdk = runCatching {
            SimpleEACManage.getInstance().takeIf { it.isFollowSystemRotation(context.packageName) }
        }.getOrNull() ?: return

        saveReading()
        // BOOX kills the process without onPause. Commit also flushes the pending reader settings and position.
        val prefs = context.getSharedPreferences("reader", Context.MODE_PRIVATE)
        if (!prefs.edit().putString(BOOK, path).putLong(REQUESTED_AT, SystemClock.elapsedRealtime()).commit()) return
        runCatching { sdk.setFollowSystemRotation(context, false) }
            .onFailure { prefs.edit().remove(BOOK).remove(REQUESTED_AT).apply() }
    }

    /** BOOX relaunches the launcher. Never reopen on a normal return from the reader or a later launch. */
    fun takeRestartBook(context: Context): String? {
        if (!isBoox) return null
        val prefs = context.getSharedPreferences("reader", Context.MODE_PRIVATE)
        val path = prefs.getString(BOOK, null) ?: return null
        val requestedAt = prefs.getLong(REQUESTED_AT, 0)
        prefs.edit().remove(BOOK).remove(REQUESTED_AT).apply()
        return path.takeIf {
            Process.getStartElapsedRealtime() >= requestedAt &&
                SystemClock.elapsedRealtime() - requestedAt in 0..RESTART_WINDOW_MS
        }
    }
}
