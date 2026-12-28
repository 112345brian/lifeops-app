package com.lifeops.briefing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidManifestTest {
    /** PanelActivity loads whatever URL it is given, and neither is for other apps. */
    @Test
    fun thePanelAndSettingsScreensAreNotExported() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .first { it.exists() }
        val activities = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(manifest).getElementsByTagName("activity")
        val exported = (0 until activities.length).map { activities.item(it) as org.w3c.dom.Element }
            .associate { it.getAttribute("android:name") to it.getAttribute("android:exported") }
        assertEquals("false", exported[".PanelActivity"])
        assertEquals("false", exported[".SettingsActivity"])
    }

    @Test
    fun packageVisibilityCoversLauncherAppsForConfigPicker() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).first { it.exists() }
        val manifest = manifestFile.readText()

        assertTrue(manifest.contains("""<queries>"""))
        assertTrue(manifest.contains("""<action android:name="android.intent.action.MAIN" />"""))
        assertTrue(manifest.contains("""<category android:name="android.intent.category.LAUNCHER" />"""))
        assertFalse(manifest.contains("""<package android:name="com.youneedabudget.evergreen.app" />"""))
        assertFalse(manifest.contains("""<package android:name="io.a24go.android.dev" />"""))
        assertFalse(manifest.contains("""<package android:name="com.apalon.weatherradar.free" />"""))
    }
}
