package com.opensolr.notes.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import com.opensolr.notes.data.NoteText
import com.opensolr.notes.data.each

/**
 * The note's tags shown as what they mean, never as text: <b>, <i>, <u>, links, and what a paste from a web page
 * brought in on the web editor (headings, lists, tables, paragraphs). Blocks and line breaks become new lines, list
 * items a bullet, entities their character. The tags stay in the stored text, which is what the index holds.
 */
object Marks {
    private val token = Regex(NoteText.TAG_PATTERN + "|" + NoteText.ENTITY_PATTERN, RegexOption.IGNORE_CASE)
    private val blocks = setOf("p", "div", "ul", "ol", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "table", "tr", "caption")
    private val linkColor = Color(0xFFC05520)
    /** The annotation on a checklist box's character: the offset of its tag in the note's text. */
    const val BOX = "box"
    const val BOX_OFF = '\u2610'
    const val BOX_ON = '\u2611'
    /** The space between a box and its words: a plain one, or the non-breaking one the web editor writes. */
    fun isSpace(c: Char): Boolean = c == ' ' || c == '\u00A0'
    /** A picture of the note on screen: one character with the "pic" annotation (id|width|height), the picture drawn over its line. */
    const val PIC = "pic"
    const val PIC_CHAR = '\u2588'
    /** The height of the line break before a checklist line in the editor (the room between two items), in the text's size. */
    private const val CHECK_GAP = 0.4
    /** Ends the line before a checklist item in the editor: nothing on screen, it keeps the cursor on that line. */
    private const val LINE_END = '\u200B'
    /** The gap after a picture made smaller, in dp: pictures side by side never touch. */
    const val PIC_GAP_DP = 10f
    /** A picture holds its place with this many blocks (Android caps one character's width, so one is not enough). */
    const val PIC_SPAN = 8
    val PIC_RUN = PIC_CHAR.toString().repeat(PIC_SPAN)
    private val picSrc = Regex("""\bsrc\s*=\s*["']pic:([a-f0-9]{32})["']""", RegexOption.IGNORE_CASE)
    private val picWidth = Regex("""\bwidth\s*=\s*["']?(\d{1,4})""", RegexOption.IGNORE_CASE)
    private val picHeight = Regex("""\bheight\s*=\s*["']?(\d{1,4})""", RegexOption.IGNORE_CASE)
    private val picSize = Regex("""\bdata-size\s*=\s*["']?(\d{1,4})""", RegexOption.IGNORE_CASE)
    private fun intAttr(attrs: String, re: Regex): Int = re.find(attrs)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** How tall a picture's line is in the editor: as wide as the text at most, never larger than the picture itself. */
    data class PicLayout(val maxWidthPx: Float, val density: Float, val fontScale: Float, val advance: Float = 0.6f) {
        /** [size] = the share of the text's width the writer gave it (10..99), 0 = its own size, as wide as the text at most. */
        fun widthPx(w: Int, h: Int, size: Int = 0): Float = when {
            size in 10..99 -> maxWidthPx * size / 100f
            w > 0 && h > 0 -> minOf(maxWidthPx, w * density)
            else -> maxWidthPx
        }
        fun heightPx(w: Int, h: Int, size: Int = 0): Float = if (w > 0 && h > 0) widthPx(w, h, size) * h / w else widthPx(w, h, size) * 0.75f
    }

    private val sizeAttr = Regex("""\s+data-size\s*=\s*["']?\d*["']?""", RegexOption.IGNORE_CASE)

    /** The note's text with the picture [id] given [size] (a share of the text's width, 100 = full); its tag otherwise as it was. */
    fun withPicSize(text: String, id: String, size: Int): String {
        val re = Regex("""<img\b[^>]*\bsrc\s*=\s*["']pic:$id["'][^>]*>""", RegexOption.IGNORE_CASE)
        return re.replace(text) { m ->
            val bare = m.value.replace(sizeAttr, "")
            if (size in 10..99) bare.removeSuffix(">").removeSuffix("/").trimEnd() + " data-size=\"" + size + "\">" else bare
        }
    }

    /** The text without tags, styled where they were (links carry a "url" annotation), plus the offset mapping. */
    fun render(text: String, picLayout: PicLayout? = null, spaced: Boolean = false, done: Color = Color.Unspecified): Pair<AnnotatedString, IntArray> {
        val out = StringBuilder()
        val spans = ArrayList<AnnotatedString.Range<SpanStyle>>()
        val links = ArrayList<AnnotatedString.Range<String>>()
        // each checklist box: its character on screen, the offset of its tag in the text
        val boxes = ArrayList<AnnotatedString.Range<String>>()
        // each picture of the note: its character on screen, "id|width|height"
        val pics = ArrayList<AnnotatedString.Range<String>>()
        // for every original offset 0..text.length, the offset in the rendered text
        val map = IntArray(text.length + 1)
        val open = ArrayList<Triple<String, Int, String>>()
        val listNumbers = ArrayList<Int>()
        var i = 0
        val m = token.toPattern().matcher(text)
        var more = m.find()
        fun breakLine() { if (out.isNotEmpty() && out[out.length - 1] != '\n') out.append('\n') }
        // the line break right after a picture is not drawn: the picture's own paragraph already ends the line, and a
        // break there would be a second line as tall as the picture
        var afterPic = false
        var rowEnds = java.util.BitSet()
        while (true) {
            val next = if (more) m.start() else text.length
            while (i < next) {
                map[i] = out.length
                val c = text[i]
                // the line break after a row of pictures is drawn as a space at the end of that row: the row's own
                // paragraph already ends the line, and the space gives the cursor a place after the pictures, in their row
                if (afterPic && c == '\n') { afterPic = false; rowEnds.set(out.length); out.append(' '); i++; continue }
                if (c != ' ' && c != '\t' && c != '\u00A0') afterPic = false
                out.append(c); i++
            }
            if (!more) break
            val start = m.start()
            map[start] = out.length
            val v = m.group()
            if (v.startsWith("&")) {
                out.append(NoteText.entity(v))
            } else {
                val closing = m.group(1) == "/"
                val tag = m.group(2).lowercase()
                if (closing) {
                    if (tag in blocks || tag == "li") breakLine()
                    if (tag == "td" || tag == "th") out.append("  ")
                    if (tag == "ol" || tag == "ul") listNumbers.removeLastOrNull()
                    val at = open.indexOfLast { it.first == tag }
                    if (at >= 0) {
                        val (t, s, href) = open.removeAt(at)
                        if (s < out.length) {
                            styleOf(t)?.let { spans.add(AnnotatedString.Range(it, s, out.length)) }
                            if (t == "a" && href.isNotEmpty()) links.add(AnnotatedString.Range(href, s, out.length))
                        }
                    }
                } else {
                    when (tag) {
                        "br" -> out.append('\n')
                        "hr" -> { breakLine(); out.append("―".repeat(12)).append('\n') }
                        "img" -> {
                            val pm = picSrc.find(m.group(3))
                            if (pm != null) {
                                val a = m.group(3)
                                pics.add(AnnotatedString.Range(pm.groupValues[1] + "|" + intAttr(a, picWidth) + "|" + intAttr(a, picHeight) + "|" + intAttr(a, picSize), out.length, out.length + PIC_SPAN))
                                out.append(PIC_RUN)
                                afterPic = true
                            } else out.append("[image]")
                        }
                        "input" -> NoteText.checkbox(m.group(3))?.let { on ->
                            boxes.add(AnnotatedString.Range(start.toString(), out.length, out.length + 1))
                            out.append(if (on) BOX_ON else BOX_OFF)
                        }
                        "li" -> {
                            breakLine()
                            val n = listNumbers.lastOrNull()
                            if (n != null && n > 0) { out.append("$n. "); listNumbers[listNumbers.size - 1] = n + 1 } else out.append("• ")
                        }
                        else -> {
                            if (tag in blocks) breakLine()
                            if (tag == "ol") listNumbers.add(1)
                            if (tag == "ul") listNumbers.add(0)
                        }
                    }
                    if (tag != "br" && tag != "hr" && tag != "img" && tag != "input") open.add(Triple(tag, out.length, if (tag == "a") NoteText.href(m.group(3)) else ""))
                }
            }
            // the tag's own characters after its first map past what it put on screen, so the cursor never lands inside it
            for (k in start + 1 until m.end()) map[k] = out.length
            i = m.end()
            more = m.find()
        }
        map[text.length] = out.length
        for ((t, s, href) in open) if (s < out.length) {
            styleOf(t)?.let { spans.add(AnnotatedString.Range(it, s, out.length)) }
            if (t == "a" && href.isNotEmpty()) links.add(AnnotatedString.Range(href, s, out.length))
        }
        // an address typed as text reads as a link too (only on screen: the note keeps it as it was written)
        var shownText = out.toString()
        autoUrl.each(shownText) { u ->
            val url = trimUrl(u.group())
            val s = u.start(); val e = s + url.length
            if (url.isEmpty() || links.any { it.start < e && s < it.end }) return@each
            spans.add(AnnotatedString.Range(styleOf("a")!!, s, e))
            links.add(AnnotatedString.Range(if (url.startsWith("www.", true)) "https://$url" else url, s, e))
        }
        // In the editor the room is between the checklist items, while the lines of one item stay as close as any other
        // lines: the line break before an item becomes a short paragraph of its own. An invisible character before that
        // break ends the line above, so the cursor at the end of that line stays on it.
        val gapAt = ArrayList<Int>()
        if (spaced && boxes.isNotEmpty()) {
            val starts = java.util.TreeSet<Int>()
            for (bx in boxes) starts.add(maxOf(shownText.lastIndexOf('\n', bx.start - 1) + 1, rowEnds.previousSetBit(bx.start - 1) + 1))
            val g = ArrayList<Int>()
            for (ls in starts) {
                if (ls == 0 || shownText[ls - 1] != '\n') continue
                val prev = shownText.lastIndexOf('\n', ls - 2) + 1
                val nl = shownText.indexOf('\n', ls).let { if (it < 0) shownText.length else it }
                if ((prev until nl).any { shownText[it] == PIC_CHAR }) continue
                g.add(ls - 1)
            }
            if (g.isNotEmpty()) {
                val at = g.toIntArray()
                // a position after a line break that becomes a gap moves by one; the end of the line above stays where it is
                fun moved(p: Int): Int {
                    var lo = 0; var hi = at.size
                    while (lo < hi) { val mid = (lo + hi) ushr 1; if (at[mid] < p) lo = mid + 1 else hi = mid }
                    return p + lo
                }
                fun <T> moved(r: AnnotatedString.Range<T>) = AnnotatedString.Range(r.item, moved(r.start), moved(r.end))
                val sb = StringBuilder(shownText.length + at.size)
                var from = 0
                for (q in at) { sb.append(shownText, from, q).append(LINE_END); from = q }
                sb.append(shownText, from, shownText.length)
                shownText = sb.toString()
                for (k in map.indices) map[k] = moved(map[k])
                for (k in spans.indices) spans[k] = moved(spans[k])
                for (k in links.indices) links[k] = moved(links[k])
                for (k in boxes.indices) boxes[k] = moved(boxes[k])
                for (k in pics.indices) pics[k] = moved(pics[k])
                val ends = java.util.BitSet()
                var e = rowEnds.nextSetBit(0)
                while (e >= 0) { ends.set(moved(e)); e = rowEnds.nextSetBit(e + 1) }
                rowEnds = ends
                // the line break itself, one past the invisible character before it
                at.forEachIndexed { i, q -> gapAt.add(q + i + 1) }
            }
        }
        val b = AnnotatedString.Builder(shownText)
        // the paragraphs of the pictures and of the checklist gaps, added at the end in the order of the text: out of order, the layout crashes
        val paras = ArrayList<AnnotatedString.Range<ParagraphStyle>>()
        spans.forEach { b.addStyle(it.item, it.start, it.end) }
        links.forEach { b.addStringAnnotation("url", it.item, it.start, it.end) }
        boxes.forEach {
            // in the editor the box is drawn over its character (EditorScreen), which only holds its place; it is drawn larger
            // than that character, so the character is made wider (never taller)
            b.addStyle(SpanStyle(color = if (spaced) Color.Transparent else linkColor, fontWeight = FontWeight.Bold, fontSize = 1.5.em, letterSpacing = if (spaced) 0.25.em else TextUnit.Unspecified), it.start, it.end)
            b.addStringAnnotation(BOX, it.item, it.start, it.end)
        }
        pics.forEach {
            b.addStyle(SpanStyle(color = Color.Transparent), it.start, it.end)
            b.addStringAnnotation(PIC, it.item, it.start, it.end)
        }
        if (picLayout != null && pics.isNotEmpty()) {
            fun parts(r: AnnotatedString.Range<String>) = r.item.split('|').let { p -> Triple(p.getOrNull(1)?.toIntOrNull() ?: 0, p.getOrNull(2)?.toIntOrNull() ?: 0, p.getOrNull(3)?.toIntOrNull() ?: 0) }
            // each picture takes its width in the line: one block of the bundled monospace font (0.6 em wide) sized to it, so
            // smaller ones sit side by side; the pictures of one line (only spaces between them) share a paragraph as tall as the tallest
            val unit = picLayout.density * picLayout.fontScale
            pics.forEach {
                val (w, h, sz) = parts(it)
                // a picture made smaller keeps a gap after it, so the next one never touches it
                // never as wide as the line itself: a run that does not fit would be broken over several lines
                val room = minOf(picLayout.widthPx(w, h, sz) + (if (sz in 10..99) PIC_GAP_DP * picLayout.density else 0f), picLayout.maxWidthPx - 4f * picLayout.density)
                b.addStyle(SpanStyle(fontFamily = com.opensolr.notes.ui.theme.NoteMono, fontWeight = FontWeight.Normal, fontStyle = FontStyle.Normal, fontSize = (room / PIC_SPAN / picLayout.advance / unit).sp), it.start, it.end)
            }
            var i = 0
            while (i < pics.size) {
                var j = i
                // pictures of one row: only spaces between them, none of them a line break of the note
                while (j + 1 < pics.size && (pics[j].end until pics[j + 1].start).all { k -> !rowEnds.get(k) && (shownText[k] == ' ' || shownText[k] == '\u00A0' || shownText[k] == '\t') }) j++
                val tall = (i..j).maxOf { k -> val (w, h, sz) = parts(pics[k]); picLayout.heightPx(w, h, sz) }
                // the row's paragraph takes the line break drawn after it, so the cursor can stand after its last picture
                val end = if (pics[j].end < shownText.length && rowEnds.get(pics[j].end)) pics[j].end + 1 else pics[j].end
                paras.add(AnnotatedString.Range(ParagraphStyle(lineHeight = (tall / unit).sp, lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Top, LineHeightStyle.Trim.None)), pics[i].start, end))
                i = j + 1
            }
        }
        // in the editor: room between a box and its words, and the gap lines before the checklist lines
        if (spaced) {
            boxes.forEach {
                if (it.end < shownText.length && isSpace(shownText[it.end])) b.addStyle(SpanStyle(fontSize = 2.em), it.end, it.end + 1)
            }
            // a ticked item reads as done: its words faded and struck through, up to the end of its line
            boxes.forEach {
                if (shownText[it.start] != BOX_ON) return@forEach
                val e = shownText.indexOf('\n', it.end).let { n -> if (n < 0) shownText.length else n }
                if (e > it.end + 1) b.addStyle(SpanStyle(color = done, textDecoration = TextDecoration.LineThrough), it.end + 1, e)
            }
            for (q in gapAt) {
                b.addStyle(SpanStyle(fontSize = CHECK_GAP.em), q, q + 1)
                paras.add(AnnotatedString.Range(ParagraphStyle(lineHeight = CHECK_GAP.em, lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)), q, q + 1))
            }
        }
        paras.sortBy { it.start }
        paras.forEach { b.addStyle(it.item, it.start, it.end) }
        return b.toAnnotatedString() to map
    }

    fun plainStyled(text: String): AnnotatedString = render(text).first.let { a ->
        if (a.text.indexOf(PIC_CHAR) < 0) a else AnnotatedString(a.text.replace(PIC_CHAR, ' '), a.spanStyles, a.paragraphStyles)
    }

    private val autoUrl = Regex("(?<![\\w@/.-])(?:https?://|www\\.)[^\\s<>\"'\u2018-\u201F\u2610\u2611]+", RegexOption.IGNORE_CASE)

    /** The address without the punctuation that ends the sentence around it; a closing bracket stays when it has its opening one. */
    private fun trimUrl(v: String): String {
        var u = v
        val pairs = mapOf(')' to '(', ']' to '[', '}' to '{')
        while (u.isNotEmpty()) {
            val c = u.last()
            val open = pairs[c]
            if (c in ".,;:!?'\"" || (open != null && u.count { it == c } > u.count { it == open })) u = u.dropLast(1) else break
        }
        return u
    }

    /**
     * The note's tags made well nested, the way it already reads on screen: a close that crosses another tag
     * (<b><a>x</b></a>) closes the tags inside it and opens them again after it, a close with no open is dropped,
     * and a tag opened again with nothing in it is left out. The selection follows the text it was on.
     */
    fun balance(v: androidx.compose.ui.text.input.TextFieldValue): androidx.compose.ui.text.input.TextFieldValue = balanced(v, false).first

    /** The same with every line closing the marks (bold, a link) it has open and the next one opening them again, so a line can be moved on its own; and where each offset went. */
    fun lineByLine(v: androidx.compose.ui.text.input.TextFieldValue): Pair<androidx.compose.ui.text.input.TextFieldValue, IntArray> = balanced(v, true)

    private fun balanced(v: androidx.compose.ui.text.input.TextFieldValue, byLine: Boolean): Pair<androidx.compose.ui.text.input.TextFieldValue, IntArray> {
        val text = v.text
        val out = StringBuilder()
        val map = IntArray(text.length + 1)
        class Open(val name: String, val tag: String, var written: Boolean)
        val stack = ArrayList<Open>()
        fun flush() { stack.forEach { if (!it.written) { out.append(it.tag); it.written = true } } }
        var i = 0
        val m = token.toPattern().matcher(text)
        var more = m.find()
        while (true) {
            val next = if (more) m.start() else text.length
            while (i < next) {
                if (byLine && text[i] == '\n') {
                    map[i] = out.length
                    var k = stack.size - 1
                    while (k >= 0 && stack[k].name !in blocks && stack[k].name != "li") {
                        if (stack[k].written) { out.append("</").append(stack[k].name).append('>'); stack[k].written = false }
                        k--
                    }
                } else { flush(); map[i] = out.length }
                out.append(text[i]); i++
            }
            if (!more) break
            val start = m.start()
            val v0 = m.group()
            if (v0.startsWith("&")) {
                flush(); map[start] = out.length; out.append(v0)
            } else {
                val closing = m.group(1) == "/"
                val name = m.group(2).lowercase()
                if (!closing && name in VOID) {
                    flush(); map[start] = out.length; out.append(v0)
                } else if (!closing) {
                    flush(); map[start] = out.length; out.append(v0); stack.add(Open(name, v0, true))
                } else {
                    map[start] = out.length
                    val at = stack.indexOfLast { it.name == name }
                    if (at >= 0) {
                        for (k in stack.size - 1 downTo at + 1) if (stack[k].written) { out.append("</").append(stack[k].name).append('>'); stack[k].written = false }
                        if (stack[at].written) out.append(v0)
                        stack.removeAt(at)
                    }
                }
            }
            for (k in start + 1 until m.end()) map[k] = out.length
            i = m.end()
            more = m.find()
        }
        map[text.length] = out.length
        val fixed = out.toString()
        if (fixed == text) return v to map
        return androidx.compose.ui.text.input.TextFieldValue(fixed, androidx.compose.ui.text.TextRange(map[v.selection.start.coerceIn(0, text.length)], map[v.selection.end.coerceIn(0, text.length)])) to map
    }

    private val VOID = setOf("br", "hr", "img", "input")

    /** Whether every tag opened in [text] is closed in it, and none is closed that was not opened there. */
    fun whole(text: String): Boolean {
        val open = ArrayList<String>()
        token.each(text) { m ->
            if (m.group().startsWith("&")) return@each
            val name = m.group(2).lowercase()
            if (name in VOID) return@each
            if (m.group(1) != "/") open.add(name) else if (open.removeLastOrNull() != name) return false
        }
        return open.isEmpty()
    }

    /**
     * A selection deleted, cut or typed over that took tags with it (it started in bold text and ended outside it, or
     * the other way): the formatting tags it held stay, after the new text, so a mark is never left open over the rest
     * of the note or lost from the text after it. A mark wholly inside what was removed goes with it, and so do the
     * checklist boxes and line breaks it held. Null when no tag was removed.
     */
    fun keepTags(before: androidx.compose.ui.text.input.TextFieldValue, after: androidx.compose.ui.text.input.TextFieldValue): androidx.compose.ui.text.input.TextFieldValue? {
        val old = before.text; val new = after.text
        if (old == new) return null
        var p = 0
        val max = minOf(old.length, new.length)
        while (p < max && old[p] == new[p]) p++
        var s = 0
        while (s < max - p && old[old.length - 1 - s] == new[new.length - 1 - s]) s++
        val removed = old.substring(p, old.length - s)
        if (removed.isEmpty()) return null
        // the formatting tags of what was removed, a pair that opened and closed inside it left out
        val kept = ArrayList<Pair<String, String>>()
        token.each(removed) { m ->
            if (m.group().startsWith("&")) return@each
            val name = m.group(2).lowercase()
            if (name in VOID) return@each
            if (m.group(1) == "/") {
                val at = kept.indexOfLast { it.first == name && !it.second.startsWith("</") }
                if (at >= 0) kept.removeAt(at) else kept.add(name to m.group())
            } else kept.add(name to m.group())
        }
        if (kept.isEmpty()) return null
        val inserted = new.substring(p, new.length - s)
        val tags = kept.joinToString("") { it.second }
        val text = old.substring(0, p) + inserted + tags + old.substring(old.length - s)
        val at = p + inserted.length
        return androidx.compose.ui.text.input.TextFieldValue(text, androidx.compose.ui.text.TextRange(at), after.composition?.let { c ->
            if (c.end <= at) c else null
        })
    }

    /**
     * One key of Backspace or Delete next to a tag takes out a character of the tag (its ">"), which would leave the
     * tag as text on screen. It is made what the writer sees: the character shown before (Backspace) or after (Delete)
     * the cursor goes, and a checklist box goes whole, with the space after it. Null when the edit is not that case.
     */
    fun fixDelete(before: androidx.compose.ui.text.input.TextFieldValue, after: androidx.compose.ui.text.input.TextFieldValue): androidx.compose.ui.text.input.TextFieldValue? {
        val old = before.text
        if (after.text.length != old.length - 1 || !before.selection.collapsed) return null
        var p = 0
        while (p < after.text.length && old[p] == after.text[p]) p++
        if (old.substring(p + 1) != after.text.substring(p)) return null
        class Tok(val range: IntRange, val box: Boolean)
        val toks = ArrayList<Tok>()
        token.each(old) { toks.add(Tok(it.start() until it.end(), it.group(2).equals("input", ignoreCase = true))) }
        if (toks.none { p in it.range }) {
            // Backspace on the one space after a box: the box goes with it, as when the item is emptied
            val box = toks.firstOrNull { it.range.last + 1 == p && it.box }
            if (box == null || before.selection.start != p + 1 || (old[p] != ' ' && old[p] != '\u00A0')) return null
            return androidx.compose.ui.text.input.TextFieldValue(old.substring(0, box.range.first) + old.substring(p + 1), androidx.compose.ui.text.TextRange(box.range.first))
        }
        val back = before.selection.start == p + 1
        val (shown, map) = render(old)
        val cr = map[before.selection.start.coerceIn(0, old.length)]
        var ti = if (back) cr - 1 else cr
        if (ti < 0 || ti >= shown.length) return before
        // a picture is several blocks on screen: any of them takes the whole picture
        shown.getStringAnnotations(PIC, ti, ti + 1).firstOrNull()?.let { ti = it.start }
        // the original offset of the shown character: the last offset that maps to it and the next one past it
        var k = -1
        for (i in 0 until old.length) if (map[i] == ti && map[i + 1] > ti) { k = i; break }
        if (k < 0) return before
        val tok = toks.firstOrNull { it.range.first == k }
        var end = if (tok != null) tok.range.last + 1 else k + 1
        if (tok != null && shown.getStringAnnotations(BOX, ti, ti + 1).isNotEmpty() && end < old.length && (old[end] == ' ' || old[end] == '\u00A0')) end++
        return androidx.compose.ui.text.input.TextFieldValue(old.substring(0, k) + old.substring(end), androidx.compose.ui.text.TextRange(k))
    }

    /** The original offset for a rendered one: the last original offset mapping at or before it. */
    fun toOriginal(map: IntArray, offset: Int): Int {
        var lo = 0; var hi = map.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (map[mid] <= offset) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun styleOf(t: String): SpanStyle? = when (t) {
        "b", "strong" -> SpanStyle(fontWeight = FontWeight.Bold)
        "i", "em" -> SpanStyle(fontStyle = FontStyle.Italic)
        "u", "ins" -> SpanStyle(textDecoration = TextDecoration.Underline)
        "s", "strike", "del" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
        "a" -> SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)
        "h1" -> SpanStyle(fontWeight = FontWeight.Bold, fontSize = 1.5.em)
        "h2" -> SpanStyle(fontWeight = FontWeight.Bold, fontSize = 1.3.em)
        "h3" -> SpanStyle(fontWeight = FontWeight.Bold, fontSize = 1.15.em)
        "h4", "h5", "h6", "th" -> SpanStyle(fontWeight = FontWeight.Bold)
        "mark" -> SpanStyle(background = Color(0x55F5C518))
        "small" -> SpanStyle(fontSize = 0.85.em)
        "sub" -> SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.8.em)
        "sup" -> SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.8.em)
        else -> null
    }

    /** The editor's view of the text: tags hidden, their style applied, cursor positions mapped both ways. */
    val transformation = transformation(null)

    /** [reads] = [text] already rendered this way, when the caller has it. */
    fun transformation(pics: PicLayout?, done: Color = Color.Unspecified, text: String? = null, reads: Pair<AnnotatedString, IntArray>? = null): VisualTransformation = Kept { t ->
        val (rendered, map) = if (reads != null && t == text) reads else render(t, pics, spaced = true, done = done)
        TransformedText(rendered, object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int = map[offset.coerceIn(0, map.size - 1)]
            override fun transformedToOriginal(offset: Int): Int = toOriginal(map, offset)
        })
    }

    /** The view made for a text is kept while the text is the same: the field asks for it several times for every letter, and again for every move of the cursor. */
    class Kept(private val make: (String) -> TransformedText) : VisualTransformation {
        private var of: String? = null
        private var view: TransformedText? = null
        override fun filter(text: AnnotatedString): TransformedText {
            view?.let { if (of == text.text) return it }
            return make(text.text).also { of = text.text; view = it }
        }
    }
}
