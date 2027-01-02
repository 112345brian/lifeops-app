package com.lifeops.briefing.views

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.FakePartRules
import com.lifeops.briefing.tasks.withPart
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class PartTaskViewsTest {
    private val zone = ZoneId.of("UTC")
    private val now = Instant.parse("2027-01-01T09:00:00Z")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private fun task(id: String) = SyncTask(id, id, 3_600_000, earliestStartEpochMillis = 0)
    private val views = PartTaskViews(FakePartRules())

    private fun show(view: SavedView, tasks: List<SyncTask>, by: TaskViews = views) =
        by.apply(view, tasks, now, zone).map { group -> group.title to group.tasks.map { it.id } }

    private fun ids(filter: TaskFilter, tasks: List<SyncTask>) =
        show(SavedView("v", "v", filter, sort = SortBy.TITLE), tasks).flatMap { it.second }

    @Test
    fun `status is done, then blocked, then doing, then ready`() {
        val rules = FakePartRules(mapOf("blocked" to listOf(Blocker.WaitsFor("x")), "done" to listOf(Blocker.WaitsFor("x"))))
        val views = PartTaskViews(rules)
        val spent = task("spent").copy(completedDurationMillis = 1)
        val whole = task("w").withPart("d")
        val tasks = listOf(
            task("done").copy(completed = true), task("blocked").copy(completedDurationMillis = 1), spent,
            task("ready"), whole, task("d").copy(completed = true),
        )
        val status = tasks.associate { it.id to views.status(it, tasks, now) }
        assertEquals(Status.DONE, status["done"])
        assertEquals(Status.BLOCKED, status["blocked"])
        assertEquals(Status.DOING, status["spent"])
        assertEquals(Status.READY, status["ready"])
        assertEquals(Status.DOING, status["w"])
        assertEquals(
            listOf("Blocked", "Ready", "Doing", "Done"),
            views.apply(BuiltInViews.BOARD, tasks, now, zone).map { it.title },
        )
    }

    @Test
    fun `a task with several attributes is in each matching view`() {
        val both = task("both").withPart("a").copy(
            deadlineEpochMillis = at("2027-02-01T10:00"), dependenciesJson = "[\"a\"]", noOwnWork = true,
            tags = listOf("x", "y"),
        )
        val tasks = listOf(both, task("a"), task("plain").copy(dependenciesJson = "[\"gone\"]"))
        assertEquals(listOf("both"), show(BuiltInViews.PROJECTS, tasks).flatMap { it.second })
        assertEquals(listOf("both"), show(BuiltInViews.MILESTONES, tasks).flatMap { it.second })
        assertEquals(listOf("both"), ids(TaskFilter(tags = setOf("y", "z")), tasks))
        assertEquals(listOf("a"), ids(TaskFilter(partOf = "both"), tasks))
        assertEquals(listOf("a", "plain"), ids(TaskFilter(waits = false), tasks))
        assertEquals(
            listOf("x" to listOf("both"), "y" to listOf("both"), "No tag" to listOf("a", "plain")),
            show(SavedView("v", "v", group = GroupBy.TAG, sort = SortBy.TITLE), tasks),
        )
    }

    @Test
    fun `a part of two wholes is under each`() {
        val tasks = listOf(task("b").withPart("p"), task("a").withPart("p"), task("p"))
        assertEquals(
            listOf("a" to listOf("p"), "b" to listOf("p"), "Not a part" to listOf("a", "b")),
            show(SavedView("v", "v", group = GroupBy.WHOLE, sort = SortBy.TITLE), tasks),
        )
    }

    @Test
    fun `missing values sort last in both directions`() {
        val tasks = listOf(
            task("none"), task("late").copy(deadlineEpochMillis = at("2027-03-01T10:00")),
            task("soon").copy(deadlineEpochMillis = at("2027-02-01T10:00")),
        )
        val view = SavedView("v", "v", sort = SortBy.DUE)
        assertEquals(listOf("soon", "late", "none"), show(view, tasks).single().second)
        assertEquals(listOf("late", "soon", "none"), show(view.copy(descending = true), tasks).single().second)
        assertEquals(
            listOf("Mon 1 Feb 2027", "Mon 1 Mar 2027", "No due date"),
            show(view.copy(group = GroupBy.DUE_DAY, descending = true), tasks).map { it.first },
        )
    }

    @Test
    fun `the order does not depend on the order the tasks come in`() {
        val tasks = listOf(task("b"), task("a"), task("c").copy(priority = 2))
        for (sort in SortBy.entries) {
            val view = SavedView("v", "v", sort = sort)
            assertEquals(show(view, tasks), show(view, tasks.reversed()))
        }
        assertEquals(listOf("c", "a", "b"), show(SavedView("v", "v"), tasks).single().second)
    }

    @Test
    fun `no match gives no group`() {
        for (group in GroupBy.entries) {
            assertEquals(emptyList<Any>(), show(SavedView("v", "v", group = group), emptyList()))
        }
        assertEquals(emptyList<String>(), ids(TaskFilter(text = "nothing"), listOf(task("a"))))
        assertEquals(listOf("a"), ids(TaskFilter(text = " \u0000 "), listOf(task("a"))))
    }
}
