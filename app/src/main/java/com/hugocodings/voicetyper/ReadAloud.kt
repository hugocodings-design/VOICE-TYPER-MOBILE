package com.hugocodings.voicetyper

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.hugocodings.voicetyper.core.Lang
import com.hugocodings.voicetyper.core.Pipeline
import com.hugocodings.voicetyper.core.ReadAloudText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * Reading a text aloud (desktop Voice Typer 0.21 « Lecture »), with the phone's own voices (Android text-to-speech).
 * The text is cleaned and cut by core [ReadAloudText] and spoken ONE piece at a time, so the app always knows which
 * piece and which word are being said ([state], from `onRangeStart`): the reading indicator shows them live, pause
 * resumes at the same word, ⏮/⏭ move by sentence. Voice per language from the settings (`readVoiceFr` / `readVoiceEn`,
 * Android voice names), else the default voice for fr-CA / en-US. The text is only kept in memory while it is read.
 */
object ReadAloud {
    data class State(
        val active: Boolean = false,     // a reading is in progress (playing or paused)
        val paused: Boolean = false,
        val pieces: List<String> = emptyList(),
        val index: Int = 0,              // piece being said
        val wordStart: Int = -1,         // word being said, in pieces[index]
        val wordEnd: Int = -1,
    ) {
        val piece: String get() = pieces.getOrElse(index) { "" }
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private val waiting = mutableListOf<() -> Unit>()
    private var session = 0L
    private var paragraphEnds: List<Boolean> = emptyList()
    private var offset = 0                 // where the current utterance starts in its piece (resume mid-piece)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val _speaking = MutableStateFlow(false)
    /** Playing now (not paused). */
    val speaking: StateFlow<Boolean> = _speaking
    val isSpeaking: Boolean get() = _state.value.active

    private fun set(s: State) { _state.value = s; _speaking.value = s.active && !s.paused }

    private fun engine(context: Context, then: () -> Unit) {
        if (tts != null && ready) { then(); return }
        waiting += then
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            main.post {
                ready = status == TextToSpeech.SUCCESS
                if (!ready) {
                    DiagnosticLog.add("Lecture : synthèse vocale du téléphone indisponible ($status)")
                    tts = null
                } else tts?.setOnUtteranceProgressListener(listener)
                val todo = waiting.toList(); waiting.clear()
                if (ready) todo.forEach { it() }
            }
        }
    }

    private fun ours(id: String): Int? {
        val parts = id.split("-")
        if (parts.size < 3 || parts[0] != "vt" || parts[1].toLongOrNull() != session) return null
        return parts[2].toIntOrNull()
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(id: String) {}

        override fun onRangeStart(id: String, start: Int, end: Int, frame: Int) {
            main.post {
                val i = ours(id) ?: return@post
                val s = _state.value
                if (s.active && !s.paused && s.index == i) set(s.copy(wordStart = offset + start, wordEnd = offset + end))
            }
        }

        override fun onDone(id: String) {
            main.post {
                val i = ours(id) ?: return@post
                val s = _state.value
                if (!s.active || s.paused || s.index != i) return@post
                if (i + 1 >= s.pieces.size) { finish(); return@post }
                val pause = if (paragraphEnds.getOrElse(i) { false }) 350L else 0L
                main.postDelayed({ if (_state.value.active && !_state.value.paused && _state.value.index == i) play(i + 1, 0) }, pause)
            }
        }

        @Deprecated("old API")
        override fun onError(id: String) { main.post { if (ours(id) != null) finish() } }
        override fun onError(id: String, errorCode: Int) { main.post { if (ours(id) != null) finish() } }
    }

    private fun finish() { tts?.stop(); set(State()) }

    private fun play(index: Int, from: Int) {
        val t = tts ?: return finish()
        val s = _state.value
        val piece = s.pieces.getOrNull(index) ?: return finish()
        offset = from.coerceIn(0, piece.length)
        set(s.copy(index = index, paused = false, wordStart = -1, wordEnd = -1))
        t.speak(piece.substring(offset), TextToSpeech.QUEUE_FLUSH, Bundle(), "vt-$session-$index")
    }

    private fun applyVoice(t: TextToSpeech, lang: Lang, voiceName: String): String? {
        val wanted = voiceName.takeIf { it.isNotBlank() }?.let { n -> runCatching { t.voices }.getOrNull()?.firstOrNull { it.name == n } }
        if (wanted != null && t.setVoice(wanted) == TextToSpeech.SUCCESS) return null
        val locale = if (lang == Lang.EN) Locale.US else Locale.CANADA_FRENCH
        val ok = t.setLanguage(locale)
        if (ok == TextToSpeech.LANG_MISSING_DATA || ok == TextToSpeech.LANG_NOT_SUPPORTED) {
            if (lang == Lang.FR && t.setLanguage(Locale.FRANCE) >= TextToSpeech.LANG_AVAILABLE) return null
            return "Voix ${if (lang == Lang.EN) "anglaise" else "française"} non installée " +
                "(Paramètres → Synthèse vocale → installer les données vocales)."
        }
        return null
    }

    /** Starts reading [text] (replaces any reading). False if there is nothing to say. */
    fun speak(context: Context, text: String, fallback: Lang?, rate: Float, onUnavailable: (String) -> Unit = {}): Boolean {
        val split = ReadAloudText.split(text)
        if (split.isEmpty()) return false
        val lang = Pipeline.guessLang(text, fallback ?: Lang.FR)
        val s = SettingsRepository.state.value
        engine(context) {
            val t = tts ?: return@engine onUnavailable("Aucune voix de synthèse sur ce téléphone (Paramètres → Synthèse vocale).")
            applyVoice(t, lang, if (lang == Lang.EN) s.readVoiceEn else s.readVoiceFr)?.let { msg -> onUnavailable(msg); return@engine }
            t.setSpeechRate(rate.coerceIn(0.5f, 2.5f))
            t.stop()
            session = System.nanoTime()
            paragraphEnds = split.map { it.second }
            set(State(active = true, pieces = split.map { it.first }))
            play(0, 0)
            DiagnosticLog.add("Lecture : ${split.size} morceaux, ${lang.tag}")
        }
        return true
    }

    /** « Continu » switched on during a reading: the rest of the text is added after what is queued. */
    fun append(text: String) {
        val s = _state.value
        if (!s.active) return
        val more = ReadAloudText.split(text)
        if (more.isEmpty()) return
        paragraphEnds = paragraphEnds.take(s.pieces.size) + more.map { it.second }
        set(s.copy(pieces = s.pieces + more.map { it.first }))
    }

    /** « Continu » switched off: stop after the first [count] pieces (never before the one being said). */
    fun truncate(count: Int) {
        val s = _state.value
        if (!s.active || count >= s.pieces.size) return
        set(s.copy(pieces = s.pieces.take(maxOf(count, s.index + 1))))
    }

    fun pause() {
        val s = _state.value
        if (!s.active || s.paused) return
        tts?.stop()
        // resume at the word being said (or the start of the piece)
        set(s.copy(paused = true, wordStart = maxOf(s.wordStart, offset).coerceAtMost(s.piece.length)))
    }

    fun resume() {
        val s = _state.value
        if (!s.active || !s.paused) return
        play(s.index, if (s.wordStart >= 0) s.wordStart else 0)
    }

    fun togglePause() { if (_state.value.paused) resume() else pause() }

    /** ⏮ / ⏭: previous / next sentence (⏮ in the first second of a sentence goes one further back). */
    fun skip(by: Int) {
        val s = _state.value
        if (!s.active) return
        val target = (s.index + by).coerceIn(0, s.pieces.size - 1)
        if (s.paused) set(s.copy(index = target, wordStart = -1, wordEnd = -1)) else play(target, 0)
    }

    fun stop() {
        session = 0
        finish()
    }

    /** The phone's voices for a language (calls back on the main thread; empty if text-to-speech is missing). */
    fun voices(context: Context, lang: Lang, callback: (List<Voice>) -> Unit) {
        engine(context) {
            val all = runCatching { tts?.voices }.getOrNull().orEmpty()
            val code = if (lang == Lang.EN) "en" else "fr"
            callback(all.filter { it.locale.language == code && !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
                .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.locale.toString() }, { it.name })))
        }
        if (tts == null && !ready) main.postDelayed({ if (!ready) callback(emptyList()) }, 4000)
    }

    /** « Voix 3 · fr-CA · hors ligne » — Android voice names (« fr-ca-x-cab-local ») mean little to people. */
    fun describe(v: Voice, number: Int): String {
        val where = if (v.isNetworkConnectionRequired) "en ligne" else "hors ligne"
        val quality = if (v.quality >= Voice.QUALITY_HIGH) " · haute qualité" else ""
        val country = v.locale.country.ifBlank { v.locale.language }.uppercase()
        return "Voix $number · ${v.locale.language}-$country · $where$quality"
    }
}
