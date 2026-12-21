package dev.airframe

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class AirborneApproachTest {
    @Test fun zoomAndGeographyAgreeAcrossTheTransition() {
        for((w,h) in listOf(1080f to 968f,1280f to 382f,720f to 1140f,1440f to 1816f)){
            val widthScale=regionalScale(w,h)
            for(latitude in listOf(-75.5,-43.6,0.0,64.2,80.1)){
                val localRadius=WORLD_M/(2*PI*cos(Math.toRadians(latitude)))
                var last=0f
                var opacity=0f
                for(i in 0..1000){
                    val p=i*.001f
                    val radius=AirborneApproach.globeRadius(p,w,widthScale,latitude)
                    assertTrue("Camera moved backwards at $p",radius>=last)
                    last=radius
                    val mix=AirborneApproach.opacityAt(p)
                    assertTrue(mix in opacity..1f)
                    if(mix>0f){
                        assertEquals(1f,AirborneApproach.centering(p),0f)
                        assertEquals(widthScale*AirborneApproach.regionalRatio(p),
                            (radius/localRadius).toFloat(),.000001f)
                    }
                    opacity=mix
                }
                assertEquals(1f,opacity,0f)
                assertEquals(widthScale,(last/localRadius).toFloat(),.000001f)
            }
        }
    }
}
