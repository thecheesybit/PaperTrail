package com.resyst.qscan.data.ocr.correction

/** Tunable thresholds and costs of the OCR post-corrector. Costs are in nats (log-probability units). */
object CorrectionConfig {
    /** Element confidence at or above which a non-dictionary token is only fixed when the fix is unambiguous. */
    const val HIGH_CONFIDENCE = 0.92f

    /** Confidence a token occurrence needs to count towards the per-document vocabulary. */
    const val DOC_VOCAB_MIN_CONFIDENCE = 0.85f

    /** A word seen this often in the document (with high confidence) is never corrected. */
    const val DOC_VOCAB_MIN_COUNT = 2

    /** Minimum score lead of the best candidate over the runner-up for ordinary tokens. */
    const val LOW_CONFIDENCE_MARGIN = 0.5

    /** Minimum score lead when the token read with high confidence or looks like a proper noun. */
    const val HIGH_CONFIDENCE_MARGIN = 1.5

    /** Strict mode only accepts a candidate whose total edit cost is at most this (about one ordinary edit). */
    const val STRICT_MAX_EDIT_COST = 2.6

    /** Maximum number of plain edit operations between the token and a candidate. */
    const val MAX_EDIT_OPS = 2

    /** Tokens of up to this many letters may only take a single plain edit. */
    const val SHORT_TOKEN_MAX_LEN = 4

    /** Tokens shorter than this are never touched (except the l/I confusion map). */
    const val MIN_TOKEN_LENGTH = 3

    /** ALL-CAPS tokens up to this length are treated as acronyms. */
    const val ACRONYM_MAX_LENGTH = 5

    /** Candidate words must have at least this raw corpus count (domain terms are exempt). */
    const val CANDIDATE_MIN_COUNT = 2_000L

    /** Corpus count given to domain terms so they rank like common words. */
    const val DOMAIN_TERM_COUNT = 20_000_000L

    // Edit costs.
    const val COST_SUBSTITUTION = 2.4
    const val COST_CONFUSABLE_SUBSTITUTION = 0.9
    const val COST_DELETION = 2.0
    const val COST_INSERTION = 1.8
    const val COST_THIN_INSERTION = 1.4
    const val COST_DOUBLE_INSERTION = 1.2
    const val COST_TRANSPOSITION = 1.5
    const val COST_DIGRAPH = 1.0

    // Context.
    /** Cap on the bonus a single neighbouring bigram can add. */
    const val BIGRAM_MAX_BONUS = 3.0

    /** Divisor turning ln(bigram count) into a bonus. */
    const val BIGRAM_LOG_DIVISOR = 4.0

    /** Max gap between two digit groups (as a fraction of line height) that still counts as kerning. */
    const val DIGIT_JOIN_MAX_GAP_RATIO = 0.15
}
