package com.lifeops.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every way of finishing or skipping something goes through one gate. This reads
 * the sources of all modules so a new caller cannot go around it unnoticed. */
class AvailabilityCallersTest {
    private val sources: List<File> = listOf("../app/src/main", "../shared/src", "src/main")
        .map(::File)
        .flatMap { root -> root.walk().filter { it.extension == "kt" && "Test" !in it.path }.toList() }

    private fun using(pattern: String): List<String> {
        val regex = Regex(pattern)
        return sources.filter { regex.containsMatchIn(it.readText()) }.map { it.name }.sorted()
    }

    @Test
    fun `the sources are found`() {
        assertTrue(sources.size > 50)
        for (module in listOf("app", "shared", "desktop")) {
            assertTrue(module, sources.any { "$module/src" in it.canonicalFile.invariantSeparatorsPath })
        }
    }

    @Test
    fun `a task's done flag is only set through the gate`() {
        assertEquals(
            listOf(
                // The gate itself.
                "Availability.kt",
                // Mirrors a task already finished in FlowSavvy.
                "FlowSavvyImport.kt",
                // Adds tasks a file says are done; tasks already here keep their own state.
                "ImportPlan.kt",
                "Parsers.kt",
                // Carries an ended routine over as its finished instance.
                "RoutineCarryOver.kt",
                // A removed routine's last instance stays as a finished task, to hold its history.
                "RoutineStore.kt",
                // The gate's caller: ticks the subtasks and an emptied parent along with a task.
                "TaskRules.kt",
                // Copies a row field for field between the table and sync.
                "TaskSync.kt",
                // Draws the gym count; changes nothing stored.
                "WidgetGym.kt",
            ),
            using("""\bcompleted\s*=\s*(true|completed|done|args)\b"""),
        )
        for (name in listOf("OwnedTaskRepository.kt", "TaskStore.kt")) {
            assertTrue(name, "completedWithRepeat(" in sources.single { it.name == name }.readText())
        }
        assertTrue("completedAs(" in sources.single { it.name == "TaskRules.kt" }.readText())
    }

    @Test
    fun `setCompleted is only reached from these`() {
        assertEquals(
            listOf(
                "CalendarPage.kt", "DesktopApp.kt",
                // Asks requireCanFinish before ticking a step, and otherwise only reopens.
                "GoalPage.kt",
                "Main.kt", "McpServer.kt", "OwnedTaskRepository.kt",
                // A routine's tick and its undo, through the repository's gate.
                "RoutineStore.kt",
                // The table's Undo only reopens.
                "TableModel.kt", "TablePage.kt", "TaskCompletion.kt",
                // A subtask's circle, through the asking commands.
                "TaskEditorHost.kt",
                "TaskStore.kt", "TasksPage.kt",
            ),
            using("""setCompleted\("""),
        )
    }

    /** The date-only check ignores what a task waits for, so who uses it is listed. */
    @Test
    fun `the date alone decides availability only here`() {
        assertEquals(
            listOf(
                "Availability.kt",
                // Start time of a step whose blockers are checked beside it.
                "GoalRules.kt",
                // Words the "available from" date.
                "McpServer.kt",
                "OwnedTaskFits.kt",
                // Words the start of a part whose blockers are checked before it.
                "WidgetParts.kt",
            ),
            using("""(?<!\.)\bisAvailable\((it\.|task\.)?(earliestStartEpochMillis\b|it,)"""),
        )
    }

    /** A window may name scheduling hours; a gate or a rule run built without them
     * would read it as no window at all, and nothing would fail. */
    @Test
    fun `every routine gate is given the scheduling hours`() {
        for (source in sources) {
            val text = source.readText()
            Regex("""(?<!class )\bRoutineGate\(([^()]*(\([^()]*\))?[^()]*)\)""").findAll(text)
                .filter { it.groupValues[1].isNotBlank() && source.name != "Availability.kt" }
                .forEach { assertTrue("${source.name}: ${it.value}", "sets" in it.value || "hours" in it.value) }
        }
        val rules = sources.single { it.name == "RoutineRules.kt" }.readText()
        assertTrue("hours = sets," in rules)
    }

    /** A day schedule without the daily maximum fills the whole day, and nothing fails. */
    @Test
    fun `every day schedule is given the daily maximum`() {
        val callers = using("""(?<!fun )\bdayPlan\(""")
        // One planner: screens ask planDays, todayPlan or calendarPlan.
        assertEquals(listOf("CalendarPlan.kt"), callers)
        for (source in sources.filter { it.name in callers }) {
            // aroundPins also keeps the times locked on the calendar, and takes them off the maximum.
            val text = source.readText()
            assertTrue(source.name, "limit = around.limit" in text)
            assertTrue(source.name, Regex("""aroundPins\([^\n]*hours\.on\(""").containsMatchIn(text))
        }
    }

    /** The phone's snapshot holds busy time beyond its calendar entries. */
    @Test
    fun `the computer counts all the busy time it was sent`() {
        for (source in sources.filter { "desktop" in it.canonicalPath }) {
            assertTrue(source.name, !Regex("""busySpans\([^)]*snapshot""").containsMatchIn(source.readText()))
        }
    }

    /** On the phone a routine is ticked or skipped through RoutineLog, which asks its window. */
    @Test
    fun `routine ticks and skips are written in one place`() {
        assertEquals(listOf("RoutineLog.kt"), using("""(?<!LifeOpsDatabase\.)\b(tickRoutine|skipRoutine)\("""))
        // Defined in RoutineTasks; the store writes the marks, and the computer's Repeats list
        // skips and unskips.
        assertEquals(listOf("RoutineStore.kt", "RoutineTasks.kt", "TasksPage.kt"), using("""\.marked\("""))
        assertTrue(".require(" in sources.single { it.name == "RoutineLog.kt" }.readText())
    }
}
