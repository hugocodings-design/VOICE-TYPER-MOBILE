package com.hugocodings.voicetyper

import android.content.Context
import com.hugocodings.voicetyper.core.Lang
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Natural voices ON THE PHONE (no PC, no Internet once installed): Supertonic 3 through sherpa-onnx — the same model
 * as desktop Voice Typer's default reading voices and TalkTome's. One model speaks French and English; voices F1–F3
 * (sid 0–2) and M1–M3 (sid 5–7). The model (~123 Mo, official sherpa-onnx release on GitHub) is downloaded once
 * from the Lecture tab into filesDir/tts. Synthesis runs on the processor, one sentence at a time.
 */
object NaturalVoices {
    private const val FOLDER = "sherpa-onnx-supertonic-3-tts-int8-2026-05-11"
    private const val URL_MODEL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$FOLDER.tar.bz2"
    const val SIZE_MB = 123

    data class Voice(val sid: Int, val label: String, val female: Boolean)

    val VOICES = listOf(
        Voice(0, "Femme 1", true), Voice(1, "Femme 2", true), Voice(2, "Femme 3", true),
        Voice(5, "Homme 1", false), Voice(6, "Homme 2", false), Voice(7, "Homme 3", false),
    )

    private val lock = Mutex()
    private var tts: OfflineTts? = null

    private fun dir(context: Context) = File(context.filesDir, "tts/$FOLDER")
    fun installed(context: Context) = File(dir(context), ".complete").exists()

    /** Downloads and unpacks the model ([progress] 0–100). */
    suspend fun install(context: Context, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        val target = dir(context)
        val parent = target.parentFile!!.apply { mkdirs() }
        val archive = File(context.cacheDir, "$FOLDER.tar.bz2")
        val conn = URL(URL_MODEL).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000; conn.readTimeout = 60_000
        conn.setRequestProperty("User-Agent", "VoiceTyperMobile")
        try {
            if (conn.responseCode !in 200..299) throw IOException("téléchargement refusé (${conn.responseCode})")
            val total = conn.contentLengthLong
            var done = 0L
            conn.inputStream.use { input ->
                archive.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) progress((done * 90 / total).toInt())
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        // unpack (paths checked: nothing may land outside the voices folder)
        target.deleteRecursively()
        val base = parent.canonicalPath + File.separator
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered())).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                val out = File(parent, e.name)
                if (!out.canonicalPath.startsWith(base)) throw IOException("archive invalide")
                if (e.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs()
                out.outputStream().use { tar.copyTo(it) }
            }
        }
        archive.delete()
        if (!File(target, "vector_estimator.int8.onnx").exists()) throw IOException("modèle incomplet")
        File(target, ".complete").writeText("ok")
        progress(100)
    }

    fun remove(context: Context) {
        tts?.release(); tts = null
        dir(context).deleteRecursively()
    }

    private fun engine(context: Context): OfflineTts {
        tts?.let { return it }
        val d = dir(context).path
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = "$d/duration_predictor.int8.onnx",
                    textEncoder = "$d/text_encoder.int8.onnx",
                    vectorEstimator = "$d/vector_estimator.int8.onnx",
                    vocoder = "$d/vocoder.int8.onnx",
                    ttsJson = "$d/tts.json",
                    unicodeIndexer = "$d/unicode_indexer.bin",
                    voiceStyle = "$d/voice.bin",
                ),
                numThreads = 4,
                debug = false,
                provider = "cpu",
            ),
        )
        return OfflineTts(config = config).also { tts = it; DiagnosticLog.add("Voix naturelles chargées (Supertonic 3)") }
    }

    /** Why the natural voice could not read the last time (shown in the Lecture tab and the indicator). */
    @Volatile var lastError: String? = null
        private set

    /** Voices in the installed model (Supertonic 3 should have 10), or null if it cannot be loaded. */
    @Volatile var speakers: Int? = null
        private set

    /**
     * One sentence → a 16-bit WAV file. Any failure — including the native library not loading, which is an Error,
     * not an Exception — becomes an IOException with a readable reason, so the reading falls back instead of crashing.
     */
    suspend fun synthesize(context: Context, text: String, sid: Int, lang: Lang, speed: Float, out: File): File =
        withContext(Dispatchers.Default) {
            if (!installed(context)) throw IOException("voix naturelles non installées")
            lock.withLock {
                try {
                    val tts = engine(context)
                    val count = runCatching { tts.numSpeakers() }.getOrNull()
                    speakers = count
                    // a model with fewer voices than expected: stay inside it rather than always falling back to voice 0
                    val voice = if (count != null && count > 0 && sid >= count) sid % count else sid
                    val audio = tts.generateWithConfig(text,
                        GenerationConfig(sid = voice, speed = speed, extra = mapOf("lang" to lang.tag)))
                    if (audio.samples.isEmpty()) throw IOException("synthèse vide")
                    out.writeBytes(wav(audio.samples, audio.sampleRate))
                    lastError = null
                    out
                } catch (e: Throwable) {
                    val why = when (e) {
                        is UnsatisfiedLinkError -> "moteur de voix absent de l'app (${e.message?.take(80)})"
                        is IOException -> e.message ?: "erreur"
                        else -> "${e.javaClass.simpleName}: ${e.message?.take(120)}"
                    }
                    lastError = why
                    DiagnosticLog.add("Voix naturelle : $why")
                    throw IOException(why)
                }
            }
        }

    /** Frees the model's memory (≈ 300 Mo) when nothing has been read for a while. */
    fun release() { tts?.release(); tts = null }

    private fun wav(samples: FloatArray, rate: Int): ByteArray {
        val data = samples.size * 2
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(data)
        for (f in samples) b.putShort((f.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        return b.array()
    }
}
