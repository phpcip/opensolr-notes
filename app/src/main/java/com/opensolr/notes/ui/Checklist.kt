package com.opensolr.notes.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.opensolr.notes.data.NoteText

/**
 * The checklist of a note: a box at the start of a line, kept in the text as <input type="checkbox"> (ticked:
 * <input type="checkbox" checked>), the same tag the web editor and the server use. Lines are the note's newlines.
 */
object Checklist {
    const val BOX = "<input type=\"checkbox\"> "
    private val boxTag = Regex("<input\\b((?:[^<>\"']|\"[^\"]*\"|'[^']*')*)/?>", RegexOption.IGNORE_CASE)
    // opening tags a pasted line may start with (a paragraph, an item): the box goes after them
    private val leadOpen = Regex("^(?:<(?!/|input\\b)[a-z][a-z0-9]*\\b(?:[^<>\"']|\"[^\"]*\"|'[^']*')*>)*", RegexOption.IGNORE_CASE)

    // a line ends at a newline, a <br>, or the edge of a block (a paragraph or item from the web editor or a paste)
    private val lineBreak = Regex("\\n|<br\\b[^>]*>|</?(?:p|div|li|ul|ol|h[1-6]|blockquote|pre|tr|table|caption)\\b(?:[^<>\"']|\"[^\"]*\"|'[^']*')*>", RegexOption.IGNORE_CASE)

    /** Where the line holding [at] starts: right after the last break before it. */
    private fun lineStart(t: String, at: Int): Int {
        var start = 0
        for (m in lineBreak.findAll(t)) {
            if (m.range.last + 1 > at) break
            start = m.range.last + 1
        }
        return start
    }

    /** Where the line starting at [at] ends: at the next break. */
    private fun lineEnd(t: String, at: Int): Int = lineBreak.find(t, at)?.range?.first ?: t.length

    /** The box a line starts with: where its tag starts and where it ends (with the one space after it). */
    private fun boxOf(t: String, ls: Int): IntRange? {
        val le = lineEnd(t, ls)
        val lead = leadOpen.find(t.substring(ls, le))?.value?.length ?: 0
        val m = boxTag.matchAt(t, ls + lead) ?: return null
        if (m.range.last >= le || NoteText.checkbox(m.groupValues[1]) == null) return null
        val next = charAt(t, m.range.last + 1)
        return m.range.first until m.range.last + 1 + (if (next == ' ' || next == '\u00A0') 1 else 0)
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
            val le = lineEnd(t, ls)
            if (le >= v.selection.max || le >= t.length) break
            ls = lineBreak.find(t, le)!!.range.last + 1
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

    /** The line [from] of a note whose lines start at [starts], and the list it is in: the checklist lines [a] until [z]. */
    private class InList(val t: String, val starts: IntArray, val from: Int, val a: Int, val z: Int, val ticked: (Int) -> Boolean?)

    private fun lineIndex(starts: IntArray, o: Int): Int { val k = starts.binarySearch(o); return if (k >= 0) k else -k - 2 }

    private fun inList(t: String, tagAt: Int): InList? {
        val starts = lineStarts(t)
        val n = starts.size
        // null: not a checklist line
        fun ticked(i: Int): Boolean? {
            val b = boxOf(t, starts[i]) ?: return null
            return NoteText.checkbox(boxTag.matchAt(t, b.first)?.groupValues?.get(1) ?: return null)
        }
        val from = lineIndex(starts, tagAt.coerceIn(0, t.length))
        if (from < 0 || ticked(from) == null) return null
        var a = from
        while (a > 0 && ticked(a - 1) != null) a--
        var z = from + 1
        while (z < n && ticked(z) != null) z++
        return InList(t, starts, from, a, z, ::ticked)
    }

    /** The line of [l] put before line [to] ([to] = the number of lines: at the end), the selection moved with the text. */
    private fun moveTo(v: TextFieldValue, l: InList, to: Int): Moved? {
        val t = l.t; val starts = l.starts; val n = starts.size; val from = l.from
        if (to == from || to == from + 1) return null
        fun end(i: Int) = if (i + 1 < n) starts[i + 1] - 1 else t.length
        val order = (0 until n).toMutableList()
        order.removeAt(from)
        order.add(if (to > from) to - 1 else to, from)
        val sb = StringBuilder(t.length)
        val newStart = IntArray(n)
        order.forEachIndexed { k, i -> if (k > 0) sb.append('\n'); newStart[i] = sb.length; sb.append(t, starts[i], end(i)) }
        val map = { o: Int -> val i = lineIndex(starts, o.coerceIn(0, t.length)).coerceAtLeast(0); newStart[i] + minOf(o - starts[i], end(i) - starts[i]) }
        return Moved(TextFieldValue(sb.toString(), TextRange(map(v.selection.start), map(v.selection.end))), map)
    }

    /** Where the item whose tag starts at [tagAt] is in its list, counted from 0. */
    fun indexInList(t: String, tagAt: Int): Int? = inList(t, tagAt)?.let { it.from - it.a }

    /** The place a ticked box's item had in its list when it was ticked, kept in its tag (data-at). */
    fun keptAt(t: String, tagAt: Int): Int? {
        val m = boxTag.matchAt(t, tagAt) ?: return null
        return Regex("""\bdata-at\s*=\s*["']?(\d{1,4})""", RegexOption.IGNORE_CASE).find(m.groupValues[1])?.groupValues?.get(1)?.toIntOrNull()
    }

    /**
     * A box just ticked ([tagAt] = where its tag starts): its line goes to the end of its list (the checklist lines
     * around it), above the items already ticked there. Null when it is already there.
     */
    fun sinkTicked(v: TextFieldValue, tagAt: Int): Moved? {
        val l = inList(v.text, tagAt) ?: return null
        if (l.ticked(l.from) != true) return null
        // right after the last item not ticked; the top of the list when every other item is ticked
        var to = l.a
        for (i in l.a until l.z) if (i != l.from && l.ticked(i) == false) to = i + 1
        return moveTo(v, l, to)
    }

    /** A box just unticked: its line goes back to [at], the place it had in its list when ticked; what is there now goes down. */
    fun restoreUnticked(v: TextFieldValue, tagAt: Int, at: Int): Moved? {
        val l = inList(v.text, tagAt) ?: return null
        if (l.ticked(l.from) != false) return null
        val p = l.a + at.coerceIn(0, l.z - l.a - 1)
        return moveTo(v, l, if (p > l.from) p + 1 else p)
    }

    /** Plain text pasted in: a line that starts with a box (copied from a checklist) gets its box back. */
    fun fromPlain(text: String): String {
        if (!Regex("(?m)^[☐☑☒]").containsMatchIn(text)) return text
        return text.lines().joinToString("\n") { l ->
            val c = l.firstOrNull()
            if (c == '☐' || c == '☑' || c == '☒') {
                (if (c == '☐') "<input type=\"checkbox\">" else "<input type=\"checkbox\" checked>") + " " + l.substring(1).removePrefix(" ")
            } else l
        }
    }
}
