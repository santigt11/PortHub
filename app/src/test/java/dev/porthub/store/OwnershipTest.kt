package dev.porthub.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OwnershipTest {
    private val owned = LibraryGame(Store.GOG, "1", "A Game")
    private val listed = LibraryGame(Store.STEAM, "2", "Another Game", meta = mapOf("unowned" to "true"))

    @Test fun `without a store nothing is said about owning a game`() = assertNull(Ownership.label(listed, connected = false, ownFiles = false))

    @Test fun `with a store it only speaks of the connected libraries`() =
        assertEquals("Not in your libraries", Ownership.label(listed, connected = true, ownFiles = false))

    @Test fun `a game in a library names its store`() = assertEquals("GOG", Ownership.label(owned, connected = true, ownFiles = false))

    @Test fun `the player's own files count, signed in or not`() {
        for (connected in listOf(true, false)) assertEquals("Your own files", Ownership.label(listed, connected, ownFiles = true))
    }

    @Test fun `a game with chosen files is the player's, but no store's`() {
        val files = listed.copy(meta = listed.meta + ("files" to "true"))
        assertEquals(listOf(true, true, "Your files"), listOf(files.isMine, files.isUnowned, files.badge))
        assertEquals(listOf(false, true), listOf(listed.isMine, owned.isMine))
    }
}
