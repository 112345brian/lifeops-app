package com.lifeops.briefing

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetRedesignTest {
    private val tasks = listOf(NextTask("a", "A", null), NextTask("c", "C", null))
    private val now = 1_000_000_000L

    private fun done(id: String, index: Int) = JustDone(id, id.uppercase(), index, now)

    @Test
    fun `a ticked task goes back where it was, once`() {
        assertEquals(listOf("a", "b", "c"), withJustDone(tasks, listOf(done("b", 1))).map { it.id })
        assertEquals(listOf("a", "c"), withJustDone(tasks, listOf(done("c", 1))).map { it.id })
        assertEquals(listOf("b"), withJustDone(emptyList(), listOf(done("b", 5))).map { it.id })
        assertEquals(listOf("b", "a", "c"), withJustDone(tasks, listOf(done("b", -3))).map { it.id })
    }

    @Test
    fun `ticks are read from a widget's state until they are old`() {
        val state = mutablePreferencesOf(JUST_DONE_KEY to """{"b":{"title":"B","index":1,"at":$now,"sent":true}}""")
        assertEquals(listOf(JustDone("b", "B", 1, now, sent = true)), justDone(state, now))
        assertEquals(emptyList<JustDone>(), justDone(state, now + JUST_DONE_MS))
        assertEquals(emptyList<JustDone>(), justDone(null, now))
        assertEquals(emptyList<JustDone>(), justDone(mutablePreferencesOf(JUST_DONE_KEY to "not json"), now))
    }

    @Test
    fun `the last task stays listed once ticked`() {
        val state = mutablePreferencesOf(
            JUST_DONE_KEY to """{"b":{"title":"B","index":0,"at":${System.currentTimeMillis()}}}""")
        assertEquals(listOf("b"), NextTasksState(tasks = emptyList()).keepingTicked(state).tasks.map { it.id })
    }

    @Test
    fun `only domains with problems are named, worst first`() {
        assertEquals(null, problemDomains(listOf(AttentionReason("money", "ok"))))
        assertEquals("Gym risk · Money watch",
            problemDomains(listOf(AttentionReason("money", "watch"), AttentionReason("gym", "risk"))))
    }

    @Test
    fun `a paragraph line is one text, bold only when all of it is`() {
        assertEquals("Pay the rent today" to false, paragraphLine("Pay the **rent** today"))
        assertEquals("Money" to true, paragraphLine("**Money**"))
    }

    @Test
    fun `the stale warning can be read on both screens`() {
        assertContrast(STALE_DAY, Color(0xFFECEEEA))
        assertContrast(STALE_NIGHT, Color(0xFF121417))
    }

    private fun assertContrast(text: Color, screen: Color) {
        val (low, high) = listOf(text.luminance(), screen.luminance()).sorted()
        assertTrue((high + 0.05f) / (low + 0.05f) >= 4.5f)
    }
}
