package com.mogs.scanner.data.repo

import org.junit.Assert.assertEquals
import org.junit.Test

class RevisionPolicyTest {

    private val current = PageContent("contour", "filter", rotation = 0)

    @Test
    fun identicalContentKeepsTheRevision() {
        assertEquals(7L, RevisionPolicy.nextRevision(current, current.copy(), currentRevision = 7))
    }

    @Test
    fun aContourChangeBumpsTheRevision() {
        val updated = current.copy(contourJson = "different contour")

        assertEquals(8L, RevisionPolicy.nextRevision(current, updated, currentRevision = 7))
    }

    @Test
    fun aFilterChangeBumpsTheRevision() {
        val updated = current.copy(filterSpecJson = "different filter")

        assertEquals(8L, RevisionPolicy.nextRevision(current, updated, currentRevision = 7))
    }

    @Test
    fun aRotationChangeBumpsTheRevision() {
        val updated = current.copy(rotation = 90)

        assertEquals(8L, RevisionPolicy.nextRevision(current, updated, currentRevision = 7))
    }

    @Test
    fun severalChangesInOneWriteBumpOnlyOnce() {
        val updated = PageContent("contour", "filter", rotation = 180)

        assertEquals(8L, RevisionPolicy.nextRevision(current, updated, currentRevision = 7))
    }
}
