package com.hugocodings.voicetyper

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.hugocodings.voicetyper.core.Lang
import com.hugocodings.voicetyper.core.Pipeline
import com.hugocodings.voicetyper.core.ReadAloudText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * Reading a text aloud (desktop Voice Typer 0.21 « Lecture »), with the phone's own voices (Android text-to-speech:
 * Google / Samsung voices, offline once downloaded). The text is cleaned and cut by core [ReadAloudText], each piece
 * queued, so the first sentence starts at once and [stop] is immediate. Language FR/EN detected on the text.
 * The text is only kept in memory while it is read: never logged nor saved.
 */
object ReadAloud {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: (() -> Unit)? = null
    private var lastId = ""
    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking

    private fun engine(context: Context, then: () -> Unit) {
        val t = tts
        if (t != null && ready) { then(); return }
        pending = then
        if (t != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (!ready) {
                DiagnosticLog.add("Lecture : synthèse vocale du téléphone indisponible ($status)")
                tts = null
            } else {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String) { _speaking.value = true }
                    override fun onDone(id: String) { if (id == lastId) _speaking.value = false }
                    @Deprecated("old API") override fun onError(id: String) { if (id == lastId) _speaking.value = false }
                    override fun onStop(id: String, interrupted: Boolean) { _speaking.value = false }
                })
            }
            pending?.takeIf { ready }?.invoke()
            pending = null
        }
    }

    /** Returns false if there is nothing to say. [onUnavailable] when the phone has no text-to-speech. */
    fun speak(context: Context, text: String, fallback: Lang?, rate: Float, onUnavailable: (String) -> Unit = {}): Boolean {
        val pieces = ReadAloudText.split(text)
        if (pieces.isEmpty()) return false
        val lang = Pipeline.guessLang(text, fallback ?: Lang.FR)
        engine(context) {
            val t = tts ?: return@engine onUnavailable("Aucune voix de synthèse sur ce téléphone (Paramètres → Synthèse vocale).")
            val locale = if (lang == Lang.EN) Locale.US else Locale.CANADA_FRENCH
            val ok = t.setLanguage(locale)
            if (ok == TextToSpeech.LANG_MISSING_DATA || ok == TextToSpeech.LANG_NOT_SUPPORTED) {
                if (lang == Lang.FR && t.setLanguage(Locale.FRANCE) >= TextToSpeech.LANG_AVAILABLE) Unit
                else return@engine onUnavailable("Voix ${if (lang == Lang.EN) "anglaise" else "française"} non installée " +
                    "(Paramètres → Synthèse vocale → installer les données vocales).")
            }
            t.setSpeechRate(rate.coerceIn(0.5f, 2.5f))
            t.stop()
            val stamp = System.nanoTime()
            pieces.forEachIndexed { i, (piece, endOfParagraph) ->
                val id = "vt-$stamp-$i"
                lastId = id
                t.speak(piece, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, Bundle(), id)
                if (endOfParagraph && i < pieces.size - 1) t.playSilentUtterance(400, TextToSpeech.QUEUE_ADD, "$id-pause")
            }
            _speaking.value = true
            DiagnosticLog.add("Lecture : ${pieces.size} morceaux, ${lang.tag}")
        }
        return true
    }

    fun stop() {
        tts?.stop()
        _speaking.value = false
    }

    val isSpeaking: Boolean get() = _speaking.value
}
