package com.lifeops.briefing.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsPagesTest {
    private fun under(page: SettingsPage) = SettingsPage.entries.filter { it.parent == page }.map { it.title }

    @Test fun theSettingsListIsTheFivePages() {
        assertEquals(
            listOf("General", "Calendars", "Events and tasks", "Scheduling hours", "Appearance"),
            under(SettingsPage.HOME),
        )
    }

    @Test fun everyPageLeadsBackToTheList() {
        for (page in SettingsPage.entries) {
            assertEquals(SettingsPage.HOME, generateSequence(page) { it.parent }.take(SettingsPage.entries.size).last())
        }
    }
}
