package com.lifeops.briefing.sync

/*
 * The computer's widgets.yaml travels whole in the operation log, under one id that [materialize]
 * never makes a task of. Only the computer writes it; the latest wins, and blank means there is
 * no file any more.
 */

const val BOARDS_ID = "boards"
internal const val BOARDS_KEY = "b:"
private const val FILE = BOARDS_KEY + "yaml"

fun boardsOp(device: String, at: Long, yaml: String) = TaskOp(device, at, BOARDS_ID, mapOf(FILE to yaml))

fun boardsValue(ops: Collection<TaskOp>): HourValue? = ops
    .filter { it.id == BOARDS_ID && it.set?.get(FILE) is String }
    .maxWithOrNull(compareBy<TaskOp> { it.at }.thenBy { it.device })
    ?.let { HourValue(it.set!![FILE] as String, it.at) }
