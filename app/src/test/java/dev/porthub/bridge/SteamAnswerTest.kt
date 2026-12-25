package dev.porthub.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamAnswerTest {
    private val asked = 1_800_000_000_000L

    @Test fun `a yes holds for its own game`() {
        assertTrue(SteamAnswer.holds("3285880 $asked", 3285880, asked + 1))
        assertFalse(SteamAnswer.holds("3285880 $asked", 2835570, asked + 1))
    }

    @Test fun `a yes runs out`() {
        assertTrue(SteamAnswer.holds("3285880 $asked", 3285880, asked + SteamAnswer.HOLDS_MS - 1))
        assertFalse(SteamAnswer.holds("3285880 $asked", 3285880, asked + SteamAnswer.HOLDS_MS))
    }

    @Test fun `one from the future doesn't count`() = assertFalse(SteamAnswer.holds("3285880 $asked", 3285880, asked - 1))

    @Test fun `no answer, a no and nonsense aren't a yes`() {
        for (kept in listOf("", "no", "3285880", "3285880 soon", "0 $asked x")) assertFalse(kept, SteamAnswer.holds(kept, 3285880, asked))
    }
}
