package com.lifeops.desktop

import com.lifeops.briefing.sync.TaskSyncState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WidgetsFileTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun onlyAGoodChangedFileIsSent() {
        val store = TaskStore(folder.root, now = { 1_000 })
        val file = File(folder.root, WIDGETS_FILE)
        var state = TaskSyncState.fresh()
        assertNull(store.widgetsOp(state))
        file.writeText("# nothing yet\n")
        assertNull(store.widgetsOp(state))
        file.writeText("boards:\n  - {name: a, scenes: []}\n")
        val sent = store.widgetsOp(state)!!
        state = state.merge(listOf(sent))
        assertNull(store.widgetsOp(state))
        file.writeText("boards: [")
        assertNull(store.widgetsOp(state))
        assertTrue(widgetsStatus(file).startsWith("Not sent"))
        // Emptied: the phone goes back to its own, and the stamp is still later.
        file.writeText("")
        val cleared = store.widgetsOp(state)!!
        assertEquals(1_001L, cleared.at)
    }
}
