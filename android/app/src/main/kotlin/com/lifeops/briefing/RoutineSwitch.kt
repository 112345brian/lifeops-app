package com.lifeops.briefing

import android.content.Context
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.isOff
import com.lifeops.briefing.data.offIds
import com.lifeops.briefing.rules.RoutineRules
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Switches a built-in routine on or off. Off keeps its row, settings and history. */
internal object RoutineSwitch {
    suspend fun set(
        context: Context, db: LifeOpsDatabase, id: String, on: Boolean,
        now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
        // Tests have no WorkManager.
        changed: suspend (Context) -> Unit = { localTasksChanged(it) },
    ) {
        require(RoutineDefaults.isBuiltIn(id)) { "$id is not a built-in routine" }
        db.routineDao().insertIfAbsent(RoutineDefaults.ALL)
        db.routineDao().setOff(id, !on)
        BriefingStore.redraw(context)
        if (!on) RoutineRemoval.syncBeforeDeleting(context, db, id)
        // After any tick under way, so it cannot put back what is taken out here.
        LifeOpsComputeWorker.tickMutex.withLock {
            // Read again: a second tap may have come while waiting.
            if (db.routineDao().isOff(id)) {
                RoutineRemoval.clearPending(context, db, id, now, zone)
            } else {
                RoutineRemoval.forget(context, id)
            }
            refreshStored(context, db, LocalDateTime.ofInstant(now, zone))
        }
        WakeAlarms.reschedule(context)
        // Redraws, and queues the tick that clears or books in FlowSavvy.
        changed(context)
    }

    /** The stored summary, without waiting for the next tick. */
    private suspend fun refreshStored(context: Context, db: LifeOpsDatabase, now: LocalDateTime) {
        refreshGymStateForAllWidgets(context, db, now)
        refreshSocialStateForAllWidgets(context, db, now)
        val off = db.routineDao().offIds()
        val nudges = currentNudges(context, db, RoutineRules.current(context, db, now), now)
        BriefingStore.updateBriefing(context) { it.withoutRoutines(off).copy(nudges = nudges) }
    }
}

/** The briefing without the reasons and figures of the routines in [off]. */
internal fun BriefingState.withoutRoutines(off: Set<String>): BriefingState {
    if (off.isEmpty()) return this
    val kept = without(off)
    return kept.copy(
        gymLast7d = kept.gymLast7d.takeUnless { "gym" in off },
        gymTarget = kept.gymTarget.takeUnless { "gym" in off },
        partnerDaysSince = kept.partnerDaysSince.takeUnless { "partner" in off },
        partnerDaysUntil = kept.partnerDaysUntil.takeUnless { "partner" in off },
        friendDaysSince = kept.friendDaysSince.takeUnless { "friends" in off },
        friendDaysUntil = kept.friendDaysUntil.takeUnless { "friends" in off },
    )
}

internal fun NextTasksState.withoutRoutines(off: Set<String>): NextTasksState =
    if ("gym" in off) copy(gymRing = null) else this
