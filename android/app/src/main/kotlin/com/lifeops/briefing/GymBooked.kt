package com.lifeops.briefing

import android.content.Context
import java.time.LocalDate

/** The days the gym cycle has already made a block for. */
internal interface GymBookedStore {
    fun gymDates(): Set<LocalDate>
    fun windDownDates(): Set<LocalDate>
    fun addGym(date: LocalDate)
    fun addWindDown(date: LocalDate)
}

internal class PrefsGymBookedStore(context: Context) : GymBookedStore {
    private val prefs = context.getSharedPreferences("lifeops_gym_booked", Context.MODE_PRIVATE)

    private fun read(key: String): Set<LocalDate> = prefs.getStringSet(key, null).orEmpty()
        .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()

    // Old days can no longer be booked, so they are dropped.
    private fun add(key: String, date: LocalDate) {
        val kept = (read(key) + date).filter { it >= date.minusDays(30) }.map { it.toString() }.toSet()
        prefs.edit().putStringSet(key, kept).commit()
    }

    /** Forgets every booking, so a day taken out with the gym switched off is booked again. */
    fun clear() {
        prefs.edit().clear().commit()
    }

    override fun gymDates() = read("gym")
    override fun windDownDates() = read("wind_down")
    override fun addGym(date: LocalDate) = add("gym", date)
    override fun addWindDown(date: LocalDate) = add("wind_down", date)
}
