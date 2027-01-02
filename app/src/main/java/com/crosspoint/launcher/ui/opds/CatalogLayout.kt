package com.crosspoint.launcher.ui.opds

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.crosspoint.launcher.ui.components.BodyText
import com.crosspoint.launcher.ui.components.Pressable
import com.crosspoint.launcher.ui.icons.LucideIcon
import com.crosspoint.launcher.ui.theme.CrossPointTheme

internal enum class CatalogView(val label: String, val icon: String) {
    COMPACT("Compact list", "rows_3"), DETAILS("Detailed list", "book_open_text"),
    GRID("Cover grid", "layout_grid"), MOSAIC("Cover mosaic", "grid_3x3")
}

internal enum class CoverSize(val label: String, val width: Int) {
    SMALL("Small", 102), MEDIUM("Medium", 126), LARGE("Large", 184)
}

internal data class CatalogLayout(val view: CatalogView, val size: CoverSize) {
    fun columns(width: Int) = when (view) {
        CatalogView.GRID, CatalogView.MOSAIC -> (width / (size.width + 26)).coerceAtLeast(1)
        else -> 1
    }

    fun save(context: Context) {
        context.getSharedPreferences("opds-display", Context.MODE_PRIVATE).edit()
            .putString("view", view.name).putString("size", size.name).apply()
    }

    companion object {
        fun read(context: Context): CatalogLayout {
            val prefs = context.getSharedPreferences("opds-display", Context.MODE_PRIVATE)
            return CatalogLayout(
                CatalogView.entries.find { it.name == prefs.getString("view", null) } ?: CatalogView.GRID,
                CoverSize.entries.find { it.name == prefs.getString("size", null) } ?: CoverSize.MEDIUM
            )
        }
    }
}

@Composable
internal fun LayoutDialog(current: CatalogLayout, close: () -> Unit, apply: (CatalogLayout) -> Unit) {
    var layout by remember { mutableStateOf(current) }
    val colors = CrossPointTheme.colors
    Dialog(onDismissRequest = close) {
        Column(Modifier.background(colors.background).border(2.dp, colors.divider)
            .verticalScroll(rememberScrollState()).padding(16.dp)) {
            BodyText("Book display", weight = FontWeight.Bold, size = 19)
            Spacer(Modifier.height(8.dp))
            CatalogView.entries.forEach { view ->
                val active = layout.view == view
                Pressable({ layout = layout.copy(view = view) }, Modifier.fillMaxWidth().semantics { selected = active }) {
                    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        LucideIcon(view.icon, Modifier.size(21.dp))
                        BodyText(view.label, Modifier.weight(1f).padding(horizontal = 12.dp), size = 16)
                        if (active) LucideIcon("check", Modifier.size(24.dp))
                    }
                }
            }
            if (layout.view != CatalogView.COMPACT) {
                BodyText("Cover size", Modifier.padding(vertical = 10.dp), weight = FontWeight.Bold, size = 15)
                Row {
                    CoverSize.entries.forEach { size ->
                        val active = layout.size == size
                        Pressable({ layout = layout.copy(size = size) }, Modifier.weight(1f).semantics { selected = active }) {
                            Box(Modifier.fillMaxWidth().height(46.dp).border(1.dp, colors.divider)
                                .background(if (active) colors.onBackground else colors.background), Alignment.Center) {
                                BodyText(size.label, color = if (active) colors.background else colors.onBackground)
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Pressable(close) { BodyText("Cancel", Modifier.padding(12.dp), size = 16) }
                Pressable({ apply(layout) }) { BodyText("Apply", Modifier.padding(12.dp), size = 16, weight = FontWeight.Bold) }
            }
        }
    }
}
