package com.lifeops.desktop

import com.lifeops.briefing.sync.SyncTask
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UndoableTest {
    private val calls = mutableListOf<Pair<Any?, Any?>>()
    private val commands = Proxy.newProxyInstance(
        TaskCommands::class.java.classLoader, arrayOf(TaskCommands::class.java),
    ) { _, method, args ->
        if (method.name == "setCompleted") calls += args[0] to args[1]
        null
    } as TaskCommands
    private val ticks = Ticks(CoroutineScope(Dispatchers.Unconfined))
    private val wrapped = undoable(commands, listOf(SyncTask("a", "Essay", 0, earliestStartEpochMillis = 0)), ticks)

    @Test
    fun `finishing offers to take it back`() {
        wrapped.setCompleted("a", true)
        assertEquals("Essay", ticks.title)
        ticks.undo()
        assertEquals(listOf<Pair<Any?, Any?>>("a" to true, "a" to false), calls)
        assertNull(ticks.title)
    }

    @Test
    fun `reopening offers nothing`() {
        wrapped.setCompleted("a", false)
        assertNull(ticks.title)
        assertEquals(listOf<Pair<Any?, Any?>>("a" to false), calls)
    }
}
