package com.lifeops.briefing.scheduling

/**
 * Where parts reach the planner (issue #24): [fits] and [dayPlan] plan what this returns.
 * To be done there: a whole's estimate is extra work on top of its parts, one with no work of
 * its own takes no time, parts without an earlier date are planned to meet the whole's due
 * date, and blocked or waiting tasks are not planned. Until then, and for tasks with none of
 * this, the list comes back as it was given.
 */
fun planParts(tasks: List<Due>): List<Due> = tasks
