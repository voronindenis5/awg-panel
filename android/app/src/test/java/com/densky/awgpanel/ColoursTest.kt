package com.densky.awgpanel

import com.densky.awgpanel.util.ActiveColours
import com.densky.awgpanel.util.isValidClientName
import com.densky.awgpanel.util.palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The colours of the clients that transfer data, handed out the way the panel's page does it. */
class ColoursTest {
    private val colours = ActiveColours()

    @Test
    fun `active clients get the palette's colours in turn`() {
        val first = colours.assign(listOf("bob", "alice"))
        assertEquals(mapOf("alice" to palette[0], "bob" to palette[1]), first)
    }

    @Test
    fun `a client keeps its colour while it stays active`() {
        val first = colours.assign(listOf("alice", "bob"))
        // alice went quiet, carol started: bob keeps what it had.
        val second = colours.assign(listOf("carol", "bob"))
        assertEquals(first["bob"], second["bob"])
        assertFalse(second.containsKey("alice"))
    }

    @Test
    fun `two clients active at once are never painted alike`() {
        val names = listOf("a", "b", "c", "d", "e", "f", "g", "h")
        repeat(5) {
            val assigned = colours.assign(names.shuffled()).values
            assertEquals(names.size, assigned.toSet().size)
        }
    }

    @Test
    fun `a colour set free is used again`() {
        val two = ActiveColours(palette.take(2))
        assertEquals(two.assign(listOf("a", "b")).size, 2)
        val next = two.assign(listOf("c", "d"))
        assertEquals(setOf(palette[0], palette[1]), next.values.toSet())
    }

    @Test
    fun `more active clients than colours is not a dead end`() {
        val few = ActiveColours(palette.take(3))
        val many = (1..10).map { "client$it" }
        val assigned = few.assign(many)
        assertEquals(many.size, assigned.size)
    }

    @Test
    fun `a name listed twice is one client`() {
        assertEquals(1, colours.assign(listOf("alice", "alice")).size)
    }
}

/** The panel's rule for client names, checked before a request is ever sent. */
class ClientNameTest {
    @Test
    fun `latin letters, digits, underscore and dash are allowed`() {
        assertTrue(isValidClientName("a"))
        assertTrue(isValidClientName("laptop"))
        assertTrue(isValidClientName("phone_2"))
        assertTrue(isValidClientName("test-client-01"))
        assertTrue(isValidClientName("A".repeat(32)))
    }

    @Test
    fun `everything else is refused before the panel has to`() {
        assertFalse(isValidClientName(""))
        assertFalse(isValidClientName("A".repeat(33)))
        assertFalse(isValidClientName("ноутбук"))
        assertFalse(isValidClientName("with space"))
        assertFalse(isValidClientName("dot.name"))
        assertFalse(isValidClientName("phone/2"))
        assertFalse(isValidClientName("a\n"))
    }
}
