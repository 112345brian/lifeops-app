package com.lifeops.briefing.sync

/*
 * Planned costs travel in the operation log like scheduling hours, under one id
 * that [materialize] never makes a task of. Each key takes the value with the
 * highest (time, device, value).
 */

/**
 * Every stored cost value (event names, amounts, payees) passes through here on
 * its way to disk or the sync, and keys hold no names or amounts. Encryption
 * replaces these two; a value that does not open is left out.
 */
object CostSeal {
    @Volatile var seal: (String) -> String = { it }
    @Volatile var open: (String) -> String? = { it }
}

const val COSTS_ID = "costs"
internal const val COST_KEY = "m:"

fun costOp(device: String, at: Long, key: String, value: String) =
    TaskOp(device, at, COSTS_ID, mapOf(COST_KEY + key to CostSeal.seal(value)))

fun costValues(ops: Collection<TaskOp>): Map<String, HourValue> {
    val found = mutableMapOf<String, HourValue>()
    ops.filter { it.id == COSTS_ID && it.set != null }
        .sortedWith(compareBy<TaskOp> { it.at }.thenBy { it.device }.thenBy { it.set!!.toSortedMap().toString() })
        .forEach { op ->
            op.set!!.forEach { (key, value) ->
                if (key.startsWith(COST_KEY) && value is String) {
                    CostSeal.open(value)?.let { found[key.removePrefix(COST_KEY)] = HourValue(it, op.at) }
                }
            }
        }
    return found
}
