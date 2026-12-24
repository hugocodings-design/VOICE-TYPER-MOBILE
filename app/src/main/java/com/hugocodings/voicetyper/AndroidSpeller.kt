package com.hugocodings.voicetyper

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import com.hugocodings.voicetyper.core.Correction
import com.hugocodings.voicetyper.core.Lang
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The phone's spell checker (Samsung / Gboard dictionary) as a [Correction.Speller], like the Windows spell checker
 * in desktop « Corriger mon texte ». Calls block (use from a background thread): the session answers on its own
 * thread. Null when the phone has no spell checker for that language.
 */
class AndroidSpeller private constructor(private val session: SpellCheckerSession, private val thread: HandlerThread,
                                         private val box: Box) : Correction.Speller, AutoCloseable {

    class Box {
        @Volatile var latch = CountDownLatch(1)
        @Volatile var sentences: Array<SentenceSuggestionsInfo>? = null
        @Volatile var words: Array<SuggestionsInfo>? = null
    }

    private fun ask(block: () -> Unit): Boolean {
        box.latch = CountDownLatch(1); box.sentences = null; box.words = null
        block()
        return box.latch.await(4, TimeUnit.SECONDS)
    }

    override fun errors(text: String): List<Pair<Int, Int>> {
        if (text.isBlank()) return emptyList()
        if (!ask { session.getSentenceSuggestions(arrayOf(TextInfo(text)), 3) }) return emptyList()
        val out = mutableListOf<Pair<Int, Int>>()
        for (info in box.sentences.orEmpty()) {
            for (i in 0 until info.suggestionsCount) {
                val attrs = info.getSuggestionsInfoAt(i).suggestionsAttributes
                val typo = attrs and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO != 0 &&
                    attrs and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY == 0
                if (typo) {
                    val s = info.getOffsetAt(i); val e = s + info.getLengthAt(i)
                    if (s >= 0 && e <= text.length && e > s) out += s to e
                }
            }
        }
        return out
    }

    override fun suggest(word: String): List<String> {
        if (!ask { session.getSentenceSuggestions(arrayOf(TextInfo(word)), 5) }) return emptyList()
        val info = box.sentences?.firstOrNull() ?: return emptyList()
        if (info.suggestionsCount == 0) return emptyList()
        val s = info.getSuggestionsInfoAt(0)
        return (0 until s.suggestionsCount).map { s.getSuggestionAt(it) }.filter { it.isNotBlank() && it != word }
    }

    override fun close() {
        runCatching { session.close() }
        thread.quitSafely()
    }

    companion object {
        fun open(context: Context, lang: Lang): AndroidSpeller? {
            val tsm = context.getSystemService(TextServicesManager::class.java) ?: return null
            val thread = HandlerThread("vt-speller").apply { start() }
            val box = Box()
            val ready = CountDownLatch(1)
            var session: SpellCheckerSession? = null
            Handler(thread.looper).post {
                val locale = if (lang == Lang.EN) Locale.US else Locale.CANADA_FRENCH
                session = runCatching {
                    tsm.newSpellCheckerSession(null, locale, object : SpellCheckerSession.SpellCheckerSessionListener {
                        override fun onGetSuggestions(results: Array<SuggestionsInfo>?) { box.words = results; box.latch.countDown() }
                        override fun onGetSentenceSuggestions(results: Array<SentenceSuggestionsInfo>?) {
                            box.sentences = results; box.latch.countDown()
                        }
                    }, false)
                }.getOrNull()
                ready.countDown()
            }
            ready.await(3, TimeUnit.SECONDS)
            val s = session ?: run { thread.quitSafely(); return null }
            return AndroidSpeller(s, thread, box)
        }
    }
}
