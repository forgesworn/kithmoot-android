package dev.forgesworn.kithmoot.ui.room

import androidx.compose.ui.text.style.TextAlign
import kotlin.test.*

class MessageTablesTest {
    private fun table(text: String) = assertIs<MessageBlock.Table>(messageBlocks(text)?.single())

    @Test fun markdownPreservesProseEscapesAndColumnAlignment() {
        val blocks = messageBlocks("Intro\r\n\r\n| Name | Score | Team |\r\n| :--- | ---: | :-: |\r\n| A\\|B | 8 | Blue |\r\n\r\nDone")!!
        assertEquals(MessageBlock.Words("Intro"), blocks.first())
        assertEquals(MessageBlock.Words("Done"), blocks.last())
        val t = assertIs<MessageBlock.Table>(blocks[1])
        assertEquals(listOf("Name", "Score", "Team"), t.header)
        assertEquals(listOf(TextAlign.Start, TextAlign.End, TextAlign.Center), t.alignment)
        assertEquals(listOf("A|B", "8", "Blue"), t.rows.single())
    }

    @Test fun terminalGridKeepsWrappedValuesAndRightAlignedNumbers() {
        val t = table("""
            ┌─────┬───────┐
            │ Set │ Count │
            ├─────┼───────┤
            │ New │     7 │
            │ day │       │
            ├─────┼───────┤
            │ old │  1024 │
            └─────┴───────┘
        """.trimIndent())
        assertEquals(listOf("Set", "Count"), t.header)
        assertEquals(listOf(listOf("New day", "7"), listOf("old", "1024")), t.rows)
        assertEquals(TextAlign.End, t.alignment.last())
    }

    @Test fun sqlAndAsciiKeepDataRowsAndEmptyCells() {
        val t = table("+--+--+\n|A |B |\n+--+--+\n|1 |  |\n|2 |3 |\n+--+--+")
        assertEquals(listOf(listOf("1", ""), listOf("2", "3")), t.rows)
        assertEquals(t.rows, table("A | B\n--+--\n1 |\u0020|\n2 | 3").rows)
        assertNull(table("+---+\n| x |\n+---+").header)
    }

    @Test fun raggedMarkdownKeepsSurplusTextAndPadsShortRows() {
        val t = table("| a | b | c |\n|---|---|---|\n| a | b |\n| a | b | c | d |")
        assertEquals(listOf("a", "b", ""), t.rows.first())
        assertEquals(listOf("a", "b", "c | d"), t.rows.last())
    }

    @Test fun malformedDrawingsKeepEverything() {
        val raw = "┌────┐\n│keep│\n│a│b│\n└────┘"
        assertEquals(MessageBlock.Grid(raw), messageBlocks(raw)?.single())
    }

    @Test fun ignoresProseAndLimitsWork() {
        for (raw in listOf("a | b", "hello\n----", "a|b\n---\nword", "a|b\n-|-|-\n1|2",
            "A|B\n- | -\n" + "a|b\n".repeat(201),
            "a|".repeat(25) + "\n" + "-|".repeat(25),
            "a|b\n-|-\n" + "a".repeat(20_000), "|\n".repeat(9_000))) {
            assertNull(messageBlocks(raw))
        }
    }

    @Test fun separatesTwoTablesAndLeavesLinksUntouched() {
        val blocks = messageBlocks("Name | Link\n- | -\nTest | https://example.org\nAnd\n+---+\n| x |\n+---+")!!
        assertEquals("https://example.org", assertIs<MessageBlock.Table>(blocks.first()).rows.first()[1])
        assertEquals(MessageBlock.Words("And"), blocks[1])
        assertEquals("x", assertIs<MessageBlock.Table>(blocks.last()).rows.single().single())
    }
}
