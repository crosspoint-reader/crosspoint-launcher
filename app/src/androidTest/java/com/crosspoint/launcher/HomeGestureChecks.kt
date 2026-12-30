package com.crosspoint.launcher

import android.app.Instrumentation
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.crosspoint.launcher.reader.ReaderSettings
import com.crosspoint.launcher.ui.components.ScrollList
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import com.crosspoint.launcher.data.SettingsRepository
import com.crosspoint.launcher.model.SearchGesture
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

object HomeGestureChecks {
    fun run(test: Instrumentation) {
        val context = test.targetContext
        val repo = SettingsRepository(context)
        val original = runBlocking { repo.settings.first().searchGesture }
        val prefs = context.getSharedPreferences("onboarding", 0)
        val completed = prefs.getBoolean("complete", false)
        val permissions = prefs.getBoolean("permissions_complete", false)
        prefs.edit().putBoolean("complete", true).putBoolean("permissions_complete", true).commit()
        runBlocking { repo.setSearchGesture(SearchGesture.BOTH) }
        val activity = test.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        fun nodes(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (node == null) emptyList() else
            listOf(node) + (0 until node.childCount).flatMap { nodes(node.getChild(it)) }
        fun waitText(text: String) {
            repeat(100) {
                if (nodes(test.uiAutomation.rootInActiveWindow).any { it.text?.toString() == text }) return
                Thread.sleep(50)
            }
            error("Missing $text")
        }
        fun command(value: String) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(value)).use { it.readBytes() }
        }
        try {
            // Header, cover area, list rows in both directions, and the bottom of Home.
            for ((from, to) in listOf(30 to 170, 200 to 90, 420 to 280, 420 to 560, 760 to 620)) {
                waitText("Browse Books")
                command("input swipe 220 $from 220 $to 250")
                waitText("Search apps")
                command("input keyevent KEYCODE_BACK")
            }
            waitText("Browse Books")
            checkListKeys(test, activity as MainActivity)
        } finally {
            test.runOnMainSync { activity.finish() }
            runBlocking { repo.setSearchGesture(original) }
            prefs.edit().putBoolean("complete", completed).putBoolean("permissions_complete", permissions).commit()
        }
    }

    private fun checkListKeys(test: Instrumentation, activity: MainActivity) {
        val prefs = activity.getSharedPreferences("reader", 0)
        val setting = ReaderSettings.VOLUME_KEYS
        val original = prefs.all[setting.key] as? Int
        val list = LazyListState()
        fun press(code: Int) {
            test.runOnMainSync {
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    check(activity.dispatchKeyEvent(KeyEvent(action, code)))
                }
            }
            test.waitForIdleSync()
        }
        try {
            test.runOnMainSync {
                activity.setContent {
                    Box {
                        ScrollList(Modifier.height(200.dp), state = list) {
                            items(30) { Spacer(Modifier.height(50.dp)) }
                        }
                    }
                }
            }
            check((1..100).any { Thread.sleep(20); list.canScrollForward }) { "List did not load" }
            prefs.edit().putInt(setting.key, 0).apply()
            press(KeyEvent.KEYCODE_VOLUME_UP)
            check(!list.canScrollBackward)
            press(KeyEvent.KEYCODE_VOLUME_DOWN)
            check(list.firstVisibleItemIndex in 3..4)
            press(KeyEvent.KEYCODE_PAGE_UP)
            check(!list.canScrollBackward)
            prefs.edit().putInt(setting.key, 1).apply()
            press(KeyEvent.KEYCODE_VOLUME_UP)
            check(list.canScrollBackward)
        } finally {
            val editor = prefs.edit()
            if (original == null) editor.remove(setting.key) else editor.putInt(setting.key, original)
            editor.apply()
        }
    }
}
