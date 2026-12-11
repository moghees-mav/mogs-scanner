package com.mogs.scanner.feature.pages.imports

import com.mogs.scanner.core.imaging.NormalizeEngine
import com.mogs.scanner.feature.camera.exif.ExifOrientation
import com.mogs.scanner.feature.camera.exif.JpegDimensions
import java.io.File
import java.io.IOException

/** The formats the import path can identify from bytes, independent of name or provider MIME. */
sealed interface DetectedImage {
    data class Jpeg(
        val width: Int,
        val height: Int,
        val orientation: ExifOrientation,
    ) : DetectedImage

    data class Png(val width: Int, val height: Int) : DetectedImage

    /** A recognised but unsupported container (HEIC/HEIF or WebP). */
    data class Unsupported(val format: String) : DetectedImage

    data class Unreadable(val reason: String) : DetectedImage

    val pixels: Int
        get() = when (this) {
            is Jpeg -> width * height
            is Png -> width * height
            is Unsupported, is Unreadable -> 0
        }
}

/** What import should do with one detected file. */
sealed interface ImportDecision {
    /** Move the JPEG bytes untouched; its EXIF orientation becomes the page rotation. */
    data class KeepAsIs(val rotation: Int) : ImportDecision

    /** Normalise to an upright, EXIF-free, <= 12 MP JPEG through the native engine. */
    data class Normalize(val reduced: Int) : ImportDecision

    data class Reject(val reason: String) : ImportDecision
}

/** Header sniffing. The only input is the file's bytes plus the existing bounded JPEG readers. */
object ImageTypeSniffer {

    fun sniff(file: File): DetectedImage {
        val header = readHeader(file) ?: return DetectedImage.Unreadable("cannot read the file")
        return when {
            isJpeg(header) -> sniffJpeg(file)
            isPng(header) -> sniffPng(header)
            isHeic(header) -> DetectedImage.Unsupported("HEIC/WebP")
            isWebp(header) -> DetectedImage.Unsupported("HEIC/WebP")
            else -> DetectedImage.Unreadable("not a JPEG or PNG")
        }
    }

    private fun sniffJpeg(file: File): DetectedImage {
        val size = JpegDimensions.read(file)
            ?: return DetectedImage.Unreadable("JPEG has no readable frame header")
        val orientation = ExifOrientation.fromJpeg(file)
        return DetectedImage.Jpeg(size.width, size.height, orientation)
    }

    private fun sniffPng(header: ByteArray): DetectedImage {
        if (header.size < PNG_HEADER_BYTES) {
            return DetectedImage.Unreadable("PNG is truncated")
        }
        val width = bigEndianInt(header, PNG_WIDTH_OFFSET)
        val height = bigEndianInt(header, PNG_HEIGHT_OFFSET)
        return if (width > 0 && height > 0) {
            DetectedImage.Png(width, height)
        } else {
            DetectedImage.Unreadable("PNG has no readable size")
        }
    }

    private fun readHeader(file: File): ByteArray? = try {
        if (!file.isFile) {
            null
        } else {
            file.inputStream().use { stream ->
                val buffer = ByteArray(HEADER_BYTES)
                val read = stream.read(buffer)
                if (read <= 0) ByteArray(0) else buffer.copyOf(read)
            }
        }
    } catch (_: IOException) {
        null
    }

    private fun isJpeg(header: ByteArray): Boolean =
        header.size >= JPEG_HEADER_BYTES &&
            header[0] == JPEG_SOI_0 &&
            header[1] == JPEG_SOI_1 &&
            header[2] == JPEG_MARKER_PREFIX

    private fun isPng(header: ByteArray): Boolean =
        header.size >= PNG_SIGNATURE.size &&
            PNG_SIGNATURE.indices.all { header[it] == PNG_SIGNATURE[it] }

    private fun isHeic(header: ByteArray): Boolean {
        if (header.size < FTYP_HEADER_BYTES || boxType(header, FTYP_OFFSET) != "ftyp") return false
        return boxType(header, BRAND_OFFSET) in HEIC_BRANDS
    }

    private fun isWebp(header: ByteArray): Boolean =
        header.size >= FTYP_HEADER_BYTES &&
            boxType(header, 0) == "RIFF" &&
            boxType(header, BRAND_OFFSET) == "WEBP"

    private fun boxType(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, BOX_TYPE_BYTES, Charsets.US_ASCII)

    private fun bigEndianInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and BYTE_MASK) shl SHIFT_24) or
            ((bytes[offset + SECOND_BYTE].toInt() and BYTE_MASK) shl SHIFT_16) or
            ((bytes[offset + THIRD_BYTE].toInt() and BYTE_MASK) shl SHIFT_8) or
            (bytes[offset + FOURTH_BYTE].toInt() and BYTE_MASK)

    private const val HEADER_BYTES = 32
    private const val JPEG_HEADER_BYTES = 3
    private const val PNG_HEADER_BYTES = 24
    private const val FTYP_HEADER_BYTES = 12
    private const val FTYP_OFFSET = 4
    private const val BRAND_OFFSET = 8
    private const val BOX_TYPE_BYTES = 4
    private const val BYTE_MASK = 0xFF
    private const val SHIFT_24 = 24
    private const val SHIFT_16 = 16
    private const val SHIFT_8 = 8
    private const val SECOND_BYTE = 1
    private const val THIRD_BYTE = 2
    private const val FOURTH_BYTE = 3
    private const val PNG_WIDTH_OFFSET = 16
    private const val PNG_HEIGHT_OFFSET = 20
    private const val JPEG_SOI_0: Byte = 0xFF.toByte()
    private const val JPEG_SOI_1: Byte = 0xD8.toByte()
    private const val JPEG_MARKER_PREFIX: Byte = 0xFF.toByte()
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )
    private val HEIC_BRANDS = setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1")
}

/** The import policy, kept pure so every branch is JVM-tested. */
object ImportPlanner {

    fun decide(image: DetectedImage): ImportDecision = when (image) {
        is DetectedImage.Jpeg -> if (image.pixels <= MAX_IMPORT_PIXELS) {
            ImportDecision.KeepAsIs(image.orientation.rotationDegreesClockwise)
        } else {
            ImportDecision.Normalize(NormalizeEngine.reducedFlagFor(image.width, image.height))
        }

        is DetectedImage.Png -> ImportDecision.Normalize(1)

        is DetectedImage.Unsupported -> ImportDecision.Reject(UNSUPPORTED_MESSAGE)

        is DetectedImage.Unreadable -> ImportDecision.Reject(UNREADABLE_MESSAGE)
    }

    /** The exact product message for a recognised unsupported container. */
    const val UNSUPPORTED_MESSAGE: String = "not supported: HEIC/WebP in this version"

    const val UNREADABLE_MESSAGE: String = "unreadable"

    private const val MAX_IMPORT_PIXELS = NormalizeEngine.MAX_IMPORT_PIXELS
}

/** One per-file rejection shown in the final summary. */
data class RejectedImport(val fileName: String, val reason: String)

/** The result shown after an import run (also after a cancel). */
data class ImportSummary(
    val added: Int,
    val rejected: List<RejectedImport>,
    val cancelled: Boolean = false,
) {
    fun headline(): String = when {
        cancelled -> "Import stopped: $added added"
        rejected.isEmpty() -> "Imported $added ${if (added == 1) "photo" else "photos"}"
        else -> "Imported $added; ${rejected.size} rejected"
    }
}

/** Progress for the "Importing n of m" row. */
data class ImportProgress(val completed: Int, val total: Int, val fileName: String)
