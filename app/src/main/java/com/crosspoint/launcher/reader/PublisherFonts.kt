package com.crosspoint.launcher.reader

import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.text.Spannable
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import java.nio.ByteBuffer
import java.util.TreeMap

/** Embedded faces belong to this open chapter. Font URLs are resolved within the EPUB archive. */
internal class PublisherFonts(private val book: EpubBook, faces: List<Face>, private val mode: Int) {
    data class Face(val family: String, val weight: Int, val slant: Int, val paths: List<String>) {
        fun relativeTo(base: String) = copy(paths = paths.mapNotNull { runCatching { EpubBook.resolve(base, it) }.getOrNull() })

        companion object {
            fun parse(body: String): Face? {
                val props = body.split(';').associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':', "").trim() }
                val family = props["font-family"]?.trim('\'', '"')?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
                val weight = props["font-weight"]?.let { it.toIntOrNull()?.coerceIn(1, 1000) ?: if (it.equals("bold", true)) 700 else 400 } ?: 400
                val slant = if (props["font-style"]?.lowercase() in listOf("italic", "oblique")) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT
                val urls = Regex("""url\(\s*(['"]?)(.*?)\1\s*\)""", RegexOption.IGNORE_CASE)
                    .findAll(props["src"].orEmpty()).map { it.groupValues[2] }
                    .filter { it.substringAfterLast('.').lowercase() in listOf("ttf", "otf", "ttc") }.toList()
                return Face(family, weight, slant, urls).takeIf { urls.isNotEmpty() }
            }
        }
    }

    private val families = faces.groupBy { it.family }
    private val loaded = mutableMapOf<String, Typeface?>()
    private var remainingBytes = 16 * 1024 * 1024

    private fun load(name: String): Typeface? {
        if (loaded.containsKey(name)) return loaded[name]
        var builder: FontFamily.Builder? = null
        for (face in families[name].orEmpty().distinctBy { it.weight to it.slant }) {
            val font = face.paths.firstNotNullOfOrNull { path ->
                runCatching {
                    val bytes = book.fontBytes(path, remainingBytes)
                    val buffer = ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); flip() }
                    Font.Builder(buffer).setWeight(face.weight).setSlant(face.slant).build().also { remainingBytes -= bytes.size }
                }.getOrNull()
            } ?: continue
            if (builder == null) builder = FontFamily.Builder(font) else builder.addFont(font)
        }
        return builder?.let { Typeface.CustomFallbackBuilder(it.build()).build() }.also { loaded[name] = it }
    }

    fun apply(text: Spannable, elements: List<EpubPosition.HtmlElement>, styles: List<Map<String, String>>) {
        val inherited = arrayOfNulls<String>(elements.size)
        val usage = mutableMapOf<String?, Int>()
        val runs = TreeMap<Int, String?>()
        var bodyFamily: String? = null
        for ((i, element) in elements.withIndex()) {
            val declaration = styles[i]["font-family"]?.takeUnless { it == "inherit" || it == "unset" }
            val family = if (declaration == null) inherited.getOrNull(element.parent) else
                declaration.split(',').map { it.trim().trim('\'', '"') }.firstOrNull { it in families }
            inherited[i] = family
            if (element.tag == "body") bodyFamily = family
            val start = element.start
            val end = element.end
            if (start < 0 || end <= start || end > text.length) continue
            if (element.tag == "p" && styles[i]["text-align"] !in listOf("center", "right"))
                usage[family] = (usage[family] ?: 0) + end - start
            if (declaration == null) continue
            val after = runs.floorEntry(end)?.value
            runs.subMap(start, true, end, false).clear()
            runs[start] = family
            runs[end] = after
        }
        val ignored = if (mode == 1) bodyFamily ?: usage.maxByOrNull { it.value }?.key else null
        for ((start, family) in runs) {
            if (family == null || family == ignored) continue
            val end = runs.higherKey(start) ?: text.length
            val face = load(family) ?: continue
            text.setSpan(EmbeddedFace(face), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    internal class EmbeddedFace(private val family: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(paint: TextPaint) = updateMeasureState(paint)
        override fun updateMeasureState(paint: TextPaint) {
            paint.typeface = Typeface.create(family, paint.typeface?.style ?: Typeface.NORMAL)
        }
    }
}
