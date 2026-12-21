package dev.airframe

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.*

@RunWith(AndroidJUnit4::class)
class ShareEditorDeviceTest {
    @get:Rule val ui=createComposeRule()

    private fun stamp()=Bitmap.createBitmap(480,480,Bitmap.Config.ARGB_8888).apply{
        val pen=Paint(Paint.ANTI_ALIAS_FLAG)
        val canvas=Canvas(this)
        // An asymmetric registration mark exposes both tilt and translation.
        pen.color=Color.RED
        canvas.drawCircle(152f,191f,52f,pen)
        pen.color=Color.GREEN
        canvas.drawCircle(340f,257f,36f,pen)
    }
    private fun image(print:SharePrint,at:Placement):Bitmap {
        val out=ByteArrayOutputStream()
        print.write(out,at)
        val bytes=out.toByteArray()
        val decoded=BitmapFactory.decodeByteArray(bytes,0,bytes.size)
        assertEquals(print.width,decoded.width)
        assertEquals(print.height,decoded.height)
        return decoded
    }
    private fun center(b:Bitmap,red:Boolean):Offset {
        val pixels=IntArray(b.width*b.height)
        b.getPixels(pixels,0,b.width,0,0,b.width,b.height)
        var x=0L
        var y=0L
        var n=0
        for(i in pixels.indices){
            val p=pixels[i]
            if(Color.alpha(p)<235 || Color.blue(p)>30)continue
            if(red && Color.red(p)>226 && Color.green(p)<30 ||
                !red && Color.green(p)>226 && Color.red(p)<30){
                x+=i%b.width;y+=i/b.width;n++
            }
        }
        assertTrue("Reference mark visible",n>20)
        return Offset((x.toFloat()/n+.5f)/b.width,(y.toFloat()/n+.5f)/b.height)
    }
    @Test fun offCenterPinchAndTurnMatchTheExportAndDoubleTapResets(){
        val print=SharePrint(stamp(),ShareSubject.STAMP,ShareShape.PORTRAIT,ShareBackdrop.NIGHT,null)
        val placement=mutableStateOf(Placement(.44f,.03f,-.03f,0f))
        ui.setContent{Box(Modifier.size(224.dp,280.dp)){ShareCanvas(print,true,placement)}}
        val view=ui.onNodeWithTag("share-preview")
        val initial=view.captureToImage().asAndroidBitmap()
        val point=center(initial,true)
        view.performTouchInput{
            val pivot=Offset(point.x*width,point.y*height)
            down(0,pivot-Offset(.13f*width,0f))
            down(1,pivot+Offset(.13f*width,0f))
            for(i in 1..16){
                val distance=width*(.13f+i*.004f)
                val angle=i*.025f
                val displacement=Offset(cos(angle)*distance,sin(angle)*distance)
                updatePointerTo(0,pivot-displacement)
                updatePointerTo(1,pivot+displacement)
                move(18)
            }
            up(0);up(1)
        }
        val placed=ui.runOnIdle{placement.value}
        assertTrue("Gesture zoomed the stamp: $placed",placed.size>.51f)
        assertTrue("Gesture rotated the stamp: $placed",placed.tilt>8f)
        val preview=view.captureToImage().asAndroidBitmap()
        val file=image(print,placed)
        val anchored=center(preview,true)
        assertEquals(point.x,anchored.x,.009f)
        assertEquals(point.y,anchored.y,.009f)
        for(red in listOf(true,false)){
            val visible=center(preview,red)
            val saved=center(file,red)
            assertEquals(visible.x,saved.x,.006f)
            assertEquals(visible.y,saved.y,.006f)
        }
        view.performTouchInput{advanceEventTime(400);doubleClick()}
        ui.runOnIdle{assertEquals(print.initial,placement.value)}
    }

    @Test fun transparentCutoutContainsNoPreviewGridOrPhotograph(){
        val photo=Bitmap.createBitmap(600,200,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.YELLOW)}
        val print=SharePrint(stamp(),ShareSubject.STAMP,ShareShape.CUTOUT,ShareBackdrop.PHOTO,photo)
        val file=image(print,Placement(.3f,-.2f,.3f,42f))
        assertEquals(0,Color.alpha(file.getPixel(0,0)))
        assertEquals(0,Color.alpha(file.getPixel(540,540)))
        assertEquals(152/480f,center(file,true).x,.002f)
        assertEquals(257/480f,center(file,false).y,.002f)
        val story=SharePrint(stamp(),ShareSubject.STAMP,ShareShape.STORY,ShareBackdrop.PHOTO,photo)
        val saved=image(story,story.initial)
        assertEquals(1920,saved.height)
        assertEquals(Color.YELLOW,saved.getPixel(10,10))
        assertEquals(Color.YELLOW,saved.getPixel(1079,1919))
    }
}
