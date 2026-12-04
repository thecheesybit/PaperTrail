package com.resyst.qscan.data.ocr.correction

import android.content.Context
import com.resyst.qscan.domain.classifier.QuestionParser
import com.resyst.qscan.domain.model.OcrCorrection
import com.resyst.qscan.domain.model.OcrLineResult
import com.resyst.qscan.domain.model.OcrResult
import com.resyst.qscan.domain.model.OcrWord
import com.resyst.qscan.domain.model.RectBox
import kotlin.math.ln
import com.resyst.qscan.data.ocr.correction.CorrectionConfig as C

/**
 * Post-OCR word corrector using unigram frequencies, bigram context, OCR confusion-weighted edit
 * distance, and per-document vocabulary. Preserves numbers, formulas, acronyms, and URLs, and
 * records every word replacement so downstream PDFs can highlight corrected words.
 */
class OcrPostCorrector(
    private val dictionary: CorrectionDictionary
) {
    /** Result of correcting an [OcrResult]: updated lines/fullText plus ordered [corrections]. */
    data class Result(
        val ocrResult: OcrResult,
        val corrections: List<OcrCorrection>
    )

    private data class CandidateScore(
        val word: String,
        val score: Double
    )

    private data class TokenSpan(
        val raw: String,
        val start: Int,
        val end: Int,
        val prefix: String,
        val core: String,
        val suffix: String,
        val confidence: Float
    )

    fun correct(ocrResult: OcrResult): Result {
        if (ocrResult.lines.isEmpty()) return Result(ocrResult, emptyList())

        val kernedLines = ocrResult.lines.map(::mergeKernedDigits)
        val docVocab = buildDocVocabulary(kernedLines)
        val perLineCorrections = kernedLines.map { mutableListOf<OcrCorrection>() }
        val correctedLines = kernedLines.mapIndexed { idx, line ->
            correctLine(line, docVocab, perLineCorrections[idx])
        }
        // Never let a "correction" turn a line into a copy of another line. Quiz options are often
        // deliberate near-spellings of each other ("Communicare" vs "Communicate"), and merging them
        // would destroy the very distinction the question is testing.
        val originalKeys = kernedLines.map { comparableKey(it.text) }
        val correctedKeys = correctedLines.map { comparableKey(it.text) }
        val updatedLines = correctedLines.mapIndexed { idx, line ->
            val changed = perLineCorrections[idx].isNotEmpty()
            val key = correctedKeys[idx]
            val collides = changed && key.isNotEmpty() && correctedKeys.indices.any { other ->
                other != idx && correctedKeys[other] == key && originalKeys[other] != originalKeys[idx]
            }
            if (collides) {
                perLineCorrections[idx].clear()
                kernedLines[idx]
            } else {
                line
            }
        }
        val allCorrections = perLineCorrections.flatten()
        val updatedFullText = updatedLines.joinToString("\n") { it.text }
        return Result(
            ocrResult = OcrResult(lines = updatedLines, fullText = updatedFullText),
            corrections = allCorrections
        )
    }

    private fun isProtectedLine(text: String): Boolean {
        val t = text.trim()
        if (QuestionParser.looksLikeOptionLine(t) || OPTION_ROW_PREFIX.containsMatchIn(t)) return true
        return t.split(WHITESPACE).count { it.isNotEmpty() } <= SHORT_LINE_MAX_WORDS
    }

    /** Line text without a leading radio/option label, lowercased letters and digits only. */
    private fun comparableKey(text: String): String =
        text.trim().replace(OPTION_LABEL_PREFIX, "").lowercase().filter { it.isLetterOrDigit() }

    private fun mergeKernedDigits(line: OcrLineResult): OcrLineResult {
        if (line.words.size < 2) return line
        val lineHeight = (line.box.bottom - line.box.top).coerceAtLeast(1)
        val maxGap = (lineHeight * C.DIGIT_JOIN_MAX_GAP_RATIO).coerceAtLeast(1.0)
        var text = line.text
        val mergedWords = ArrayList<OcrWord>(line.words.size)
        var i = 0
        var changed = false
        while (i < line.words.size) {
            val cur = line.words[i]
            if (i + 1 < line.words.size) {
                val next = line.words[i + 1]
                val bothDigits = cur.text.isNotEmpty() && cur.text.all { it in '0'..'9' } &&
                    next.text.isNotEmpty() && next.text.all { it in '0'..'9' }
                val gap = next.box.left - cur.box.right
                val yOverlap = minOf(cur.box.bottom, next.box.bottom) - maxOf(cur.box.top, next.box.top)
                if (bothDigits && gap in -2..maxGap.toInt() && yOverlap > 0) {
                    val pair = "${cur.text} ${next.text}"
                    val idx = text.indexOf(pair)
                    if (idx >= 0) {
                        text = text.replaceRange(idx, idx + pair.length, "${cur.text}${next.text}")
                        mergedWords += OcrWord(
                            text = "${cur.text}${next.text}",
                            confidence = minOf(cur.confidence, next.confidence),
                            box = RectBox(
                                left = minOf(cur.box.left, next.box.left),
                                top = minOf(cur.box.top, next.box.top),
                                right = maxOf(cur.box.right, next.box.right),
                                bottom = maxOf(cur.box.bottom, next.box.bottom)
                            )
                        )
                        changed = true
                        i += 2
                        continue
                    }
                }
            }
            mergedWords += cur
            i++
        }
        return if (changed) line.copy(text = text, words = mergedWords) else line
    }

    private fun buildDocVocabulary(lines: List<OcrLineResult>): Set<String> {
        val counts = HashMap<String, Int>()
        for (line in lines) {
            for (span in tokenize(line)) {
                if (span.confidence < C.DOC_VOCAB_MIN_CONFIDENCE) continue
                if (!isAsciiAlpha(span.core) || span.core.length < C.MIN_TOKEN_LENGTH) continue
                val lower = span.core.lowercase()
                counts[lower] = (counts[lower] ?: 0) + 1
            }
        }
        return counts.filterValues { it >= C.DOC_VOCAB_MIN_COUNT }.keys
    }

    private fun correctLine(
        line: OcrLineResult,
        docVocab: Set<String>,
        outCorrections: MutableList<OcrCorrection>
    ): OcrLineResult {
        // Answer options are names and deliberate near-misses (Moodle, WebCT, ATutor, Jargons,
        // Communicare): "fixing" them changes the answer key. Only longer prose lines are corrected.
        if (isProtectedLine(line.text)) return line
        val spans = tokenize(line)
        if (spans.isEmpty()) return line

        val coresLower = spans.map { s ->
            if (isAsciiAlpha(s.core)) s.core.lowercase() else null
        }

        val sb = StringBuilder(line.text.length + 8)
        var cursor = 0
        var changed = false
        for (i in spans.indices) {
            val span = spans[i]
            if (span.start > cursor) {
                sb.append(line.text, cursor, span.start)
            }
            val atSentenceStart = i == 0 || spans[i - 1].suffix.any { it == '.' || it == '?' || it == '!' }
            val prevLower = (i - 1).takeIf { it >= 0 }?.let { coresLower[it] }
            val nextLower = (i + 1).takeIf { it < spans.size }?.let { coresLower[it] }
            val replacement = chooseReplacement(
                core = span.core,
                confidence = span.confidence,
                atSentenceStart = atSentenceStart,
                prevLower = prevLower,
                nextLower = nextLower,
                docVocab = docVocab
            )
            if (replacement != null && replacement != span.core) {
                sb.append(span.prefix).append(replacement).append(span.suffix)
                outCorrections += OcrCorrection(
                    original = span.core,
                    corrected = replacement,
                    confidence = span.confidence
                )
                changed = true
            } else {
                sb.append(span.raw)
            }
            cursor = span.end
        }
        if (cursor < line.text.length) {
            sb.append(line.text, cursor, line.text.length)
        }
        return if (changed) line.copy(text = sb.toString()) else line
    }

    private fun chooseReplacement(
        core: String,
        confidence: Float,
        atSentenceStart: Boolean,
        prevLower: String?,
        nextLower: String?,
        docVocab: Set<String>
    ): String? {
        if (core.length < C.MIN_TOKEN_LENGTH || !isAsciiAlpha(core)) return null
        if (core.length <= C.ACRONYM_MAX_LENGTH && core.all { it.isUpperCase() }) return null

        val lower = core.lowercase()
        // "commUnication": a stray capital inside a lowercase dictionary word.
        if (core.length >= 5 && core[0].isLowerCase() && core.drop(1).any { it.isUpperCase() } &&
            core.count { it.isUpperCase() } == 1 && dictionary.contains(lower)
        ) {
            return lower
        }
        if (dictionary.contains(lower) || lower in docVocab) {
            // Fix leading double-uppercase OCR artifacts like "MUst" -> "Must".
            if (core.length >= 4 &&
                core[0].isUpperCase() &&
                core[1].isUpperCase() &&
                core.drop(2).all { it.isLowerCase() } &&
                dictionary.contains(lower)
            ) {
                return dictionary.canonicalCase(lower) ?: lower.replaceFirstChar { it.uppercaseChar() }
            }
            return null
        }

        if (isCamelCaseDictionaryCompound(core)) return null

        val maxOps = if (lower.length <= C.SHORT_TOKEN_MAX_LEN) 1 else C.MAX_EDIT_OPS
        val candidates = dictionary.candidates(lower, maxOps, C.CANDIDATE_MIN_COUNT)
        if (candidates.isEmpty()) return null

        val isProperNoun = !atSentenceStart && core[0].isUpperCase() && core.drop(1).all { it.isLowerCase() }
        val strict = confidence >= C.HIGH_CONFIDENCE || isProperNoun

        var best: CandidateScore? = null
        var second: CandidateScore? = null
        for (c in candidates) {
            val editCost = WeightedEditDistance.weightedCost(lower, c.word)
            if (strict && editCost > C.STRICT_MAX_EDIT_COST) continue
            val bonusLeft = bigramBonus(prevLower, c.word)
            val bonusRight = bigramBonus(c.word, nextLower)
            val score = FREQ_WEIGHT * c.logFreq + bonusLeft + bonusRight - editCost
            val item = CandidateScore(c.word, score)
            if (best == null || item.score > best.score) {
                second = best
                best = item
            } else if (second == null || item.score > second.score) {
                second = item
            }
        }

        val winner = best ?: return null
        val margin = if (strict) C.HIGH_CONFIDENCE_MARGIN else C.LOW_CONFIDENCE_MARGIN
        if (second != null && (winner.score - second.score) < margin) return null

        return restoreCase(core, winner.word)
    }

    private fun bigramBonus(first: String?, second: String?): Double {
        if (first == null || second == null) return 0.0
        val count = dictionary.bigramCount(first, second)
        if (count <= 0) return 0.0
        return minOf(C.BIGRAM_MAX_BONUS, ln(count.toDouble()) / C.BIGRAM_LOG_DIVISOR)
    }

    private fun isCamelCaseDictionaryCompound(core: String): Boolean {
        if (!core[0].isLowerCase()) return false
        val upperIdx = core.indexOfFirst { it.isUpperCase() }
        if (upperIdx < 3 || core.length - upperIdx < 3) return false
        if (core.drop(upperIdx + 1).any { it.isUpperCase() }) return false
        val left = core.substring(0, upperIdx)
        val right = core.substring(upperIdx).lowercase()
        return dictionary.contains(left) && dictionary.contains(right)
    }

    private fun restoreCase(original: String, candidateLower: String): String {
        dictionary.canonicalCase(candidateLower)?.let { return it }
        return when {
            original.all { it.isUpperCase() } -> candidateLower.uppercase()
            original[0].isUpperCase() -> candidateLower.replaceFirstChar { it.uppercaseChar() }
            else -> candidateLower
        }
    }

    private fun tokenize(line: OcrLineResult): List<TokenSpan> {
        val matches = TOKEN_REGEX.findAll(line.text).toList()
        if (matches.isEmpty()) return emptyList()
        val words = line.words
        var wordCursor = 0
        return matches.map { m ->
            val raw = m.value
            val (prefix, core, suffix) = splitAffixes(raw)
            var conf = line.confidence
            if (words.isNotEmpty()) {
                val searchEnd = minOf(words.size, wordCursor + 3)
                for (wi in wordCursor until searchEnd) {
                    val wText = words[wi].text
                    if (wText == raw || (core.isNotEmpty() && wText.contains(core))) {
                        conf = words[wi].confidence
                        wordCursor = wi + 1
                        break
                    }
                }
            }
            TokenSpan(
                raw = raw,
                start = m.range.first,
                end = m.range.last + 1,
                prefix = prefix,
                core = core,
                suffix = suffix,
                confidence = conf
            )
        }
    }

    private fun splitAffixes(token: String): Triple<String, String, String> {
        var s = 0
        var e = token.length
        while (s < e && !token[s].isLetterOrDigit()) s++
        while (e > s && !token[e - 1].isLetterOrDigit()) e--
        return Triple(token.substring(0, s), token.substring(s, e), token.substring(e))
    }

    private fun isAsciiAlpha(s: String): Boolean =
        s.isNotEmpty() && s.all { it in 'a'..'z' || it in 'A'..'Z' }

    companion object {
        private const val FREQ_WEIGHT = 0.35
        private val TOKEN_REGEX = Regex("""\S+""")
        private const val SHORT_LINE_MAX_WORDS = 4
        private val WHITESPACE = Regex("""\s+""")
        /** "Oa. ", "O 2. ", "0d. ", "Of. ", "a. ", "3) ": an option row with or without its radio ring. */
        private val OPTION_ROW_PREFIX = Regex("""^(?:[Oo0○◯◉●□☐]\s*)?[A-Ha-h1-9lI][.),:]\s*\S""")
        private val OPTION_LABEL_PREFIX = Regex("""^(?:[Oo0○◯◉●□☐]\s*)?[A-Ha-h1-6][.)\],:]?\s+""")

        /** Loads the bundled frequency dictionary and trimmed bigrams from Android assets. */
        fun fromAssets(context: Context): OcrPostCorrector {
            val assets = context.assets
            val dict = assets.open("dict/frequency_dictionary_en_82_765.txt").use { uni ->
                assets.open("dict/bigrams_trimmed.txt").use { bi ->
                    val domain = runCatching { assets.open("dict/domain_terms.txt") }.getOrNull()
                    try {
                        CorrectionDictionary.load(unigrams = uni, bigrams = bi, domainTerms = domain)
                    } finally {
                        domain?.close()
                    }
                }
            }
            return OcrPostCorrector(dict)
        }
    }
}
