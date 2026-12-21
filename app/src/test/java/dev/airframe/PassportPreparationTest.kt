package dev.airframe

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PassportPreparationTest {
    private val now = Instant.parse("2026-06-12T21:00:00Z").toEpochMilli()
    private val index get() = CoreTest.shared
    private fun journey(arrival:Long) = Flight(
        "test", "AA", "3", "American Airlines",
        Stop(index["JFK"]!!, Times(scheduled = arrival - 6 * HOUR)),
        Stop(index["LAX"]!!, Times(scheduled = arrival, actual = arrival)),
        user = "sample",
    )
    private fun library(f:Flight) = Library(
        cloud = Snapshot(accountId = "sample"), local = listOf(f)
    )

    @Test fun neverReuseAcrossDeletionCorrectionOrAccountChange() = runBlocking {
        val f = journey(now - ARRIVAL_WINDOW - MINUTE)
        val a = library(f)
        val cache = PassportPreparation()
        val original = cache.warm(a, now)
        assertSame(original, cache.warm(a, now + 4000))
        assertSame(original.all.network, cache.lookup(a.visible, now)?.all?.network)
        assertEquals(1, original.year(2026).count)
        assertEquals(1, original.all.network.lines.size)
        val b = a.copy(cloud = Snapshot(accountId = "other"))
        assertNull(cache.lookup(b.visible, now))
        assertNotSame(original, cache.warm(b, now))
        assertNull(cache.lookup(a.visible, now))
        val c = a.add(f.copy(cancelled = true))
        assertNull(cache.lookup(c.visible, now))
        assertEquals(1, cache.warm(c, now).all.cancelled)
        assertEquals(0, cache.warm(c, now).all.count)
        val removed = c.drop(f.key)
        assertNull(cache.lookup(removed.visible, now))
        assertTrue(cache.warm(removed, now).all.rows.isEmpty())
    }

    @Test fun newArrivalAndEventWithinTheSameMinuteChangeHistory() = runBlocking {
        val cache = PassportPreparation()
        val arrival = now + 5000
        // A record archived on the other device enters immediately at the gate.
        val f = journey(arrival).copy(
            archived = true, recordId = "parked",
            updates = listOf(Update(arrival + 1000, "Status", "Cancelled", phase = Phase.CANCELLED))
        )
        val trips = library(f)
        val earlier = cache.warm(trips, now)
        assertEquals(0, earlier.all.count)
        assertSame(earlier, cache.lookup(trips.visible, arrival - 1))
        assertNull(cache.lookup(trips.visible, arrival))
        assertEquals(1, cache.warm(trips, arrival).all.count)
        assertNull(cache.lookup(trips.visible, arrival - 1))
        assertNull(cache.lookup(trips.visible, arrival + 1000))
        assertEquals(1, cache.warm(trips, arrival + 1000).all.cancelled)
    }

    @Test fun baggageWindowEndsInsideAMinuteWithoutAnotherNetworkRead() = runBlocking {
        val cutoff = now + 5000
        val trips = library(journey(cutoff - ARRIVAL_WINDOW))
        val cache = PassportPreparation()
        val old = cache.warm(trips, now)
        assertEquals(0, old.all.count)
        assertSame(old, cache.lookup(trips.visible, cutoff - 1))
        assertNull(cache.lookup(trips.visible, cutoff))
        assertEquals(1, cache.warm(trips, cutoff).all.count)
    }

    @Test fun scheduledAndUnconfirmedDiversionUseTheExactCutoff() = runBlocking {
        val cache = PassportPreparation()
        for (diverted in listOf(false, true)) {
            val end = now + 5000 - if (diverted) 6 * HOUR else 0
            val f = journey(end)
            val trips = library(f.copy(
                arr = f.arr.copy(gateTime = Times(scheduled = end)),
                divertedTo = if (diverted) index["ONT"] else null
            ))
            val earlier = cache.warm(trips, now)
            assertEquals(0, earlier.all.count)
            assertSame(earlier, cache.lookup(trips.visible, now + 5000))
            assertNull(cache.lookup(trips.visible, now + 5001))
            assertEquals(1, cache.warm(trips, now + 5001).all.count)
            assertNull(cache.lookup(trips.visible, now + MINUTE))
        }
    }
}
