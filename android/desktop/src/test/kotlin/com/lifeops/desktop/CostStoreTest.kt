package com.lifeops.desktop

import com.lifeops.briefing.sync.TaskSyncState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CostStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun costsAreKeptInTheSharedLogAndOnlyChangesAreWritten() {
        var at = 100L
        val store = TaskStore(folder.root, { at++ })
        store.changeCosts(mapOf("c:e:a" to "x"))
        store.changeCosts(mapOf("c:e:a" to "x"))
        assertEquals(mapOf("c:e:a" to "x"), store.list().costs)
        assertEquals(1, TaskSyncState.load(folder.root.resolve("tasks-state.jsonl")).log.size)
        store.changeCosts(mapOf("c:e:a" to ""))
        assertEquals(mapOf("c:e:a" to ""), store.list().costs)
        assertTrue(store.list().tasks.isEmpty())
    }
}
