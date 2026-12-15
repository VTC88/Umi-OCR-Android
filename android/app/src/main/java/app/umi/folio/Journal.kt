package app.umi.folio

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

data class Note(val key: String, val time: Long, val text: String, val edited: Boolean)

/** One disk queue, one durable clear barrier. Every callback is checked again on delivery.
 * A draft equal to "" is a real edit. Only snippets are loaded for the index. */
class Journal(context: Context) {
    private class Store(context: Context) : SQLiteOpenHelper(context, "local-sheets.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) = db.execSQL(
            "CREATE TABLE notes(id TEXT PRIMARY KEY,stamp INTEGER,body TEXT,edited INTEGER)"
        )
        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit
    }

    private val db = Store(context)
    private val queue = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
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
            val conn = db.writableDatabase
            conn.beginTransaction()
            try {
                conn.execSQL("INSERT OR REPLACE INTO notes VALUES(?,?,?,?)",
                    arrayOf(note.key, note.time, note.text, if (note.edited) 1 else 0))
                conn.execSQL(
                    "DELETE FROM notes WHERE rowid NOT IN " +
                        "(SELECT rowid FROM notes ORDER BY stamp DESC,rowid DESC LIMIT $MAX_PAGES)"
                )
                conn.setTransactionSuccessful()
            } finally { conn.endTransaction() }
        }) { done() }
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
    }, done)

    fun load(key: String, done: (Note?) -> Unit) = dispatch(stamp, {
        db.readableDatabase.rawQuery(
            "SELECT id,stamp,body,edited FROM notes WHERE id=?", arrayOf(key)
        ).use { c ->
            if (c.moveToFirst()) Note(c.getString(0), c.getLong(1), c.getString(2), c.getInt(3) == 1)
            else null
        }
    }, done)

    fun clear(done: () -> Unit) {
        val mark = epoch.incrementAndGet()
        dispatch(mark, { db.writableDatabase.delete("notes", null, null) }) { done() }
    }

    internal fun closeAfterWrites(done: () -> Unit) {
        queue.execute { db.close(); main.post { done() } }
        queue.shutdown()
    }
}
