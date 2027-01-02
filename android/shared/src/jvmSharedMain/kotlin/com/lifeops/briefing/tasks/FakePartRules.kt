package com.lifeops.briefing.tasks

import com.lifeops.briefing.sync.SyncTask

/**
 * For tests of what uses [PartRules]. It follows the direct links and holds no rule: what is
 * blocked or refused is what the test says, and [allParts] is the direct parts only.
 */
class FakePartRules(
    private val blocked: Map<String, List<Blocker>> = emptyMap(),
    /** Set to have every change refused with it. */
    var refusal: String? = null,
) : PartRules {
    override fun parts(id: String, tasks: List<SyncTask>): List<SyncTask> {
        val byId = tasks.associateBy { it.id }
        return TaskTree(tasks).children(id).mapNotNull(byId::get)
    }

    override fun wholes(id: String, tasks: List<SyncTask>): List<SyncTask> = TaskTree(tasks).let { tree -> tasks.filter { id in tree.children(it.id) } }

    override fun allParts(id: String, tasks: List<SyncTask>): List<SyncTask> = parts(id, tasks)

    override fun blockers(id: String, tasks: List<SyncTask>): List<Blocker> = blocked[id].orEmpty()

    /** [before] is ignored: the part goes last. */
    override fun addPart(whole: String, part: String, tasks: List<SyncTask>, before: String?): LinkResult =
        changed(whole, tasks) { it.withPart(part) }

    override fun removePart(whole: String, part: String, tasks: List<SyncTask>): LinkResult =
        changed(whole, tasks) { it.withoutPart(part) }

    override fun setWaitsFor(id: String, waitsFor: List<String>, tasks: List<SyncTask>): LinkResult =
        changed(id, tasks) { it.copy(dependenciesJson = org.json.JSONArray(waitsFor).toString()) }

    override fun openParts(id: String, tasks: List<SyncTask>): List<SyncTask> = parts(id, tasks).filter { !it.completed }

    private fun changed(id: String, tasks: List<SyncTask>, edit: (SyncTask) -> SyncTask): LinkResult {
        refusal?.let { return LinkResult.Refused(it) }
        val task = tasks.find { it.id == id } ?: return LinkResult.Refused("No such task")
        return LinkResult.Done(listOf(edit(task)).filter { it != task })
    }
}
