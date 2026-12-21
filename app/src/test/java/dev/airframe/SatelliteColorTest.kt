package dev.airframe

import org.junit.Assert.*
import org.junit.Test

class SatelliteColorTest {
    private fun rgb(r:Int,g:Int,b:Int)=(255 shl 24) or (r shl 16) or (g shl 8) or b
    private fun channels(pixel:Int)=listOf(pixel ushr 16 and 255,pixel ushr 8 and 255,pixel and 255)

    @Test fun welshFieldsAndCoastalWaterKeepDistinctDaylightColors() {
        val pixels=intArrayOf(rgb(32,58,24),rgb(24,55,46),rgb(13,29,46))
        SatelliteColor.grade(pixels)
        fun near(pixel:Int,r:Int,g:Int,b:Int) {
            channels(pixel).zip(listOf(r,g,b)).forEach{(actual,expected)->
                assertEquals(expected.toDouble(),actual.toDouble(),7.0)
            }
        }
        near(pixels[0],124,132,80)
        near(pixels[1],52,81,101)
        near(pixels[2],52,81,101)
    }

    @Test fun neutralRampPreservesShadowDetailAndHighlightOrder() {
        val ramp=IntArray(256){rgb(it,it,it)}
        SatelliteColor.grade(ramp)
        val levels=ramp.map{it and 255}
        for(i in ramp.indices)assertEquals(rgb(levels[i],levels[i],levels[i]),ramp[i])
        assertTrue(levels.zipWithNext().all{(a,b)->b>=a && b-a<=6})
        assertTrue(levels[0]<levels[8] && levels[8]<levels[24])
        assertTrue(levels[220]<levels[245] && levels[245]<levels[255])
        assertEquals(-1,ramp.last())
    }

    @Test fun dryLandAndCityStayWarmRegardlessOfAdjacentTiles() {
        val city=rgb(68,67,47)
        val desert=rgb(180,140,90)
        val first=intArrayOf(city,desert,rgb(254,254,255))
        val second=intArrayOf(rgb(3,11,17),city,desert)
        SatelliteColor.grade(first)
        SatelliteColor.grade(second)
        for(i in 0..1) {
            assertEquals(first[i],second[i+1])
            val (r,g,b)=channels(first[i])
            assertTrue(r>=g && g>b && r<255)
        }
    }
}
