package com.crosspoint.launcher.ui.opds

import android.util.LruCache
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.crosspoint.launcher.data.CoverImages
import com.crosspoint.launcher.data.OpdsRepository
import com.crosspoint.launcher.model.OpdsEntry
import com.crosspoint.launcher.model.OpdsServer
import com.crosspoint.launcher.ui.components.BodyText
import com.crosspoint.launcher.ui.components.BookCover
import com.crosspoint.launcher.ui.components.Pressable
import com.crosspoint.launcher.ui.icons.LucideIcon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Keep decoded covers only while browsing this server. Bound both memory and simultaneous requests. */
internal class CatalogCovers(private val repo: OpdsRepository) {
    private val slots = Semaphore(3)
    private val images = object : LruCache<String, ImageBitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    @Composable
    fun image(server: OpdsServer, url: String?): ImageBitmap? = key(this, url) {
        if (url == null) null else produceState(images.get(url)) { value = load(server, url) }.value
    }

    private suspend fun load(server: OpdsServer, url: String): ImageBitmap? = slots.withPermit {
        images.get(url) ?: withContext(Dispatchers.IO) {
            try {
                val file = repo.cover(server, url)
                try {
                    CoverImages.decode { file.inputStream() }?.asImageBitmap()?.also { images.put(url, it) }
                } finally { file.delete() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null } // A missing image still leaves a usable book.
        }
    }
}

/** Count visual rows before the book, keeping the same anchor when the column count changes. */
internal fun rowFor(entries: List<OpdsEntry>, columns: Int, anchor: Int): Int {
    var row = 0
    var start = 0
    while (start < entries.size) {
        val end = endOfGroup(entries, start)
        if (anchor < end) return row + (anchor - start) / columns
        row += (end - start + columns - 1) / columns
        start = end
    }
    return row
}

private fun endOfGroup(entries: List<OpdsEntry>, start: Int): Int {
    var end = start + 1
    if (entries[start].type == OpdsEntry.Type.BOOK) {
        while (end < entries.size && entries[end].type == OpdsEntry.Type.BOOK && entries[end].heading == entries[start].heading) end++
    }
    return end
}

/** Split only consecutive books within a heading. Facets and navigation keep full-width rows. */
internal fun LazyListScope.catalogRows(
    entries: List<OpdsEntry>, columns: Int, layout: CatalogLayout,
    covers: CatalogCovers, server: OpdsServer, select: (OpdsEntry) -> Unit
) {
    var start = 0
    while (start < entries.size) {
        val first = entries[start]
        if (first.heading.isNotBlank() && (start == 0 || entries[start - 1].heading != first.heading)) {
            item { BodyText(first.heading, weight = FontWeight.Bold, size = 16, modifier = Modifier.padding(top = 12.dp)) }
        }
        val index = start
        if (layout.view == CatalogView.COMPACT || layout.view == CatalogView.DETAILS || first.type == OpdsEntry.Type.NAVIGATION) {
            item(key = index) {
                val detailed = layout.view == CatalogView.DETAILS && first.type == OpdsEntry.Type.BOOK
                CatalogRow(first, detailed, { select(first) }) {
                    if (detailed) {
                        BookCover("", "", covers.image(server, first.thumbnailHref),
                            Modifier.width((layout.size.width / 2).dp).aspectRatio(2f / 3f))
                    } else LucideIcon(if (first.type == OpdsEntry.Type.BOOK) "book" else "folder", Modifier.size(22.dp))
                }
            }
            start++
            continue
        }
        val end = endOfGroup(entries, start)
        itemsIndexed(entries.subList(start, end).chunked(columns), key = { row, _ -> index + row * columns }) { _, books ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                books.forEach { book ->
                    Pressable(onClick = { select(book) }, modifier = Modifier.weight(1f)) {
                        val cover = covers.image(server, book.thumbnailHref)
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            val mosaic = layout.view == CatalogView.MOSAIC
                            BookCover(if (mosaic) book.title else "", if (mosaic) book.author else "", cover,
                                Modifier.widthIn(max = layout.size.width.dp).fillMaxWidth().aspectRatio(2f / 3f))
                            if (mosaic) return@Column
                            Spacer(Modifier.height(6.dp))
                            BodyText(book.title, size = 15, weight = FontWeight.SemiBold, maxLines = 2)
                            if (book.author.isNotBlank()) BodyText(book.author, size = 13, muted = true)
                        }
                    }
                }
                repeat(columns - books.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        start = end
    }
}

@Composable
private fun CatalogRow(entry: OpdsEntry, detailed: Boolean, select: () -> Unit, icon: @Composable () -> Unit) {
    Pressable(onClick = select, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            icon()
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                BodyText(entry.title, size = 16, maxLines = 2)
                if (entry.author.isNotBlank()) BodyText(entry.author, muted = true, size = 12)
                if (detailed && entry.metadata.isNotBlank()) BodyText(entry.metadata, muted = true, size = 12, maxLines = 2)
                if (entry.detail.isNotBlank()) BodyText(entry.detail, muted = true, size = 12)
            }
            LucideIcon("chevron_right", Modifier.size(20.dp))
        }
    }
}
