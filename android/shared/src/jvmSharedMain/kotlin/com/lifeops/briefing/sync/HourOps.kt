package com.lifeops.briefing.sync

/*
 * Scheduling hours travel in the same operation log as tasks, under one id that
 * [materialize] never makes a task of (it has no title). Each key takes the
 * value with the highest (time, device, value).
 */

const val HOURS_ID = "hours"
internal const val HOUR_KEY = "h:"

data class HourValue(val value: String, val at: Long)

fun hourOp(device: String, at: Long, key: String, value: String) =
    TaskOp(device, at, HOURS_ID, mapOf(HOUR_KEY + key to value))

fun hourValues(ops: Collection<TaskOp>): Map<String, HourValue> {
    val found = mutableMapOf<String, HourValue>()
    ops.filter { it.id == HOURS_ID && it.set != null }
        .sortedWith(compareBy<TaskOp> { it.at }.thenBy { it.device }.thenBy { it.set!!.toSortedMap().toString() })
        .forEach { op ->
            op.set!!.forEach { (key, value) ->
                if (key.startsWith(HOUR_KEY) && value is String) {
                    found[key.removePrefix(HOUR_KEY)] = HourValue(value, op.at)
                }
            }
        }
    return found
}
