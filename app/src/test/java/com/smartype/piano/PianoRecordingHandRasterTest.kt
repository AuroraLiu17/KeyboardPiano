package com.smartype.piano

import com.pico.spatial.core.math.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PianoRecordingHandRasterTest {
    @Test
    fun theFingerWebIsContinuousAndTheTipsRemainSeparate() {
        val projection = arrayOf(floatArrayOf(20f, 0f, 0f, 0f), floatArrayOf(0f, 18f, 0f, -.7f),
            floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 1f))
        val raster = PianoRecordingHandRaster(64, 64, projection, ShortArray(64 * 64) { 2000 })
        val surface = PianoRecordingHandSurface(raster)
        val palm = Vector3(0f, 0f, .025f)
        val left = Vector3(-.012f, 0f, .083f)
        val right = Vector3(.012f, 0f, .083f)
        surface.begin(listOf(palm, left, right), Vector3(.033f, .018f, .034f))
        surface.ellipsoid(palm, Vector3(.024f, .010f, .023f), .005f)
        for (tip in listOf(left, right)) {
            surface.capsule(Vector3(tip.x, 0f, .040f), tip, .006f, .005f, 1.1f, .004f)
        }
        surface.draw(Vector3(0f, 0f, 0f), Vector3(1f, 0f, 0f), Vector3(0f, 1f, 0f), Vector3(0f, 0f, -1f), 1f)

        assertNotEquals(0, raster.pixels[30 * 64 + 32])
        assertNotEquals(0, raster.pixels[14 * 64 + 24])
        assertNotEquals(0, raster.pixels[14 * 64 + 40])
        assertEquals(0, raster.pixels[14 * 64 + 32])
    }

    @Test
    fun theStageOccludesTheHandAndClearingRemovesThePreviousPose() {
        val scene = ShortArray(64) { pixel -> if (pixel % 8 < 4) 500 else 2000 }
        val raster = PianoRecordingHandRaster(8, 8, emptyArray(), scene)

        draw(raster, 1f, 0xab7850)

        assertEquals(0, raster.pixels[2 * 8 + 2])
        assertEquals(0xffab7850.toInt(), raster.pixels[2 * 8 + 4])
        assertNotNull(raster.bounds)

        raster.clear()
        assertEquals(0, raster.pixels[2 * 8 + 4])
        assertNull(raster.bounds)
    }

    @Test
    fun aNearFingerWinsRegardlessOfMeshOrder() {
        val raster = PianoRecordingHandRaster(8, 8, emptyArray(), ShortArray(64) { 2000 })

        draw(raster, 1.25f, 0xd0a085)
        draw(raster, 1f, 0x704a3a)
        assertEquals(0xffd0a085.toInt(), raster.pixels[2 * 8 + 2])

        raster.clear()
        draw(raster, 1f, 0x704a3a)
        draw(raster, 1.25f, 0xd0a085)
        assertEquals(0xffd0a085.toInt(), raster.pixels[2 * 8 + 2])
    }

    private fun draw(raster: PianoRecordingHandRaster, depth: Float, pigment: Int) {
        fun at(x: Float, y: Float) = PianoRecordingHandRaster.Vertex(x, y, depth, 1f, pigment)
        raster.triangle(at(1f, 1f), at(7f, 1f), at(1f, 7f))
    }
}
