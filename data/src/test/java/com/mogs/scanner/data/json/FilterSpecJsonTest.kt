package com.mogs.scanner.data.json

import com.mogs.scanner.core.model.FilterName
import com.mogs.scanner.core.model.FilterSpec
import org.junit.Assert.assertEquals
import org.junit.Test

class FilterSpecJsonTest {

    @Test
    fun defaultSpecRoundTrips() {
        val decoded = FilterSpecJson.decode(FilterSpecJson.encode(FilterSpec.DEFAULT))

        assertEquals(FilterSpec.DEFAULT, decoded)
        assertEquals(FilterName.Original, decoded.name)
        assertEquals(emptyMap<String, String>(), decoded.parameters)
    }

    @Test
    fun everyFilterNameRoundTrips() {
        FilterName.entries.forEach { name ->
            val spec = FilterSpec(name = name, parameters = mapOf("strength" to "0.5"))
            val decoded = FilterSpecJson.decode(FilterSpecJson.encode(spec))
            assertEquals(spec, decoded)
        }
    }

    @Test
    fun malformedOrUnknownSpecsFallBackToTheDefault() {
        val corrupt = listOf(
            null,
            "",
            "not json",
            """{"name":"Sepia"}""",
            """{"name":"BW","parameters":"not a map"}""",
            "x".repeat(MAX_JSON_CHARS + 1),
        )

        corrupt.forEach { input ->
            assertEquals(FilterSpec.DEFAULT, FilterSpecJson.decode(input))
        }
    }

    private companion object {
        const val MAX_JSON_CHARS = 64 * 1024
    }
}
