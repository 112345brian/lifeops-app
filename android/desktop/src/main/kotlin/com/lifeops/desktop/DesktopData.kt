package com.lifeops.desktop

import com.lifeops.briefing.FlowSavvyClient
import com.lifeops.briefing.RealFlowSavvyFetch
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.nextTasksFromSchedule
import com.lifeops.briefing.todayEventsFromSchedule
import java.io.File
import java.time.Duration
import java.time.LocalDateTime

/** What FlowSavvy says right now, and the one write desktop makes. */
interface Tasks {
    fun upNext(now: LocalDateTime): NextTasksState
    fun complete(taskId: String)
}

class FlowSavvyTasks(private val client: FlowSavvyClient) : Tasks {
    override fun upNext(now: LocalDateTime): NextTasksState {
        val items = RealFlowSavvyFetch(client).fetch(now).scheduleItems
        return NextTasksState(
            tasks = nextTasksFromSchedule(items, now, n = 8),
            events = todayEventsFromSchedule(items, now),
        )
    }

    override fun complete(taskId: String) {
        client.completeTask(taskId)
    }
}

data class DesktopState(
    /** Null until a snapshot has been read at least once. */
    val snapshot: PhoneSnapshot? = null,
    /** Live tasks when FlowSavvy is set up and reachable, otherwise the snapshot's. */
    val tasks: NextTasksState = NextTasksState(tasks = emptyList()),
    val live: Boolean = false,
    val snapshotProblem: String? = null,
    val tasksProblem: String? = null,
)

/**
 * Reads the phone's snapshot, then FlowSavvy. A snapshot that is missing or
 * half-synced keeps the last good one, so a sync in progress never blanks the
 * screen.
 */
fun refresh(
    previous: DesktopState, snapshotFile: File, tasks: Tasks?, now: LocalDateTime, cipher: SecretCipher = systemCipher,
): DesktopState {
    var snapshot = previous.snapshot
    var snapshotProblem: String? = null
    if (!snapshotFile.isFile) {
        snapshotProblem = "No phone data yet. Paste the sync key into the phone's Settings."
    } else {
        try {
            snapshot = PhoneSnapshot.fromJson(readSealed(snapshotFile, cipher))
        } catch (e: Exception) {
            snapshotProblem = "Could not read the phone data: ${e.message}"
        }
    }

    val fromPhone = snapshot?.nextTasks ?: NextTasksState(tasks = emptyList())
    if (tasks == null) return DesktopState(snapshot, fromPhone, live = false, snapshotProblem)
    return try {
        DesktopState(snapshot, tasks.upNext(now), live = true, snapshotProblem)
    } catch (e: Exception) {
        DesktopState(snapshot, fromPhone, live = false, snapshotProblem, "FlowSavvy: ${e.message}")
    }
}

/** "updated 5 min ago", so a stale snapshot is never mistaken for a current one. */
fun ageText(exportedAtEpochMillis: Long, nowEpochMillis: Long): String {
    val age = Duration.ofMillis((nowEpochMillis - exportedAtEpochMillis).coerceAtLeast(0))
    return when {
        age.toMinutes() < 1 -> "updated just now"
        age.toHours() < 1 -> "updated ${age.toMinutes()} min ago"
        age.toDays() < 1 -> "updated ${age.toHours()} h ago"
        else -> "updated ${age.toDays()} d ago"
    }
}
