package com.mogs.scanner.data.json

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One normalized contour point; `android.graphics.PointF` is mapped at the data boundary. */
@Serializable
data class ContourPointDto(val x: Float, val y: Float)

/**
 * The stored contour JSON (ADR 008 section 4.1): the fields of the validated
 * `:core:model.PageContour`, with an explicit schema version and the interpolation name.
 */
@Serializable
data class ContourDto(
    val version: Int = ContourJson.VERSION,
    val top: List<ContourPointDto>,
    val bottom: List<ContourPointDto>,
    val left: List<ContourPointDto>? = null,
    val right: List<ContourPointDto>? = null,
    val interp: String = ContourJson.INTERP_CENTRIPETAL_CATMULL_ROM,
)

/** Result of reading a `contourJson` column. [needsReview] means the text was corrupt. */
data class ContourDecode(val contour: ContourDto, val needsReview: Boolean)

/**
 * Pure-Kotlin contour codec: serialization, validation and the default contour (ADR 008 section
 * 4.1). It avoids `PointF` so the read/write/validation rules are JVM-testable; the
 * `PointF` conversion lives in `ContourMapping.kt`.
 */
object ContourJson {

    const val VERSION: Int = 1
    const val INTERP_CENTRIPETAL_CATMULL_ROM: String = "CENTRIPETAL_CATMULL_ROM"

    private const val MAX_JSON_CHARS = 256 * 1024
    private const val MIN_EDGE_POINTS = 4
    private const val MAX_EDGE_POINTS = 64
    private const val MIN_SIDE_POINTS = 2
    private const val POINTS_PER_EDGE = 5
    // T-07a: editor points may be dragged slightly outside the image, -10%..+110% (ADR 009).
    private const val NORMALIZED_MIN = -0.10f
    private const val NORMALIZED_MAX = 1.10f
    private const val IMAGE_MAX = 1f
    private const val NORMALIZED_EPSILON = 1e-6f

    /** Spec 3.2's inset fallback: 8% margins. */
    private const val DEFAULT_INSET = 0.08f

    private val json = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = true
    }

    /**
     * Serializes [contour], validating it first. Throws [IllegalArgumentException] for anything
     * that would not validate on read back.
     */
    fun encode(contour: ContourDto): String {
        require(isValid(contour)) { "refusing to store an invalid contour" }
        return json.encodeToString(ContourDto.serializer(), contour)
    }

    /**
     * Reads a stored contour. Anything unreadable or invalid returns the default contour with
     * [ContourDecode.needsReview] set; this function never throws (ADR 008 section 4.3).
     */
    fun decode(jsonText: String?): ContourDecode {
        val parsed = parse(jsonText)
        return if (parsed == null) {
            ContourDecode(default(), needsReview = true)
        } else {
            ContourDecode(parsed, needsReview = false)
        }
    }

    /** Structural and range validation shared by the write and read paths. */
    fun isValid(contour: ContourDto): Boolean =
        contour.version == VERSION &&
            contour.interp == INTERP_CENTRIPETAL_CATMULL_ROM &&
            isValidEdge(contour.top) &&
            isValidEdge(contour.bottom) &&
            (contour.left == null || isValidSide(contour.left)) &&
            (contour.right == null || isValidSide(contour.right))

    /** The default contour: 8% insets, 5 points per top/bottom edge, no side points. */
    fun default(): ContourDto = ContourDto(
        top = edge(DEFAULT_INSET),
        bottom = edge(IMAGE_MAX - DEFAULT_INSET),
    )

    private fun parse(jsonText: String?): ContourDto? {
        if (jsonText.isNullOrBlank() || jsonText.length > MAX_JSON_CHARS) return null
        val decoded = runCatching { json.decodeFromString(ContourDto.serializer(), jsonText) }
            .getOrNull()
        return decoded?.takeIf(::isValid)
    }

    private fun isValidEdge(points: List<ContourPointDto>): Boolean =
        points.size in MIN_EDGE_POINTS..MAX_EDGE_POINTS && points.all(::isValidPoint)

    private fun isValidSide(points: List<ContourPointDto>): Boolean =
        points.size in MIN_SIDE_POINTS..MAX_EDGE_POINTS && points.all(::isValidPoint)

    private fun isValidPoint(point: ContourPointDto): Boolean =
        isNormalized(point.x) && isNormalized(point.y)

    private fun isNormalized(value: Float): Boolean =
        value.isFinite() &&
            value >= NORMALIZED_MIN - NORMALIZED_EPSILON &&
            value <= NORMALIZED_MAX + NORMALIZED_EPSILON

    private fun edge(y: Float): List<ContourPointDto> {
        val left = DEFAULT_INSET
        val right = IMAGE_MAX - DEFAULT_INSET
        val step = (right - left) / (POINTS_PER_EDGE - 1)
        return (0 until POINTS_PER_EDGE).map { index -> ContourPointDto(left + step * index, y) }
    }
}
