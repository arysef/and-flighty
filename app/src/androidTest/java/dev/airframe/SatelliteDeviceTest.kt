package dev.airframe

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SatelliteDeviceTest {
    @get:Rule val ui=createComposeRule()
    private fun jpeg(size:Int=256):ByteArray {
        val b=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888)
        b.eraseColor(0xff224022.toInt())
        return ByteArrayOutputStream().use {
            assertTrue(b.compress(Bitmap.CompressFormat.JPEG,88,it))
            b.recycle()
            it.toByteArray()
        }
    }

    @Test fun coalescesRequestsRejectsInvalidImagesAndClearsMemory() {
        val calls=AtomicInteger()
        val data=jpeg()
        val tiles=SatelliteTiles { key->
            calls.incrementAndGet()
            delay(35)
            when(key.y){
                0->data
                1->jpeg(16)
                2->data.copyOf(data.size-2)
                else->null
            }
        }
        val first=SatelliteTile(9,0,0)
        runBlocking {
            val results=List(8){async{tiles.get(first)}}.awaitAll()
            assertNotNull(results.first())
            assertTrue(results.all{it===tiles.peek(first)})
            assertEquals(1,calls.get())
            for(i in 1..3)repeat(2){assertNull(tiles.get(first.copy(y=i)))}
            assertEquals(4,calls.get())
            tiles.clear()
            assertNull(tiles.peek(first))
        }
    }

    @Test fun zoomDuringDownloadCancelsOldDetailAndCannotReplaceANewerView() {
        Assume.assumeTrue(android.os.Build.HARDWARE=="ranchu")
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val repo=app.repository()
        runBlocking{repo.waitReady()}
        val data=jpeg()
        val started=AtomicInteger()
        val cancelled=AtomicInteger()
        val tiles=SatelliteTiles { key->
            if(key.z==11) {
                started.incrementAndGet()
                try {awaitCancellation()} finally {cancelled.incrementAndGet()}
            }
            data
        }
        val map=SatelliteMap(tiles,repo)
        fun pose(scale:Float)=GlobePose(1080f,Point(51.95,-4.0),540f,800f,
            AirborneApproach.globeRadius(1f,1f,scale,51.95))
        ui.setContent {LaunchedEffect(map){map.follow(true)}}
        map.aim(pose(.014f),1600f)
        ui.waitUntil(12_000){started.get()>0}
        assertEquals(9,map.image?.area?.z)
        map.aim(pose(.032f),1600f)
        ui.waitUntil(12_000){map.ready==12}
        assertEquals(12,map.image?.area?.z)
        assertTrue(cancelled.get()>0)
        map.aim(null,1600f)
        ui.waitUntil(5000){map.image==null}
        assertNull(map.ready)
    }
}
