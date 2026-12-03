package com.resyst.qscan.data.pipeline

/** Pure helpers for keeping a project's question numbers contiguous. */
object QuestionNumbering {

    /**
     * Returns the (pageId, newNumber) pairs that must be written so that [pages] (id to current
     * number) become 1..N ordered by current number (ties keep input order). Unchanged pages are omitted.
     */
    fun renumberContiguously(pages: List<Pair<String, Int>>): List<Pair<String, Int>> =
        pages.sortedBy { it.second }
            .mapIndexedNotNull { index, (id, number) ->
                val target = index + 1
                if (number == target) null else id to target
            }
}
