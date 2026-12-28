package com.lifeops.briefing.ui

import com.lifeops.briefing.routines.RoutineView

/**
 * [fresh] in the order already on screen, new routines last, so a row never moves
 * out from under the next swipe. Leaving the screen sorts again.
 */
fun keepOrder(shown: List<RoutineView>, fresh: List<RoutineView>): List<RoutineView> {
    val place = shown.withIndex().associate { it.value.routine.id to it.index }
    return fresh.sortedBy { place[it.routine.id] ?: place.size }
}
