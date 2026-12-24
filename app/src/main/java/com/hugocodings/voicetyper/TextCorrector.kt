package com.hugocodings.voicetyper

import android.content.Context
import com.hugocodings.voicetyper.core.Correction
import com.hugocodings.voicetyper.core.HomePc
import com.hugocodings.voicetyper.core.Lang
import com.hugocodings.voicetyper.core.Pipeline
import com.hugocodings.voicetyper.core.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * « Corriger mon texte » on the phone (desktop Voice Typer 0.21): the home PC's writing AI corrects each sentence
 * (Home Connections `/v1/correct`, only with the PC engine's address + key), core [Correction.check] keeps the real
 * corrections only, and the phone's spell checker adds the words both missed (proposed, not ticked). Without the PC,
 * only the spell checker. Texts are never logged.
 */
object TextCorrector {
    data class Found(val text: String, val changes: List<Correction.Change>, val lang: Lang, val note: String?)

    class TooLong : IOException("Texte trop long : sélectionnez au plus deux pages à corriger.")

    suspend fun find(context: Context, text: String, s: Settings): Found = withContext(Dispatchers.IO) {
        if (text.length > Correction.MAX_CHARS) throw TooLong()
        val lang = Pipeline.guessLang(text, s.language ?: Lang.FR)
        val spans = Correction.pieces(text)
        val sentences = spans.map { (a, b) -> text.substring(a, b) }
        val keep = s.vocabulary.flatMap { it.lowercase().split(Regex("\\s+")) }.filter { it.isNotEmpty() }.toSet()
        var corrected = sentences
        var note: String? = null
        if (sentences.isNotEmpty()) {
            if (HomePc.usesHome(s.pcAddress, s.pcKey)) {
                try {
                    corrected = PcEngine.correct(s.pcAddress, s.pcKey, sentences, lang.tag)
                    DiagnosticLog.add("Correction : ${sentences.size} phrases corrigées par le PC")
                } catch (e: IOException) {
                    note = "PC : ${e.message} — seul le correcteur orthographique du téléphone a vérifié le texte."
                    DiagnosticLog.add("Correction : PC indisponible (${e.message})")
                }
            } else {
                note = "Sans le PC (Home Connections, carte Moteur), seul le correcteur orthographique du téléphone vérifie le texte."
            }
        }
        val own = AndroidSpeller.open(context, lang)
        val other = AndroidSpeller.open(context, if (lang == Lang.FR) Lang.EN else Lang.FR)
        val changes = try {
            Correction.check(text, spans, corrected, lang, keep, own, other)
        } finally {
            own?.close(); other?.close()
        }
        if (own == null && note != null && corrected === sentences) {
            note = "Ni le PC ni un correcteur orthographique ne sont disponibles sur ce téléphone."
        }
        Found(text, changes, lang, note)
    }
}
