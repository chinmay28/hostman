package io.github.chinmay28.hostman.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FailoverJournalTest {
    private fun event(at: Long, kind: FailoverEvent.Kind = FailoverEvent.Kind.FAILOVER) = FailoverEvent(
        at, kind, "http://a.local:8899",
        if (kind == FailoverEvent.Kind.FAILOVER) "Backup (http://b.local:8899)" else null,
        "timed out",
    )

    @Test
    fun newestFirstAndCappedAtTwenty() {
        var j = FailoverJournal()
        for (i in 1..21L) j = j.add(event(i))
        assertEquals(FailoverJournal.CAP, j.events.size)
        assertEquals(21L, j.events.first().at)
        // The 21st dropped the oldest.
        assertEquals(2L, j.events.last().at)
    }

    @Test
    fun roundTripsThroughJson() {
        val j = FailoverJournal().add(event(1)).add(event(2, FailoverEvent.Kind.NONE_REACHABLE))
        val back = FailoverJournal.parse(j.toJson())
        assertEquals(j, back)
        assertNull(back.events.first().to)
        assertTrue(j.toJson().contains("\"none-reachable\""))
    }

    @Test
    fun garbageIsDroppedNeverThrown() {
        assertTrue(FailoverJournal.parse(null).events.isEmpty())
        assertTrue(FailoverJournal.parse("{").events.isEmpty())
        assertTrue(FailoverJournal.parse("{\"a\":1}").events.isEmpty())
        val mixed = """[
            7, "x", {},
            {"at":5,"kind":"failover","from":"a","to":"b","reason":"HTTP 503"},
            {"at":6,"kind":"teleport","from":"a","to":"b"},
            {"at":7,"kind":"failover","from":"a","to":null},
            {"at":-1,"kind":"failover","from":"a","to":"b"},
            {"at":8,"kind":"none-reachable","from":"a","to":null,"reason":"timed out"}
        ]"""
        val j = FailoverJournal.parse(mixed)
        assertEquals(listOf(8L, 5L), j.events.map { it.at })
        assertEquals("HTTP 503", j.events[1].reason)
    }

    @Test
    fun aTooLongStoredJournalIsCutToTheNewest() {
        val arr = (1..30).joinToString(",", "[", "]") { """{"at":$it,"kind":"failover","from":"a","to":"b","reason":"r"}""" }
        val j = FailoverJournal.parse(arr)
        assertEquals(20, j.events.size)
        assertEquals(30L, j.events.first().at)
    }

    @Test
    fun aServerIsDescribedByNameAndAddress() {
        assertEquals("http://a.local:8899", FailoverJournal.describe(ServerEntry("http://a.local:8899")))
        assertEquals("Pi (http://a.local:8899)", FailoverJournal.describe(ServerEntry("http://a.local:8899", "Pi")))
    }
}
