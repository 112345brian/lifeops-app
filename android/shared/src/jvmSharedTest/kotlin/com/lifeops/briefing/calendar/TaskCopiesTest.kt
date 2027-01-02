package com.lifeops.briefing.calendar

import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.decodeTask
import com.lifeops.briefing.sync.encode
import com.lifeops.briefing.tags.TagAction
import com.lifeops.briefing.tags.tagEdit
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskCopiesTest {
    private val work = calendarRef("aa", "Work")
    private val home = calendarRef("bb", "Home")
    private val calendars = mapOf(1L to "aa", 2L to "bb")
    private val now = at("10:00")

    private fun at(time: String, day: Int = 28) = Instant.parse("2026-12-${day}T$time:00Z")
    private fun millis(time: String, day: Int = 28) = at(time, day).toEpochMilli()

    private fun task(id: String = "a", tags: List<String> = emptyList(), calendar: String? = null) =
        SyncTask(id, id, 3_600_000, earliestStartEpochMillis = 0, tags = tags, syncCalendar = calendar)

    private fun wanted(from: String, to: String, task: String = "a", day: Int = 28, fixed: Boolean = false) =
        WantedCopy(task, task, millis(from, day), millis(to, day), fixed = fixed)

    private var nextId = 1L

    /** An entry as this code wrote it for [w]. */
    private fun written(w: WantedCopy, calendar: Long = 1, owner: String = "me", id: Long = nextId++): FoundEntry {
        val marker = CopyMarker(owner, w.task, calendars.getValue(calendar), w.end, CopyMarker.print(w.title, w.start, w.end))
        return FoundEntry(id, calendar, w.title, w.start, w.end, w.location, marker.description(), false)
    }

    private fun changes(
        wanted: List<WantedCopy>, found: List<FoundEntry>, targets: Map<String, Long?> = mapOf("a" to 1L), at: Instant = now,
    ) = copyChanges(wanted, ownedEntries(found, calendars, "me", targets.keys), targets, calendars, "me", at)

    @Test
    fun `a task's own choice beats its tags, the first tag beats the rest, and the default is last`() {
        val settings = mapOf(DEFAULT_CALENDAR_KEY to work, TAG_CALENDAR_KEY + "x" to home, TAG_CALENDAR_KEY + "y" to NO_CALENDAR)
        assertEquals(work, chosenCalendar(task(), settings))
        assertEquals(home, chosenCalendar(task(tags = listOf("plain", "x", "y")), settings))
        assertNull(chosenCalendar(task(tags = listOf("y", "x")), settings))
        assertEquals(work, chosenCalendar(task(tags = listOf("y"), calendar = work), settings))
        assertNull(chosenCalendar(task(calendar = NO_CALENDAR), settings))
        // Off until chosen, and a cleared setting says nothing.
        assertNull(chosenCalendar(task(), emptyMap()))
        assertEquals(work, chosenCalendar(task(tags = listOf("x")), mapOf(DEFAULT_CALENDAR_KEY to work, TAG_CALENDAR_KEY + "x" to "")))
    }

    @Test
    fun `nothing is looked at until something was chosen`() {
        assertTrue(!copiesConfigured(listOf(task()), mapOf(DEFAULT_CALENDAR_KEY to "")))
        assertTrue(copiesConfigured(listOf(task(calendar = work)), emptyMap()))
        // Turned off again: the entries still have to be taken out.
        assertTrue(copiesConfigured(emptyList(), mapOf(DEFAULT_CALENDAR_KEY to "", CALENDAR_OWNER_KEY to "me")))
    }

    @Test
    fun `a calendar is named the same on every phone and holds no address`() {
        assertEquals(calendarHash("com.google", "A@x.com", "a@x.com"), calendarHash("com.google", "a@x.com", "A@X.com"))
        val ref = calendarRef("ab12", "a@x.com")
        assertEquals("ab12", refHash(ref))
        assertTrue('@' !in ref)
        assertNull(refHash(""))
        assertNull(refHash(NO_CALENDAR))
    }

    @Test
    fun `the choice travels with the task and older saved tasks have none`() {
        val chosen = task(calendar = work)
        assertEquals(work, decodeTask(chosen.encode())!!.syncCalendar)
        val old = TaskOp("d", 1, "a", mapOf("title" to "T", "estimatedDurationMillis" to 1L, "earliestStartEpochMillis" to 0L))
        assertNull(decodeTask(old.toLine())!!.syncCalendar)
    }

    @Test
    fun `renaming or deleting a tag carries its calendar`() {
        val stored = mapOf("listcolour:x" to "#1976D2", TAG_CALENDAR_KEY + "x" to home)
        val renamed = tagEdit(TagAction.Change("x", "z", null, null), stored, emptyList()).settings
        assertEquals(home, renamed[TAG_CALENDAR_KEY + "z"])
        assertEquals("", renamed[TAG_CALENDAR_KEY + "x"])
        assertEquals("", tagEdit(TagAction.Delete("x"), stored, emptyList()).settings[TAG_CALENDAR_KEY + "x"])
    }

    @Test
    fun `work blocks and fixed times are wanted, events, finished and past times are not`() {
        val tasks = listOf(
            task("planned").copy(location = "Desk"),
            task("fixed").copy(pinnedBlocksJson = encodePins(listOf(TimeSpan(at("14:00"), at("15:00"))))),
            task("done").copy(completed = true, pinnedBlocksJson = encodePins(listOf(TimeSpan(at("16:00"), at("17:00"))), done = true)),
            task("past").copy(pinnedBlocksJson = encodePins(listOf(TimeSpan(at("07:00"), at("08:00"))))),
        )
        val event = CalEvent("1@0", 1, "Lunch", TimeSpan(at("12:00"), at("13:00")))
        val plan = calendarPlan(tasks, listOf(event), WorkHours(Duration.ofHours(8)), now, at("00:00").atZone(ZoneOffset.UTC).toLocalDate(), ZoneOffset.UTC)
        val found = wantedCopies(plan, now).filter { it.task != "past" }
        assertEquals(setOf("planned", "fixed"), found.mapTo(mutableSetOf()) { it.task })
        assertTrue(found.single { it.task == "fixed" }.fixed)
        assertEquals("Desk", found.first { it.task == "planned" }.location)
        assertTrue(wantedCopies(plan, now).none { it.end <= now.toEpochMilli() })
    }

    @Test
    fun `a second run changes nothing`() {
        val blocks = listOf(wanted("11:00", "12:00"), wanted("13:00", "14:00"))
        val first = changes(blocks, emptyList())
        assertEquals(2, first.insert.size)
        val found = first.insert.mapIndexed { i, w ->
            FoundEntry(i.toLong(), w.calendarId, w.title, w.start, w.end, w.location, w.description, false)
        }
        assertEquals(CopyChanges(), changes(blocks, found))
    }

    @Test
    fun `a moved block updates its entry, and an extra one is added or removed`() {
        val one = written(wanted("11:00", "12:00"))
        val two = written(wanted("13:00", "14:00"))
        val moved = changes(listOf(wanted("13:00", "14:00"), wanted("15:00", "16:00")), listOf(one, two))
        assertEquals(listOf(one.id), moved.update.map { it.first })
        assertEquals(millis("15:00"), moved.update.single().second.start)
        assertTrue(moved.insert.isEmpty() && moved.delete.isEmpty())
        assertEquals(listOf(one.id), changes(listOf(wanted("13:00", "14:00")), listOf(one, two)).delete)
        assertEquals(1, changes(listOf(wanted("11:00", "12:00"), wanted("13:00", "14:00")), listOf(one)).insert.size)
    }

    @Test
    fun `edits made to a copy are overwritten`() {
        val entry = written(wanted("13:00", "14:00"))
        for (edited in listOf(
            entry.copy(title = "mine now"),
            entry.copy(start = millis("18:00"), end = millis("19:00")),
            // Moved into the past: still the entry that was to end at 14:00.
            entry.copy(start = millis("08:00"), end = millis("09:00")),
        )) {
            val fixed = changes(listOf(wanted("13:00", "14:00")), listOf(edited)).update.single().second
            assertEquals(millis("13:00") to millis("14:00"), fixed.start to fixed.end)
            assertEquals("a", fixed.title)
        }
    }

    @Test
    fun `a block under way keeps its start when planned again from now`() {
        val entry = written(wanted("09:00", "11:00"))
        assertEquals(CopyChanges(), changes(listOf(wanted("10:00", "11:02")), listOf(entry)))
        val longer = changes(listOf(wanted("10:00", "12:00")), listOf(entry)).update.single().second
        assertEquals(millis("09:00") to millis("12:00"), longer.start to longer.end)
        // A fixed time is the user's and follows to the minute.
        val fixed = changes(listOf(wanted("10:00", "11:00", fixed = true)), listOf(entry)).update.single().second
        assertEquals(millis("10:00"), fixed.start)
    }

    @Test
    fun `completion removes what is ahead and keeps what is over`() {
        val over = written(wanted("08:00", "09:00"))
        val ahead = written(wanted("13:00", "14:00"))
        assertEquals(listOf(ahead.id), changes(emptyList(), listOf(over, ahead)).delete)
    }

    @Test
    fun `deleting, turning off and changing calendar remove every entry`() {
        val over = written(wanted("08:00", "09:00"))
        val ahead = written(wanted("13:00", "14:00"))
        val both = listOf(over.id, ahead.id)
        assertEquals(both, changes(emptyList(), listOf(over, ahead), targets = mapOf("a" to null)).delete)
        // Deleted: not in targets, and recognised by the owner.
        assertEquals(both, changes(emptyList(), listOf(over, ahead), targets = emptyMap()).delete)
        val moved = changes(listOf(wanted("13:00", "14:00")), listOf(over, ahead), targets = mapOf("a" to 2L))
        assertEquals(both, moved.delete)
        assertEquals(listOf(2L), moved.insert.map { it.calendarId })
    }

    @Test
    fun `the user's entries are never touched`() {
        val ours = written(wanted("13:00", "14:00"))
        val others = listOf(
            FoundEntry(100, 1, "a", ours.start, ours.end, "", null, false),
            FoundEntry(101, 1, "a", ours.start, ours.end, "", "about [lifeops-sync ", false),
            // Copied by the user to another calendar.
            ours.copy(id = 102, calendarId = 2),
            // Made into a series.
            ours.copy(id = 103, repeats = true),
            // Another person's LifeOps in a shared calendar.
            written(wanted("13:00", "14:00", task = "theirs"), owner = "them", id = 104),
            // Duplicated and moved by the user.
            ours.copy(id = 105, start = millis("18:00"), end = millis("19:00")),
        )
        val done = changes(emptyList(), others + ours, targets = mapOf("a" to null))
        assertEquals(listOf(ours.id), done.delete)
        assertTrue(done.update.isEmpty() && done.insert.isEmpty())
    }

    @Test
    fun `after a reinstall entries of known tasks are ours again, and exact duplicates go`() {
        val w = wanted("13:00", "14:00")
        val old = written(w, owner = "lost-id")
        val adopted = changes(listOf(w), listOf(old))
        assertTrue(adopted.insert.isEmpty() && adopted.delete.isEmpty())
        assertEquals(listOf(old.id), adopted.update.map { it.first })
        val twin = written(w)
        assertEquals(1, changes(listOf(w), listOf(twin, twin.copy(id = 99))).delete.size)
    }

    @Test
    fun `one block at a time keeps fixed times and the earliest planned block of all tasks`() {
        val fixed = wanted("15:00", "16:00", task = "f", fixed = true)
        val later = wanted("13:00", "14:00", task = "a")
        val next = wanted("11:00", "12:00", task = "c")
        val tied = wanted("11:00", "12:00", task = "b")
        val all = listOf(fixed, later, next, tied)
        assertEquals(all, booked(all, oneBlock = false))
        assertEquals(listOf(fixed, tied), booked(all, oneBlock = true))
        assertEquals(booked(all, true), booked(all.reversed(), true))
        assertEquals(emptyList<WantedCopy>(), booked(emptyList(), true))
    }

    @Test
    fun `when the booked block is over it stays and the next is added`() {
        val over = written(wanted("08:00", "09:00"))
        val rolled = changes(booked(listOf(wanted("13:00", "14:00", task = "b")), true), listOf(over), mapOf("a" to 1L, "b" to 2L))
        assertTrue(rolled.delete.isEmpty() && rolled.update.isEmpty())
        assertEquals(listOf(2L), rolled.insert.map { it.calendarId })
        // An earlier block turning up takes the place of the one booked ahead.
        val ahead = written(wanted("13:00", "14:00"))
        val sooner = changes(listOf(wanted("11:00", "12:00", task = "b")), listOf(ahead), mapOf("a" to 1L, "b" to 1L))
        assertEquals(listOf(ahead.id), sooner.delete)
        assertEquals(1, sooner.insert.size)
    }

    @Test
    fun `a marker survives ids with spaces and web descriptions`() {
        val marker = CopyMarker("me-1", "local:sub a/ü", "aa", 5, "ff")
        assertEquals(marker, CopyMarker.parse("<p>x</p><br>${marker.line()}<br>more"))
    }
}
