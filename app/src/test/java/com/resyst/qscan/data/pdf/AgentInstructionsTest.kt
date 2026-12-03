package com.resyst.qscan.data.pdf

import org.junit.Assert.assertTrue
import org.junit.Test

class AgentInstructionsTest {

    private val text = AgentInstructions.asPlainText

    @Test
    fun `names the three agents with their models and effort`() {
        assertTrue(text.contains("Orchestrator: Claude Opus 5.5"))
        assertTrue(text.contains("Worker: Claude Sonnet 5.5"))
        assertTrue(text.contains("Reviewer: Claude Sonnet 5.5"))
        assertTrue(text.contains("exactly 3 agents"))
        assertTrue(text.contains("medium effort"))
    }

    @Test
    fun `asks for a marked answer key with no explanations`() {
        assertTrue(text.contains("different colour"))
        assertTrue(text.contains("No explanations"))
        assertTrue(text.contains("order"))
    }

    @Test
    fun `lists every question type tag used by the generator`() {
        listOf("[Single Choice]", "[Multi-Select]", "[True/False]", "[Matching]", "[Short Answer]", "[Essay/Cloze]")
            .forEach { tag -> assertTrue("missing $tag", text.contains(tag)) }
    }

    @Test
    fun `lets the sharer override the baked-in steps`() {
        assertTrue(text.contains("do what they ask instead"))
    }
}
