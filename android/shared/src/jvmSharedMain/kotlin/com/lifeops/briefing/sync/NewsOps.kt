package com.lifeops.briefing.sync

/*
 * News settings travel in the operation log like scheduling hours, under one id
 * that [materialize] never makes a task of. Each key takes the value with the
 * highest (time, device, value).
 */

const val NEWS_ID = "news"
internal const val NEWS_KEY = "n:"

fun newsOp(device: String, at: Long, key: String, value: String) =
    TaskOp(device, at, NEWS_ID, mapOf(NEWS_KEY + key to value))

fun newsValues(ops: Collection<TaskOp>): Map<String, HourValue> {
    val found = mutableMapOf<String, HourValue>()
    ops.filter { it.id == NEWS_ID && it.set != null }
        .sortedWith(compareBy<TaskOp> { it.at }.thenBy { it.device }.thenBy { it.set!!.toSortedMap().toString() })
        .forEach { op ->
            op.set!!.forEach { (key, value) ->
                if (key.startsWith(NEWS_KEY) && value is String) {
                    found[key.removePrefix(NEWS_KEY)] = HourValue(value, op.at)
                }
            }
        }
    return found
}

/**
 * What may be sent under a key with no secret: no money, and no feed address,
 * which can hold a subscriber's token.
 */
internal fun withoutPrivateOps(ops: Collection<TaskOp>): List<TaskOp> = ops.filter { op ->
    // widgets.yaml can hold feed addresses too, so all of it stays.
    op.id != MONEY_OPS_ID && op.id != BOARDS_ID && !(op.id == NEWS_ID && op.set.orEmpty().any { (key, value) ->
        key.startsWith(NEWS_KEY + "feed:") || "added:" in key || "added:" in value.toString()
    })
}
