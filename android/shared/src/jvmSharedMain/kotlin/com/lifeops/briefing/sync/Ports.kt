package com.lifeops.briefing.sync

import com.lifeops.briefing.attach.Attachment
import java.io.IOException

/** A failure in words fit to show. */
class SyncException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** What arrived since the last fetch. [ids] are the documents they came in. */
class Fetched(
    val ops: List<TaskOp>,
    val ids: Set<String>,
    val cursor: String?,
    /** Requests to ask Claude that came in the same way; only the computer acts on them. */
    val asks: List<Ask> = emptyList(),
    /** The phone's newest push address, if one came in. */
    val pushToken: String? = null,
    /** Routine windows changed on the computer; only the phone acts on them. */
    val routineEdits: List<RoutineEdit> = emptyList(),
    /** Attachments and what became of proposals, that came in the same way. */
    val notes: List<Attachment> = emptyList(),
    /** Completions moved to another day on the computer; only the phone acts on them. */
    val completionMoves: List<CompletionMove> = emptyList(),
    /** Routines added or changed on the computer; only the phone acts on them. */
    val routineDefs: List<RoutineDef> = emptyList(),
    /** Calendar changes asked for on the computer; only the phone acts on them. */
    val eventRequests: List<EventRequest> = emptyList(),
)

/** This, with the operations (only those, and their ids) of [all] too. */
fun Fetched.withOps(all: Fetched): Fetched = Fetched(
    all.ops + ops, all.ids + ids, cursor, asks, pushToken, routineEdits, notes, completionMoves, routineDefs,
    eventRequests,
)

/** Where operations are shared. Every call throws [IOException] on failure. */
interface OpsRemote {
    val id: String

    /** Whether a computer has ever announced itself under this key. */
    fun paired(): Boolean

    fun fetch(since: String?): Fetched

    /** Adds operations; adding one that is already there succeeds. */
    fun create(ops: List<TaskOp>)
}

/**
 * One exchange with [remote]: what is new since [since] goes to [take], which keeps it and
 * returns what the other side lacks. That is sent, and only then handed to [sent].
 * Returns how many operations went out. Devices differ in how they keep things, not in this order.
 */
inline fun shareOps(
    remote: OpsRemote, since: String?, take: (Fetched) -> List<TaskOp>, sent: (List<TaskOp>) -> Unit,
    /** Read every operation again; anything else still comes only from after [since]. */
    reread: Boolean = false,
): Int {
    var fetched = remote.fetch(since)
    if (reread && since != null) fetched = fetched.withOps(remote.fetch(null))
    val unsent = take(fetched)
    if (unsent.isEmpty()) return 0
    remote.create(unsent)
    sent(unsent)
    return unsent.size
}
