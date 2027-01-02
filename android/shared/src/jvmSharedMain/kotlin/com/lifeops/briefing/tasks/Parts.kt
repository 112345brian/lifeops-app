package com.lifeops.briefing.tasks

import com.lifeops.briefing.sync.SyncTask

/* Rules for parts, waits-for and waiting-on (issue #23). The stored links are in PartLinks.kt,
 * waits-for stays in [SyncTask.dependenciesJson]. */

/** One reason a task cannot be worked on or finished yet. */
sealed interface Blocker {
    /** A part of it that is still open. */
    data class OpenPart(val id: String) : Blocker

    /** An open task it waits for. */
    data class WaitsFor(val id: String) : Blocker

    /** An open part before it in [whole], which has its parts in order. */
    data class EarlierPart(val id: String, val whole: String) : Blocker

    /** Something outside the list. */
    data class WaitingOn(val text: String, val checkAgainEpochMillis: Long?) : Blocker
}

/** What became of a wanted change. A caller must show [Refused.why]; nothing was changed then. */
sealed interface LinkResult {
    /** The tasks to save, only those that differ. Empty when it was already so. */
    data class Done(val changed: List<SyncTask>) : LinkResult
    data class Refused(val why: String) : LinkResult
}

/**
 * Pure: every function takes all tasks and stores nothing. Ids that name no task are skipped.
 *
 * - No loop across parts and waits-for together is ever made. One that two devices made is
 *   ignored by every reading here, never thrown.
 * - A task may be part of several wholes, and is counted once.
 */
interface PartRules {
    /** The direct parts of [id], first to last. */
    fun parts(id: String, tasks: List<SyncTask>): List<SyncTask>

    /** The tasks [id] is directly a part of. */
    fun wholes(id: String, tasks: List<SyncTask>): List<SyncTask>

    /** Parts, their parts and so on, each once, without [id] itself. */
    fun allParts(id: String, tasks: List<SyncTask>): List<SyncTask>

    /** Empty when [id] is free to be worked on, which its start time aside. */
    fun blockers(id: String, tasks: List<SyncTask>): List<Blocker>

    /** Makes [part] a part of [whole], before the part [before] or last. One already there moves. */
    fun addPart(whole: String, part: String, tasks: List<SyncTask>, before: String? = null): LinkResult

    /** Takes [part] out of [whole]; the task itself stays. */
    fun removePart(whole: String, part: String, tasks: List<SyncTask>): LinkResult

    /** Replaces what [id] waits for. */
    fun setWaitsFor(id: String, waitsFor: List<String>, tasks: List<SyncTask>): LinkResult

    /** The open parts to ask about before [id] is finished or deleted. Neither may finish or
     * delete them without the user's answer. */
    fun openParts(id: String, tasks: List<SyncTask>): List<SyncTask>
}

/** Issue #23 writes these. Nothing in the app may call them until it has. */
object DefaultPartRules : PartRules {
    override fun parts(id: String, tasks: List<SyncTask>): List<SyncTask> = TODO("#23")
    override fun wholes(id: String, tasks: List<SyncTask>): List<SyncTask> = TODO("#23")
    override fun allParts(id: String, tasks: List<SyncTask>): List<SyncTask> = TODO("#23")
    override fun blockers(id: String, tasks: List<SyncTask>): List<Blocker> = TODO("#23")
    override fun addPart(whole: String, part: String, tasks: List<SyncTask>, before: String?): LinkResult = TODO("#23")
    override fun removePart(whole: String, part: String, tasks: List<SyncTask>): LinkResult = TODO("#23")
    override fun setWaitsFor(id: String, waitsFor: List<String>, tasks: List<SyncTask>): LinkResult = TODO("#23")
    override fun openParts(id: String, tasks: List<SyncTask>): List<SyncTask> = TODO("#23")
}
