package com.opensolr.notes.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.opensolr.notes.data.NoteText
import com.opensolr.notes.data.each

/**
 * The checklist of a note: a box at the start of a line, kept in the text as <input type="checkbox"> (ticked:
 * <input type="checkbox" checked>), the same tag the web editor and the server use. Lines are the note's newlines.
 */
object Checklist {
    const val BOX = "<input type=\"checkbox\"> "
    private val boxTag = Regex("<input\\b((?:[^<>\"']|\"[^\"]*\"|'[^']*')*)/?>", RegexOption.IGNORE_CASE)
    // tags a line may start with (a paragraph, an item, a mark opened here or one of the line above closed here): the box goes after them
    private val leadOpen = Regex("^(?:</?(?!input\\b|img\\b)[a-z][a-z0-9]*\\b(?:[^<>\"']|\"[^\"]*\"|'[^']*')*>)*", RegexOption.IGNORE_CASE)

    // a line ends at a newline, a <br>, or the edge of a block (a paragraph or item from the web editor or a paste)
    private const val BREAK_TAG = "<br\\b[^>]*>|</?(?:p|div|li|ul|ol|h[1-6]|blockquote|pre|tr|table|caption)\\b(?:[^<>\"']|\"[^\"]*\"|'[^']*')*>"
    private val lineBreak = Regex("\\n|$BREAK_TAG", RegexOption.IGNORE_CASE)
    // the same tags looked for in one line of the text; group 1 = one that starts in it and does not end in it
    private val lineTag = Regex("$BREAK_TAG|(<(?:br|/?(?:p|div|li|ul|ol|h[1-6]|blockquote|pre|tr|table|caption))\\b)", RegexOption.IGNORE_CASE)

    /** Where the line holding [at] starts: right after the last break before it. */
    private fun lineStart(t: String, at: Int): Int {
        var start = 0
        lineBreak.each(t) { m ->
            if (m.end() > at) return start
            start = m.end()
        }
        return start
    }

    /** The next break from [at] on, looked for in the text up to the next newline: a matcher copies all the text it is given. */
    private fun nextBreak(t: String, at: Int): IntRange? {
        val nl = t.indexOf('\n', at)
        val line = t.substring(at, if (nl < 0) t.length else nl)
        val m = if ('<' in line) lineTag.find(line) else null
        return when {
            m == null -> if (nl < 0) null else nl..nl
            // a tag with a newline inside it: only the whole text tells where it ends
            m.groups[1] != null -> lineBreak.find(t, at)?.range
            else -> at + m.range.first..at + m.range.last
        }
    }

    /** Where the line starting at [at] ends: at the next break. */
    private fun lineEnd(t: String, at: Int): Int = nextBreak(t, at)?.first ?: t.length

    /** The box a line starts with: where its tag starts and where it ends (with the one space after it). */
    private fun boxOf(t: String, ls: Int): IntRange? {
        val line = t.substring(ls, lineEnd(t, ls))
        val lead = leadOpen.find(line)?.value?.length ?: 0
        val m = boxTag.matchAt(line, lead) ?: return null
        if (NoteText.checkbox(m.groupValues[1]) == null) return null
        val end = ls + m.range.last + 1
        val next = charAt(t, end)
        return ls + lead until end + (if (next == ' ' || next == '\u00A0') 1 else 0)
    }
    private fun charAt(t: String, i: Int) = if (i < t.length) t[i] else '\n'

    private class Edit(val at: Int, val remove: Int, val insert: String)

    /** The edits made, last first, with the selection moved along with the text. */
    private fun apply(v: TextFieldValue, edits: List<Edit>): TextFieldValue {
        val sb = StringBuilder(v.text)
        var s = v.selection.start; var e = v.selection.end
        fun move(o: Int, ed: Edit): Int = when {
            o <= ed.at -> o
            o < ed.at + ed.remove -> ed.at + ed.insert.length
            else -> o - ed.remove + ed.insert.length
        }
        for (ed in edits.sortedByDescending { it.at }) {
            sb.replace(ed.at, ed.at + ed.remove, ed.insert)
            s = move(s, ed); e = move(e, ed)
        }
        return TextFieldValue(sb.toString(), TextRange(s, e))
    }

    /** The checklist button: every line the selection touches gets a box, or loses it when they all have one. */
    fun toggleLines(v: TextFieldValue): TextFieldValue {
        val t = v.text
        val starts = ArrayList<Int>()
        var ls = lineStart(t, v.selection.min)
        while (true) {
            starts.add(ls)
            val br = nextBreak(t, ls)
            if (br == null || br.first >= v.selection.max) break
            ls = br.last + 1
        }
        val boxes = starts.map { boxOf(t, it) }
        val all = boxes.all { it != null }
        val edits = starts.indices.mapNotNull { i ->
            val b = boxes[i]
            when {
                all -> Edit(b!!.first, b.last + 1 - b.first, "")
                b == null -> {
                    val lead = leadOpen.find(t.substring(starts[i], lineEnd(t, starts[i])))?.value?.length ?: 0
                    Edit(starts[i] + lead, 0, BOX)
                }
                else -> null
            }
        }
        val out = apply(v, edits)
        // a single new box: the cursor goes after it, where the item is written
        if (!all && starts.size == 1 && v.selection.collapsed && edits.size == 1 && out.selection.start <= edits[0].at + BOX.length) {
            return out.copy(selection = TextRange(edits[0].at + BOX.length))
        }
        return out
    }

    /**
     * Enter on a checklist line: a new line with an empty box under it; Enter on an item with nothing written after its
     * box takes that box away instead, as Keep does. [before] is the text before the key, [after] what the field made.
     */
    fun onEnter(before: TextFieldValue, after: TextFieldValue): TextFieldValue? {
        if (after.text.length != before.text.length + 1 || !after.selection.collapsed || !before.selection.collapsed) return null
        val at = after.selection.start
        if (at < 1 || after.text[at - 1] != '\n' || before.selection.start != at - 1) return null
        if (after.text.substring(0, at - 1) != before.text.substring(0, at - 1) || after.text.substring(at) != before.text.substring(at - 1)) return null
        val t = before.text
        val ls = lineStart(t, at - 1)
        val b = boxOf(t, ls) ?: return null
        val rest = t.substring(b.last + 1, lineEnd(t, ls))
        if (NoteText.plain(rest).isBlank()) {
            // the empty item ends the list: its box goes, the cursor stays on the line
            val cleaned = t.substring(0, b.first) + t.substring(b.last + 1)
            return TextFieldValue(cleaned, TextRange(b.first))
        }
        val text = after.text.substring(0, at) + BOX + after.text.substring(at)
        return TextFieldValue(text, TextRange(at + BOX.length))
    }

    /** A tap on a box: it is ticked or unticked; [tagAt] is where its tag starts in the text, [at] the item's place in its list, kept when ticked. */
    fun toggleAt(v: TextFieldValue, tagAt: Int, at: Int? = null): TextFieldValue? {
        val m = boxTag.matchAt(v.text, tagAt) ?: return null
        val on = NoteText.checkbox(m.groupValues[1]) ?: return null
        val tag = if (on) "<input type=\"checkbox\">" else "<input type=\"checkbox\" checked" + (if (at != null) " data-at=\"$at\"" else "") + ">"
        return apply(v, listOf(Edit(m.range.first, m.range.last + 1 - m.range.first, tag)))
    }

    /**
     * A box right after a picture, on the picture's own line (the web editor leaves it so when the line break between
     * them is taken out), gets a line of its own: that is how it reads, and only then is it an item of its list.
     */
    fun ownLines(t: String): String = if (t.contains("pic:")) afterPicture.replace(t, "$1\n") else t
    private val afterPicture = Regex("(<img\\b[^>]*[\"']pic:[^>]*>)[ \\t\\u00A0]*(?=(?:<(?!/|img\\b|input\\b)[a-z][^>]*>)*<input\\b)", RegexOption.IGNORE_CASE)

    /** Where each line of the note starts (lines are its newlines). */
    fun lineStarts(t: String): IntArray {
        val starts = ArrayList<Int>()
        starts.add(0)
        var i = t.indexOf('\n')
        while (i >= 0) { starts.add(i + 1); i = t.indexOf('\n', i + 1) }
        return starts.toIntArray()
    }

    /** A line dragged by its box: line [from] is put before line [to] ([to] = the number of lines: at the end). Null when it stays. */
    fun moveLine(v: TextFieldValue, from: Int, to: Int): TextFieldValue? {
        val lines = v.text.split('\n').toMutableList()
        if (from !in lines.indices || to !in 0..lines.size || to == from || to == from + 1) return null
        val line = lines.removeAt(from)
        val at = if (to > from) to - 1 else to
        lines.add(at, line)
        val start = lines.take(at).sumOf { it.length + 1 }
        return TextFieldValue(lines.joinToString("\n"), TextRange(start + line.length))
    }

    /** A line moved in the text: the text after, and where any offset of the text before is now. */
    class Moved(val value: TextFieldValue, val map: (Int) -> Int)

    /** An item: the line with its box and all that is right under it (its details, its pictures, its links), to the next box or empty line: lines [s] until [e]. */
    private class Item(val s: Int, val e: Int, val ticked: Boolean)

    /** A list of a note whose lines start at [starts]: its [items], with only empty lines between them, and the one asked for. */
    private class InList(val t: String, val starts: IntArray, val items: List<Item>, val from: Int)

    private fun lineIndex(starts: IntArray, o: Int): Int { val k = starts.binarySearch(o); return if (k >= 0) k else -k - 2 }

    private fun inList(t: String, tagAt: Int): InList? {
        val starts = lineStarts(t)
        val n = starts.size
        // the box a line starts with: ticked or not; null when it starts with none
        val box = Array(n) { i -> boxOf(t, starts[i])?.let { b -> NoteText.checkbox(boxTag.matchAt(t.substring(b.first, b.last + 1), 0)?.groupValues?.get(1).orEmpty()) } }
        fun empty(i: Int): Boolean {
            val line = t.substring(starts[i], if (i + 1 < n) starts[i + 1] - 1 else t.length)
            return !line.contains("<img", ignoreCase = true) && NoteText.plain(line).isBlank()
        }
        val items = ArrayList<Item>()
        var i = 0
        while (i < n) {
            val on = box[i]
            if (on == null) { i++; continue }
            var e = i + 1
            while (e < n && box[e] == null && !empty(e)) e++
            items.add(Item(i, e, on)); i = e
        }
        val line = lineIndex(starts, tagAt.coerceIn(0, t.length))
        val me = items.indexOfFirst { it.s == line }
        if (me < 0) return null
        fun next(k: Int) = (items[k].e until items[k + 1].s).all { empty(it) }
        var a = me
        while (a > 0 && next(a - 1)) a--
        var z = me + 1
        while (z < items.size && next(z - 1)) z++
        return InList(t, starts, items.subList(a, z), me - a)
    }

    /** Sound tags have their marks closed line by line in one pass; broken ones get this many at most, and this many characters in all after the first. */
    private const val MARK_PASSES = 100
    private const val MARK_CHARS = 3_000_000

    /** The item put before the item [to] of its list ([to] = how many there are: at the end); the empty lines between items stay where they are. */
    private fun moveTo(v: TextFieldValue, tagAt: Int, l: InList, to: Int, pass: Int = 0, gone: Int = 0): Moved? {
        if (to == l.from || to == l.from + 1) return null
        val n = l.starts.size
        fun end(i: Int) = if (i + 1 < n) l.starts[i + 1] - 1 else l.t.length
        // a mark that runs over from one item into the next (bold opened in one, closed in the other) is first closed at every line
        if (l.items.any { !Marks.whole(l.t.substring(l.starts[it.s], end(it.e - 1))) }) {
            val (w, where) = Marks.lineByLine(v)
            if (w.text != v.text) {
                // with broken quotes the marks can read differently after every pass, the text longer each time, without end: the item then stays where it is
                val through = if (pass == 0) 0 else gone + w.text.length
                if (pass == MARK_PASSES || through > MARK_CHARS) return null
                val tag = where[tagAt]
                val moved = moveTo(w, tag, inList(w.text, tag) ?: return null, to, pass + 1, through) ?: return null
                return Moved(moved.value) { o -> moved.map(where[o.coerceIn(0, where.size - 1)]) }
            }
        }
        // and the list can read shorter once they are closed: there is no such place in it, the item stays too
        if (to > l.items.size) return null
        val places = l.items.indices.toMutableList()
        places.removeAt(l.from)
        places.add(if (to > l.from) to - 1 else to, l.from)
        val order = ArrayList<Int>(n)
        order.addAll(0 until l.items[0].s)
        places.forEachIndexed { k, p ->
            order.addAll(l.items[p].s until l.items[p].e)
            order.addAll(l.items[k].e until (l.items.getOrNull(k + 1)?.s ?: n))
        }
        val sb = StringBuilder(l.t.length)
        val newStart = IntArray(n)
        order.forEachIndexed { k, i -> if (k > 0) sb.append('\n'); newStart[i] = sb.length; sb.append(l.t, l.starts[i], end(i)) }
        val map = { o: Int -> val i = lineIndex(l.starts, o.coerceIn(0, l.t.length)).coerceAtLeast(0); newStart[i] + minOf(o - l.starts[i], end(i) - l.starts[i]) }
        return Moved(TextFieldValue(sb.toString(), TextRange(map(v.selection.start), map(v.selection.end))), map)
    }

    /** Where the item whose tag starts at [tagAt] is in its list, counted from 0. */
    fun indexInList(t: String, tagAt: Int): Int? = inList(t, tagAt)?.from

    private val dataAt = Regex("""\bdata-at\s*=\s*["']?(\d{1,4})""", RegexOption.IGNORE_CASE)

    /** The place a ticked box's item had in its list when it was ticked, kept in its tag (data-at). */
    fun keptAt(t: String, tagAt: Int): Int? {
        val m = boxTag.matchAt(t, tagAt) ?: return null
        return dataAt.find(m.groupValues[1])?.groupValues?.get(1)?.toIntOrNull()
    }

    /**
     * A box just ticked ([tagAt] = where its tag starts): its item, with all that is under it, goes to the end of its
     * list, above the items already ticked there. Null when it is already there.
     */
    fun sinkTicked(v: TextFieldValue, tagAt: Int): Moved? {
        val l = inList(v.text, tagAt) ?: return null
        if (!l.items[l.from].ticked) return null
        // right after the last item not ticked; the top of the list when every other item is ticked
        return moveTo(v, tagAt, l, l.items.indexOfLast { !it.ticked } + 1)
    }

    /** A box just unticked: its item goes back to [at], the place it had in its list when ticked; what is there now goes down. */
    fun restoreUnticked(v: TextFieldValue, tagAt: Int, at: Int): Moved? {
        val l = inList(v.text, tagAt) ?: return null
        if (l.items[l.from].ticked) return null
        val p = at.coerceIn(0, l.items.size - 1)
        return moveTo(v, tagAt, l, if (p > l.from) p + 1 else p)
    }

    private val boxedLine = Regex("(?m)^[☐☑☒]")

    /** Plain text pasted in: a line that starts with a box (copied from a checklist) gets its box back. */
    fun fromPlain(text: String): String {
        if (!boxedLine.containsMatchIn(text)) return text
        return text.lines().joinToString("\n") { l ->
            val c = l.firstOrNull()
            if (c == '☐' || c == '☑' || c == '☒') {
                (if (c == '☐') "<input type=\"checkbox\">" else "<input type=\"checkbox\" checked>") + " " + l.substring(1).removePrefix(" ")
            } else l
        }
    }
}
