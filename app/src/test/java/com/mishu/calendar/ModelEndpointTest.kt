package com.mishu.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelEndpointTest {
    @Test fun defaultOllama() {
        val settings = ModelSettings("http://127.0.0.1:11434/", "fixture")
        assertTrue(usesOllama(settings))
        assertEquals("http://127.0.0.1:11434/api/chat", modelEndpoint(settings))
    }

    @Test fun ollamaPathIsNotDuplicated() {
        assertEquals("http://localhost:11434/api/chat", modelEndpoint(ModelSettings("http://localhost:11434/api/chat", "fixture")))
        assertEquals("http://localhost:11434/api/chat", modelEndpoint(ModelSettings("http://localhost:11434/api/", "fixture")))
    }

    @Test fun openAiBaseAndFullEndpointAreNotDuplicated() {
        val base = ModelSettings("https://api.example.test/openai/v1/", "fixture")
        val full = ModelSettings("https://api.example.test/openai/v1/chat/completions", "fixture")
        assertFalse(usesOllama(base))
        assertFalse(usesOllama(full))
        assertEquals("https://api.example.test/openai/v1/chat/completions", modelEndpoint(base))
        assertEquals(modelEndpoint(base), modelEndpoint(full))
    }

    @Test fun dedicatedHostCanUseOpenAiWithKey() {
        val settings = ModelSettings("https://api.example.test/", "fixture", "test-placeholder")
        assertFalse(usesOllama(settings))
        assertEquals("https://api.example.test/v1/chat/completions", modelEndpoint(settings))
    }
}
