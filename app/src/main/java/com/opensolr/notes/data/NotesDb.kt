package com.opensolr.notes.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.UUID

data class Note(
    val id: String,
    val title: String,
    val text: String,
    val category: String,
    val createdAt: Long,
    val updatedAt: Long,
    val synced: Boolean,
    val deleted: Boolean,
    /** The place in this phone's own order; 0 = by date. */
    val position: Long = 0,
) {
    /** The title shown: the one given, else the first sentence of the text. */
    val shownTitle: String get() = title.ifBlank { NoteText.titleOf(text) }
}

/** The notes on this phone: every note the account has, written here first and sent to the index after. */
class NotesDb(context: Context) : SQLiteOpenHelper(context.applicationContext, "notes.db", null, 4) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE note (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL DEFAULT '',
                text TEXT NOT NULL DEFAULT '',
                category TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0,
                deleted INTEGER NOT NULL DEFAULT 0,
                pinned INTEGER NOT NULL DEFAULT 0,
                position INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL("CREATE INDEX note_created ON note(deleted, created_at DESC)")
        db.execSQL("CREATE INDEX note_synced ON note(synced)")
        db.execSQL("CREATE TABLE known (id TEXT PRIMARY KEY)")
        db.execSQL(HELD)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 2: the phone's own order and pins
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE note ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE note ADD COLUMN position INTEGER NOT NULL DEFAULT 0")
        }
        // 3: the notes the index has had, so an edit of a note deleted on another device loses to the deletion
        if (oldVersion < 3) {
            db.execSQL("CREATE TABLE known (id TEXT PRIMARY KEY)")
            db.execSQL("INSERT OR IGNORE INTO known SELECT id FROM note WHERE synced = 1")
        }
        // 4: what a session that ended left unsent
        if (oldVersion < 4) db.execSQL(HELD)
    }

    /** The order of the list as an index, made once, with all a page needs to know which of its rows changed: without it the list only comes slower. */
    override fun onOpen(db: SQLiteDatabase) {
        runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS note_order ON note(deleted, $HAS_PLACE, position, created_at DESC, id, updated_at, synced)") }
    }

    /** One page of the list, in the phone's order; [limit] rows from [offset]. A row of [have] is used again while its note is the same. */
    fun lines(from: Long? = null, to: Long? = null, limit: Int = PAGE, offset: Int = 0, have: List<NoteLine> = emptyList()): List<NoteLine> {
        val where = StringBuilder("deleted = 0")
        val args = ArrayList<String>()
        if (from != null) { where.append(" AND created_at >= ?"); args.add(from.toString()) }
        if (to != null) { where.append(" AND created_at <= ?"); args.add(to.toString()) }
        return lines(readableDatabase.query("note", STAMPS, where.toString(), args.toTypedArray(), null, null, ORDER_SQL, "$offset,$limit"), have)
    }

    /** The rows of the notes [ids], the deleted ones left out. */
    fun linesOf(ids: List<String>, have: List<NoteLine>): List<NoteLine> = ids.chunked(500).flatMap { chunk ->
        lines(readableDatabase.query("note", STAMPS, "id IN (${chunk.joinToString(",") { "?" }}) AND +deleted = 0", chunk.toTypedArray(), null, null, null), have)
    }

    /** The rows of the notes in [found] ([STAMPS]), in its order; only the new and the changed ones are read from the notes. */
    private fun lines(found: android.database.Cursor, have: List<NoteLine>): List<NoteLine> {
        class Stamp(val id: String, val created: Long, val updated: Long, val synced: Boolean)
        val stamps = found.use { c -> buildList { while (c.moveToNext()) add(Stamp(c.getString(0), c.getLong(1), c.getLong(2), c.getInt(3) == 1)) } }
        val byId = HashMap<String, NoteLine>()
        have.forEach { byId[it.id] = it }
        stamps.filter { byId[it.id]?.updatedAt != it.updated }.chunked(PAGE).forEach { chunk ->
            val piece = "substr(text, 1, ${NoteHead.PIECE})"
            readableDatabase.rawQuery(
                "SELECT id, title, $piece, $piece = text, text LIKE '%pic:%', created_at, updated_at, synced FROM note WHERE id IN (${chunk.joinToString(",") { "?" }})",
                Array(chunk.size) { chunk[it].id },
            ).use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0); val title = c.getString(1); val text = c.getString(2); val whole = c.getInt(3) == 1
                    var head = NoteHead.read(title, text, whole)
                    var pic = NoteHead.pic(text, whole)
                    if (head == null || (pic == null && !whole && c.getInt(4) == 1)) {
                        // a text too long to be read at once: its beginning is what there is to show
                        val all = runCatching { get(id)?.text }.getOrNull() ?: text
                        head = head ?: NoteHead.read(title, all, true)
                        pic = pic ?: NoteHead.pic(all, true)
                    }
                    byId[id] = NoteLine(id, head!!.first, head.second, pic, c.getLong(5), c.getLong(6), c.getInt(7) == 1)
                }
            }
        }
        return stamps.mapNotNull { s -> byId[s.id]?.let { if (it.synced == s.synced && it.createdAt == s.created) it else it.copy(synced = s.synced, createdAt = s.created) } }
    }

    /** New notes (no place yet) newest first; then the phone's own order; the id last, so no two notes ever change places between two pages. */
    private val ORDER_SQL = "$HAS_PLACE, position ASC, created_at DESC, id"

    /** The phone's order of all its notes, as listed: every note gets its place, so a later move keeps the rest where they are. */
    /** The order of the notes on screen; every placed note not among them keeps its order, behind them. */
    fun setOrder(ids: List<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE note SET position = position + ? WHERE position > 0", arrayOf(ids.size))
            ids.forEachIndexed { i, id -> db.execSQL("UPDATE note SET position = ? WHERE id = ?", arrayOf(i + 1, id)) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun byIds(ids: List<String>): Map<String, Note> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<String, Note>()
        ids.chunked(500).forEach { chunk ->
            readableDatabase.query("note", null, "id IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray(), null, null, null).use { c ->
                while (c.moveToNext()) read(c).let { out[it.id] = it }
            }
        }
        return out
    }

    fun get(id: String): Note? = readableDatabase.query("note", null, "id = ?", arrayOf(id), null, null, null).use { c -> if (c.moveToFirst()) read(c) else null }

    fun unsynced(): List<Note> = readableDatabase.query("note", null, "synced = 0", null, null, null, "updated_at").use { c -> buildList { while (c.moveToNext()) add(read(c)) } }

    companion object {
        const val PAGE = 60
        private val STAMPS = arrayOf("id", "created_at", "updated_at", "synced")
        /** 1 for a note with a place in the order; written as in the index, so the index answers for it. */
        private const val HAS_PLACE = "(CASE WHEN position > 0 THEN 1 ELSE 0 END)"
        /** Places start here and are spaced GAP apart: room to move above the first one and between any two. */
        private const val BASE = 1L shl 40
        private const val GAP = 1L shl 20
        /** Unsent changes of an account whose session ended, out of sight until that account signs in again. */
        private const val HELD = """CREATE TABLE held (
            owner TEXT NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL, text TEXT NOT NULL, category TEXT NOT NULL,
            created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, deleted INTEGER NOT NULL, position INTEGER NOT NULL,
            known INTEGER NOT NULL, PRIMARY KEY (owner, id)
        )"""
    }

    fun count(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM note WHERE deleted = 0", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /** A new note, or the edited text of one: written at once, then sent to the index on its own. */
    fun save(id: String?, title: String, text: String, category: String): Note {
        val now = System.currentTimeMillis()
        val existing = id?.let { get(it) }
        val note = Note(
            id = existing?.id ?: UUID.randomUUID().toString(),
            title = title.trim(),
            text = text,
            category = category.trim(),
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            synced = false,
            deleted = false,
            position = existing?.position ?: 0L,
        )
        writableDatabase.insertWithOnConflict("note", null, values(note), SQLiteDatabase.CONFLICT_REPLACE)
        return note
    }

    /** The index has the note as it was sent: with [updatedAt] and at [position]. Edited or moved meanwhile, it waits for the next sync. */
    fun markSynced(id: String, updatedAt: Long, position: Long?) {
        writableDatabase.execSQL("UPDATE note SET synced = 1 WHERE id = ? AND updated_at = ? AND position = ?", arrayOf(id, updatedAt, position ?: 0L))
    }

    fun delete(id: String) {
        writableDatabase.update("note", ContentValues().apply { put("deleted", 1); put("synced", 0); put("updated_at", System.currentTimeMillis()) }, "id = ?", arrayOf(id))
    }

    /** Several notes marked deleted in one transaction, to be sent together. */
    fun deleteMany(ids: Collection<String>) {
        val w = writableDatabase
        w.beginTransaction()
        try {
            ids.forEach { delete(it) }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    fun purge(id: String) {
        writableDatabase.delete("note", "id = ? AND deleted = 1", arrayOf(id))
    }

    /** A note read back from the index (another phone wrote it): kept when newer than what this phone has. */
    fun upsertFromIndex(note: Note) {
        val local = get(note.id)
        if (local != null && (local.updatedAt >= note.updatedAt || !local.synced)) return
        writableDatabase.insertWithOnConflict("note", null, values(note.copy(synced = true, deleted = false, position = local?.position ?: 0L)), SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun markAllUnsynced() {
        writableDatabase.execSQL("UPDATE note SET synced = 0 WHERE deleted = 0")
    }

    /** Synced notes the index no longer has (deleted on another phone) leave this phone too; unsent edits stay. */
    fun dropMissing(present: Set<String>) {
        val gone = readableDatabase.rawQuery("SELECT id FROM note WHERE synced = 1 AND deleted = 0", null).use { c ->
            buildList { while (c.moveToNext()) c.getString(0).takeIf { it !in present }?.let { add(it) } }
        }
        if (gone.isEmpty()) return
        val w = writableDatabase
        w.beginTransaction()
        try {
            gone.chunked(500).forEach { ids ->
                w.delete("note", "synced = 1 AND deleted = 0 AND id IN (" + ids.joinToString(",") { "?" } + ")", ids.toTypedArray())
            }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    /** Every picture the notes on this phone show (deleted ones not yet sent included: their pictures are still theirs). */
    fun picIds(): Set<String> = picsOf("note") + heldPicIds()

    /** The pictures of the notes that wait for their account. */
    fun heldPicIds(): Set<String> = picsOf("held")

    private fun picsOf(table: String): Set<String> = readableDatabase.rawQuery("SELECT text FROM $table WHERE text LIKE '%pic:%'", null).use { c ->
        buildSet { while (c.moveToNext()) addAll(Pics.idsIn(c.getString(0) ?: "")) }
    }

    /** The changes the index has not got: notes written, edited, moved or deleted here. */
    fun unsentCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM note WHERE synced = 0", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /** No note of the account stays in the app; its unsent changes are held for [owner], or go too when that is empty. */
    fun clearAll(owner: String) {
        val w = writableDatabase
        w.beginTransaction()
        try {
            if (owner.isNotEmpty()) w.execSQL(
                "INSERT OR REPLACE INTO held (owner, id, title, text, category, created_at, updated_at, deleted, position, known) " +
                    "SELECT ?, id, title, text, category, created_at, updated_at, deleted, position, id IN (SELECT id FROM known) FROM note WHERE synced = 0",
                arrayOf(owner),
            )
            w.delete("note", null, null)
            w.delete("known", null, null)
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    /** The changes held for [owner] are notes of the app again, for the next sync to send. */
    fun takeBack(owner: String) {
        val w = writableDatabase
        w.beginTransaction()
        try {
            w.execSQL(
                "INSERT OR IGNORE INTO note (id, title, text, category, created_at, updated_at, synced, deleted, position) " +
                    "SELECT id, title, text, category, created_at, updated_at, 0, deleted, position FROM held WHERE owner = ?", arrayOf(owner),
            )
            w.execSQL("INSERT OR IGNORE INTO known (id) SELECT id FROM held WHERE owner = ? AND known = 1", arrayOf(owner))
            w.delete("held", "owner = ?", arrayOf(owner))
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    /** The accounts with notes held here, and how many each has. */
    fun held(): List<Pair<String, Int>> = readableDatabase.rawQuery("SELECT owner, COUNT(*) FROM held WHERE deleted = 0 GROUP BY owner ORDER BY owner", null).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0) to c.getInt(1)) }
    }

    /** Of [ids], the notes the index has had. */
    fun knownIds(ids: Collection<String>): Set<String> {
        val out = HashSet<String>()
        ids.chunked(500).forEach { chunk ->
            readableDatabase.rawQuery("SELECT id FROM known WHERE id IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray()).use { c ->
                while (c.moveToNext()) out.add(c.getString(0))
            }
        }
        return out
    }

    fun markKnown(ids: Collection<String>) {
        val w = writableDatabase
        ids.forEach { w.execSQL("INSERT OR IGNORE INTO known (id) VALUES (?)", arrayOf(it)) }
    }

    /** A note deleted on another device while this one still had an edit of it: gone here too. */
    fun forget(id: String) {
        writableDatabase.delete("note", "id = ?", arrayOf(id))
    }

    /** Every placed note marked for the next sync, so this phone's order goes up with it. */
    fun markPlacedUnsynced() {
        writableDatabase.execSQL("UPDATE note SET synced = 0 WHERE deleted = 0 AND position > 0")
    }

    /** No row of [known] outlives its note. */
    fun dropStaleKnown() {
        writableDatabase.execSQL("DELETE FROM known WHERE id NOT IN (SELECT id FROM note)")
    }

    /** The place another device gave a note, taken when this phone has no unsent change of it. */
    fun setPlace(id: String, position: Long) {
        writableDatabase.execSQL("UPDATE note SET position = ? WHERE id = ? AND synced = 1", arrayOf(position, id))
    }

    /**
     * [movedId] dropped where it is in [ids] (the list as shown, from the top): only the notes whose place changes are
     * written, and marked for the next sync. Places are spaced [GAP] apart, so a move usually writes the moved note alone.
     * A note with no place yet (a new one) stands above all that have one: it gets the place it stands at, above them.
     * Only when two neighbours leave no room is every note placed again, in the same order.
     */
    fun placeMoved(ids: List<String>, movedId: String) {
        val k = ids.indexOf(movedId)
        if (k < 0) return
        val w = writableDatabase
        w.beginTransaction()
        try {
            val unplaced = column(w, "SELECT id FROM note WHERE deleted = 0 AND $HAS_PLACE = 0 AND id <> ? ORDER BY $ORDER_SQL", movedId)
            val room = unplaced.isEmpty() || unplaced.toHashSet().let { new -> ids.none { it in new } } || placeNew(w, unplaced, movedId)
            // the neighbours it was dropped between; one that another device deleted meanwhile is passed over
            val above = (k - 1 downTo 0).firstNotNullOfOrNull { placeOf(w, ids[it]) }
            val below = (k + 1 until ids.size).firstNotNullOfOrNull { placeOf(w, ids[it]) } ?: above?.let { nextAfter(w, it, movedId) }
            // alone on the screen: nothing to stand above or below of, nothing moved
            if (above == null && below == null) return
            val place = when {
                above == null -> below!!.position - GAP
                below == null -> above.position + GAP
                below.position - above.position >= 2 -> above.position + (below.position - above.position) / 2
                else -> 0L
            }
            if (room && place > 0) w.execSQL("UPDATE note SET position = ?, synced = 0 WHERE id = ?", arrayOf(place, movedId))
            else placeAll(w, movedId, above?.id, below?.id)
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    private class Place(val id: String, val position: Long, val created: Long)

    private fun placeOf(w: SQLiteDatabase, id: String): Place? =
        w.rawQuery("SELECT position, created_at FROM note WHERE id = ? AND +deleted = 0", arrayOf(id)).use { c -> if (c.moveToFirst()) Place(id, c.getLong(0), c.getLong(1)) else null }

    /** The placed note right after [at] in the order of the list, [movedId] left out: the first one below the screen. */
    private fun nextAfter(w: SQLiteDatabase, at: Place, movedId: String): Place? = w.rawQuery(
        "SELECT id, position, created_at FROM note WHERE deleted = 0 AND $HAS_PLACE = 1 AND position >= ${at.position} " +
            "AND (position > ${at.position} OR created_at < ${at.created} OR (created_at = ${at.created} AND id > ?)) AND id <> ? ORDER BY $ORDER_SQL LIMIT 1",
        arrayOf(at.id, movedId),
    ).use { c -> if (c.moveToFirst()) Place(c.getString(0), c.getLong(1), c.getLong(2)) else null }

    private fun column(w: SQLiteDatabase, sql: String, vararg args: String): List<String> =
        w.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    /** The notes with no place yet, [unplaced] from the top, placed right above the first one that has a place; false when there is no room for them. */
    private fun placeNew(w: SQLiteDatabase, unplaced: List<String>, movedId: String): Boolean {
        val first = w.rawQuery("SELECT position FROM note WHERE deleted = 0 AND $HAS_PLACE = 1 AND id <> ? ORDER BY position LIMIT 1", arrayOf(movedId)).use { c -> if (c.moveToFirst()) c.getLong(0) else null }
        val top = if (first == null) BASE else first - GAP * unplaced.size
        if (top <= 0) return false
        unplaced.forEachIndexed { i, id -> w.execSQL("UPDATE note SET position = ?, synced = 0 WHERE id = ?", arrayOf(top + GAP * i, id)) }
        return true
    }

    /** Every note placed again in the order it has, the moved one after [above], or before [below] at the top. */
    private fun placeAll(w: SQLiteDatabase, movedId: String, above: String?, below: String?) {
        val old = LinkedHashMap<String, Long>()
        w.rawQuery("SELECT id, position FROM note WHERE deleted = 0 ORDER BY $ORDER_SQL", null).use { c -> while (c.moveToNext()) old[c.getString(0)] = c.getLong(1) }
        if (movedId !in old) return
        val full = old.keys.filterTo(ArrayList()) { it != movedId }
        full.add(if (above != null) full.indexOf(above) + 1 else full.indexOf(below).coerceAtLeast(0), movedId)
        full.forEachIndexed { i, id ->
            val p = BASE + GAP * i
            if (old[id] != p) w.execSQL("UPDATE note SET position = ?, synced = 0 WHERE id = ?", arrayOf(p, id))
        }
    }

    private fun values(n: Note) = ContentValues().apply {
        put("id", n.id); put("title", n.title); put("text", n.text); put("category", n.category)
        put("created_at", n.createdAt); put("updated_at", n.updatedAt); put("synced", if (n.synced) 1 else 0); put("deleted", if (n.deleted) 1 else 0)
        put("position", n.position)
    }

    private fun read(c: android.database.Cursor) = Note(
        id = c.getString(c.getColumnIndexOrThrow("id")),
        title = c.getString(c.getColumnIndexOrThrow("title")),
        text = c.getString(c.getColumnIndexOrThrow("text")),
        category = c.getString(c.getColumnIndexOrThrow("category")),
        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
        updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
        synced = c.getInt(c.getColumnIndexOrThrow("synced")) == 1,
        deleted = c.getInt(c.getColumnIndexOrThrow("deleted")) == 1,
        position = c.getLong(c.getColumnIndexOrThrow("position")),
    )
}

/**
 * Every match in [text], one matcher for all of them: each new matcher copies the whole text (twice, on Android), and
 * findAll, next() and replace with a function make one per match.
 */
internal inline fun Regex.each(text: String, act: (java.util.regex.Matcher) -> Unit) {
    val m = toPattern().matcher(text)
    while (m.find()) act(m)
}

/** [text] with every match replaced by what [by] makes of it, one matcher for all of them. */
internal inline fun Regex.swap(text: String, by: (java.util.regex.Matcher) -> String): String {
    val m = toPattern().matcher(text)
    if (!m.find()) return text
    val sb = StringBuilder(text.length)
    var from = 0
    do { sb.append(text, from, m.start()).append(by(m)); from = m.end() } while (m.find())
    return sb.append(text, from, text.length).toString()
}

/** What the index gets when the writer gave no title: the first sentence, and the first two as the description. */
object NoteText {
    private val sentenceEnd = Regex("(?<=[.!?])\\s+|\\n+")

    /** The tags a note may hold (the same list as the web editor and the server): group 1 = "/", 2 = name, 3 = attributes. */
    const val TAG_PATTERN = "<(/?)(a|b|strong|i|em|u|s|strike|del|ins|mark|small|sub|sup|code|kbd|span|p|div|br|hr|ul|ol|li|h[1-6]|blockquote|pre|table|thead|tbody|tfoot|tr|td|th|caption|img|input)\\b((?:[^<>\"']|\"[^\"]*\"|'[^']*')*)/?>"
    const val ENTITY_PATTERN = "&(?:#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{1,31});"
    private val tag = Regex(TAG_PATTERN, RegexOption.IGNORE_CASE)
    private val entityRe = Regex(ENTITY_PATTERN)
    private val blockEnd = setOf("p", "div", "ul", "ol", "li", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "table", "tr", "caption", "hr")
    private val named = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "mdash" to "—", "ndash" to "–", "hellip" to "…", "copy" to "©", "reg" to "®", "trade" to "™", "laquo" to "«", "raquo" to "»", "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘", "rsquo" to "’", "bull" to "•", "euro" to "€")

    /** The character of one entity (&amp;, &#39;, &#x2014;); an unknown one stays as written. */
    fun entity(e: String): String {
        val body = e.substring(1, e.length - 1)
        val cp = when {
            body.startsWith("#x") || body.startsWith("#X") -> body.substring(2).toIntOrNull(16)
            body.startsWith("#") -> body.substring(1).toIntOrNull()
            else -> return named[body] ?: e
        }
        return if (cp != null && cp in 1..0x10FFFF) String(Character.toChars(cp)) else e
    }

    private val typeCheckbox = Regex("""\btype\s*=\s*(?:"checkbox"|'checkbox'|checkbox(?=[\s/>]|$))""", RegexOption.IGNORE_CASE)
    private val checkedRe = Regex("""(?:^|\s)checked(?:\s*=|\s|/|$)""", RegexOption.IGNORE_CASE)

    /** A checklist box: true when ticked, false when not, null when the input is not a checkbox. */
    fun checkbox(attrs: String): Boolean? {
        if (!typeCheckbox.containsMatchIn(attrs)) return null
        return checkedRe.containsMatchIn(attrs)
    }

    private val hrefRe = Regex("""href\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""", RegexOption.IGNORE_CASE)
    private val schemeRe = Regex("^(https?:|mailto:)", RegexOption.IGNORE_CASE)

    /** The address of a link tag's attributes, when it is http, https or mailto. */
    fun href(attrs: String): String {
        val v = hrefRe.find(attrs) ?: return ""
        val raw = v.groupValues[1].ifEmpty { v.groupValues[2] }.ifEmpty { v.groupValues[3] }
        val url = entityRe.swap(raw) { entity(it.group()) }.trim()
        return if (schemeRe.containsMatchIn(url)) url else ""
    }

    private val trailingBlanks = Regex("[ \t]+\n")
    private val manyBreaks = Regex("\n{3,}")

    /** The note's text: no tags, entities read, blocks and line breaks on their own lines. */
    fun plain(text: String): String {
        var s = tag.swap(text) { m ->
            val t = m.group(2).lowercase()
            val closing = m.group(1) == "/"
            when {
                // a checklist box reads as the box itself, ticked or not
                t == "input" -> when (checkbox(m.group(3))) { true -> "\u2611"; false -> "\u2610"; null -> "" }
                t == "br" || (closing && t in blockEnd) || (!closing && (t == "li" || t == "hr")) -> "\n"
                closing && (t == "td" || t == "th") -> " "
                else -> ""
            }
        }
        s = entityRe.swap(s) { entity(it.group()) }.replace('\u00A0', ' ')
        return s.replace(trailingBlanks, "\n").replace(manyBreaks, "\n\n").trim('\n')
    }

    fun sentences(text: String): List<String> = plain(text).trim().split(sentenceEnd).map { it.trim() }.filter { it.isNotEmpty() }

    fun titleOf(text: String): String = cut(sentences(text).firstOrNull().orEmpty(), 250)

    fun descriptionOf(text: String): String = cut(sentences(text).take(2).joinToString(" "), 1200)

    /** At most [max] characters, cut at a word when possible. */
    fun cut(s: String, max: Int): String {
        if (s.length <= max) return s
        val head = s.substring(0, max)
        val space = head.lastIndexOf(' ')
        return (if (space > max / 2) head.substring(0, space) else head).trimEnd()
    }
}
