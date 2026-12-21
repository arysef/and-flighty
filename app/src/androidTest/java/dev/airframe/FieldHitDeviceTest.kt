package dev.airframe

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import org.junit.Assert.*
import org.junit.Test

class FieldHitDeviceTest {
    private val airport=Airport("AAA","Example","Example","US",Point(40.0,-70.0),"America/New_York")
    private val a=PierGate("A1",WorldPoint(0.0,0.0))
    private val b=PierGate("A2",WorldPoint(4.0,1.0))
    private val remote=PierGate("A3",WorldPoint(98.0,29.0))
    private val terminal=Terminal("Terminal A",listOf(WorldPoint(-140.0,-25.0),WorldPoint(140.0,25.0)),listOf(a,b,remote))
    private val field=FieldLayout(airport,listOf(terminal))

    @Test fun overlappingStandsCannotStealATapFromTheVisibleLabel(){
        val painter=FieldPainter(field,1f)
        val image=Bitmap.createBitmap(400,640,Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(image)
            fun show(x:Double,gate:String="",zone:String="",exclude:RectF?=null) {
                painter.paint(canvas,400f,640f,FieldCamera(x,0.0,400.0),zone,gate,true,null,0f,null,
                    overlays=FieldOverlays(24f,true,false,false,exclude))
            }
            show(0.0)
            assertEquals("A1",painter.hitStation(200f,320f)?.gate)
            // A2 is nearer but there was no space for its label.
            assertEquals("A1",painter.hitStation(204f,319f)?.gate)
            assertEquals("A3",painter.hitStation(298f,291f)?.gate)
            show(0.0,exclude=RectF(270f,260f,345f,321f))
            assertNull(painter.hitStation(298f,291f,near=true))
            show(0.0,"A9","A")
            val target=painter.hitStation(200f,320f)
            assertEquals("Terminal A",target?.terminal)
            assertEquals("",target?.gate)
            show(0.0,"A1","A")
            assertNull(painter.hitStation(204f,319f,near=true))
            show(1500.0)
            assertNull(painter.hitStation(200f,320f,true))
            assertNull(painter.hitStation(298f,291f,true))
        } finally {image.recycle()}
    }
}
