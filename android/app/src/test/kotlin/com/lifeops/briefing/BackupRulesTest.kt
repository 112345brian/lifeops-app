package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** Tasks are backed up; secrets never are. */
class BackupRulesTest {
    private fun excluded(file: String, section: String): Set<String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/$file"))
        val nodes = (document.getElementsByTagName(section).item(0) as Element).getElementsByTagName("exclude")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .map { "${it.getAttribute("domain")}/${it.getAttribute("path")}" }.toSet()
    }

    @Test
    fun `the database is kept and every secret is left out, in all three lists`() {
        val expected = setOf(
            "sharedpref/${WidgetKeys.CONFIG_PREFS_NAME}.xml",
            "file/flowsavvy_local_import.properties",
            "file/ynab_local_import.properties",
            "root/app_webview",
            "sharedpref/cloud_sync.xml",
            "sharedpref/phone_asks.xml",
            "file/suggestion.json",
            "sharedpref/breakdowns.xml",
            "sharedpref/computer_money.xml",
            "sharedpref/lifeops_sticky_nudges.xml",
            "sharedpref/lifeops_board_private.xml",
            "sharedpref/${WidgetKeys.LOCATION_PREFS_NAME}.xml",
            "sharedpref/${WidgetKeys.WEATHER_PREFS_NAME}.xml",
            "file/datastore",
            "database/lifeops.db-shm",
        )
        assertEquals(expected, excluded("data_extraction_rules.xml", "cloud-backup"))
        assertEquals(expected, excluded("data_extraction_rules.xml", "device-transfer"))
        assertEquals(expected, excluded("backup_rules.xml", "full-backup-content"))
    }

    @Test
    fun `tasks go to a cloud backup only when it is encrypted`() {
        val rules = File("src/main/res/xml/data_extraction_rules.xml").readText()
        assertEquals(true, "<cloud-backup disableIfNoEncryptionCapabilities=\"true\">" in rules)
    }
}
