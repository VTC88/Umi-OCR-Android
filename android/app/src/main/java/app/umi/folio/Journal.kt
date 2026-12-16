package app.umi.folio

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

data class Note(
    val key: String,
    val time: Long,
    val text: String,
    val edited: Boolean,
    val original: Reading? = null,
    val smart: Boolean = true,
    val showAll: Boolean = false
)

/** Original OCR, paragraph/chrome flags, and bounded per-line first-pass
 * differences. No images, coordinates, pending suggestions, or source paths. */
internal object NoteArchive {
    fun pack(r: Reading): ByteArray {
        // Without typography keep v2/v3 byte-for-byte. Otherwise v4 stores
        // 5 style bits alongside each length, still 4 bytes per OCR box.
        // No image, coordinates, or additional document-sized string.
        val changed = r.lines.withIndex().filter { it.value.refined }
        val styled = r.layout.isNotEmpty()
        val header = if (changed.isEmpty() && !styled) 0 else 8
        val extra = changed.sumOf { 8 + it.value.text.length * 2 }
        val out = ByteBuffer.allocate(r.lines.size * 4 + header + extra)
        if (header != 0) {
            out.putInt(if (styled) LAYOUT else VERSION)
            // In v4, a negative row count promises a following delta. Detect
            // truncation even at the exact boundary between rows and deltas.
            out.putInt(if (styled && changed.isNotEmpty()) -r.lines.size else r.lines.size)
        }
        r.lines.forEachIndexed { i, row ->
            val flags = (if (i in r.breaks) 1 else 0) or (if (i in r.chrome) 2 else 0)
            val flow = r.layout[i]
            val style = if (flow == null) 0 else (flow.face.ordinal shl 3) or flow.lead.ordinal
            val length = row.originalText.length shl (if (styled) 7 else 2)
            out.putInt(length or (style shl 2) or flags)
        }
        for ((i, row) in changed) {
            out.putInt(i).putInt(row.text.length)
            for (ch in row.text) out.putChar(ch)
        }
        return out.array()
    }

    private const val VERSION = -3
    private const val LAYOUT = -4

    fun unpack(raw: String, metadata: ByteArray): Reading? {
        if (metadata.size !in 4..80_000 || raw.length > MAX_PAGE_TEXT + 16_000) return null
        val input = ByteBuffer.wrap(metadata)
        val styled = input.getInt(0) == LAYOUT
        val count = if (styled || input.getInt(0) == VERSION) {
            if (input.remaining() < 8) return null
            input.int
            val stored = input.int
            val rows = if (styled && stored < 0) -stored else stored
            val hasDelta = !styled || stored < 0
            if (rows !in 1..16_000 || input.remaining() < rows * 4 ||
                hasDelta != (input.remaining() > rows * 4)) return null
            rows
        } else {
            if (metadata.size % 4 != 0 || metadata.size > 64_000) return null
            metadata.size / 4
        }
        val lines = mutableListOf<Line>()
        val breaks = mutableSetOf<Int>()
        val chrome = mutableSetOf<Int>()
        val layout = mutableMapOf<Int, RowFlow>()
        var start = 0
        for (i in 0 until count) {
            if (i > 0) {
                if (start >= raw.length || raw[start] != '\n') return null
                start++
            }
            val entry = input.int
            if (styled && entry and 0x7c != 0) {
                val face = Face.entries.getOrNull((entry ushr 5) and 3) ?: return null
                val lead = Lead.entries.getOrNull((entry ushr 2) and 7) ?: return null
                layout[i] = RowFlow(face, lead)
            }
            val length = entry ushr (if (styled) 7 else 2)
            if (length == 0 || length > raw.length - start) return null
            lines += Line(raw.substring(start, start + length), Box(0, 0, 0, 0))
            if (entry and 1 != 0) breaks += i
            if (entry and 2 != 0) chrome += i
            start += length
        }
        if (start != raw.length) return null
        var previous = -1
        var alignedSize = raw.length
        while (input.hasRemaining()) {
            if (input.remaining() < 8) return null
            val i = input.int
            val size = input.int
            if (i !in lines.indices || i <= previous || size !in 1..128 || input.remaining() < 2 * size) return null
            val value = String(CharArray(size) { input.char })
            if (value.isBlank() || '\n' in value || '\r' in value) return null
            val old = lines[i]
            alignedSize += size - old.text.length
            lines[i] = old.copy(text = value, primary = old.text)
            previous = i
        }
        if (alignedSize > MAX_PAGE_TEXT + 16_000) return null
        return Reading(lines, breaks, chrome = chrome, layout = layout)
    }
}

/** One disk queue, one durable clear barrier. Every callback is checked again on delivery.
 * A draft equal to "" is a real edit. Only snippets are loaded for the index. */
class Journal internal constructor(context: Context, name: String = "local-sheets.db") {
    private class Store(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 2) {
        override fun onCreate(db: SQLiteDatabase) = db.execSQL(
            "CREATE TABLE notes(id TEXT PRIMARY KEY,stamp INTEGER,body TEXT,edited INTEGER," +
                "ocr TEXT,line_info BLOB,smart INTEGER NOT NULL DEFAULT 1,all_lines INTEGER NOT NULL DEFAULT 0)"
        )
        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
            if (old == 1 && new >= 2) {
                db.execSQL("ALTER TABLE notes ADD COLUMN ocr TEXT")
                db.execSQL("ALTER TABLE notes ADD COLUMN line_info BLOB")
                db.execSQL("ALTER TABLE notes ADD COLUMN smart INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE notes ADD COLUMN all_lines INTEGER NOT NULL DEFAULT 0")
            }
        }
    }

    private val db = Store(context, name)
    private val queue = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    // A key is a UUID, never recycled. Only the disk queue writes this set;
    // the main thread also checks it when older callbacks are delivered.
    // Forget it on clear (new epoch) or process death (no more pending jobs).
    private val erased = ConcurrentHashMap.newKeySet<String>()
    private val epoch = AtomicLong()
    val stamp get() = epoch.get()
    var failure: () -> Unit = {}

    private fun <T> dispatch(mark: Long, work: () -> T, done: (T) -> Unit) {
        queue.execute {
            if (mark != stamp) return@execute
            try {
                val value = work()
                main.post { if (mark == stamp) done(value) }
            } catch (_: Exception) {
                main.post { if (mark == stamp) failure() }
            }
        }
    }

    fun save(mark: Long, note: Note, done: () -> Unit = {}) {
        dispatch(mark, {
            if (note.key in erased) return@dispatch false
            val conn = db.writableDatabase
            conn.beginTransaction()
            try {
                val original = note.original
                conn.execSQL(
                    "INSERT OR REPLACE INTO notes(id,stamp,body,edited,ocr,line_info,smart,all_lines)" +
                        " VALUES(?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(note.key, note.time, note.text, if (note.edited) 1 else 0,
                        original?.raw?.takeUnless { it == note.text }, original?.let(NoteArchive::pack),
                        if (note.smart) 1 else 0, if (note.showAll) 1 else 0)
                )
                conn.execSQL(
                    "DELETE FROM notes WHERE rowid NOT IN " +
                        "(SELECT rowid FROM notes ORDER BY stamp DESC,rowid DESC LIMIT $MAX_PAGES)"
                )
                conn.setTransactionSuccessful()
            } finally { conn.endTransaction() }
            true
        }) { if (it && note.key !in erased) done() }
    }

    fun list(done: (List<Note>) -> Unit) = dispatch(stamp, {
        db.readableDatabase.rawQuery(
            "SELECT id,stamp,substr(body,1,72),edited FROM notes ORDER BY stamp DESC,rowid DESC", null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Note(cursor.getString(0), cursor.getLong(1), cursor.getString(2), cursor.getInt(3) == 1))
                }
            }
        }
    }) { index -> done(index.filterNot { it.key in erased }) }

    fun load(key: String, done: (Note?) -> Unit) = dispatch(stamp, {
        val conn = db.readableDatabase
        val note = conn.rawQuery(
            "SELECT id,stamp,body,edited,smart,all_lines FROM notes WHERE id=?", arrayOf(key)
        ).use { c ->
            if (c.moveToFirst()) Note(c.getString(0), c.getLong(1), c.getString(2),
                c.getInt(3) == 1, smart = c.getInt(4) == 1, showAll = c.getInt(5) == 1)
            else null
        }
        // Do not load two near-limit CJK strings into one CursorWindow row.
        // A flag blob with NULL OCR denotes an OCR string identical to body;
        // without a flag blob this is an old record with no retained OCR.
        val original = if (note == null) null else conn.rawQuery(
            "SELECT ocr,line_info FROM notes WHERE id=?", arrayOf(key)
        ).use { c ->
            if (c.moveToFirst() && !c.isNull(1))
                NoteArchive.unpack(if (c.isNull(0)) note.text else c.getString(0), c.getBlob(1))
            else null // v1 does not contain original OCR, so don't fabricate it.
        }
        note?.copy(original = original)
    }) { note -> done(note?.takeUnless { key in erased }) }

    // Do not advance the global clear epoch: edits to other pages must commit.
    fun delete(key: String, done: (Boolean) -> Unit) {
        dispatch(stamp, {
            val removed = db.writableDatabase.delete("notes", "id=?", arrayOf(key))
            erased.add(key)
            removed == 1
        }, done)
    }

    fun clear(done: () -> Unit) {
        val mark = epoch.incrementAndGet()
        dispatch(mark, {
            db.writableDatabase.delete("notes", null, null)
            erased.clear()
        }) { done() }
    }

    internal fun closeAfterWrites(done: () -> Unit) {
        queue.execute { db.close(); main.post { done() } }
        queue.shutdown()
    }
}
