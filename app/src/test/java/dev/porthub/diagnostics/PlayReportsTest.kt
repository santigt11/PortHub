package dev.porthub.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlayReportsTest {
    @get:Rule val folder = TemporaryFolder()

    private val report = PlayReport(
        "0b0f7c1e-5a55-4c39-9d0e-0d3c1d0a7e11", "Some Game", "Steam", "some-game", "Some Game (port)", "v1.2.3.4", PlayResult.PROBLEMS, Smoothness.UNEVEN,
        listOf(PlayProblem.SOUND, PlayProblem.SAVES), "Pocket 5", "SM8250", "Adreno (TM) 650", "13", "Android's own", "2026-12-24",
    )

    /** tools/community_reports.py --selftest reads the same text. */
    @Test fun `the text keeps its form, also after cleaning`() {
        val text = """
            PortHub play report 1
            Id: 0b0f7c1e-5a55-4c39-9d0e-0d3c1d0a7e11
            Game: Some Game (Steam)
            Port: Some Game (port) [some-game]
            Release: v1.2.3.4
            Result: PROBLEMS
            Runs: UNEVEN
            Problems: SOUND, SAVES
            Model: Pocket 5
            Chip: SM8250
            GPU: Adreno (TM) 650
            Android: 13
            Driver: Android's own
            Day: 2026-12-24
        """.trimIndent()
        assertEquals(text, report.text())
        assertEquals(text, ReportCleaner.clean(report.text()))
    }

    @Test fun `a name can't add lines of its own`() =
        assertTrue("\nResult: GREAT" !in report.copy(game = "Game\nResult: GREAT").text())

    @Test fun `the player's note is separate and cleaned`() {
        val draft = ReportDraft("Some Game", listOf(ReportPart("play", "What you said, and the device", report.text(), required = true)), play = true)
        val text = draft.text("Mail me at a.b@example.com", emptySet())
        assertTrue(text.startsWith("Note:\nMail me at [email]\n\n"))
    }

    @Test fun `the last one for a port is kept`() {
        val own = OwnPlayReports(folder.root.resolve("own.json"))
        assertNull(own["some-game"])
        own.put(report); own.put(report.copy(result = PlayResult.GREAT)); own.put(report.copy(port = "other"))
        assertEquals(PlayResult.GREAT, own["some-game"]?.result)
        assertEquals(2, own.all().size)
    }

    private fun row(model: String, result: PlayResult, gpu: String = "Adreno 740", release: String = "v2", vararg problems: PlayProblem) = PlayRow("p", release, result, model, gpu, problems.toList())

    @Test fun `closest devices first, with how many said it`() {
        val all = CommunityReports(rows = listOf(
            row("Pocket 5", PlayResult.GREAT, "Adreno 650"), row("Pocket 5", PlayResult.PROBLEMS, "Adreno 650", "v2", PlayProblem.SOUND), row("Pocket 5", PlayResult.GREAT, "Adreno 650"),
            row("Phone", PlayResult.GREAT, "Adreno 650"), row("Other", PlayResult.FAILS, "Mali-G57", "v2", PlayProblem.SOUND, PlayProblem.CRASHES),
        ))
        assertEquals(listOf(
            "On this model: 3 players. 2 \"plays well\", 1 \"plays, with problems\"",
            "On devices with the same graphics chip: 1 player says \"plays well\"",
            "On other devices: 1 player says \"doesn't start\"",
            "Named most: sound (2), crashes (1)",
        ), all.about("p", "pocket 5", "Adreno 650", "v2"))
        assertEquals(emptyList<String>(), all.about("another", "Pocket 5", "Adreno 650", "v2"))
    }

    @Test fun `reports about this version count alone`() {
        val all = CommunityReports(rows = listOf(row("A", PlayResult.FAILS, release = "v1"), row("A", PlayResult.GREAT)))
        assertEquals(listOf("On this model: 1 player says \"plays well\""), all.about("p", "A", null, "v2"))
        assertEquals("These are about other versions of the port.", all.about("p", "A", null, "v3").last())
        assertEquals("These are about other versions of the port.", all.about("p", "A", null, null).last())
    }

    @Test fun `the bundled file can be read`() {
        val file = java.io.File("src/main/assets/community.json").takeIf { it.isFile } ?: java.io.File("app/src/main/assets/community.json")
        assertEquals(1, dev.porthub.ports.PortJson.decodeFromString(CommunityReports.serializer(), file.readText()).version)
    }
}
