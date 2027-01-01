package com.lifeops.briefing.board

import java.time.DayOfWeek
import java.time.LocalTime

/** What a new scheduled widget starts as: weather in the morning, the way home at 5 pm. */
fun exampleBoard(id: String = "my-day"): Board {
    val weekdays = Condition.Days(DayOfWeek.entries.filter { it < DayOfWeek.SATURDAY }.toSet())
    return Board(
        id = id,
        name = "My day",
        scenes = listOf(
            Scene(
                "Morning",
                Condition.Time(LocalTime.of(5, 0), LocalTime.of(11, 0)),
                listOf(
                    Block(Block.Content.Weather),
                    Block(Block.Content.Calendar(hours = 12)),
                    Block(Block.Content.Tasks(TaskFilter.TODAY, count = 3)),
                ),
            ),
            Scene(
                "Going home",
                Condition.All(listOf(weekdays, Condition.Time(LocalTime.of(17, 0), LocalTime.of(19, 0)))),
                listOf(Block(Block.Content.Commute(to = "Home")), Block(Block.Content.Weather)),
            ),
            Scene(
                "Evening",
                Condition.Time(LocalTime.of(19, 0), LocalTime.of(23, 0)),
                listOf(Block(Block.Content.Habits()), Block(Block.Content.Calendar(hours = 18))),
            ),
            Scene(
                "The rest of the day",
                blocks = listOf(Block(Block.Content.Calendar()), Block(Block.Content.Tasks(TaskFilter.TODAY))),
            ),
        ),
    )
}
