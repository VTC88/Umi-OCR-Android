package app.umi.folio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeskObserversTest {
    @Test fun outgoingStopAfterIncomingStartPreservesIndexAndStatusDelivery() {
        val observers = DeskObservers()
        val events = mutableListOf<String>()
        val stopOld = observers.attach({ events += "old:$it" }, { events += "old:$it" })
        val stopNew = observers.attach({ events += "new:$it" }, { events += "new:$it" })

        stopOld()
        observers.changed?.invoke(Change.INDEX)
        observers.tell?.invoke("deleted")
        assertEquals(listOf("new:INDEX", "new:deleted"), events)

        stopNew()
        assertNull(observers.changed)
        assertNull(observers.tell)
    }

    @Test fun stoppingCurrentDoesNotRestoreOlderWindowAndOldReleaseIsIdempotent() {
        val observers = DeskObservers()
        val listener: (Change) -> Unit = {}
        val toast: (String) -> Unit = {}
        val stopOld = observers.attach(listener, toast)
        val stopNew = observers.attach(listener, toast)
        stopOld()
        assertEquals(listener, observers.changed)
        stopNew()
        stopOld()
        assertNull(observers.changed)
        assertNull(observers.tell)
    }
}
