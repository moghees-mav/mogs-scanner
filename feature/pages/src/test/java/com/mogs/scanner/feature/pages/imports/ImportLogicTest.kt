package com.mogs.scanner.feature.pages.imports

import com.mogs.scanner.feature.camera.exif.ExifOrientation
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for import sniffing, the normalise/keep decision, and the summary wording. */
class ImportLogicTest {

    @Test
    fun readsJpegTypeSizeAndExifFromBytes() {
        val file = temporary("photo.bin", jpeg(7000, 4000))
        val detected = ImageTypeSniffer.sniff(file) as DetectedImage.Jpeg
        assertEquals(7000, detected.width)
        assertEquals(4000, detected.height)
        assertEquals(ExifOrientation.NORMAL, detected.orientation)

        val decision = ImportPlanner.decide(detected)
        assertEquals(ImportDecision.Normalize(2), decision)
    }

    @Test
    fun keepsASmallJpegAndUsesItsExifRotation() {
        val file = temporary("small.dat", jpeg(4000, 3000, orientation = 6))
        val detected = ImageTypeSniffer.sniff(file) as DetectedImage.Jpeg
        val decision = ImportPlanner.decide(detected)
        assertEquals(ImportDecision.KeepAsIs(90), decision)
    }

    @Test
    fun normalisesPng() {
        val file = temporary("page.png", png(800, 1200))
        val detected = ImageTypeSniffer.sniff(file) as DetectedImage.Png
        assertEquals(800 * 1200, detected.pixels)
        assertEquals(ImportDecision.Normalize(1), ImportPlanner.decide(detected))
    }

    @Test
    fun recognisesUnsupportedContainersWithoutUsingTheName() {
        assertEquals(
            ImportDecision.Reject(ImportPlanner.UNSUPPORTED_MESSAGE),
            ImportPlanner.decide(ImageTypeSniffer.sniff(temporary("photo.jpg", heic()))),
        )
        assertEquals(
            ImportDecision.Reject(ImportPlanner.UNSUPPORTED_MESSAGE),
            ImportPlanner.decide(ImageTypeSniffer.sniff(temporary("photo.png", webp()))),
        )
    }

    @Test
    fun garbageIsUnreadable() {
        val file = temporary("photo.jpg", "not an image at all".toByteArray())
        assertTrue(ImageTypeSniffer.sniff(file) is DetectedImage.Unreadable)
        assertEquals(
            ImportDecision.Reject(ImportPlanner.UNREADABLE_MESSAGE),
            ImportPlanner.decide(ImageTypeSniffer.sniff(file)),
        )
    }

    @Test
    fun summaryListsRejectedFilesAndCountsAddedPhotos() {
        val summary = ImportSummary(
            added = 3,
            rejected = listOf(
                RejectedImport("clip.heic", ImportPlanner.UNSUPPORTED_MESSAGE),
                RejectedImport("notes.txt", ImportPlanner.UNREADABLE_MESSAGE),
            ),
        )
        assertEquals("Imported 3; 2 rejected", summary.headline())
        assertEquals("clip.heic: not supported: HEIC/WebP in this version", rejectLine(summary, 0))
    }

    @Test
    fun cancelledSummarySaysStopped() {
        assertEquals("Import stopped: 2 added", ImportSummary(2, emptyList(), cancelled = true).headline())
    }

    private fun rejectLine(summary: ImportSummary, index: Int): String {
        val rejected = summary.rejected[index]
        return "${rejected.fileName}: ${rejected.reason}"
    }

    private fun temporary(name: String, bytes: ByteArray): File =
        File.createTempFile("import-", "-$name").apply {
            deleteOnExit()
            writeBytes(bytes)
        }

    private fun jpeg(width: Int, height: Int, orientation: Int = 1): ByteArray {
        val app1 = exifApp1(orientation)
        val sof = byteArrayOf(
            0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08,
            (height shr 8).toByte(), height.toByte(),
            (width shr 8).toByte(), width.toByte(),
            0x03,
            0x01, 0x11, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11, 0x01,
        )
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app1 + sof +
            byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    }

    private fun exifApp1(orientation: Int): ByteArray {
        val tiff = byteArrayOf(
            0x49, 0x49, 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00,
            0x01, 0x00,
            0x12, 0x01, 0x03, 0x00, 0x01, 0x00, 0x00, 0x00,
            orientation.toByte(), 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
        )
        val payload = "Exif".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0) + tiff
        val length = payload.size + 2
        return byteArrayOf(
            0xFF.toByte(), 0xE1.toByte(),
            (length shr 8).toByte(), length.toByte(),
        ) + payload
    }

    private fun png(width: Int, height: Int): ByteArray {
        val header = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D,
            0x49, 0x48, 0x44, 0x52,
        )
        val size = byteArrayOf(
            (width shr 24).toByte(), (width shr 16).toByte(), (width shr 8).toByte(), width.toByte(),
            (height shr 24).toByte(), (height shr 16).toByte(), (height shr 8).toByte(), height.toByte(),
        )
        return header + size + ByteArray(5)
    }

    private fun heic(): ByteArray =
        byteArrayOf(0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()) +
            "heic".toByteArray(Charsets.US_ASCII) + ByteArray(8)

    private fun webp(): ByteArray =
        "RIFF".toByteArray(Charsets.US_ASCII) + ByteArray(4) + "WEBP".toByteArray(Charsets.US_ASCII)
}
