package app.umi.folio

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real SQLite queries; intentionally independent of the live app's journal. */
class HistoryArchiveTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private fun await(latch: CountDownLatch) = assertTrue(latch.await(20, TimeUnit.SECONDS))
    private fun isolated() = "history-proof-${UUID.randomUUID()}.db"

    @Test fun migrateVersionOneWithoutLosingAnUneditedOrEmptyEditedRecord() {
        val file = isolated()
        val legacy = app.getDatabasePath(file)
        check(legacy.parentFile!!.exists() || legacy.parentFile!!.mkdirs())
        SQLiteDatabase.openOrCreateDatabase(legacy, null).use { db ->
            db.execSQL("CREATE TABLE notes(id TEXT PRIMARY KEY,stamp INTEGER,body TEXT,edited INTEGER)")
            db.execSQL("INSERT INTO notes VALUES (?,?,?,?)", arrayOf<Any>("old-recognition", 1, "旧识别内容", 0))
            db.execSQL("INSERT INTO notes VALUES (?,?,?,?)", arrayOf<Any>("old-empty-draft", 2, "", 1))
            db.version = 1
        }
        val journal = Journal(app, file)
        val finished = CountDownLatch(1)
        journal.list { index ->
            assertEquals(listOf("old-empty-draft", "old-recognition"), index.map { it.key })
            journal.load("old-recognition") { note ->
                val page = Leaf.reopen(journal.stamp, checkNotNull(note))
                assertEquals("旧识别内容", page.body)
                assertTrue(page.done)
                assertNull(page.draft)
                assertNull(page.reading)
                assertNull(page.source)
                assertEquals("全文", page.label)
                journal.load("old-empty-draft") { edited ->
                    val draft = Leaf.reopen(journal.stamp, checkNotNull(edited))
                    assertEquals("", draft.body)
                    assertTrue(draft.done)
                    assertEquals("", draft.draft)
                    assertNull(draft.reading)
                    journal.closeAfterWrites { finished.countDown() }
                }
            }
        }
        try { await(finished) } finally { app.deleteDatabase(file) }
    }

    @Test fun origAndFilteredEditsSurviveReopenAndMaximumCjkCursorWindow() {
        val file = isolated()
        val journal = Journal(app, file)
        val handoff = CountDownLatch(1)
        val raw = Reading(
            listOf("顶部 12:00", "正文 7.0 万", "底部提示").map {
                Line(it, Box(1,2,3,4))
            }, breaks = setOf(0,1), chrome = setOf(0,2)
        )
        val note = Leaf(journal.stamp, "small").apply {
            reading = raw
            draft = "保留了校对稿"
        }.note()
        val large = "文".repeat(MAX_PAGE_TEXT - 1)
        val largeRaw = Reading(listOf(Line(large, Box(1,2,3,4))), setOf(0))
        val max = Note("large", note.time + 1, "字".repeat(MAX_PAGE_TEXT), true, largeRaw)
        val same = Note("same", note.time + 2, raw.raw, false, raw, smart = false, showAll = true)
        journal.save(journal.stamp, note) {
            journal.save(journal.stamp, max) {
                journal.save(journal.stamp, same) { journal.closeAfterWrites { handoff.countDown() } }
            }
        }
        val finished = CountDownLatch(1)
        try {
            await(handoff)
            val db = Journal(app, file)
            db.load("small") { saved ->
                val page = Leaf.reopen(db.stamp, checkNotNull(saved))
                assertEquals("保留了校对稿", displayText(page))
                assertEquals("正文 7.0 万", page.reading?.body(false))
                assertNull(page.source)
                assertNull(page.crop)
                assertTrue(checkNotNull(page.reading).lines.none { it.box.valid() })
                page.mode = Mode.ORIGINAL
                assertEquals(raw.raw, displayText(page))
                assertEquals(displayText(page), page.output)
                assertEquals("识别原文", page.label)
                page.mode = Mode.TYPE
                assertEquals("保留了校对稿", page.output)

                db.load("large") { readback ->
                    assertEquals(MAX_PAGE_TEXT, readback?.text?.length)
                    assertEquals(large, readback?.original?.raw)
                    db.load("same") { equal ->
                        val unchanged = Leaf.reopen(db.stamp, checkNotNull(equal))
                        assertEquals(raw.raw, unchanged.body)
                        assertEquals(raw.raw, unchanged.reading?.raw)
                        assertEquals(raw.chrome, unchanged.reading?.chrome)
                        assertTrue(unchanged.showAll)
                        assertFalse(unchanged.smart)
                        db.clear {
                            db.load("small") { gone ->
                                assertNull(gone)
                                db.closeAfterWrites { finished.countDown() }
                            }
                        }
                    }
                }
            }
            await(finished)
        } finally { app.deleteDatabase(file) }
    }
}
