package app.umi.folio

import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class HistoryDeleteTest {
    /** Real isolated database, two same-time notes. Delete must neither
     * cancel an unrelated edit nor admit a stale edit or a cached OCR body. */
    @Test fun delayedSaveDoesNotReviveDeletedKeyAfterReopen() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "delete-proof-${UUID.randomUUID()}.db"
        val db = Journal(app, file)
        val mark = db.stamp
        val raw = Reading(listOf(Line("识别原文", Box(0, 0, 42, 16))), setOf(0))
        val first = Note("a' OR 1=1 --", 42, "相同编辑稿", true, raw)
        val other = first.copy(key = "other")
        val closed = CountDownLatch(1)
        val done = CountDownLatch(1)
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                db.save(mark, first)
                db.save(mark, other)
                db.delete(first.key) { removed ->
                    assertTrue(removed)
                    db.save(mark, first.copy(text = "迟到的旧稿"))
                    db.load(first.key) { missing ->
                        assertNull(missing)
                        db.closeAfterWrites { closed.countDown() }
                    }
                }
                db.save(mark, first)
                db.save(mark, other.copy(text = "保留这次编辑"))
            }
            assertTrue(closed.await(20, TimeUnit.SECONDS))
            val reopened = Journal(app, file)
            reopened.list { notes ->
                assertEquals(listOf(other.key), notes.map { it.key })
                reopened.load(other.key) { survivor ->
                    assertEquals("保留这次编辑", survivor?.text)
                    assertEquals(raw.raw, survivor?.original?.raw)
                    reopened.load(first.key) { missing ->
                        assertNull(missing)
                        reopened.closeAfterWrites { done.countDown() }
                    }
                }
            }
            assertTrue(done.await(20, TimeUnit.SECONDS))
        } finally { app.deleteDatabase(file) }
    }
}
