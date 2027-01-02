package com.lifeops.briefing.views

/** Views every device has without saving them. They are filters: no task is stored as either. */
object BuiltInViews {
    val PROJECTS = SavedView("builtin:projects", "Has steps", TaskFilter(hasParts = true))
    val MILESTONES = SavedView(
        "builtin:milestones", "Milestones", TaskFilter(hasDue = true, waits = true, noOwnWork = true), sort = SortBy.DUE,
    )

    /** The Kanban columns. */
    val BOARD = SavedView("builtin:board", "By status", group = GroupBy.STATUS)
}
