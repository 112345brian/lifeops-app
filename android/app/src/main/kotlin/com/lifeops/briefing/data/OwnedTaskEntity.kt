package com.lifeops.briefing.data

import com.lifeops.briefing.tasks.RoutineSettings
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.lifeops.briefing.PastTask
import com.lifeops.briefing.remainingMillis
import com.lifeops.briefing.spentMillis

/** LifeOps-owned task, independent of the periodically replaced remote cache.
 * Duration is actual remaining effort, not calendar time between start and due.
 * JSON fields preserve constraints until scheduling adapters consume them. */
@Entity(tableName = "owned_tasks")
data class OwnedTaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val estimatedDurationMillis: Long,
    val completedDurationMillis: Long = 0,
    val earliestStartEpochMillis: Long,
    val deadlineEpochMillis: Long? = null,
    val priority: Int = 0,
    val completed: Boolean = false,
    val splittable: Boolean = false,
    val minimumBlockMillis: Long = 15 * 60_000L,
    val dependenciesJson: String = "[]",
    val pinnedBlocksJson: String = "[]",
    val recurrenceJson: String? = null,
    val sourceProvider: String? = null,
    val sourceId: String? = null,
    val sourceJson: String? = null,
    /** Timed sessions on top of [completedDurationMillis]; see logEntries. */
    @ColumnInfo(defaultValue = "'{}'") val spentJson: String = "{}",
    @ColumnInfo(defaultValue = "'{}'") val partsJson: String = "{}",
    val kind: String? = null,
    /** The app filled the estimate in, so what is learned may replace it. */
    @ColumnInfo(defaultValue = "0") val estimateGuessed: Boolean = false,
    val shape: String? = null,
    @ColumnInfo(defaultValue = "'{}'") val itemsJson: String = "{}",
    @ColumnInfo(defaultValue = "0") val claudeMillis: Long = 0,
    val claudeWhy: String? = null,
    val sheet: String? = null,
    /** In the order they were added. */
    @ColumnInfo(defaultValue = "''") val tags: List<String> = emptyList(),
    /** Whether [priority] is the user's or a tag's. */
    @ColumnInfo(defaultValue = "0") val prioritySource: Int = 0,
    /** Scheduling hours such as "mon-fri 09:00-17:00"; null for any time. */
    val hoursSpec: String? = null,
    @ColumnInfo(defaultValue = "0") val wholeBlock: Boolean = false,
    /** A missed repeat moves on to the next one. */
    @ColumnInfo(defaultValue = "0") val dropIfMissed: Boolean = false,
    /** Plain text. */
    val notes: String? = null,
    val location: String? = null,
    /** "#RRGGBB" or null. */
    val colour: String? = null,
    /** Time kept free before and after the work. */
    @ColumnInfo(defaultValue = "0") val bufferBeforeMinutes: Int = 0,
    @ColumnInfo(defaultValue = "0") val bufferAfterMinutes: Int = 0,
    /** Where the user moved it in the list; see placedUnder. */
    val placedAfter: String? = null,
    /** See [com.lifeops.briefing.sync.SyncTask.freshEachRepeat]. */
    @ColumnInfo(defaultValue = "0") val freshEachRepeat: Boolean = false,
    val syncCalendar: String? = null,
    /** These are as on [com.lifeops.briefing.sync.SyncTask], field for field. */
    @ColumnInfo(defaultValue = "'{}'") val partOrderJson: String = "{}",
    val parentId: String? = null,
    @ColumnInfo(defaultValue = "0") val partsInOrder: Boolean = false,
    @ColumnInfo(defaultValue = "0") val noOwnWork: Boolean = false,
    val waitingOn: String? = null,
    val checkAgainEpochMillis: Long? = null,
    val createdAtEpochMillis: Long? = null,
    val completedAtEpochMillis: Long? = null,
    @ColumnInfo(defaultValue = "'[]'") val remindersJson: String = "[]",
    val assessment: String? = null,
    @ColumnInfo(defaultValue = "'{}'") val daysJson: String = "{}",
    val routineJson: String? = null,
) {
    init {
        require(id.isNotBlank()) { "Task ID must not be blank" }
        require(title.isNotBlank()) { "Task title must not be blank" }
        require(estimatedDurationMillis > 0) { "Estimate must be positive" }
        require(completedDurationMillis >= 0) { "Progress must not be negative" }
        require(minimumBlockMillis > 0) { "Minimum block must be positive" }
        // Overdue work is valid stored state. The planner reports that it
        // cannot fit rather than rejecting the task or silently moving its due date.
        require((sourceProvider == null) == (sourceId == null)) { "Source provider and ID must be paired" }
    }

    /** Real time spent; may pass the estimate. */
    val spentDurationMillis: Long
        get() = spentMillis(completedDurationMillis, spentJson)

    /** As on the synced task: nothing is left of a switched-off routine. */
    val remainingDurationMillis: Long
        get() = if (RoutineSettings.parse(routineJson)?.off == true) 0L
        else remainingMillis(estimatedDurationMillis, spentDurationMillis, minimumBlockMillis, completed)
}

fun OwnedTaskEntity.toPast() = PastTask(
    title, kind, estimatedDurationMillis, spentDurationMillis, completed, spentJson, partsJson,
    given = !estimateGuessed && shape == null,
    tags = tags, location = location, hoursSpec = hoursSpec, deadlineMillis = deadlineEpochMillis,
)
