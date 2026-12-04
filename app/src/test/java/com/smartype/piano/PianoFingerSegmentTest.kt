package com.smartype.piano

import com.pico.spatial.core.math.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PianoFingerSegmentTest {
    private val up = Vector3(0f, 1f, 0f)

    @Test
    fun flatFingerGetsSmallLiftAboveItsOwnMidpoint() {
        val segment = requireNotNull(PianoFingerSegment.from(Vector3(0f, .02f, 0f), Vector3(.02f, .02f, 0f)))
        val point = segment.lightPosition(up)
        assertEquals(.01f, point.x, 1e-6f)
        assertEquals(.0225f, point.y, 1e-6f)
        assertEquals(0f, point.z, 1e-6f)
    }

    @Test
    fun bentFingerLiftIsPerpendicularAndDoesNotExceedTwoPointFiveMillimeters() {
        val segment = requireNotNull(PianoFingerSegment.from(Vector3(0f, 0f, 0f), Vector3(.014f, .014f, 0f)))
        val shift = segment.lightPosition(up) - segment.center
        assertEquals(0f, shift.x + shift.y, 1e-6f)
        assertTrue(shift.y > 0f && shift.length() <= .0025f)
    }

    @Test
    fun verticalAndInvalidJointsDoNotCreateSidewaysOffset() {
        val start = Vector3(0f, 0f, 0f)
        val vertical = requireNotNull(PianoFingerSegment.from(start, Vector3(0f, .02f, 0f)))
        assertEquals(0f, (vertical.lightPosition(up) - vertical.center).length(), 1e-6f)
        assertNull(PianoFingerSegment.from(start, start))
    }
}
