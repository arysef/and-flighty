package dev.airframe

import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@SdkSuppress(minSdkVersion=33)
@RunWith(AndroidJUnit4::class)
class PlanetSurfaceTest {
    @get:Rule val ui=createComposeRule()

    /** Follow the paired thumb gesture into open water west of the
     * Galapagos. The night lights alone are effectively a solid color here.
     * Use the real offline texture, a known sun and no labels or routes. */
    @Test fun openPacificShowsDepthAndColorOnTheUnlitSide() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Airframe
        val repo=app.repo
        runBlocking{repo.waitReady()}
        ui.waitUntil(10000){repo.textures.value!=null}
        val shader=PlanetShader(repo.textures.value!!)
        val pacific=Point(-3.0,-106.0)
        val noon=pacific.vector()
        val midnight=Point(3.0,74.0).vector()
        var sun by mutableStateOf(midnight)
        var radius by mutableFloatStateOf(2.4f)
        var turned by mutableStateOf(false)
        var style by mutableStateOf("Globe")
        ui.setContent{
            Canvas(Modifier.fillMaxSize().testTag("water")) {
                shader.render(drawContext.canvas.nativeCanvas,size.width*.5f,size.height*.5f,
                    size.width*radius,Basis(pacific),sun,style,1,
                    if(turned)size.height else size.width,if(turned)size.width else size.height,false)
            }
        }
        fun water():List<Int>{
            ui.waitForIdle()
            val pixels=ui.onNodeWithTag("water").captureToImage().toPixelMap()
            // Longitudes 114 to 98 W, between the equator and 8 S.
            val w=pixels.width
            val h=pixels.height
            return buildList{
                for(y in h/2-w/9 until h/2+w/5 step 8)for(x in w/6 until w*5/6 step 8){
                    val c=pixels[x,y]
                    add((c.blue*255).toInt() shl 8 or (c.red*255).toInt())
                }
            }
        }
        val automatic=water()
        ui.runOnIdle{sun=noon}
        val day=water()
        ui.runOnIdle{style="Night"}
        val night=water()
        val blues=night.map{it shr 8}.sorted()
        val spread=blues[blues.size*9/10]-blues[blues.size/10]
        val tint=night.map{(it shr 8)-(it and 255)}.average()
        val delta=day.indices.map{(day[it] shr 8)-(night[it] shr 8)}.average()
        android.util.Log.i("GlobePixels","Pacific blue minus red $tint, 10–90 range $spread, day gain $delta")
        assertTrue("Night sea nearly gray ($tint)",tint>10.0)
        assertTrue("Little bathymetry on dark ocean ($spread)",spread>=5)
        assertTrue("Night washed out ($delta)",delta>19.0)
        assertTrue("Forced night and the unlit side must agree",night==automatic)
        ui.runOnIdle{radius=.85f}
        val wide=water()
        val quiet=wide.map{(it shr 8)-(it and 255)}.sorted()[wide.size/2]
        assertTrue("Wide ocean should stay muted ($quiet, $tint)",quiet in 5..13 && tint>quiet+6)
        ui.runOnIdle{radius=2.4f}
        assertTrue("Resizing altered ocean colors",water()==night)
        // Hold the camera still while the available axes swap. No labels,
        // bars or surface recreation can mask a shift in the ocean palette.
        ui.runOnIdle{turned=true}
        assertTrue("Rotation changed the color of open water",water()==night)
    }

    @Test fun theOfflineTilesResolveRidgesAndClearOnReturnToTheWideMap() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Airframe
        val repo=app.repo
        runBlocking{repo.waitReady()}
        ui.waitUntil(10000){repo.textures.value!=null}
        val shader=PlanetShader(repo.textures.value!!)
        val state=GlobeDetailState(repo.globeDetail)
        val center=Point(39.6,-106.35)
        val pose=GlobePose(1080f,center,540f,1080f,1080f*13)
        ui.setContent{
            LaunchedEffect(state){state.follow()}
            Canvas(Modifier.fillMaxSize().testTag("mountains")) {
                shader.render(drawContext.canvas.nativeCanvas,size.width*.5f,size.height*.5f,
                    size.width*13f,Basis(center),center.vector(),"Day",1,size.width,size.height,false,state)
            }
        }
        fun ridge():List<Float>{
            ui.waitForIdle()
            val pixels=ui.onNodeWithTag("mountains").captureToImage().toPixelMap()
            val w=pixels.width
            val h=pixels.height
            return buildList{
                for(y in h*3/8 until h*5/8 step 4)for(x in w/6 until w*5/6 step 4){
                    add(pixels[x,y].green*255)
                    add(pixels[x+2,y+1].green*255)
                }
            }
        }
        fun contrast(p:List<Float>)=p.indices.step(2).map{abs(p[it]-p[it+1])}.average()
        val original=ridge()
        ui.runOnIdle{ state.target(pose,2160f) }
        ui.waitUntil(9000){state.opacity(13f)>.99f}
        val detail=ridge()
        val change=contrast(detail)/contrast(original)
        android.util.Log.i("GlobePixels","Ridge contrast "+contrast(original)+" to "+contrast(detail))
        assertTrue("Offline detail did not sharpen the ground ($change)",change>1.55)
        val window=DetailWindow.at(pose,2160f)!!
        val image=checkNotNull(state.image)
        assertEquals(DetailLevel.LOCAL,image.window.level)
        assertTrue(image.towns.any{it.name=="Boulder" || it.name=="Colorado Springs" || it.name=="Grand Junction"})
        assertSame(image,runBlocking{repo.globeDetail.read(window)})
        ui.runOnIdle{state.target(null,2160f)}
        ui.waitUntil(2000){state.image==null}
        val reverted=ridge()
        assertTrue("Old terrain remained on the shader",original.indices.map{abs(original[it]-reverted[it])}.average()<.2)
    }

    @Test fun firstReadyFrameHasGeographyAndIndependentCameraState(){
        fun bitmap()=Bitmap.createBitmap(32,16,Bitmap.Config.ARGB_8888).apply { eraseColor(0xff56963f.toInt()) }
        val set=PlanetTextures(bitmap(),bitmap(),bitmap())
        set.prepareSurface()
        var source by mutableStateOf<PlanetTextures?>(null)
        var overlay by mutableStateOf(false)
        var section by mutableIntStateOf(0)
        val camera=HomePlanets()
        val shown=mutableListOf<PlanetShader?>()
        val detail=mutableListOf<PlanetShader?>()
        ui.setContent{
            val earth=source
            key(section){
                val ball=rememberPlanet(earth,null,camera)
                if(earth!=null)SideEffect{shown.add(ball.shader)}
            }
            if(overlay){
                val second=rememberPlanet(earth,null)
                SideEffect{detail.add(second.shader)}
            }
        }
        ui.runOnIdle{source=set}
        ui.runOnIdle{
            assertTrue(shown.isNotEmpty())
            assertNotNull("An available texture must not produce a solid navy frame",shown.first())
        }
        // Prepare the next surface without changing the shader used by home.
        set.prepareSurface()
        ui.runOnIdle{overlay=true}
        ui.runOnIdle{
            assertNotNull(detail.first())
            assertNotSame(shown.first(),detail.first())
            section++
        }
        ui.runOnIdle{
            assertTrue(shown.size>1)
            assertTrue(shown.all{it===shown.first()})
        }
    }
}
