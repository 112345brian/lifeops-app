package com.lifeops.briefing.scheduling

data class SavedPreference(val id: String, val text: String, val enabled: Boolean = true)
data class PriorityAdvice(
    val taskId: String,
    val adjustment: Int,
    val rationale: String,
    val preferenceIds: Set<String>,
)

internal fun acceptedAdvice(
    tasks: List<PlanningTask>, advice: List<PriorityAdvice>,
    preferences: List<SavedPreference>, enabled: Boolean,
): List<PriorityAdvice> {
    if (!enabled) return emptyList()
    val ids = tasks.map { it.id }.toSet()
    val known = preferences.groupBy { it.id }.filterValues {
        it.size == 1 && it.single().enabled && it.single().text.isNotBlank()
    }.keys
    return advice.groupBy { it.taskId }.values.filter { it.size == 1 }.map { it.single() }
        .filter { it.taskId in ids && it.adjustment in -1..1 && it.rationale.isNotBlank() &&
            it.preferenceIds.isNotEmpty() && known.containsAll(it.preferenceIds) }.sortedBy { it.taskId }
}
