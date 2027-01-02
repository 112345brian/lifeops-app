package com.lifeops.briefing.board

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BoardSyncedTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val mine = Board("mine", "Mine", emptyList())
    private val file = "boards:\n  - {name: From the computer, scenes: []}\n"

    private fun names() = BoardStore.boards(context).map { it.name }

    @Test
    fun theComputersFileTakesOverAndGivesBack() {
        BoardStore.save(context, mine)
        val own = names()
        assertTrue(BoardStore.takeSynced(context, file, 5))
        assertTrue(BoardStore.isSynced(context))
        assertEquals(listOf("From the computer"), names())
        // Older, the same again, and one this version cannot read change nothing.
        assertFalse(BoardStore.takeSynced(context, "", 4))
        assertFalse(BoardStore.takeSynced(context, file, 5))
        assertFalse(BoardStore.takeSynced(context, "boards: [", 6))
        assertEquals(listOf("From the computer"), names())
        assertTrue(BoardStore.takeSynced(context, "", 7))
        assertEquals(own, names())
    }
}
