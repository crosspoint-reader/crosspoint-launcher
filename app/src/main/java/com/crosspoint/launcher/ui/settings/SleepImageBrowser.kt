package com.crosspoint.launcher.ui.settings

import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.crosspoint.launcher.ui.components.BodyText
import com.crosspoint.launcher.ui.components.ScreenHeader
import com.crosspoint.launcher.ui.components.ScrollList
import com.crosspoint.launcher.util.Launching
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif")
private data class ImageEntry(val file: File, val directory: Boolean)

/** Shared-storage browser for Android builds with neither a firmware picker nor a content picker. */
@Composable
internal fun SleepImageBrowser(hasStorage: Boolean, onSelect: (File) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val root = Environment.getExternalStorageDirectory()
    var path by rememberSaveable { mutableStateOf(root.path) }
    val directory = File(path)
    fun back() {
        if (directory == root) onClose() else path = directory.parent ?: root.path
    }
    BackHandler { back() }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        ScreenHeader(if (directory == root) "Choose sleep image" else directory.name, ::back)
        if (!hasStorage) {
            ActionRow("Grant storage access", "Browse images on this device", "folder_open") {
                Launching.openManageStorageSettings(context)
            }
        } else key(path) {
            val entries by produceState<List<ImageEntry>?>(null) {
                value = withContext(Dispatchers.IO) {
                    directory.listFiles().orEmpty().mapNotNull { file ->
                        when {
                            file.isHidden || (directory == root && file.name == "Android") -> null
                            file.isDirectory -> ImageEntry(file, true)
                            file.isFile && file.extension.lowercase() in imageExtensions -> ImageEntry(file, false)
                            else -> null
                        }
                    }.sortedWith(compareByDescending<ImageEntry> { it.directory }.thenBy { it.file.name.lowercase() })
                }
            }
            val files = entries
            when {
                files == null -> BodyText("Loading…")
                files.isEmpty() -> BodyText("No accessible images or folders here.")
                else -> ScrollList(Modifier.fillMaxSize()) {
                    items(files, key = { it.file.path }) { entry ->
                        ActionRow(entry.file.name, "", if (entry.directory) "folder_open" else "image") {
                            if (entry.directory) path = entry.file.path else onSelect(entry.file)
                        }
                    }
                }
            }
        }
    }
}
