package com.lifeops.briefing

/**
 * The work each open task still owes, as the warnings read it. Whether it fits
 * before its deadline is answered by `scheduling.fits`, from the user's hours.
 */

private const val NO_DEADLINE: Double = 1e9

private fun nz(v: Double?, default: Double): Double = v ?: default

/** One task with work still owed. */
data class Assignment(
    val title: String? = null,
    val dueInHours: Double? = null,
    val dueInDays: Double? = null,
    val remainingMin: Double? = null,
    val progress: Double? = null,
    val startsInHours: Double? = null,
    val priority: Int = 0,
    /** Scheduling hours; see [RawTaskItem.hours]. */
    val hours: String? = null,
    /** The list it is filed in. */
    val list: String? = null,
    val bufferMinutes: Int = 0,
    val id: String? = null,
    /** See [RawTaskItem.after]. */
    val after: List<String> = emptyList(),
)

/** Two hours or more owed within two days and not started. */
fun atRiskAssignments(assignments: List<Assignment>): List<Assignment> =
    assignments.filter {
        nz(it.dueInHours, NO_DEADLINE) <= 48.0 &&
            nz(it.progress, 0.0) == 0.0 &&
            nz(it.remainingMin, 0.0) >= 120.0
    }
