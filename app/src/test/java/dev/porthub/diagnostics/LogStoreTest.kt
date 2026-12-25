package dev.porthub.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private var time = 1_000_000L
    private fun dir() = tmp.root.resolve("log")
    private fun store(budget: Long = 5_000) = LogStore(dir(), { time }, budget)
    private fun entry(text: String, work: String? = null) = LogEntry(time, "I", "Test", text, work)

    @Test fun whatIsWrittenComesBackInOrderAfterARestart() {
        store().apply { add(entry("one")); add(entry("two\nlines", "setup:x")) }
        store().add(entry("three"))
        assertEquals(listOf("one", "two\nlines", "three"), store().last(10).map { it.text })
        assertEquals(listOf("two\nlines", "three"), store().last(2).map { it.text })
        assertEquals(listOf("two\nlines"), store().last(10) { it.work == "setup:x" }.map { it.text })
    }

    @Test fun itStaysWithinItsBudgetAndKeepsTheNewest() {
        val s = store()
        repeat(500) { time++; s.add(entry("line $it")) }
        assertTrue(dir().listFiles()!!.sumOf { it.length() } <= 5_000)
        assertEquals("line 499", s.last(1).single().text)
        assertTrue(s.last(1_000).size > 20)
    }

    @Test fun oldDaysGo() {
        val s = store()
        s.add(entry("old"))
        dir().listFiles()!!.single().setLastModified(time)
        time += 8 * 86_400_000L
        s.add(entry("new"))
        assertEquals(listOf("new"), s.last(10).map { it.text })
    }

    @Test fun aCutOffLineIsSkipped() {
        store().add(entry("whole"))
        dir().listFiles()!!.single().appendText("{\"time\":12,\"lev")
        assertEquals(listOf("whole"), store().last(10).map { it.text })
    }

    @Test fun noFolderMeansNoLog() = assertEquals(emptyList<LogEntry>(), store().last(10))
}
