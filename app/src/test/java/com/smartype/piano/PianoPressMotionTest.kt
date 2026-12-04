package com.smartype.piano

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PianoPressMotionTest {
    private val motion = PianoPressMotion()
    private fun ms(time: Long) = time * 1_000_000L

    @Test fun aTapBetweenRenderFramesStillDepressesTheKey() {
        motion.press("KeyY", ms(0))
        motion.release("KeyY", ms(5))
        assertEquals(1f, motion.sample(ms(24)).getValue("KeyY"), .001f)
        assertTrue(motion.sample(ms(52)).getValue("KeyY") in .01f.. .99f)
        assertTrue(motion.sample(ms(100)).isEmpty())
    }

    @Test fun twoPhysicalKeysAtTheSamePitchMoveIndependently() {
        motion.press("KeyY", ms(0))
        motion.press("Comma", ms(10))
        motion.release("KeyY", ms(70))
        val sample = motion.sample(ms(100))
        assertTrue(sample.getValue("KeyY") in .01f.. .99f)
        assertEquals(1f, sample.getValue("Comma"), .001f)
        motion.clear()
        assertTrue(motion.sample(ms(101)).isEmpty())
    }

    @Test fun repeatingDuringReboundContinuesFromTheCurrentDepth() {
        motion.press("KeyY", ms(0))
        motion.release("KeyY", ms(50))
        val depth = motion.sample(ms(80)).getValue("KeyY")
        motion.press("KeyY", ms(80))
        assertEquals(depth, motion.sample(ms(80)).getValue("KeyY"), .001f)
        assertEquals(1f, motion.sample(ms(110)).getValue("KeyY"), .001f)
    }
}
