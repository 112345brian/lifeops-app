package com.lifeops.briefing

import com.lifeops.briefing.routines.saveRoutine
import com.lifeops.briefing.routines.routine
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.sync.RoutineDef
import com.lifeops.briefing.sync.RoutineShape
import java.io.File

/**
 * Takes in the routines added or changed on the computer. Each is applied once,
 * noted in [done]: the same lines can be fetched again, and one must not bring
 * back a routine removed since. True when a routine changed.
 */
internal suspend fun applyRoutineDefs(db: LifeOpsDatabase, defs: List<RoutineDef>, done: File): Boolean {
    if (defs.isEmpty()) return false
    val applied = if (done.isFile) done.readLines().toSet() else emptySet()
    var changed = false
    defs.sortedBy { it.at }.filterNot { it.id in applied }.forEach { def ->
        // Off ones too: the change is kept for when it is on again.
        val routine = db.routine(def.routine)
        val shape = def.shape
        val next = when {
            def.was == null && routine == null -> RoutineEntity(
                id = def.routine, title = shape.title, timesPerWindow = shape.times, perDays = shape.perDays,
                anchor = shape.anchor, onDue = shape.onDue,
            )
            routine != null && def.was == routine.shape() -> routine.copy(
                title = shape.title, timesPerWindow = shape.times, perDays = shape.perDays,
                anchor = shape.anchor, onDue = shape.onDue,
            )
            // Changed on the phone since, or gone: the phone's stands.
            else -> null
        }
        if (next != null) {
            db.saveRoutine(next)
            changed = true
        }
        done.appendText(def.id + "\n")
    }
    return changed
}

private fun RoutineEntity.shape() = RoutineShape(title, timesPerWindow, perDays, anchor, onDue)
