package com.hugocodings.voicetyper.core

import java.text.Normalizer

/**
 * Correcting a text that is already written: the mistakes only, never the wording. Port of desktop Voice Typer
 * `correction.py` (« Corriger mon texte », 0.21), same rules and tests.
 *
 * The home PC's writing AI (Home Connections `POST /v1/correct`) proposes a corrected copy of each sentence;
 * [compare] turns the differences into small changes and [plausible] keeps only those that look like a correction
 * (spelling, agreement, a homophone, punctuation). Anything else — another word, a sentence added, a number or a
 * name changed — is dropped. The phone's spell checker ([Speller]) has a say on every word and adds those the AI
 * missed (proposed, not ticked). Texts are never logged.
 *
 * No `(?U)` in these regexes (Android's ICU refuses it): letters and digits are written as `\p{L}\p{M}\p{N}`.
 */
object Correction {
    const val MAX_CHARS = 6000   // about two pages: beyond, the user selects the part to correct
    const val MAX_PIECE = 400

    data class Change(
        val start: Int,
        val end: Int,
        val old: String,
        val new: String,
        var sure: Boolean = true,      // false: only the spell checker thinks so → proposed, not ticked
        var unknown: String = "",      // the word no dictionary knows
        val options: List<String> = emptyList(),
    )

    /** The phone's spell checker: misspelled spans of a text, suggestions for a word. */
    interface Speller {
        fun errors(text: String): List<Pair<Int, Int>>
        fun suggest(word: String): List<String>
    }

    private const val AL = "\\p{L}\\p{M}\\p{N}"
    private val TOKEN = Regex("(?:https?://|www\\.)\\S+|\\S+@\\S+|[$AL]+(?:[.,:]\\p{N}+)*|\\s+|.", RegexOption.DOT_MATCHES_ALL)
    private val WORD = Regex("[\\p{L}\\p{M}]")
    private val WORDS = Regex("[$AL]+(?:['’][$AL]+)*")
    private val LINE = Regex("[^\\r\\n\\u000b\\u0007]+")
    private val LEAD = Regex("^[\\s>\\-–—*•▪◦·]*(?:\\p{N}{1,2}[.)]\\s+)?")
    private val PART = Regex(".+?(?:[.!?…]+[»\"”’)]*(?=\\s+[A-ZÀ-Ý«\"“0-9])|$)")
    private val SYMBOLS = Regex("[$€£%#&*+=/@]")

    private val CLOSED = mapOf(
        Lang.FR to ("a à as ai ait ont on sont son est et ait es ce se ceux ces ses c s d l m n t j qu y ou où la là l'a les leur " +
            "leurs mes mais met de des du dès au aux un une le en ne pas que qui quel quelle qu'elle peu peut peux ni si " +
            "s'y sa ça été était"),
        Lang.EN to ("a an the to too two of off is are was were be been has have had do does did its it's it their there they're " +
            "your you're then than in on at for and or that this these those who whom not no will would can could"),
    ).mapValues { it.value.split(" ").toSet() }

    /** Mistakes a small model prefers to rephrase. */
    private val RULES = mapOf(
        Lang.FR to listOf(
            Regex("\\b([Ee]st) ce (?=qu)") to "$1-ce ",
            Regex("\\bsi[ -](?=joints?\\b)") to "ci-",
            Regex("\\bSi[ -](?=joints?\\b)") to "Ci-",
        ),
        Lang.EN to listOf(Regex("\\b([Aa])lot(?= of\\b)") to "$1 lot"),
    )

    /** Sentences to correct one by one (line ends, indents and bullets are never given to the AI). */
    fun pieces(text: String): List<Pair<Int, Int>> {
        val found = mutableListOf<Pair<Int, Int>>()
        for (line in LINE.findAll(text)) {
            val body = line.value
            val lead = LEAD.find(body)?.range?.let { it.last + 1 } ?: 0
            val a = line.range.first + lead
            for (part in PART.findAll(body.substring(lead))) {
                var s = a + part.range.first
                var e = a + part.range.last + 1
                while (s < e && text[s].isWhitespace()) s++
                while (e > s && text[e - 1].isWhitespace()) e--
                while (e - s > MAX_PIECE) {
                    var cut = text.lastIndexOf(' ', s + MAX_PIECE - 1).let { if (it >= s) it else -1 }
                    cut = if (cut > s) cut else s + MAX_PIECE
                    found += s to cut
                    s = cut + 1
                }
                if (WORD.containsMatchIn(text.substring(s, e))) found += s to e
            }
        }
        return found
    }

    private fun plain(word: String): String {
        val n = Normalizer.normalize(word.lowercase().replace("œ", "oe").replace("æ", "ae"), Normalizer.Form.NFD)
        return n.filter { it.isLetterOrDigit() }
    }

    private fun digits(text: String) = text.filter { it.isDigit() }
    private fun words(text: String) = WORDS.findAll(text).map { it.value }.toList()
    private fun isUpperWord(w: String) = w.any { it.isLetter() } && w.filter { it.isLetter() }.all { it.isUpperCase() }

    /** Is « old → new » a correction, not another way to say it? */
    fun plausible(old: String, new: String, lang: Lang, first: Boolean = false, keep: Set<String> = emptySet(),
                  misspelled: Boolean = false): Boolean {
        if (old == new || digits(old) != digits(new) || "@" in old + new || "://" in old + new) return false
        val before = words(old)
        val after = words(new)
        if (before.any { it.lowercase() in keep && it !in after }) return false
        if (before.isEmpty() && after.isEmpty() && old.trim() == new.trim()) return false
        if (before.isEmpty() && after.isEmpty()) {          // punctuation
            val o = old.trim()
            return new.trim().length <= 2 && !SYMBOLS.containsMatchIn(old + new) &&
                !(o.isNotEmpty() && new.trim().isEmpty() && "()[]«»\"“”".contains(o))
        }
        val closed = CLOSED.getValue(lang)
        fun small(ws: List<String>) = ws.map { it.lowercase().replace("’", "'") }
            .all { w -> w in closed || w.split("'").all { it in closed } }

        if (before.isEmpty()) return after.size == 1 && small(after)
        if (after.isEmpty()) return before.size == 1 && small(before)
        if (kotlin.math.abs(before.size - after.size) > 2 || maxOf(before.size, after.size) > 6) return false
        val a = before.joinToString("") { plain(it) }
        val b = after.joinToString("") { plain(it) }
        if (first && before[0][0].isUpperCase() && after[0][0].isLowerCase()) return false
        if (a == b) {                                       // accents, capitals, hyphens, spaces
            val names = before.filter { it[0].isUpperCase() }
            if (names.isNotEmpty() && !first && after.any { it[0].isLowerCase() } && old.lowercase() == new.lowercase()) return false
            return !before.all { isUpperWord(it) && it.length > 1 } || old.lowercase() != new.lowercase()
        }
        if (small(before) && small(after)) return true
        if (before[0][0].isUpperCase() && !first && before[0].lowercase() !in closed) return false   // a name
        if (a.isEmpty() || b.isEmpty()) return false
        val ratio = SequenceMatcher.ofStrings(a, b).ratio()
        if ((a.take(2) == b.take(2) && maxOf(a.length, b.length) <= 8) || (misspelled && a[0] == b[0])) return ratio >= 0.35
        return (ratio >= (if (minOf(a.length, b.length) > 3) 0.6 else 0.5) && a[0] == b[0]) || ratio >= 0.8
    }

    private fun tokens(s: String) = TOKEN.findAll(s).map { it.value }.toList()

    /** The acceptable changes between text[start:end] and its corrected copy. */
    fun compare(text: String, start: Int, corrected: String, end: Int, lang: Lang, keep: Set<String> = emptySet(),
                misspelled: (String) -> Boolean = { false }): List<Change> {
        val old = tokens(text.substring(start, end))
        val new = tokens(corrected.trim())
        val places = ArrayList<Int>(old.size + 1)
        var at = start
        for (t in old) { places += at; at += t.length }
        places += at

        val merged = SequenceMatcher(old, new).opcodes().map { op ->
            val glue = op.tag == "equal" && op.i2 - op.i1 == 1 && old[op.i1] in setOf(" ", "'", "’") &&
                !(op.i1 == 0 && op.i2 == old.size)
            arrayOf<Any>(if (glue) "glue" else op.tag, op.i1, op.i2, op.j1, op.j2)
        }.toMutableList()
        // « l' » + « a » … : changes around a lone space or apostrophe go together
        val out = mutableListOf<Array<Any>>()
        for ((i, m) in merged.withIndex()) {
            if (m[0] == "glue") {
                val joined = i > 0 && i < merged.size - 1 && old[m[1] as Int] in setOf("'", "’")
                m[0] = if (joined) "replace" else "equal"
            }
            if (m[0] != "equal" && out.isNotEmpty() && out.last()[0] != "equal") {
                out.last()[2] = m[2]; out.last()[4] = m[4]
            } else out += m
        }

        val found = mutableListOf<Change>()
        val reworded = mutableListOf<Int>()                 // where the AI added or dropped words on its own
        for (m in out) {
            val tag = m[0] as String
            if (tag == "equal") continue
            var a = m[1] as Int; var b = m[2] as Int; var c = m[3] as Int; var d = m[4] as Int
            val spot = places[a]
            if (a == b) {                                   // an insertion takes a neighbour along
                if (a > 0 && !old[a - 1].isBlank()) { a -= 1; c -= 1 }
                else if (b < old.size) { b += 1; d += 1 }
                else if (a > 0) { a -= 1; c -= 1 }
            }
            val first = !WORD.containsMatchIn(old.subList(0, a).joinToString(""))
            val before = old.subList(a, b).joinToString("")
            var after = new.subList(maxOf(c, 0), minOf(d, new.size)).joinToString("")
            var core = before to after
            if (tag == "insert") core = "" to after.replaceFirst(before, "")
            if (after.lowercase() in setOf("cela", "cella") && before.lowercase() in setOf("sa", "ca")) {  // right mistake, stiffer word
                after = if (before[0].isUpperCase()) "Ça" else "ça"
                core = before to after
            }
            if (plausible(core.first, core.second, lang, first, keep, misspelled(before))) {
                found += Change(places[a], places[b], before, after)
            } else if (words(core.first).size != words(core.second).size) reworded += spot
        }
        for (ch in found) {                                 // half of another wording is often a new mistake: not ticked
            if (reworded.any { r -> words(text.substring(minOf(ch.end, r), maxOf(ch.start, r))).size <= 2 }) ch.sure = false
        }
        return found
    }

    private val TAIL_WORD = Regex("[\\p{L}\\p{M}\\p{N}_'’]*$")
    private val HEAD_WORD = Regex("^[\\p{L}\\p{M}\\p{N}_'’]*")
    private val IN_ADDRESS = Regex("[/@_\\\\]|\\.[\\p{L}\\p{N}_]")

    /**
     * All the changes to propose, in the order of the text. [other]: the speller of the other language (an English
     * word in a French e-mail is not a mistake).
     */
    fun check(text: String, spans: List<Pair<Int, Int>>, corrected: List<String>, lang: Lang, keep: Set<String> = emptySet(),
              speller: Speller? = null, other: Speller? = null): List<Change> {
        val misspelled: (String) -> Boolean = if (speller != null) { t -> speller.errors(t).isNotEmpty() } else { _ -> false }
        val changes = mutableListOf<Change>()
        for ((span, new) in spans.zip(corrected)) {
            val (a, b) = span
            val found = compare(text, a, new, b, lang, keep, misspelled).toMutableList()
            for ((wrong, right) in RULES.getValue(lang)) {
                for (m in wrong.findAll(text.substring(0, b), a)) {
                    val ms = m.range.first; val me = m.range.last + 1
                    if (found.none { it.start < me && ms < it.end }) {
                        found += Change(ms, me, m.value, right.replace("$1", m.groupValues.getOrElse(1) { "" }))
                    }
                }
            }
            changes += found.sortedBy { it.start }
        }
        if (speller == null) return changes
        val kept = mutableListOf<Change>()
        for (ch in changes) {
            // judged as whole words: « doesn » alone does not exist, « doesn't » does
            val before = TAIL_WORD.find(text.substring(0, ch.start))?.value.orEmpty()
            val after = HEAD_WORD.find(text.substring(ch.end))?.value.orEmpty()
            val oldW = before + ch.old + after
            val newW = before + ch.new + after
            val oldBad = speller.errors(oldW)
            if (speller.errors(newW).isNotEmpty() && oldBad.isEmpty()) continue   // the AI would write a word that does not exist
            if (oldBad.isNotEmpty()) ch.unknown = unknown(oldW, oldBad)
            kept += ch
        }
        for ((a, b) in spans) {
            for ((s0, e0) in speller.errors(text.substring(a, b))) {
                val s = a + s0; val e = a + e0
                val word = text.substring(s, e)
                if (word.lowercase() in keep || !WORD.containsMatchIn(word) || word.any { it.isDigit() } ||
                    kept.any { it.start < e && s < it.end } || "@" in text.substring(maxOf(a, s - 1), minOf(e + 1, text.length))) continue
                val around = text.substring(maxOf(a, s - 1), s) + text.substring(e, minOf(b, e + 2))
                if (IN_ADDRESS.containsMatchIn(around)) continue        // inside an address
                if (other != null && other.errors(word).isEmpty()) continue
                if ("-" in word && word.split("-").all { it.length > 1 && speller.errors(it).isEmpty() }) continue  // « appelez-moi »
                val options = speller.suggest(word)
                kept += Change(s, e, word, options.firstOrNull() ?: word, sure = false, unknown = word, options = options)
            }
        }
        return kept.sortedBy { it.start }
    }

    private fun unknown(old: String, spots: List<Pair<Int, Int>>): String {
        val ws = spots.map { (a, b) -> old.substring(a, b) }
        return if (ws.size == 1 && ws[0].length > 2) ws[0] else ""
    }

    fun apply(text: String, changes: List<Change>): String {
        var t = text
        for (ch in changes.sortedByDescending { it.start }) t = t.substring(0, ch.start) + ch.new + t.substring(ch.end)
        return t
    }

    /** What stands before and after the words, on one line and cut at a space (desktop `gui/review.around`). */
    fun around(text: String, start: Int, end: Int, size: Int = CONTEXT): Pair<String, String> {
        fun squash(t: String) = t.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        var before = squash(text.substring(maxOf(0, start - size - 12), start).split("\n").last().split("\r").last())
        val next = text.getOrNull(end)
        var after = if (next == null || next == '\r' || next == '\n') "" else
            squash(text.substring(end, minOf(text.length, end + size + 12)).lines().first())
        if (before.length > size) before = "…" + before.takeLast(size).substringAfter(' ', "")
        if (after.length > size) after = after.take(size).substringBeforeLast(' ', "") + "…"
        val space = if (start > 0 && text[start - 1].isWhitespace()) " " else ""
        val gap = if (next != null && next.isWhitespace()) " " else ""
        return (before + space) to (gap + after)
    }

    const val CONTEXT = 26
}
