package com.lifeops.briefing.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/** How one listening ends, or gets on. */
internal sealed interface Heard {
    data class Partial(val text: String) : Heard
    data class Said(val text: String) : Heard
    /** [needsLanguage]: the phone has no offline speech for this language yet. */
    data class Failed(val why: String, val needsLanguage: Boolean = false) : Heard
}

/** Null when the recognizer's result holds no words. */
internal fun firstWords(results: List<String>?): String? = results?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }

internal fun failure(error: Int): Heard.Failed = when (error) {
    // 12 and 13: ERROR_LANGUAGE_NOT_SUPPORTED and ERROR_LANGUAGE_UNAVAILABLE.
    12, 13 -> Heard.Failed("No offline speech yet", needsLanguage = true)
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Heard.Failed("Didn't catch that")
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> Heard.Failed("Microphone is off")
    SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> Heard.Failed("Microphone is busy")
    else -> Heard.Failed("Speech failed ($error)")
}

/**
 * Speech to text on the phone only: Android's on-device recognizer, never the
 * cloud one. This app gets the words and no audio. Main thread only.
 */
internal class Dictation(private val context: Context) {
    private var recognizer: SpeechRecognizer? = null

    val available: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    private fun request(names: List<String>): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .apply {
            // So that a task's own name is heard as it is written.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && names.isNotEmpty()) {
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(names.take(100)))
            }
        }

    fun listen(names: List<String>, heard: (Heard) -> Unit) {
        close()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !available) {
            return heard(Heard.Failed("No offline speech on this phone"))
        }
        val made = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        recognizer = made
        made.setRecognitionListener(object : RecognitionListener {
            private fun words(bundle: Bundle?) = firstWords(bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))

            // A recognizer already replaced or closed says nothing more.
            private fun tell(it: Heard) {
                if (recognizer !== made) return
                if (it !is Heard.Partial) close()
                heard(it)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                words(partialResults)?.let { tell(Heard.Partial(it)) }
            }

            override fun onResults(results: Bundle?) =
                tell(words(results)?.let(Heard::Said) ?: Heard.Failed("Didn't catch that"))

            override fun onError(error: Int) = tell(failure(error))
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        made.startListening(request(names))
    }

    /** Ends the sentence now; the words still arrive. */
    fun stop() {
        recognizer?.stopListening()
    }

    /** Asks Android to fetch its own offline speech; only on the user's tap. */
    fun downloadLanguage() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !available) return
        val made = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        made.triggerModelDownload(request(emptyList()))
    }

    fun close() {
        recognizer?.destroy()
        recognizer = null
    }
}
