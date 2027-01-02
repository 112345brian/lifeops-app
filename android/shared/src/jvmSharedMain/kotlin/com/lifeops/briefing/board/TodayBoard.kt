package com.lifeops.briefing.board

/**
 * The Today screen as a board, before anyone changes it. One block a scene and every scene
 * stacked, so each part has its own switch and its own place in the order.
 */
fun todayBoard(): Board {
    fun part(name: String, content: Block.Content) = Scene(name, blocks = listOf(Block(content)))
    return Board(
        id = "today",
        name = "Today",
        stack = true,
        scenes = listOf(
            part("Tasks and events", Block.Content.Agenda()),
            part("Money", Block.Content.Money),
            part("Gym", Block.Content.Gym),
            // Only what there is something to do about.
            part("Routines", Block.Content.Habits(dueOnly = true, count = 20)),
            part("Coming up", Block.Content.ComingUp()),
        ),
    )
}
