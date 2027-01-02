package com.lifeops.briefing.views

/* What the apps and MCP offer, so that a view has the same name and tasks in each. */

/** The saved views among the synced [settings], by name. */
fun savedViews(settings: Map<String, String>): List<SavedView> = settings.entries
    .filter { it.key.startsWith(SAVED_VIEW_KEY) }
    .mapNotNull { savedViewOf(it.key.removePrefix(SAVED_VIEW_KEY), it.value) }
    .sortedWith(compareBy<SavedView> { it.name }.thenBy { it.id })

/** The views that can be chosen beside the task lists: the built-in ones, then [saved]. */
fun offeredViews(saved: List<SavedView>): List<SavedView> {
    val builtIn = listOf(BuiltInViews.PROJECTS, BuiltInViews.MILESTONES, BuiltInViews.BOARD)
    return builtIn + saved.filter { view -> builtIn.none { it.id == view.id } }
}

/** The offered view with this id, else with this name in any case; null for none. */
fun offeredView(idOrName: String, saved: List<SavedView>): SavedView? {
    val offered = offeredViews(saved)
    return offered.find { it.id == idOrName }
        // What "By status" was called, which agents and scripts still ask for.
        ?: BuiltInViews.BOARD.takeIf { idOrName.equals("Board", ignoreCase = true) }
        // What "Has steps" was called, likewise.
        ?: BuiltInViews.PROJECTS.takeIf { idOrName.equals("Projects", ignoreCase = true) }
        ?: offered.find { it.name.equals(idOrName, ignoreCase = true) }
}
