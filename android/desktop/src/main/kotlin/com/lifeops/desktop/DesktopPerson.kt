package com.lifeops.desktop

import com.lifeops.briefing.ai.Person
import com.lifeops.briefing.ai.routineLine
import com.lifeops.briefing.data.PhoneSnapshot

/** Who the user is, from the synced settings and the routines the phone last sent. */
fun desktopPerson(settings: Map<String, String>, phone: PhoneSnapshot?): Person = Person(
    settings,
    phone?.routines.orEmpty().map { routineLine(it.title, it.timesPerWindow, it.perDays) },
)
