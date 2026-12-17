package io.github.chinmay28.hostman.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerListTest {
    private fun list(vararg addresses: String): ServerList =
        addresses.fold(ServerList()) { l, a -> l.add(a).getOrThrow() }

    @Test
    fun addressesAreNormalisedAsTheSingleAddressWas() {
        val l = list("nakedpi.local", "https://hostman.example.com", "192.168.2.123:9000")
        assertEquals(
            listOf("http://nakedpi.local:8899", "https://hostman.example.com", "http://192.168.2.123:9000"),
            l.entries.map { it.address },
        )
        assertEquals(0, l.active)
    }

    @Test
    fun anUnreadableAddressIsRefusedWithTheReason() {
        val r = ServerList().add("ftp://x")
        assertTrue(r.isFailure)
        assertEquals("The address must start with http:// or https://.", r.exceptionOrNull()!!.message)
        assertTrue(ServerList().add("  ").isFailure)
    }

    @Test
    fun duplicatesAreRefusedByOriginNotBySpelling() {
        val l = list("nakedpi.local")
        val r = l.add("http://NakedPi.local:8899/hosts")
        assertTrue(r.isFailure)
        assertEquals("nakedpi.local is already in the list.", r.exceptionOrNull()!!.message)
        // A different port is a different server.
        assertTrue(l.add("nakedpi.local:9000").isSuccess)
    }

    @Test
    fun editingKeepsWhichOneIsInUseAndRefusesAClash() {
        val l = list("a.local", "b.local").use(1)
        val edited = l.edit(1, "c.local", " Pi ").getOrThrow()
        assertEquals(ServerEntry("http://c.local:8899", "Pi"), edited.entries[1])
        assertEquals(1, edited.active)
        assertTrue(l.edit(1, "a.local").isFailure)
        // Editing an entry to its own address (a rename) is not a clash.
        assertEquals("Home", l.edit(0, "a.local", "Home").getOrThrow().entries[0].label)
        assertTrue(l.edit(5, "x.local").isFailure)
    }

    @Test
    fun removingKeepsTheSameServerInUse() {
        val l = list("a.local", "b.local", "c.local").use(2)
        assertEquals("http://c.local:8899", l.remove(0, inServerMode = true).getOrThrow().current!!.address)
        assertEquals("http://c.local:8899", l.remove(1, inServerMode = true).getOrThrow().current!!.address)
        // The one in use removed: the next takes over, or the last when it was last.
        assertEquals("http://b.local:8899", l.remove(2, inServerMode = true).getOrThrow().current!!.address)
        assertEquals("http://b.local:8899", l.use(0).remove(0, inServerMode = true).getOrThrow().current!!.address)
    }

    @Test
    fun theLastServerStaysWhileInServerMode() {
        val one = list("a.local")
        assertTrue(one.remove(0, inServerMode = true).isFailure)
        val none = one.remove(0, inServerMode = false).getOrThrow()
        assertTrue(none.isEmpty)
        assertNull(none.current)
    }

    @Test
    fun movingReordersAndFollowsTheOneInUse() {
        val l = list("a.local", "b.local", "c.local").use(0)
        val down = l.moveDown(0)
        assertEquals(listOf("b.local", "a.local", "c.local"), down.entries.map { it.label })
        assertEquals("a.local", down.current!!.label)
        val up = down.moveUp(2)
        assertEquals(listOf("b.local", "c.local", "a.local"), up.entries.map { it.label })
        assertEquals("a.local", up.current!!.label)
        // Off either end: nothing moves.
        assertEquals(up, up.moveUp(0))
        assertEquals(up, up.moveDown(2))
    }

    @Test
    fun useChangesOnlyWhichOneIsInUse() {
        val l = list("a.local", "b.local")
        assertEquals(1, l.use(1).active)
        assertEquals(l.entries, l.use(1).entries)
        assertEquals(l, l.use(7))
        assertEquals(1, l.indexOf(Origin.parse("b.local").getOrThrow()))
        assertEquals(-1, l.indexOf(Origin.parse("z.local").getOrThrow()))
    }

    @Test
    fun theOldSingleAddressBecomesTheOnlyEntry() {
        val l = ServerList.upgrade("http://nakedpi.local:8899")
        assertEquals(listOf(ServerEntry("http://nakedpi.local:8899")), l.entries)
        assertEquals(0, l.active)
        assertTrue(ServerList.upgrade("").isEmpty)
        assertTrue(ServerList.upgrade(null).isEmpty)
        assertTrue(ServerList.upgrade("ftp://x").isEmpty)
    }

    @Test
    fun roundTripsThroughJson() {
        val l = list("a.local", "b.local").edit(1, "b.local", "Backup").getOrThrow().use(1)
        assertEquals(l, ServerList.parse(l.toJson()))
        assertEquals(ServerList(), ServerList.parse(ServerList().toJson()))
    }

    @Test
    fun aDamagedListIsReadAsFarAsItGoes() {
        assertTrue(ServerList.parse(null).isEmpty)
        assertTrue(ServerList.parse("not json").isEmpty)
        assertTrue(ServerList.parse("[]").isEmpty)
        val json = """{"active":9,"servers":[{"address":"a.local"},{"address":"ftp://bad"},7,{"address":"http://a.local:8899"},{"address":"b.local","name":"B"}]}"""
        val l = ServerList.parse(json)
        assertEquals(listOf("a.local", "B"), l.entries.map { it.label })
        assertEquals(0, l.active)
        // The one in use survives losing a bad entry before it.
        val shifted = ServerList.parse("""{"active":2,"servers":[{"address":"a.local"},{"address":"ftp://bad"},{"address":"c.local"}]}""")
        assertEquals("c.local", shifted.current!!.label)
    }
}
