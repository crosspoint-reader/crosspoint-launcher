package com.crosspoint.launcher.reader

import android.content.Context
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.text.LineBreaker
import android.os.Build
import android.text.Layout
import android.text.Spannable
import android.text.Spanned
import android.text.TextPaint
import android.text.method.TransformationMethod
import android.text.style.CharacterStyle
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.UpdateLayout
import android.view.View
import android.widget.TextView
import kotlin.math.floor

/**
 * The chapter text: selectable, never scrolled within itself, and justified on every Android version.
 *
 * Before Android 15, selectable text is broken into lines for justification (some run a little wide, to be squeezed) but
 * drawn without it, so the ends of long lines were cut off. There, the layout reads the text through [Justified], which
 * stretches or squeezes each line's spaces once the lines are known. Android then measures the lines at their full width,
 * so drawing, selection, handles and links all agree.
 */
internal class ReaderTextView(context: Context) : TextView(context) {
    private var measuring = false

    init {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) transformationMethod = object : TransformationMethod {
            override fun getTransformation(source: CharSequence, view: View): CharSequence = if (source is Spannable) Justified(source) else source
            override fun onFocusChanged(view: View, source: CharSequence, focused: Boolean, direction: Int, previous: Rect?) = Unit
        }
    }

    // Lines must be broken with the spaces at their own width.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measuring = true
        try { super.onMeasure(widthMeasureSpec, heightMeasureSpec) } finally { measuring = false }
    }

    val pageGap get() = (-lineSpacingExtra.toInt()).coerceAtLeast(0)

    // Android 11 can carry a superscript's ascent or a page break's descent through
    // the rest of a paragraph. Keep the line metrics used to fit the pages.
    private class PageGaps(layout: Layout, pages: IntArray, gap: Int) : LineHeightSpan, UpdateLayout {
        private val starts = IntArray(layout.lineCount) { layout.getLineStart(it) }
        private val ascents = IntArray(layout.lineCount) { layout.getLineAscent(it) }
        // Android already subtracted the negative spacing on all but the last line.
        private val descents = IntArray(layout.lineCount) { layout.getLineDescent(it) + gap }

        init {
            for (i in 1 until pages.size) descents[pages[i] - 1] += gap
        }

        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
            val line = starts.binarySearch(start)
            if (line < 0) return
            if (line > 0) fm.ascent = ascents[line]
            if (line < starts.lastIndex) fm.descent = descents[line]
        }
    }

    /** DynamicLayout reflows immediately on span changes. Keep justification out of that measurement too. */
    fun setPageGaps(pages: IntArray?) {
        val content = text as? Spannable ?: return
        measuring = true
        try {
            for (span in content.getSpans(0, content.length, PageGaps::class.java)) content.removeSpan(span)
            if (pages != null) content.setSpan(PageGaps(layout, pages, pageGap), 0, content.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } finally { measuring = false }
    }

    // Selectable text scrolls itself to its cursor, which starts at offset 0. In a chapter opening with a centered
    // paragraph that has a left margin, Android gets that wrong and shifts every page left by half the margin.
    // The text always fits its own view (only the ScrollView scrolls), so it never needs to move.
    override fun scrollTo(x: Int, y: Int) = super.scrollTo(0, 0)

    /** Widens (or narrows) the space at [at]. Whole pixels, because Android 10 rounds anything finer. */
    private class Space(val at: Int, private val pixels: Int) : MetricAffectingSpan() {
        override fun updateDrawState(paint: TextPaint) = updateMeasureState(paint)
        override fun updateMeasureState(paint: TextPaint) { paint.letterSpacing += pixels / (paint.textSize * paint.textScaleX) }
    }

    /** The text itself, plus a width for every space of a justified line. Those spans exist only here, worked out per line as it is used. */
    private inner class Justified(private val content: Spannable) : Spannable by content {
        private var known: Layout? = null
        private val lines = HashMap<Int, List<Space>>()
        /** While a line is being worked out: the spaces to measure it with. */
        private var trial: List<Space>? = null

        override fun toString() = content.toString()
        override fun getSpanStart(tag: Any?) = if (tag is Space) tag.at else content.getSpanStart(tag)
        override fun getSpanEnd(tag: Any?) = if (tag is Space) tag.at + 1 else content.getSpanEnd(tag)
        override fun getSpanFlags(tag: Any?) = if (tag is Space) Spanned.SPAN_EXCLUSIVE_EXCLUSIVE else content.getSpanFlags(tag)

        override fun <T : Any?> getSpans(start: Int, end: Int, type: Class<T>): Array<T> {
            val own = content.getSpans(start, end, type)
            if (type != MetricAffectingSpan::class.java && type != CharacterStyle::class.java) return own
            val spaces = (trial ?: spaces(start, end)).filter { it.at >= start && it.at < end }
            if (spaces.isEmpty()) return own
            @Suppress("UNCHECKED_CAST")
            val all = java.lang.reflect.Array.newInstance(type, own.size + spaces.size) as Array<Any?>
            own.forEachIndexed { i, span -> all[i] = span }
            spaces.forEachIndexed { i, span -> all[own.size + i] = span }
            @Suppress("UNCHECKED_CAST")
            return all as Array<T>
        }

        private fun spaces(start: Int, end: Int): List<Space> {
            val layout = layout
            // A layout that is still being built isn't the view's yet, or is being measured.
            if (measuring || end <= start || layout == null || layout.text !== this || justificationMode == LineBreaker.JUSTIFICATION_MODE_NONE) return emptyList()
            if (known !== layout) { known = layout; lines.clear() }
            return (layout.getLineForOffset(start)..layout.getLineForOffset(end - 1)).flatMap { line -> lines.getOrPut(line) { justify(layout, line) } }
        }

        private fun justify(layout: Layout, line: Int): List<Space> {
            val start = layout.getLineStart(line)
            val end = layout.getLineEnd(line)
            val last = (end - 1 downTo start).firstOrNull { !content[it].isWhitespace() } ?: return emptyList()
            val at = (start until last).filter { content[it] == ' ' }
            if (at.isEmpty()) return emptyList()
            // Shared out evenly: the first i spaces together get i/n of it.
            fun share(extra: Int) = at.mapIndexed { i, offset -> Space(offset, Math.floorDiv(extra * (i + 1), at.size) - Math.floorDiv(extra * i, at.size)) }
            fun missing(extra: Int): Int {
                trial = share(extra)
                return try { floor(layout.width - layout.getLineMax(line)).toInt() } finally { trial = null }
            }
            // A paragraph's last line, and centered or right-aligned text, is only ever squeezed to fit.
            val squeezeOnly = end == content.length || content[end - 1] == '\n' || layout.getParagraphAlignment(line) != Layout.Alignment.ALIGN_NORMAL
            var extra = 0
            // Measured again with the new spacing, since a space that changes width loses its kerning.
            for (pass in 1..4) {
                val missing = missing(extra)
                if (missing == 0 || squeezeOnly && extra + missing >= 0) break
                extra += missing
            }
            return if (extra == 0) emptyList() else share(extra)
        }
    }
}
