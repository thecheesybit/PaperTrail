package com.resyst.qscan.data.ocr.correction

import java.io.InputStream
import kotlin.math.ln

/**
 * Immutable word-frequency dictionary: unigram log-frequencies, bigram counts, and length-bucketed
 * candidate lists with letter-bag masks for fast pruning. Pure Kotlin, safe on any JVM.
 */
class CorrectionDictionary private constructor(
    private val index: HashMap<String, Int>,
    private val words: Array<String>,
    private val logFreq: FloatArray,
    private val masks: IntArray,
    private val rawCounts: LongArray,
    private val buckets: Map<Int, IntArray>,
    private val bigrams: HashMap<String, Int>,
    private val canonicalCase: Map<String, String>
) {
    /** One candidate word with its precomputed log frequency. */
    class Entry(val word: String, val logFreq: Double)

    val size: Int get() = words.size

    /** True when [lower] (already lower-cased) is a dictionary or domain word. */
    fun contains(lower: String): Boolean = index.containsKey(lower)

    /** ln(count) of [lower], or null when unknown. */
    fun logFrequency(lower: String): Double? = index[lower]?.let { logFreq[it].toDouble() }

    /** Domain-supplied spelling (e.g. "WebCT") when it has internal capitals, else null. */
    fun canonicalCase(lower: String): String? = canonicalCase[lower]

    /** Raw count of the bigram "[first] [second]" (both lower-case), or 0. */
    fun bigramCount(first: String, second: String): Int = bigrams["$first $second"] ?: 0

    /**
     * Candidate words within [maxOps] plain edits of [observed] (lower-case letters), ordered arbitrarily.
     * Length buckets (+/-[maxOps]) and a letter-bag mask prune the search before the bounded DP runs.
     */
    fun candidates(observed: String, maxOps: Int, minCount: Long): List<Entry> {
        val obsMask = maskOf(observed)
        val out = ArrayList<Entry>()
        val maxMaskDiff = 2 * maxOps
        for (len in (observed.length - maxOps)..(observed.length + maxOps)) {
            val ids = buckets[len] ?: continue
            for (id in ids) {
                if (Integer.bitCount(masks[id] xor obsMask) > maxMaskDiff) continue
                if (rawCounts[id] < minCount) continue
                val w = words[id]
                if (w == observed) continue
                if (WeightedEditDistance.boundedDistance(observed, w, maxOps) > maxOps) continue
                out += Entry(w, logFreq[id].toDouble())
            }
        }
        return out
    }

    companion object {
        private const val DOMAIN_COUNT = CorrectionConfig.DOMAIN_TERM_COUNT

        /** Builds a dictionary from line-based sources: "word count", "w1 w2 count" and bare domain terms. */
        fun load(
            unigrams: InputStream,
            bigrams: InputStream? = null,
            domainTerms: InputStream? = null
        ): CorrectionDictionary {
            val counts = HashMap<String, Long>(100_000)
            val canonical = HashMap<String, String>()
            unigrams.bufferedReader(Charsets.UTF_8).useLines { seq ->
                for (raw in seq) {
                    val line = raw.trim().trimStart('﻿')
                    val sp = line.lastIndexOf(' ')
                    if (sp <= 0) continue
                    val word = line.substring(0, sp).lowercase()
                    val count = line.substring(sp + 1).toLongOrNull() ?: continue
                    if (word.isNotEmpty()) counts.merge(word, count, Long::plus)
                }
            }
            domainTerms?.bufferedReader(Charsets.UTF_8)?.useLines { seq ->
                for (raw in seq) {
                    val term = raw.substringBefore('#').trim().trimStart('﻿')
                    if (term.isEmpty() || term.contains(' ')) continue
                    val lower = term.lowercase()
                    counts[lower] = maxOf(counts[lower] ?: 0L, DOMAIN_COUNT)
                    if (term.drop(1).any { it.isUpperCase() }) canonical[lower] = term
                }
            }
            val bigramMap = HashMap<String, Int>(80_000)
            bigrams?.bufferedReader(Charsets.UTF_8)?.useLines { seq ->
                for (raw in seq) {
                    val line = raw.trim().trimStart('﻿')
                    val sp = line.lastIndexOf(' ')
                    if (sp <= 0) continue
                    val count = line.substring(sp + 1).toLongOrNull() ?: continue
                    bigramMap[line.substring(0, sp).lowercase()] = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }
            }
            return build(counts, bigramMap, canonical)
        }

        /** Test/programmatic constructor. */
        fun of(
            counts: Map<String, Long>,
            bigrams: Map<String, Int> = emptyMap(),
            canonicalCase: Map<String, String> = emptyMap()
        ): CorrectionDictionary = build(counts.mapKeys { it.key.lowercase() }, HashMap(bigrams), canonicalCase)

        private fun build(
            counts: Map<String, Long>,
            bigrams: HashMap<String, Int>,
            canonical: Map<String, String>
        ): CorrectionDictionary {
            val ordered = counts.entries.sortedByDescending { it.value }
            val n = ordered.size
            val index = HashMap<String, Int>(n * 2)
            val words = Array(n) { ordered[it].key }
            val logFreq = FloatArray(n) { ln(ordered[it].value.coerceAtLeast(1L).toDouble()).toFloat() }
            val raw = LongArray(n) { ordered[it].value }
            val masks = IntArray(n) { maskOf(words[it]) }
            val byLen = HashMap<Int, MutableList<Int>>()
            for (i in 0 until n) {
                index[words[i]] = i
                if (words[i].all { it in 'a'..'z' }) byLen.getOrPut(words[i].length) { ArrayList() }.add(i)
            }
            val buckets = byLen.mapValues { it.value.toIntArray() }
            return CorrectionDictionary(index, words, logFreq, masks, raw, buckets, bigrams, canonical)
        }

        /** 26-bit bag of the a-z letters in [s]. */
        internal fun maskOf(s: String): Int {
            var m = 0
            for (c in s) if (c in 'a'..'z') m = m or (1 shl (c - 'a'))
            return m
        }
    }
}
