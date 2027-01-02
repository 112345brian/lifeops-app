package com.lifeops.briefing

import com.lifeops.briefing.routines.liveRoutines
import android.content.Context
import com.lifeops.briefing.ai.Person
import com.lifeops.briefing.ai.routineLine
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.tasteSettings
import java.time.LocalTime

/** Who the user is, from what this phone holds. */
suspend fun phonePerson(context: Context, db: LifeOpsDatabase): Person {
    fun clock(minutes: Int) = LocalTime.of(minutes / 60 % 24, minutes % 60).toString()
    return Person(
        db.tasteSettings(),
        db.liveRoutines().map { routineLine(it.title, it.timesPerWindow, it.perDays) },
        if (ReminderSettings.quiet(context)) "${clock(ReminderSettings.quietStart(context))}-${clock(ReminderSettings.quietEnd(context))}" else null,
    )
}
