package com.lifeops.briefing.board

import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.boardsOp
import com.lifeops.briefing.sync.boardsValue
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.withoutPrivateOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardYamlTest {
    private fun why(yaml: String): String {
        val error = runCatching { readBoards(yaml) }.exceptionOrNull()
        assertTrue("$yaml gave $error", error is IllegalArgumentException)
        return error!!.message!!
    }

    private fun scene(inner: String) = "boards:\n  - name: a\n    scenes:\n      - $inner\n"

    @Test
    fun theTemplateChangesNothingUntilItIsUncommented() {
        assertEquals(emptyList<Board>(), readBoards(WIDGETS_FILE_TEMPLATE))
        val written = WIDGETS_FILE_TEMPLATE.lines().dropWhile { it != "# boards:" }
            .joinToString("\n") { it.removePrefix("# ").removePrefix("#") }
        val board = readBoards(written).single()
        assertEquals("My day", board.id)
        assertEquals(listOf("Morning", "Work", "The rest"), board.scenes.map { it.name })
    }

    @Test
    fun aTypoIsAnErrorNotSomethingLeftOut() {
        assertTrue(why(scene("{blok: []}")).contains("blok"))
        assertTrue(why(scene("{blocks: [{type: weather, count: 2}]}")).contains("count"))
        assertTrue(why(scene("{when: {type: time, from: '5:00', to: '9:00', days: [mon]}}")).contains("days"))
        assertTrue(why(scene("{when: weekdays}")).isNotBlank())
        assertTrue(why("boards:\n  - name: a\n    scenes:\n").contains("no value"))
        assertTrue(why("bords: []").contains("boards"))
        assertTrue(why("boards: [").isNotBlank())
        assertTrue(why("boards: []\nboards: []").isNotBlank())
        assertTrue(why("boards:\n  - {name: a, scenes: []}\n  - {name: a, scenes: []}").contains("same"))
    }

    @Test
    fun repeatedPartsCannotRunAway() {
        val bomb = buildString {
            appendLine("boards:")
            appendLine("  - &a0 [x, x]")
            for (i in 1..30) appendLine("  - &a$i [*a${i - 1}, *a${i - 1}]")
        }
        assertTrue(why(bomb).isNotBlank())
        assertTrue(why("boards: &b [*b]").isNotBlank())
    }

    @Test
    fun theFileSurvivesTheLogAndNeverGoesOutUnencrypted() {
        val op = boardsOp("pc", 5, "boards: []\n# two\nlines")
        assertEquals(op, TaskOp.parse(op.toLine()))
        assertEquals("newer", boardsValue(listOf(boardsOp("pc", 9, "newer"), op))!!.value)
        assertEquals(emptyList<Any>(), materialize(listOf(op)))
        assertEquals(emptyList<TaskOp>(), withoutPrivateOps(listOf(op)))
    }
}
