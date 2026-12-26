package com.lifeops.briefing.data

import androidx.room.Entity
import androidx.room.PrimaryKey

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
) {
    init {
        require(id.isNotBlank()) { "Task ID must not be blank" }
        require(title.isNotBlank()) { "Task title must not be blank" }
        require(estimatedDurationMillis > 0) { "Estimate must be positive" }
        require(completedDurationMillis in 0..estimatedDurationMillis) { "Progress must be within estimate" }
        require(minimumBlockMillis > 0) { "Minimum block must be positive" }
        // Overdue work is valid stored state. The planner reports that it
        // cannot fit rather than rejecting the task or silently moving its due date.
        require((sourceProvider == null) == (sourceId == null)) { "Source provider and ID must be paired" }
    }

    val remainingDurationMillis: Long
        get() = if (completed) 0 else estimatedDurationMillis - completedDurationMillis
}
