package com.lifeops.briefing.scheduling

import java.time.Duration
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class TaskSchedulerTest {
    private val origin = Instant.parse("2026-12-26T09:00:00Z")
    private fun span(start: Long, end: Long) = TimeSpan(origin.plusSeconds(start * 60), origin.plusSeconds(end * 60))
    private fun task(id: String, minutes: Long = 60, priority: Int = 0,
                     dependencies: Set<String> = emptySet(), split: Boolean = false,
                     pins: List<TimeSpan> = emptyList()) = PlanningTask(
        id, Duration.ofMinutes(minutes), origin, origin.plusSeconds(240 * 60),
        priority, dependencies, split, Duration.ofMinutes(15), pins)
    private fun run(tasks: List<PlanningTask>, busy: List<TimeSpan> = emptyList(),
                    previous: Map<String, List<TimeSpan>> = emptyMap()) =
        scheduleTasks(tasks, listOf(span(0, 240)), busy, previous)

    @Test fun avoidsOverlappingBusyAndOtherTasks() {
        val r = run(listOf(task("a"), task("b")), listOf(span(0, 30), span(15, 60)))
        assertEquals(listOf(span(60, 120)), r.blocks["a"])
        assertEquals(listOf(span(120, 180)), r.blocks["b"])
    }
    @Test fun splitsAroundBusyTime() {
        val r = run(listOf(task("a", split = true)), listOf(span(30, 60)))
        assertEquals(listOf(span(0, 30), span(60, 90)), r.blocks["a"])
    }
    @Test fun failedTaskReleasesTentativeSlots() {
        val r = run(listOf(task("a", 300, split = true), task("b")))
        assertEquals(Issue.NO_CAPACITY, r.issues["a"])
        assertEquals(listOf(span(0, 60)), r.blocks["b"])
    }
    @Test fun dependencyFinishesBeforeDependentStarts() {
        val r = run(listOf(task("a", priority = 5, dependencies = setOf("b")), task("b")))
        assertEquals(listOf(span(0, 60)), r.blocks["b"])
        assertEquals(listOf(span(60, 120)), r.blocks["a"])
    }
    @Test fun cyclesAndMissingDependenciesTerminate() {
        val r = run(listOf(task("a", dependencies = setOf("b")), task("b", dependencies = setOf("a")),
            task("c", dependencies = setOf("missing"))))
        assertEquals(setOf("a", "b", "c"), r.issues.keys)
        assertTrue(r.issues.values.all { it == Issue.DEPENDENCY })
    }
    @Test fun reservesPinsBeforeAutomaticWork() {
        val r = run(listOf(task("a"), task("z", pins = listOf(span(0, 60)))))
        assertEquals(listOf(span(60, 120)), r.blocks["a"])
        assertEquals(listOf(span(0, 60)), r.blocks["z"])
    }

    @Test fun structurallyBlockedPinsDoNotReserveCapacity() {
        val tasks = listOf(
            task("missing", dependencies = setOf("unknown"), pins = listOf(span(0, 60))),
            task("cycle1", dependencies = setOf("cycle2"), pins = listOf(span(60, 120))),
            task("cycle2", dependencies = setOf("cycle1")),
            task("dependent", dependencies = setOf("missing"), pins = listOf(span(120, 180))),
            task("independent", 180),
        )
        val result = run(tasks)
        assertEquals(listOf(span(0, 180)), result.blocks["independent"])
        listOf("missing", "cycle1", "cycle2", "dependent").forEach {
            assertEquals(Issue.DEPENDENCY, result.issues[it])
        }
    }

    @Test fun failedPrerequisiteReleasesDependentPinsBeforeIndependentWork() {
        val result = run(listOf(
            task("fails", 300, priority = 5),
            task("child", dependencies = setOf("fails"), pins = listOf(span(0, 60))),
            task("grandchild", dependencies = setOf("child"), pins = listOf(span(60, 120))),
            task("independent", 120),
        ))
        assertEquals(Issue.NO_CAPACITY, result.issues["fails"])
        assertEquals(Issue.DEPENDENCY, result.issues["child"])
        assertEquals(Issue.DEPENDENCY, result.issues["grandchild"])
        assertEquals(listOf(span(0, 120)), result.blocks["independent"])
    }
    @Test fun invalidPinsAreReportedAndNeverMoved() {
        val r = run(listOf(task("a", pins = listOf(span(0, 60)))), listOf(span(0, 30)))
        assertEquals(Issue.INVALID_PIN, r.issues["a"])
        assertFalse(r.blocks.containsKey("a"))
    }
    @Test fun preservesValidPreviousPlacement() {
        assertEquals(listOf(span(120, 180)), run(listOf(task("a")), previous = mapOf("a" to listOf(span(120, 180)))).blocks["a"])
    }
    @Test fun invalidPreviousPlacementIsReplanned() {
        val r = run(listOf(task("a")), listOf(span(120, 180)), mapOf("a" to listOf(span(120, 180))))
        assertEquals(listOf(span(0, 60)), r.blocks["a"])
    }
    @Test fun tiesAreIndependentOfInputOrder() {
        assertEquals(run(listOf(task("a"), task("b"))), run(listOf(task("b"), task("a"))))
    }
    @Test fun adviceRequiresEnabledSavedPreferencesAndCannotCrossPriorityTiers() {
        val tasks = listOf(task("a"), task("b"), task("c", priority = 1))
        val advice = listOf(PriorityAdvice("b", 1, "Protect partner time", setOf("partner")))
        val r = scheduleTasks(tasks, listOf(span(0, 240)), advice = advice,
            preferences = listOf(SavedPreference("partner", "Protect partner time")), aiEnabled = true)
        assertEquals(listOf(span(0, 60)), r.blocks["c"])
        assertEquals(listOf(span(60, 120)), r.blocks["b"])
        assertEquals(advice, r.acceptedAdvice)
        assertTrue(scheduleTasks(tasks, listOf(span(0, 240)), advice = advice, aiEnabled = true).acceptedAdvice.isEmpty())
        assertTrue(scheduleTasks(tasks, listOf(span(0, 240)), advice = advice).acceptedAdvice.isEmpty())
    }
    @Test fun duplicateOrBlankAdviceIsIgnored() {
        val a = PriorityAdvice("a", 1, "reason", setOf("p"))
        val prefs = listOf(SavedPreference("p", "Preference"))
        val r = scheduleTasks(listOf(task("a")), listOf(span(0, 240)), advice = listOf(a, a), preferences = prefs, aiEnabled = true)
        assertTrue(r.acceptedAdvice.isEmpty())
    }
}
