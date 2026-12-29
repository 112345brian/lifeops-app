package com.lifeops.briefing.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.SpeechRecognizer
import com.lifeops.briefing.ui.MainActivity
import com.lifeops.briefing.ui.openTaskIntent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DictationTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun source(path: String) = listOf(File(path), File("app/$path")).first { it.exists() }.readText()

    @Test
    fun blankResultsAreNotWords() {
        listOf(null, emptyList(), listOf(""), listOf("  ")).forEach { assertNull(firstWords(it)) }
        assertEquals("buy milk", firstWords(listOf(" buy milk ", "by milk")))
    }

    @Test
    fun onlyAMissingLanguageOffersADownload() {
        assertTrue(failure(12).needsLanguage)
        assertTrue(failure(13).needsLanguage)
        listOf(
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, 99,
        ).forEach { assertFalse("$it", failure(it).needsLanguage) }
    }

    @Test
    fun theMicrophoneAndTheRecognizerAreDeclared() {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue(Manifest.permission.RECORD_AUDIO in info.requestedPermissions.orEmpty())
        assertTrue(source("src/main/AndroidManifest.xml").contains("android.speech.RecognitionService"))
    }

    /** The cloud recognizer and the system's speech dialog may both send audio away. */
    @Test
    fun speechStaysOnThePhone() {
        val code = source("src/main/kotlin/com/lifeops/briefing/voice/Dictation.kt")
        assertFalse(Regex("\\bcreateSpeechRecognizer\\b").containsMatchIn(code))
        val screen = source("src/main/kotlin/com/lifeops/briefing/ui/VoiceActivity.kt")
        assertFalse(screen.contains("RecognizerIntent"))
    }

    @Test
    fun editOpensTheApp() {
        val intent = openTaskIntent(context, "local:1")
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }
}
