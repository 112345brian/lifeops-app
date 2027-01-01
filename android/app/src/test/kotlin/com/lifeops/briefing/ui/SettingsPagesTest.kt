package com.lifeops.briefing.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsPagesTest {
    private fun under(page: SettingsPage) = SettingsPage.entries.filter { it.parent == page }.map { it.title }

    @Test fun connectionsAndBriefingAreOnTheFirstLevel() {
        assertEquals(
            listOf("Computer", "YNAB", "FlowSavvy", "AI", "Web panel", "Calendars", "Events and tasks",
                "Scheduling hours", "Daily briefing", "Appearance", "Advanced"),
            under(SettingsPage.HOME),
        )
    }

    @Test fun everyPageLeadsBackToTheList() {
        for (page in SettingsPage.entries) {
            assertEquals(SettingsPage.HOME, generateSequence(page) { it.parent }.take(SettingsPage.entries.size).last())
        }
    }
}
