package com.hugocodings.voicetyper.core

/**
 * What to say when reading a text aloud: port of desktop Voice Typer `reader.clean` / `reader.split` (0.21).
 * A link becomes its site name, bullets and formatting signs are dropped, lines cut by the page width (PDF, e-mails)
 * are joined, then the text is cut into sentences (long ones at a comma or a space) so the first one starts quickly
 * and « Arrêter » is immediate. The text is only kept in memory while it is read.
 */
object ReadAloudText {
    const val MAX_CHARS = 240

    private val URL = Regex("(?:https?://|www\\.)([^\\s/<>()\"]+)[^\\s<>()\"]*", RegexOption.IGNORE_CASE)
    private val ABBREVIATION = Regex("(?:^|[\\s(])(?:M|MM|Mr|Mrs|Ms|Mme|Mlle|Dr|Me|St|Ste|No|no|ex|etc|p|vs|e\\.g|i\\.e|[A-Z])\\.$")
    private val SENTENCE_END = Regex("(?<=[.!?…])[»\"”)]*\\s+(?=[^\\s.!?…»])")
    private val BULLET = Regex("^\\s*(?:[-*•▪◦‣–—>#]+\\s+)")
    private val FORMATTING = Regex("[*_`~|#<>\\\\]+")
    private val EMOJI = Regex("[\\x{1F000}-\\x{1FAFF}\\u2600-\\u27BF\\uFE0F\\u200B-\\u200F]")
    private val SPACES = Regex("\\s+")
    private val HAS_WORD = Regex("[\\p{L}\\p{N}]")

    fun clean(input: String): String {
        var text = input.replace("\r\n", "\n").replace("\r", "\n").replace("\u00ad", "").replace("\ufeff", "")
        text = Regex("[\\u0002\\uFFFE]\\n?").replace(text, "")
        text = Regex("(?<=[\\p{L}\\p{M}])-\\n[ \\t]*(?=[a-zà-ÿ])").replace(text, "")   // « ex-\npress »
        text = URL.replace(text) { m -> m.groupValues[1].replace(Regex("^www\\.", RegexOption.IGNORE_CASE), "").trimEnd('.', ',', ';', ':', '!', '?') }
        val out = mutableListOf<String>()
        var joinable = false
        var long = false
        for (raw in text.split("\n")) {
            var line = BULLET.replace(raw, "")
            val bullet = line != raw && raw.isNotBlank()
            line = FORMATTING.replace(line, " ")
            line = EMOJI.replace(line, "")
            line = SPACES.replace(line, " ").trim()
            if (line.isEmpty()) { joinable = false; continue }
            if (joinable && !bullet && (line[0].isLowerCase() || long)) out[out.size - 1] = out.last() + " " + line
            else out += line
            joinable = out.last().last() !in ".!?:;…"
            long = line.length >= 45     // a full line without a full stop goes on, even before a capital letter
        }
        return out.joinToString("\n")
    }

    private fun sentences(paragraph: String): List<String> {
        val parts = mutableListOf<String>()
        for (piece in paragraph.split(SENTENCE_END)) {
            if (parts.isNotEmpty() && ABBREVIATION.containsMatchIn(parts.last())) parts[parts.size - 1] = parts.last() + " " + piece
            else parts += piece
        }
        return parts
    }

    /** [(piece to say, last piece of its paragraph)]. */
    fun split(text: String): List<Pair<String, Boolean>> {
        val pieces = mutableListOf<Pair<String, Boolean>>()
        for (paragraph in clean(text).split("\n")) {
            val found = mutableListOf<String>()
            for (s in sentences(paragraph)) {
                var sentence = s
                while (sentence.length > MAX_CHARS) {
                    val head = sentence.take(MAX_CHARS)
                    var cut = listOf(", ", "; ", ": ", " – ", " — ").maxOf { head.lastIndexOf(it) }
                    cut = if (cut > MAX_CHARS / 3) cut + 1 else head.lastIndexOf(' ')
                    if (cut <= 0) cut = MAX_CHARS
                    found += sentence.take(cut).trim()
                    sentence = sentence.substring(cut).trim()
                }
                found += sentence
            }
            val kept = found.filter { HAS_WORD.containsMatchIn(it) }
            kept.forEachIndexed { i, f -> pieces += f to (i == kept.size - 1) }
        }
        return pieces
    }

    private val WORD_RE = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}'’\\-]*")

    /**
     * The word being said when [fraction] (0…1) of a piece's audio has played — for voices that do not report words
     * (the PC's AI voices), like desktop `pacing.word_times`: each word weighs its letters + 1, a comma adds a short
     * pause, a full stop a longer one.
     */
    fun wordAt(piece: String, fraction: Double): Pair<Int, Int>? {
        val words = WORD_RE.findAll(piece).toList()
        if (words.isEmpty()) return null
        val weights = words.map { m ->
            val after = piece.substring(m.range.last + 1).trimStart().firstOrNull()
            m.value.length + 1.0 + when (after) { ',', ';', ':' -> 3.0; '.', '!', '?', '…' -> 5.0; else -> 0.0 }
        }
        val total = weights.sum()
        var acc = 0.0
        val target = fraction.coerceIn(0.0, 1.0) * total
        for ((i, m) in words.withIndex()) {
            acc += weights[i]
            if (acc >= target) return m.range.first to m.range.last + 1
        }
        val last = words.last()
        return last.range.first to last.range.last + 1
    }
}
