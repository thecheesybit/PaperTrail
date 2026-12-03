package com.resyst.qscan.data.ocr.correction

/** Character- and digraph-level OCR confusion tables (lower-case). */
internal object OcrConfusions {
    private val singlePairs = listOf(
        'l' to 'i', 'l' to 't', 'l' to '1', 'i' to 'j', 'i' to '1', 'o' to '0', 'o' to 'c', 'o' to 'a',
        'e' to 'c', 's' to '5', 'b' to '8', 'z' to '2', 'f' to 't', 'n' to 'h', 'u' to 'v', 'h' to 'b',
        'q' to 'g', 'g' to '9', 'y' to 'v', 'r' to 'n', 'a' to 'e', 'k' to 'h', 'u' to 'n', 'c' to 'r'
    )

    /** Multi-glyph confusions: left side as read, right side as intended (applied in both directions). */
    val digraphs: List<Pair<String, String>> = listOf(
        "rn" to "m", "cl" to "d", "vv" to "w", "ii" to "u", "li" to "h", "ri" to "n",
        "lo" to "b", "ol" to "d", "nn" to "m"
    )

    private val singles: Set<Long> = buildSet {
        for ((a, b) in singlePairs) {
            add(key(a, b)); add(key(b, a))
        }
    }

    private fun key(a: Char, b: Char): Long = (a.code.toLong() shl 16) or b.code.toLong()

    fun isConfusable(a: Char, b: Char): Boolean = key(a, b) in singles

    /** Letters whose thin glyphs are the ones OCR most often drops. */
    fun isThin(c: Char): Boolean = c == 'i' || c == 'l' || c == 't' || c == 'r' || c == 'j' || c == 'f'
}
