package dev.porthub.ui

import dev.porthub.ui.Markdown.Heading
import dev.porthub.ui.Markdown.Item
import dev.porthub.ui.Markdown.Paragraph
import dev.porthub.ui.Markdown.Span
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTest {
    @Test fun readsReleaseNotes() = assertEquals(
        listOf(
            Heading(2, "Hades on more phones"), Paragraph("Install the APK."), Heading(3, "Fixed"),
            Item(0, "•", "**Hades** no longer closes\non Exynos."), Item(1, "•", "Also the Thor"), Item(0, "2.", "Second"),
            Markdown.Rule, Markdown.Code("a **b**\n# c"), Paragraph("End"),
        ),
        Markdown.blocks("## Hades on more phones\r\n\r\nInstall the APK.\r\n### Fixed\r\n- **Hades** no longer closes\r\n  on Exynos.\r\n  - Also the Thor\n2. Second\n\n---\n```\na **b**\n# c\n```\n<!-- hidden\nnote -->\nEnd"),
    )

    @Test fun formatsInline() {
        assertEquals(listOf(Span("Hades", bold = true), Span(" and "), Span("this", italic = true), Span(" "), Span("a*b*", code = true)), Markdown.spans("**Hades** and *this* `a*b*`"))
        assertEquals(listOf(Span("See "), Span("PR 26", url = "https://x.y/26"), Span(".")), Markdown.spans("See [PR 26](https://x.y/26)."))
        assertEquals(listOf(Span("At "), Span("https://x.y/a_b_c", url = "https://x.y/a_b_c"), Span(".")), Markdown.spans("At https://x.y/a_b_c."))
        assertEquals(listOf(Span("a ", bold = true), Span("link", bold = true, url = "https://x.y")), Markdown.spans("**a [link](https://x.y)**"))
    }

    @Test fun leavesOrdinaryTextAlone() {
        for (s in listOf("2 * 3 * 4", "snake_case_name", "5 < 6 [x]", "**open", "")) assertEquals(s, Markdown.spans(s).joinToString("") { it.text })
        assertEquals(listOf(Span("snake_case_name")), Markdown.spans("snake_case_name"))
        assertEquals(listOf(Span("*not italic*")), Markdown.spans("\\*not italic\\*"))
    }

    @Test fun opensOnlyWebPages() = assertEquals(listOf(Span("tap")), Markdown.spans("[tap](intent://x)"))
}
