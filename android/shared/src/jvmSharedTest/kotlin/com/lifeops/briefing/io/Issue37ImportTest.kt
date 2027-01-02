package com.lifeops.briefing.io

import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.partIds
import com.lifeops.briefing.tasks.withPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class Issue37ImportTest {
    private val zone = ZoneOffset.UTC

    private fun at(text: String) = LocalDateTime.parse(text).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun plan(bundle: ImportBundle, existing: List<SyncTask> = emptyList()) = planImport(bundle, existing, 0)

    private fun List<SyncTask>.named(title: String) = single { it.title == title }

    private fun List<SyncTask>.partsOf(title: String) =
        named(title).partIds.map { id -> single { it.id == id }.title }

    private val trello = """
        {"lists":[{"id":"l1","name":"Garden","pos":1},{"id":"l2","name":"Old","closed":true},{"id":"l3","name":"Empty"}],
         "cards":[{"id":"c1","name":"Dig bed","idList":"l1","pos":2,"due":"2027-03-01T12:00:00.000Z"},
                  {"id":"c2","name":"Buy seeds","idList":"l1","pos":1,"dueComplete":true,"labels":[{"name":"shop"}]},
                  {"id":"c3","name":"Gone","idList":"l1","closed":true},
                  {"id":"c4","name":"Older","idList":"l2"}],
         "checklists":[{"id":"k1","idCard":"c1","name":"Steps","checkItems":[
            {"id":"i2","name":"Rake","pos":2,"state":"incomplete"},{"id":"i1","name":"Weed","pos":1,"state":"complete"}]}]}
    """

    @Test
    fun `a Trello list becomes a task with its cards and their items as parts`() {
        val made = plan(parseImport("board.json", trello, zone)).add
        assertEquals(listOf("Buy seeds", "Dig bed"), made.partsOf("Garden"))
        assertEquals(listOf("Weed", "Rake"), made.partsOf("Dig bed"))
        assertEquals(at("2027-03-01T12:00"), made.named("Dig bed").deadlineEpochMillis)
        assertTrue(made.named("Garden").noOwnWork)
        assertTrue(made.named("Buy seeds").completed)
        assertEquals(listOf("shop"), made.named("Buy seeds").tags)
        assertEquals(5, made.size)
    }

    @Test
    fun `the same file twice adds nothing`() {
        val first = plan(parseImport("board.json", trello, zone))
        val again = plan(parseImport("board.json", trello, zone), first.add)
        assertTrue(again.add.isEmpty())
        assertEquals(first.add.size, again.already)
        assertEquals(first.add, again.here)
    }

    @Test
    fun `a delete is final`() {
        val bundle = parseImport("board.json", trello, zone)
        val gone = plan(bundle).add.named("Dig bed").id
        val plan = planImport(bundle, emptyList(), 0, deleted = setOf(gone))
        assertEquals(1, plan.deleted)
        assertTrue(plan.add.none { it.id == gone })
    }

    @Test
    fun `a milestone holds its issues`() {
        val json = """[
            {"number":1,"title":"Hinge","url":"https://example.com/a/b/issues/1","state":"OPEN",
             "milestone":{"title":"v1","dueOn":"2027-04-01T00:00:00Z"},"labels":[{"name":"bug"}]},
            {"number":2,"title":"Latch","url":"https://example.com/a/b/issues/2","state":"CLOSED",
             "milestone":{"title":"v1","dueOn":"2027-04-01T00:00:00Z"}}]"""
        val made = plan(parseImport("issues.json", json, zone)).add
        assertEquals(listOf("Hinge", "Latch"), made.partsOf("v1"))
        assertEquals(at("2027-04-01T00:00"), made.named("v1").deadlineEpochMillis)
        assertTrue(made.named("Latch").completed)
    }

    @Test
    fun `a Projects TSV maps parent issues and milestones`() {
        val tsv = "Title\tURL\tStatus\tParent issue\tMilestone\n" +
            "Shed\thttps://example.com/a/b/issues/1\tTodo\t\t\n" +
            "\"Roof\" felt\thttps://example.com/a/b/issues/2\tDone\tShed\tSpring\n"
        val made = plan(parseImport("board.tsv", tsv, zone)).add
        assertEquals(listOf("\"Roof\" felt"), made.partsOf("Shed"))
        assertEquals(listOf("\"Roof\" felt"), made.partsOf("Spring"))
        assertTrue(made.named("\"Roof\" felt").completed)
    }

    @Test
    fun `CSV reads quoted cells, skips blank titles and says so`() {
        val csv = "\uFEFFName;Due;Notes;List\r\n\"Call; then write\";2027-02-03;\"two\nlines\";Admin\r\n;2027-01-01;x;\r\n" +
            "Post\u0000card;05/06/2027;;Admin\r\n"
        val bundle = parseImport("t.csv", csv, zone)
        val made = plan(bundle).add
        assertEquals(listOf("Call; then write", "Postcard"), made.partsOf("Admin"))
        assertEquals(at("2027-02-03T23:59"), made.named("Call; then write").deadlineEpochMillis)
        assertEquals("two\nlines", made.named("Call; then write").notes)
        assertEquals(2, bundle.warnings.size)
    }

    @Test
    fun `two equal rows are two tasks, and stay two the second time`() {
        val bundle = parseImport("t.csv", "title\nWater plants\nWater plants\n", zone)
        val made = plan(bundle).add
        assertEquals(2, made.size)
        assertTrue(plan(bundle, made).add.isEmpty())
    }

    @Test
    fun `links that loop are left out`() {
        val bundle = parseImport("t.csv", "id,title,parts\nlocal:a,A,local:b\nlocal:b,B,local:a\n", zone)
        val plan = plan(bundle)
        assertEquals(listOf("local:b"), plan.add.named("A").partIds)
        assertTrue(plan.add.named("B").partIds.isEmpty())
        assertTrue(plan.warnings.any { "loop" in it })
    }

    @Test
    fun `a file that is something else is refused`() {
        for (text in listOf("", "  ", "{", "{\"a\":1}", "[{\"a\":1}]", "colour,size\nred,2\n", "title\n")) {
            assertThrows(text, IllegalArgumentException::class.java) { parseImport("x", text, zone) }
        }
    }

    @Test
    fun `pasted indented lines are parts`() {
        var n = 0
        val bundle = parseLines("- Party\n\t* [x] Invite\n\t1. Food\n        Cake\n\n  -  \nTidy", { "local:${n++}" })
        val made = plan(bundle).add
        assertEquals(listOf("Invite", "Food"), made.partsOf("Party"))
        assertEquals(listOf("Cake"), made.partsOf("Food"))
        assertTrue(made.named("Invite").completed)
        assertEquals(5, made.size)
    }

    @Test
    fun `pasted lines can go under a task already here`() {
        var n = 0
        val whole = SyncTask("local:w", "Trip", 60_000, earliestStartEpochMillis = 0)
        val plan = planImport(parseLines("Pack\nBook", { "local:${n++}" }), listOf(whole), 0, into = whole.id)
        assertEquals(listOf("local:0", "local:1"), plan.here.single().partIds)
    }

    private val tree = listOf(
        SyncTask("local:w", "=Move, \"house\"", 60_000, earliestStartEpochMillis = at("2027-01-02T00:00"),
            deadlineEpochMillis = at("2027-02-01T17:00"), notes = "line\nline", priority = -1)
            .withPart("local:b").withPart("local:a"),
        SyncTask("local:a", "Boxes", 60_000, earliestStartEpochMillis = 0, completed = true),
        SyncTask("local:b", "Van", 60_000, earliestStartEpochMillis = 0, dependenciesJson = "[\"local:a\"]"),
    )

    @Test
    fun `export then import keeps titles, dates and parts`() {
        for ((name, text) in listOf("t.json" to exportJson(tree), "t.csv" to exportCsv(tree, zone))) {
            val back = plan(parseImport(name, text, zone)).add.associateBy { it.id }
            for (task in tree) {
                val found = back.getValue(task.id)
                assertEquals(name, task.title, found.title)
                assertEquals(name, task.deadlineEpochMillis, found.deadlineEpochMillis)
                assertEquals(name, task.earliestStartEpochMillis, found.earliestStartEpochMillis)
                assertEquals(name, task.partIds, found.partIds)
                assertEquals(name, dependencyIds(task.dependenciesJson), dependencyIds(found.dependenciesJson))
                assertEquals(name, task.completed, found.completed)
                assertEquals(name, task.priority, found.priority)
            }
            assertTrue(plan(parseImport(name, text, zone), tree).add.isEmpty())
        }
    }

    @Test
    fun `a template copy is new work with the same shape`() {
        var n = 0
        val copies = copyWithParts("local:w", tree, { "local:new${n++}" }, "Move again")
        val top = copies.first()
        assertEquals("Move again", top.title)
        assertEquals(listOf("Van", "Boxes"), top.partIds.map { id -> copies.single { it.id == id }.title })
        assertTrue(copies.none { it.completed })
        val van = copies.named("Van")
        assertEquals(listOf(copies.named("Boxes").id), dependencyIds(van.dependenciesJson))
    }
}
