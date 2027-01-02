package com.lifeops.desktop

import com.lifeops.briefing.io.copyWithParts
import com.lifeops.briefing.io.exportCsv
import com.lifeops.briefing.io.exportJson
import com.lifeops.briefing.io.parseImport
import com.lifeops.briefing.io.parseLines
import com.lifeops.briefing.tasks.partIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Issue37ImportStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private var clock = 1_800_000_000_000L

    private fun store(name: String) = TaskStore(folder.newFolder(name), { clock++ })

    private fun TaskStore.import(name: String, text: String) = plan(parseImport(name, text)).also { carryOut(it) }

    private fun TaskStore.shape(): Set<List<Any?>> {
        val tasks = list().tasks
        val titles = tasks.associate { it.id to it.title }
        return tasks.map { listOf(it.title, it.deadlineEpochMillis, it.completed, it.partIds.map(titles::get)) }.toSet()
    }

    private val csv = "title,due,list,priority\nSand,2027-03-01 10:00,Fence,high\nPaint,2027-03-02,Fence,\n"

    @Test
    fun `the same file twice adds nothing`() {
        val store = store("a")
        assertEquals(3, store.import("t.csv", csv).add.size)
        val before = store.list().tasks
        assertEquals(0, store.import("t.csv", csv).add.size)
        assertEquals(before, store.list().tasks)
    }

    @Test
    fun `what was deleted stays deleted`() {
        val store = store("a")
        store.import("t.csv", csv)
        store.delete(store.list().tasks.single { it.title == "Sand" }.id)
        val again = store.import("t.csv", csv)
        assertEquals(0, again.add.size)
        assertEquals(1, again.deleted)
    }

    @Test
    fun `a new row joins the list already here`() {
        val store = store("a")
        store.import("t.csv", csv)
        store.import("t.csv", csv + "Oil,,Fence,\n")
        val tasks = store.list().tasks
        val fence = tasks.single { it.title == "Fence" }
        assertEquals(listOf("Sand", "Paint", "Oil"), fence.partIds.map { id -> tasks.single { it.id == id }.title })
    }

    @Test
    fun `export then import into an empty store keeps titles, dates and parts`() {
        val first = store("a")
        first.import("t.csv", csv)
        first.setCompleted(first.list().tasks.single { it.title == "Paint" }.id, true)
        val tasks = first.list().tasks
        for ((name, text) in listOf("t.json" to exportJson(tasks), "t.csv" to exportCsv(tasks))) {
            val second = store("b-$name")
            second.import(name, text)
            assertEquals(name, first.shape(), second.shape())
            assertEquals(name, 0, second.import(name, text).add.size)
        }
    }

    @Test
    fun `pasted lines become parts of the chosen task`() {
        val store = store("a")
        val trip = store.add("Trip", 30, null)
        var n = 0
        store.carryOut(store.plan(parseLines("Pack\n  Socks", { "local:p${n++}" }), trip.id))
        val tasks = store.list().tasks
        assertEquals(listOf("local:p0"), tasks.single { it.id == trip.id }.partIds)
        assertEquals(listOf("local:p1"), tasks.single { it.id == "local:p0" }.partIds)
    }

    @Test
    fun `a template copy is saved whole`() {
        val store = store("a")
        store.import("t.csv", csv)
        val fence = store.list().tasks.single { it.title == "Fence" }
        var n = 0
        copyWithParts(fence.id, store.list().tasks, { "local:c${n++}" }).forEach { store.saveNew(it) }
        val tasks = store.list().tasks
        assertEquals(6, tasks.size)
        assertEquals(2, tasks.single { it.id == "local:c0" }.partIds.size)
        assertTrue(tasks.single { it.id == "local:c0" }.createdAtEpochMillis != null)
    }
}
