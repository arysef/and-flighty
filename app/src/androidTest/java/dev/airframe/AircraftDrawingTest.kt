package dev.airframe

import android.graphics.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AircraftDrawingTest {
    @Test fun allIllustrationsFitBothAnExportAndASmallRow(){
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val stop=Stop(Airport("AAA","Test","Example","US",null,"UTC"),Times())
        val flights=listOf("AA" to "American Airlines", "BA" to "British Airways",
            "UA" to "United Airlines", "ZZ" to "Northwestern Ocean Airways International",
            "DL" to "Delta Air Lines", "KL" to "KLM", "AS" to "Alaska Airlines")
        val profiles=AircraftFamily.entries
        val canvasWidth=480
        val gallery=if(InstrumentationRegistry.getArguments().getString("render")=="yes")
            Bitmap.createBitmap(2*canvasWidth,((profiles.size+1)/2)*172,Bitmap.Config.ARGB_8888) else null
        val sheet=gallery?.let{Canvas(it).apply {drawColor(0xff96c8fa.toInt())}}
        val label=Paint(Paint.ANTI_ALIAS_FLAG).apply {color=0xff153b64.toInt();textSize=15f}
        val jetsByProfile=mutableSetOf<Int>()
        for((index,profile) in profiles.withIndex()){
            val (code,name)=flights[index%flights.size]
            val f=Flight("sample",code,"10",name,stop,stop)
            val fin=tailResource(code)?.let{BitmapFactory.decodeResource(app.resources,it)}
            val art=aircraftPicture(f,fin,profile)
            assertEquals(profile.height,art.height)
            for((w,h) in listOf(1000 to art.height,232 to 59,209 to 100)){
                val pad=6
                val row=Bitmap.createBitmap(w+2*pad,h+2*pad,Bitmap.Config.ARGB_8888)
                val c=Canvas(row)
                c.fitAircraft(art,RectF(pad.toFloat(),pad.toFloat(),w+pad.toFloat(),h+pad.toFloat()))
                val pixels=IntArray(row.width*row.height)
                row.getPixels(pixels,0,row.width,0,0,row.width,row.height)
                var filled=0
                var cut=0
                for(i in pixels.indices) if(pixels[i] ushr 24>0){
                    filled++
                    if(i%row.width !in pad+1 until pad+w-1 || i/row.width !in pad+1 until pad+h-1)cut++
                }
                assertTrue("$profile at ${w}x$h should be visible",filled>w*h/8)
                assertEquals("$profile clipped at ${w}x$h",0,cut)
                if(w==1000)assertTrue("duplicate profile $profile",jetsByProfile.add(pixels.contentHashCode()))
                row.recycle()
            }
            if(sheet!=null){
                val x=canvasWidth*(index%2).toFloat()
                val y=172f*(index/2)
                sheet.drawText(profile.name,x+8,y+19,label)
                sheet.fitAircraft(art,RectF(x+4,y+21,x+canvasWidth-4,y+171))
            }
        }
        if(gallery!=null){
            val folder=File(app.cacheDir,"route-samples").apply{mkdirs()}
            File(folder,"fleet.png").outputStream().use{gallery.compress(Bitmap.CompressFormat.PNG,100,it)}
            gallery.recycle()
        }
    }
}
