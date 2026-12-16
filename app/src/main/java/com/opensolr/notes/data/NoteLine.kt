package com.opensolr.notes.data

/** A note as its row in the list shows it, without its text; made once for each version of the note. */
data class NoteLine(
    val id: String,
    /** The title given, else the first sentence; blank when there is neither. */
    val title: String,
    /** The first lines under the title. */
    val body: String,
    /** The first picture in the note, or null. */
    val pic: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val synced: Boolean,
)

/** What a row shows, read from the beginning of the note's text: the same as from the whole text, or null. */
object NoteHead {
    /** How much of a text is read for its row. */
    const val PIECE = 6000
    /** The first lines are cut at 1200; past this many characters nothing after them can change them. */
    private const val SURE = 1240
    private val tag = Regex(NoteText.TAG_PATTERN, RegexOption.IGNORE_CASE).toPattern()

    /** The title shown and the lines under it; null when [piece] is not [whole] and what follows could change them. */
    fun read(title: String, piece: String, whole: Boolean): Pair<String, String>? {
        val text = if (whole) piece else unsplit(piece)
        // two sentences followed by a third are complete, and so is what is longer than the row's cut
        if (!whole) NoteText.sentences(text).let { if (it.size < 3 && it.sumOf { s -> s.length } <= SURE) return null }
        val shown = title.ifBlank { NoteText.titleOf(text) }
        val body = NoteText.descriptionOf(text)
        return shown to if (title.isBlank()) body.removePrefix(shown).trim() else body
    }

    /** The first picture in [piece], when no more text is needed to know it. */
    fun pic(piece: String, whole: Boolean): String? =
        Pics.idsIn(if (whole) piece else piece.substring(0, piece.lastIndexOf('>') + 1)).firstOrNull()

    /** A piece up to the first tag its end may have cut in two. */
    private fun unsplit(piece: String): String {
        val m = tag.matcher(piece)
        var from = 0
        while (true) {
            val next = if (m.find()) m.start() else piece.length
            var at = piece.indexOf('<', from)
            while (at in 0 until next) {
                if (open(piece, at)) return piece.substring(0, at)
                at = piece.indexOf('<', at + 1)
            }
            if (next == piece.length) return piece
            from = m.end()
        }
    }

    private fun open(t: String, at: Int): Boolean {
        var quote = ' '
        for (i in at + 1 until t.length) {
            val c = t[i]
            if (quote != ' ') { if (c == quote) quote = ' ' }
            else if (c == '"' || c == '\'') quote = c
            else if (c == '<' || c == '>') return false
        }
        return true
    }
}
