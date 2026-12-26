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
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
        val source: String = "",         // « Camille · PC » or « Téléphone »
    ) {
        val piece: String get() = pieces.getOrElse(index) { "" }
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private val waiting = mutableListOf<() -> Unit>()
    private var session = 0L
    private var reading = 0L               // number sent to the PC, always growing
    private var sample = false             // trying a voice: the PC's audio is kept (never for the user's texts)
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
        // Google's voices when installed: high quality, and their names tell women from men (see [choices])
        val google = runCatching { context.packageManager.getPackageInfo(GOOGLE_TTS, 0) }.isSuccess
        val onInit = TextToSpeech.OnInitListener { status ->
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
        tts = if (google) TextToSpeech(context.applicationContext, onInit, GOOGLE_TTS) else TextToSpeech(context.applicationContext, onInit)
    }

    private const val GOOGLE_TTS = "com.google.android.tts"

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

    private fun finish() {
        tts?.stop()
        releasePc()
        set(State())
        main.removeCallbacks(freeNatural)
        main.postDelayed(freeNatural, 5 * 60_000L)      // the natural voice leaves the memory after 5 min unused
    }

    private val freeNatural = Runnable { if (!_state.value.active) NaturalVoices.release() }

    /** Why the PC's voice was not used the last time (shown by « Tester la voix du PC »). */
    @Volatile var lastPcError: String? = null
        private set

    // ---- the home PC's AI voices (Kokoro and Qwen3-TTS through Home Connections) ----

    /**
     * The PC's voices, the same as TalkTome's: Kokoro ([sid] ≥ 0, well under a second a sentence; French has only one
     * voice) then Qwen3-TTS (pc_server/qwen_voices.json, 3 women + 3 men per language, several seconds a sentence).
     */
    data class PcVoice(val id: String, val name: String, val female: Boolean, val lang: Lang, val sid: Int = -1,
                       val british: Boolean = false) {
        val fast: Boolean get() = sid >= 0
    }

    val PC_VOICES = listOf(
        PcVoice("kokoro-siwis", "Siwis", true, Lang.FR, 30),
        PcVoice("kokoro-heart", "Heart", true, Lang.EN, 3), PcVoice("kokoro-bella", "Bella", true, Lang.EN, 2),
        PcVoice("kokoro-emma", "Emma", true, Lang.EN, 21, british = true),
        PcVoice("kokoro-michael", "Michael", false, Lang.EN, 16), PcVoice("kokoro-fenrir", "Fenrir", false, Lang.EN, 14),
        PcVoice("kokoro-george", "George", false, Lang.EN, 26, british = true),
        PcVoice("qwen3-fr-f1", "Camille", true, Lang.FR), PcVoice("qwen3-fr-f2", "Élise", true, Lang.FR),
        PcVoice("qwen3-fr-f3", "Margaux", true, Lang.FR), PcVoice("qwen3-fr-m1", "Julien", false, Lang.FR),
        PcVoice("qwen3-fr-m2", "Antoine", false, Lang.FR), PcVoice("qwen3-fr-m3", "Mathis", false, Lang.FR),
        PcVoice("qwen3-en-f1", "Olivia", true, Lang.EN), PcVoice("qwen3-en-f2", "Grace", true, Lang.EN),
        PcVoice("qwen3-en-f3", "Hannah", true, Lang.EN), PcVoice("qwen3-en-m1", "Daniel", false, Lang.EN),
        PcVoice("qwen3-en-m2", "James", false, Lang.EN), PcVoice("qwen3-en-m3", "Ethan", false, Lang.EN),
    )

    /** The voice [id] if it speaks [lang], else the first (fast) one of this language. */
    fun pcVoice(id: String, lang: Lang): PcVoice =
        PC_VOICES.firstOrNull { it.id == id && it.lang == lang } ?: PC_VOICES.first { it.lang == lang }

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    private var appContext: Context? = null
    private var pc = false                 // this reading plays audio files (the PC's voice or the natural voice)
    private var local = false              // …made on the phone by the natural voices (Supertonic), not the PC
    private var naturalSid = 0
    private var pcVoice = ""
    private var pcLang = Lang.FR
    private var pcRate = 1f
    private var player: android.media.MediaPlayer? = null
    private var playerIndex = -1
    private val audio = HashMap<Int, kotlinx.coroutines.Deferred<java.io.File>>()

    private fun releasePc() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null; playerIndex = -1
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        audio.clear()
        appContext?.cacheDir?.listFiles { f -> f.name.startsWith("read-") && f.name.endsWith(".wav") }?.forEach { it.delete() }
    }

    /** The sentence's audio from the PC, asked once (the next ones are prepared while one plays). */
    private fun audioFor(index: Int): kotlinx.coroutines.Deferred<java.io.File> = audio.getOrPut(index) {
        val text = _state.value.pieces.getOrNull(index).orEmpty()
        val my = session
        val s = SettingsRepository.state.value
        val ctx = appContext
        val dir = ctx?.cacheDir ?: java.io.File("/tmp")
        val file = java.io.File(dir, "read-$my-$index.wav")
        val fromPhone = local
        val number = reading
        val voice = pcVoice(pcVoice, pcLang)
        val kept = if (sample && !fromPhone) sampleFile(dir, text) else null
        scope.async(kotlinx.coroutines.Dispatchers.IO) {
            if (fromPhone && ctx != null) NaturalVoices.synthesize(ctx, text, naturalSid, pcLang, pcRate, file)
            else if (kept != null && kept.length() > 100) kept
            else {
                val wav = PcEngine.tts(s.pcAddress, s.pcKey, text, voice, pcRate, number)
                file.writeBytes(wav)
                if (kept != null) runCatching {
                    kept.parentFile?.mkdirs()
                    val part = java.io.File(kept.path + ".part")
                    part.writeBytes(wav)
                    part.renameTo(kept)
                }
                file
            }
        }
    }

    /** Where the audio of a voice sample is kept: hearing a voice again does not make the PC compute it again. */
    private fun sampleFile(dir: java.io.File, text: String): java.io.File {
        val f = java.io.File(dir, "voice-samples/$pcVoice-${(pcRate * 100).toInt()}-${Integer.toHexString(text.hashCode())}.wav")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() > SAMPLE_DAYS * 86_400_000L) f.delete()
        return f
    }

    private const val SAMPLE_DAYS = 30   // the voices can be prepared again on the PC

    private fun playPc(index: Int) {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null; playerIndex = -1
        val s = _state.value
        val piece = s.pieces.getOrNull(index) ?: return finish()
        set(s.copy(index = index, paused = false, wordStart = -1, wordEnd = -1))
        val my = session
        scope.launch {
            val file = try {
                audioFor(index).await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (session == my) fallbackToPhone(index, e.message)
                return@launch
            }
            if (session != my || _state.value.index != index || _state.value.paused) return@launch
            val mp = android.media.MediaPlayer()
            try {
                mp.setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                mp.setDataSource(file.path)
                mp.prepare()
            } catch (e: Exception) {
                mp.release()
                fallbackToPhone(index, "audio du PC illisible")
                return@launch
            }
            player = mp; playerIndex = index
            mp.setOnCompletionListener { if (session == my) onPcDone(index) }
            mp.start()
            for (next in index + 1..index + 2) if (next < _state.value.pieces.size) audioFor(next)
            while (isActive && player === mp) {       // word being said, estimated (the AI voice reports none)
                runCatching {
                    if (mp.isPlaying && mp.duration > 0) {
                        ReadAloudText.wordAt(piece, mp.currentPosition.toDouble() / mp.duration)?.let { (a, b) ->
                            val st = _state.value
                            if (st.index == index && !st.paused && (st.wordStart != a)) set(st.copy(wordStart = a, wordEnd = b))
                        }
                    }
                }
                kotlinx.coroutines.delay(80)
            }
        }
    }

    private fun onPcDone(i: Int) {
        val s = _state.value
        if (!s.active || s.paused || s.index != i) return
        if (i + 1 >= s.pieces.size) { finish(); return }
        val pause = if (paragraphEnds.getOrElse(i) { false }) 300L else 0L
        main.postDelayed({ if (_state.value.active && !_state.value.paused && _state.value.index == i) playPc(i + 1) }, pause)
    }

    /**
     * The PC does not answer: the same reading goes on from the same sentence with the natural voice of the phone
     * (if installed), else Android's voice. The reason is kept for the indicator and the « Tester » button.
     */
    private fun fallbackToPhone(index: Int, why: String?) {
        lastPcError = why
        val ctx = appContext ?: return finish()
        if (!local && NaturalVoices.installed(ctx)) {
            DiagnosticLog.add("Lecture : voix du PC indisponible (${why ?: "?"}) : voix naturelle du téléphone")
            local = true
            audio.clear()
            set(_state.value.copy(source = "Voix naturelle (PC : ${why ?: "injoignable"})"))
            playPc(index)
            return
        }
        DiagnosticLog.add("Lecture : voix ${if (local) "naturelle" else "du PC"} indisponible (${why ?: "?"}) : voix Android")
        val failed = if (local) "voix naturelle" else "PC"
        pc = false
        local = false
        releasePc()
        set(_state.value.copy(source = "Voix Android ($failed : ${why ?: "indisponible"})"))
        val st = SettingsRepository.state.value
        engine(ctx) {
            val t = tts ?: return@engine finish()
            applyVoice(t, pcLang, if (pcLang == Lang.EN) st.readVoiceEn else st.readVoiceFr)
            t.setSpeechRate(pcRate.coerceIn(0.5f, 2.5f))
            if (_state.value.active) play(index, 0)
        }
    }

    private fun play(index: Int, from: Int) {
        if (pc) return playPc(index)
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

    /**
     * Starts reading [text] (replaces any reading). False if there is nothing to say. [keep] = the app's own sample
     * sentence, whose PC audio is kept; never for a text of the user.
     */
    fun speak(context: Context, text: String, fallback: Lang?, rate: Float, keep: Boolean = false,
              onUnavailable: (String) -> Unit = {}): Boolean {
        val split = ReadAloudText.split(text)
        if (split.isEmpty()) return false
        val lang = Pipeline.guessLang(text, fallback ?: Lang.FR)
        val s = SettingsRepository.state.value
        appContext = context.applicationContext
        main.removeCallbacks(freeNatural)
        val usePc = s.readVoices == "pc" && com.hugocodings.voicetyper.core.HomePc.usesHome(s.pcAddress, s.pcKey)
        val useNatural = !usePc && s.readVoices != "system" && NaturalVoices.installed(context)
        if (usePc || useNatural) {
            tts?.stop()
            releasePc()
            pc = true
            local = useNatural
            pcLang = lang
            pcRate = rate
            pcVoice = pcVoice(if (lang == Lang.EN) s.readPcVoiceEn else s.readPcVoiceFr, lang).id
            naturalSid = (if (lang == Lang.EN) s.readNaturalEn else s.readNaturalFr)
                .takeIf { sid -> NaturalVoices.VOICES.any { it.sid == sid } } ?: 0
            session = System.nanoTime()
            reading = maxOf(reading + 1, System.currentTimeMillis())
            sample = keep
            paragraphEnds = split.map { it.second }
            val source = if (usePc) "${PC_VOICES.first { it.id == pcVoice }.name} · PC"
                else "${NaturalVoices.VOICES.first { it.sid == naturalSid }.label} · voix naturelle"
            set(State(active = true, pieces = split.map { it.first }, source = source))
            playPc(0)
            DiagnosticLog.add("Lecture : ${split.size} morceaux, ${lang.tag}, ${if (usePc) "voix IA du PC" else "voix naturelle"}")
            return true
        }
        pc = false
        engine(context) {
            val t = tts ?: return@engine onUnavailable("Aucune voix de synthèse sur ce téléphone (Paramètres → Synthèse vocale).")
            applyVoice(t, lang, if (lang == Lang.EN) s.readVoiceEn else s.readVoiceFr)?.let { msg -> onUnavailable(msg); return@engine }
            t.setSpeechRate(rate.coerceIn(0.5f, 2.5f))
            t.stop()
            session = System.nanoTime()
            paragraphEnds = split.map { it.second }
            set(State(active = true, pieces = split.map { it.first }, source = "Téléphone"))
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
        if (pc) {
            runCatching { player?.pause() }
            set(s.copy(paused = true))
            return
        }
        tts?.stop()
        // resume at the word being said (or the start of the piece)
        set(s.copy(paused = true, wordStart = maxOf(s.wordStart, offset).coerceAtMost(s.piece.length)))
    }

    fun resume() {
        val s = _state.value
        if (!s.active || !s.paused) return
        if (pc) {
            val p = player
            if (p != null && playerIndex == s.index) { set(s.copy(paused = false)); runCatching { p.start() } } else playPc(s.index)
            return
        }
        play(s.index, if (s.wordStart >= 0) s.wordStart else 0)
    }

    fun togglePause() { if (_state.value.paused) resume() else pause() }

    /** ⏮ / ⏭: previous / next sentence (⏮ in the first second of a sentence goes one further back). */
    fun skip(by: Int) {
        val s = _state.value
        if (!s.active) return
        val target = (s.index + by).coerceIn(0, s.pieces.size - 1)
        if (s.paused) {
            if (pc) { player?.let { runCatching { it.stop() }; it.release() }; player = null; playerIndex = -1 }
            set(s.copy(index = target, wordStart = -1, wordEnd = -1))
        } else play(target, 0)
    }

    fun stop() {
        session = 0
        finish()
    }

    /** A voice offered in the Lecture tab: « Femme 1 · Canada ». */
    data class Choice(val voice: Voice, val label: String, val female: Boolean?)

    // Google text-to-speech voice codes (name « fr-ca-x-cab-local » → « cab ») and who speaks
    private val FEMALE = setOf("fra", "frc", "caa", "cac", "sfg", "iob", "iog", "tpc", "tpf", "gba", "gbc", "gbg", "aua", "auc",
        "ena", "enc", "cxa", "cxc")
    private val MALE = setOf("frb", "frd", "cab", "cad", "iol", "iom", "tpd", "gbb", "gbd", "rjs", "aub", "aud", "end", "ene",
        "cxb", "cxd")

    private fun gender(v: Voice): Boolean? {
        val name = v.name.lowercase()
        val code = name.substringAfter("-x-", "").substringBefore("-")
        if (code in FEMALE) return true
        if (code in MALE) return false
        Regex("smt([fm])\\d").find(name)?.let { return it.groupValues[1] == "f" }        // Samsung voices
        val f = v.features.orEmpty().joinToString(" ").lowercase()
        if ("female" in f) return true
        if ("male" in f) return false
        return null
    }

    private fun region(v: Voice) = when (v.locale.country.uppercase()) {
        "CA" -> "Canada"; "FR" -> "France"; "US" -> "États-Unis"; "GB" -> "Royaume-Uni"; "AU" -> "Australie"
        "IN" -> "Inde"; "BE" -> "Belgique"; "CH" -> "Suisse"; "" -> v.locale.language
        else -> v.locale.displayCountry
    }

    /**
     * Only high-quality voices, at most 3 women and 3 men per language (offline first, Canada first for French and
     * United States first for English); without known genders, the 6 best voices.
     */
    fun choices(all: List<Voice>, lang: Lang): List<Choice> {
        val code = if (lang == Lang.EN) "en" else "fr"
        val order = if (lang == Lang.EN) listOf("US", "CA", "GB", "AU", "IN") else listOf("CA", "FR", "BE", "CH")
        val usable = all.filter {
            it.locale.language == code && !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
        }
        val good = usable.filter { it.quality >= Voice.QUALITY_HIGH }.ifEmpty { usable }
            .sortedWith(compareBy({ order.indexOf(it.locale.country.uppercase()).let { i -> if (i < 0) 99 else i } },
                { it.isNetworkConnectionRequired }, { -it.quality }, { it.name }))
            // « …-local » and « …-network » are the same voice: keep one (the offline one, sorted first)
            .distinctBy { v -> v.name.lowercase().substringBeforeLast("-").ifEmpty { v.name } }
        val women = good.filter { gender(it) == true }.take(3)
        val men = good.filter { gender(it) == false }.take(3)
        fun label(v: Voice, who: String, n: Int) = "$who $n · ${region(v)}" + if (v.isNetworkConnectionRequired) " · en ligne" else ""
        if (women.isEmpty() && men.isEmpty()) return good.take(6).mapIndexed { i, v -> Choice(v, label(v, "Voix", i + 1), null) }
        return women.mapIndexed { i, v -> Choice(v, label(v, "Femme", i + 1), true) } +
            men.mapIndexed { i, v -> Choice(v, label(v, "Homme", i + 1), false) }
    }

    /** The voices to offer for a language (calls back on the main thread; empty if text-to-speech is missing). */
    fun voices(context: Context, lang: Lang, callback: (List<Choice>) -> Unit) {
        var answered = false
        engine(context) {
            answered = true
            callback(choices(runCatching { tts?.voices?.toList() }.getOrNull().orEmpty(), lang))
        }
        main.postDelayed({ if (!answered) callback(emptyList()) }, 5000)
    }
}
