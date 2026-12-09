package com.mogs.scanner.data.json

import com.mogs.scanner.core.model.FilterName
import com.mogs.scanner.core.model.FilterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Wire form of a [FilterSpec] (ADR 008 section 4.2). */
@Serializable
data class FilterSpecDto(
    val name: String = FilterName.Original.name,
    val parameters: Map<String, String> = emptyMap(),
)

/**
 * Filter-spec JSON. Unlike a contour, a malformed spec has no user-visible content to preserve, so
 * it falls back to [FilterSpec.DEFAULT] without a review flag.
 */
object FilterSpecJson {

    private const val MAX_JSON_CHARS = 64 * 1024

    private val json = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = true
    }

    fun encode(spec: FilterSpec): String =
        json.encodeToString(FilterSpecDto.serializer(), FilterSpecDto(spec.name.name, spec.parameters))

    fun decode(jsonText: String?): FilterSpec {
        val dto = if (jsonText.isNullOrBlank() || jsonText.length > MAX_JSON_CHARS) {
            null
        } else {
            runCatching { json.decodeFromString(FilterSpecDto.serializer(), jsonText) }.getOrNull()
        }
        val name = dto?.let { parsed -> FilterName.entries.firstOrNull { it.name == parsed.name } }
        return if (dto != null && name != null) {
            FilterSpec(name = name, parameters = dto.parameters)
        } else {
            FilterSpec.DEFAULT
        }
    }
}
