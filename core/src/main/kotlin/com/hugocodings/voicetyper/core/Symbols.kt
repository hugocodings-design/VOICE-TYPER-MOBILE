package com.hugocodings.voicetyper.core

/**
 * Symbols said out loud → the symbol: « a commercial » / « arobase » → "@", e-mail and web addresses put back
 * together ("jean point tremblay a commercial gmail point com" → "jean.tremblay@gmail.com"), « Jean tiret Pierre »
 * → "Jean-Pierre". Port of desktop `voice_typer/symbols.py`; keep both in step.
 *
 * Applied with the voice commands (same switch), BEFORE [VoiceCommands] (whose « virgule » / « point final » must not
 * touch an address). Only phrases that cannot be ordinary speech are replaced everywhere (« arobase »,
 * « esperluette », « barre oblique »…); « point », « souligné » only become symbols INSIDE an address.
 */
object Symbols {

    private enum class Attach { BOTH, NEXT, SPACE }

    private class Sym(val phrases: List<String>, val symbol: String, val attach: Attach)

    private val SYMBOLS = mapOf(
        Lang.FR to listOf(
            Sym(listOf("esperluette", "et commercial", "perluette"), "&", Attach.SPACE),
            Sym(listOf("barre oblique inversée", "barre oblique inverse", "antislash", "anti-slash", "barre inversée"), "\\", Attach.BOTH),
            Sym(listOf("barre oblique", "slash"), "/", Attach.BOTH),
            Sym(listOf("dièse", "hashtag", "carré dièse"), "#", Attach.NEXT),
            Sym(listOf("astérisque"), "*", Attach.SPACE),
            Sym(listOf("signe de dollar", "signe dollar", "symbole de dollar", "symbole dollar"), "$", Attach.SPACE),
            Sym(listOf("signe égal", "signe égale", "signe d'égalité"), "=", Attach.SPACE),
            Sym(listOf("signe plus"), "+", Attach.SPACE),
            Sym(listOf("tiret bas"), "_", Attach.BOTH),
        ),
        Lang.EN to listOf(
            Sym(listOf("ampersand"), "&", Attach.SPACE),
            Sym(listOf("backslash", "back slash"), "\\", Attach.BOTH),
            Sym(listOf("forward slash", "slash"), "/", Attach.BOTH),
            Sym(listOf("hashtag", "pound sign", "hash sign"), "#", Attach.NEXT),
            Sym(listOf("asterisk"), "*", Attach.SPACE),
            Sym(listOf("dollar sign"), "$", Attach.SPACE),
            Sym(listOf("equals sign", "equal sign"), "=", Attach.SPACE),
            Sym(listOf("plus sign"), "+", Attach.SPACE),
        ),
    )

    /** Separators that are symbols only inside an address. */
    private val SEP = mapOf(
        Lang.FR to linkedMapOf("point" to ".", "tiret" to "-", "trait d'union" to "-", "souligné" to "_",
            "soulignement" to "_", "tiret bas" to "_", "underscore" to "_", "barre de soulignement" to "_"),
        Lang.EN to linkedMapOf("dot" to ".", "period" to ".", "point" to ".", "dash" to "-", "hyphen" to "-",
            "underscore" to "_"),
    )

    val TLDS = setOf("com", "ca", "net", "org", "fr", "io", "info", "gouv", "gov", "edu", "be", "ch", "us", "uk", "co",
        "biz", "quebec", "app", "dev", "ai", "me", "tv")

    /** Words that never start an address (« c'est le point… »), so a chain does not swallow the sentence before it. */
    private val STOP = setOf(
        "le", "la", "les", "l", "un", "une", "des", "de", "du", "d", "au", "aux", "à", "a", "et", "ou", "est", "c'est",
        "mon", "ma", "mes", "ton", "ta", "son", "sa", "notre", "votre", "leur", "ce", "cet", "cette", "ces", "en",
        "sur", "par", "pour", "avec", "dans", "je", "tu", "il", "elle", "on", "nous", "vous", "ils", "elles", "qui",
        "que", "quoi", "the", "an", "is", "my", "your", "our", "his", "her", "their", "to", "of", "and", "or", "at",
        "in", "for", "with", "it", "this", "that", "me", "us", "email", "courriel", "adresse", "address",
        "site", "website", "web", "écrire", "write", "ici", "here", "voici", "c", "s",
    )

    /** « point final », « point virgule », « point d'interrogation »… are voice commands, not part of an address. */
    private val COMMAND_AFTER_POINT = setOf("final", "virgule", "d", "d'interrogation", "d'exclamation", "à", "a", "de",
        "par", "du", "important", "de vue")

    // \w, \b and case folding must cover accented letters, like Python's re. On the JVM (tests) that takes (?U)
    // (UNICODE_CHARACTER_CLASS). Android's regex engine (ICU) REJECTS (?U) — PatternSyntaxException "Invalid value
    // for match mode flags" in this object's init, which crashed the accessibility service (0.10.4: bubble dead,
    // « Bulle » never checked) — but its \w and \b are already Unicode, and (?u) gives Unicode case folding.
    private val UNICODE_CLASS = runCatching { Regex("(?U)\\w") }.isSuccess
    private val U = if (UNICODE_CLASS) "(?U)" else ""
    private val IU = when {
        UNICODE_CLASS -> "(?iU)"
        runCatching { Regex("(?iu)\\w") }.isSuccess -> "(?iu)"
        else -> "(?i)" // ICU folds case with Unicode rules anyway
    }

    private fun esc(s: String) = buildString { for (c in s) { if (c in "\\.[]{}()*+?^$|-") append('\\'); append(c) } }

    private fun words(phrase: String): String =
        phrase.split(Regex("[\\s\\-]+")).joinToString("[\\s\\-]+") { esc(it).replace("'", "['’]") }

    private fun alt(phrases: List<String>): String = phrases.sortedByDescending { it.length }.joinToString("|") { words(it) }

    private fun langs(language: Lang?): List<Lang> = if (language != null) listOf(language) else listOf(Lang.FR, Lang.EN)

    // how recognizers write "@" when they hear it (« A. Commercial », « à robas », « arroba »…)
    private const val AT_FR = "[aà]\\.?[ \\t-]*commerciale?|at[ \\t]+commercial|[aà][ \\t-]?r{1,2}obas?e?z?|" +
        "arr?oba(?:s|se|z)?|arr?obase|@"
    private const val AT_EN = "at[ \\t]+(?:sign|symbol)|commercial[ \\t]+at|@"
    private val WWW = Regex(IU + "\\b(?:w[ \\t.]{0,2}w[ \\t.]{0,2}w|double[ \\t-]?v[ \\t-]+double[ \\t-]?v[ \\t-]+double[ \\t-]?v|" +
        "triple[ \\t-]?w|trois[ \\t]+w|3[ \\t]*w)\\b")
    private val EN_AT_WORD = Regex(IU + "(?<=\\w)[ \\t]+at[ \\t]+(?=[\\w-]+(?:\\.[a-z]|[ \\t,]+(?:dot|point)[ \\t,]+\\w))")

    private fun replaceSymbols(text: String, lang: Lang): String {
        val at = if (lang == Lang.FR) AT_FR else AT_EN
        // recognizers put commas / periods around what they hear as a separate word: « jean, A. Commercial, gmail »
        var t = Regex(IU + "[ \\t]*[,.]?[ \\t]*(?<![\\w@])(?:$at)(?!\\w)[ \\t]*(?:[,.](?=[ \\t]*\\w))?[ \\t]*")
            .replace(text) { " @ " }
        if (lang == Lang.EN) t = EN_AT_WORD.replace(t) { " @ " }   // "john at gmail dot com": "at" only before a domain
        t = WWW.replace(t) { "www" }
        for (s in SYMBOLS.getValue(lang)) {
            val pat = if (s.attach == Attach.BOTH) "[ \\t]*[,.]?[ \\t]*\\b(?:${alt(s.phrases)})\\b[ \\t]*[,.]?[ \\t]*"
            else "[ \\t]*\\b(?:${alt(s.phrases)})\\b[ \\t]*"
            val rep = if (s.attach == Attach.NEXT) " " + s.symbol else " " + s.symbol + " "
            t = Regex(IU + pat).replace(t) { rep }
        }
        return t
    }

    // ---- putting an address back together ----------------------------------------------------------------------
    private val TOKEN = Regex(U + "(\\s*)(\\w+(?:[.\\-_]\\w+)*|.)")

    /** (spaces before, token): words keep inner dots / hyphens ("gmail.com", "marie-eve"); every other character
     *  is its own token. Joining space + token gives the text back unchanged. */
    private fun tokens(text: String): List<Pair<String, String>> {
        val out = TOKEN.findAll(text).map { it.groupValues[1] to it.groupValues[2] }.toMutableList()
        val used = out.sumOf { it.first.length + it.second.length }
        if (used < text.length) out += text.substring(used) to ""
        return out
    }

    private fun isWord(tok: String) = tok.isNotEmpty() && (tok[0].isLetterOrDigit() || tok[0] == '_')

    private fun skipCommas(toks: List<Pair<String, String>>, from: Int): Int {
        var j = from
        while (j < toks.size && toks[j].second == ",") j++
        return j
    }

    /** Separator at toks[j] → (symbol, index after it). Spoken (« point », « tiret bas »), or typed by the recognizer. */
    private fun sep(toks: List<Pair<String, String>>, j: Int, seps: Map<String, String>): Pair<String, Int>? {
        val tok = if (j < toks.size) toks[j].second else ""
        if (tok in setOf("@", "/", ".", "-", "_")) return tok to j + 1
        for ((phrase, sym) in seps.entries.sortedByDescending { it.key.length }) {
            val ws = phrase.split(Regex("[\\s\\-']+")).filter { it.isNotEmpty() }
            var k = j
            var ok = true
            for (w in ws) {
                while (k < toks.size && toks[k].second in setOf("'", "’", "-")) k++
                if (k >= toks.size || toks[k].second.lowercase() != w) { ok = false; break }
                k++
            }
            if (ok) return sym to k
        }
        return null
    }

    private fun domainOk(text: String): Boolean {
        val host = text.split("/")[0].split("@").last()
        val labels = host.split(".").filter { it.isNotEmpty() }
        return labels.size >= 2 && (labels.last().lowercase() in TLDS || labels[0].lowercase() == "www")
    }

    /** An address starting at toks[i] → (text, index after it), or null. */
    private fun chain(toks: List<Pair<String, String>>, i: Int, seps: Map<String, String>): Pair<String, Int>? {
        val parts = mutableListOf(toks[i].second)
        var hasAt = "@" in parts[0]
        val www = parts[0].lowercase().startsWith("www")
        var j = i + 1
        var nTokens = 1
        while (true) {
            val k = skipCommas(toks, j)
            val (sym, after) = sep(toks, k, seps) ?: break
            val k2 = skipCommas(toks, after)
            if (k2 >= toks.size || !isWord(toks[k2].second)) break
            val name = toks[k2].second
            val joined = parts.joinToString("")
            if (sym == "@" && hasAt) break
            if (sym == "/" && !domainOk(joined)) break
            if (sym in setOf(".", "-", "_") && name.lowercase().replace("’", "'") in COMMAND_AFTER_POINT) break
            if (sym == "." && toks[k].second == "." &&
                !(name in TLDS || www || (hasAt && "." !in joined.split("@").last()))) break  // a sentence end
            if (toks[k].second in setOf("-", "_") && toks[k].first.isNotEmpty()) break   // a dash typed between words
            parts += listOf(sym, name)
            hasAt = hasAt || sym == "@"
            j = k2 + 1
            nTokens++
        }
        val text = parts.joinToString("")
        if (nTokens < 2 || !domainOk(text) || (hasAt && "." !in text.split("@").last().split("/")[0])) return null
        val slash = text.indexOf('/')
        val fixed = if (slash < 0) text.lowercase() else text.substring(0, slash).lowercase() + text.substring(slash)
        return fixed to j
    }

    private val MENTION = Regex(U + "(?<![\\w@])@[ \\t]+(?=[A-ZÀ-Ý])")
    private val SLASHES = Regex(U + "(?<=\\w)[ \\t]*([/\\\\])[ \\t]*(?=\\w)")
    private val UNDERSCORE = Regex(U + "(?<=\\w)[ \\t]+_[ \\t]+(?=\\w)")

    private fun assemble(text: String, lang: Lang): String {
        val seps = SEP.getValue(lang)
        val toks = tokens(text)
        val out = StringBuilder()
        var i = 0
        while (i < toks.size) {
            val (space, tok) = toks[i]
            if (isWord(tok) && (tok.lowercase() !in STOP || tok.lowercase() == "www")) {
                val found = chain(toks, i, seps)
                if (found != null) {
                    out.append(space).append(found.first)
                    i = found.second
                    continue
                }
            }
            out.append(space).append(tok)
            i++
        }
        var t = MENTION.replace(out.toString()) { "@" }                 // « arobase Marie » → "@Marie"
        t = SLASHES.replace(t) { it.groupValues[1] }                    // « 2024 barre oblique 15 » → "2024/15"
        return UNDERSCORE.replace(t) { "_" }
    }

    // ---- « tiret » / « trait d'union » outside an address ------------------------------------------------------
    private val HYPHEN_WORDS = mapOf(Lang.FR to listOf("trait d'union", "tiret"), Lang.EN to listOf("hyphen"))
    // a voice command (applied after us) ends right before: « à la ligne tiret » = list item, « virgule tiret » = " - "
    private val LINE_COMMANDS = setOf("ligne", "paragraphe", "line", "paragraph")
    private val OTHER_COMMANDS = setOf("virgule", "point", "points", "exclamation", "interrogation", "comma", "period", "colon")
    private val ARTICLES = mapOf(
        Lang.FR to setOf("le", "un", "du", "au", "ce", "des", "les", "ces", "mon", "ton", "son"),
        Lang.EN to setOf("the", "a", "an", "this", "that"),
    )
    private val PREV_WORD = Regex(U + "([\\w'’]+)[ \\t]*[,.]?[ \\t]*\\z")
    private val LINE_START = Regex("(?:\\A|\\n)[ \\t]*\\z")
    private val NEXT_WORD = Regex(U + "\\A[ \\t]*[,.]?[ \\t]*(?=\\w)")
    private val LEADING_SPACES = Regex("\\A[ \\t]*")

    /** « Jean tiret Pierre » → Jean-Pierre, « porte trait d'union monnaie » → porte-monnaie, « tiret » at the start
     *  of a line → "- " (list), « un tiret » / « le tiret » (the word itself) is left alone. */
    private fun hyphens(input: String, lang: Lang): String {
        val w = alt(HYPHEN_WORDS.getValue(lang))
        // recognizers often glue the word to its neighbours: « Jean-tiret-Pierre », « porte-trait-d'union-monnaie »
        var text = Regex(IU + "(?<=\\w)[-‐]((?:$w))(?=[-‐]\\w|(?![\\w'’-]))").replace(input) { " " + it.groupValues[1] }
        text = Regex(IU + "(?<![\\w'’-])((?:$w))[-‐](?=\\w)(?!bas\\b)").replace(text) { it.groupValues[1] + " " }
        val pat = Regex(IU + "(?<![\\w'’-])(?:$w)(?![\\w'’-])(?![ \\t,.]+bas\\b)")
        val out = StringBuilder()
        var last = 0
        for (m in pat.findAll(text)) {
            val start = m.range.first
            val end = m.range.last + 1
            val before = if (start >= last) text.substring(last, start) else ""
            val after = text.substring(end)
            val prev = PREV_WORD.find(before)?.groups?.get(1)
            val prevWord = prev?.value?.lowercase()
            val prevEnd = prev?.range?.last?.plus(1) ?: 0
            val lineStart = LINE_START.containsMatchIn(before)
            val nxt = NEXT_WORD.find(after)?.value
            if (lineStart || (prevWord != null && prevWord in LINE_COMMANDS)) {   // « à la ligne tiret pain »
                out.append(if (lineStart) before else before.substring(0, prevEnd) + " ")
                out.append("- ")
                last = end + (nxt?.length ?: LEADING_SPACES.find(after)!!.value.length)
                continue
            }
            if (prevWord != null && prevWord in ARTICLES.getValue(lang)) continue  // « ajoute un tiret »: keep the word
            if (prevWord != null && prevWord in OTHER_COMMANDS) {   // « virgule tiret »: the command stays readable
                out.append(before.substring(0, prevEnd))
                out.append(" -" + if (nxt != null) " " else "")
                last = end + (nxt?.length ?: 0)
                continue
            }
            if (prev != null) {   // between two words, or at the end: « … tiret » → "…-"
                out.append(before.substring(0, prevEnd))
                out.append("-")
                last = end + (nxt?.length ?: 0)
            }
        }
        out.append(text.substring(last))
        return out.toString()
    }

    private val SPACES = Regex("[ \\t]{2,}")
    private val SPACE_BEFORE_PUNCT = Regex("[ \\t]+([,.])(?=\\s|$)")

    /** Spoken symbols → symbols, spoken addresses → addresses. [language] null (auto) tries French then English. */
    fun apply(text: String, language: Lang?): String {
        if (text.isEmpty()) return text
        var t = text
        for (lang in langs(language)) {
            t = replaceSymbols(t, lang)
            t = assemble(t, lang)
            t = hyphens(t, lang)
        }
        t = SPACES.replace(t, " ")
        t = SPACE_BEFORE_PUNCT.replace(t) { it.groupValues[1] }
        return t.trim(' ', '\t')
    }

    /** Rows for the voice-commands card (what to say → what you get). */
    fun reference(lang: Lang): List<Pair<String, String>> = if (lang == Lang.FR) listOf(
        "« a commercial » / « arobase »" to "@",
        "« jean point tremblay a commercial gmail point com »" to "jean.tremblay@gmail.com",
        "« exemple point com » · « tiret » / « souligné » dans une adresse" to "exemple.com · - _",
        "« Jean tiret Pierre » · « porte trait d'union monnaie »" to "Jean-Pierre · porte-monnaie",
        "« esperluette » / « barre oblique » / « dièse » / « astérisque »" to "& / # *",
    ) else listOf(
        "\"at sign\" (or \"at\" before a domain)" to "@",
        "\"john dot smith at gmail dot com\"" to "john.smith@gmail.com",
        "\"example dot com\" · \"dash\" / \"underscore\" in an address" to "example.com · - _",
        "\"well hyphen known\"" to "well-known",
        "\"ampersand\" / \"slash\" / \"hashtag\" / \"asterisk\"" to "& / # *",
    )
}
