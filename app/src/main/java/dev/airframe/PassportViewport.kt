package dev.airframe

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlin.math.*

/** The printed map has a fixed aspect ratio. Offsets and touch points
 * are fractions of its width and height, so changing device size cannot
 * move a route away from the middle of the paper. */
internal data class PassportViewport(
    val zoom:Float=1f, val left:Float=0f, val top:Float=0f
) {
    fun transform(x:Float,y:Float,panX:Float,panY:Float,scale:Float):PassportViewport {
        if(!scale.isFinite() || scale<=0f || !x.isFinite() || !y.isFinite() ||
            !panX.isFinite() || !panY.isFinite())return this
        val next=(zoom*scale).coerceIn(1f,8f)
        if(next<=1.00001f)return PassportViewport()
        val ratio=next/zoom
        fun move(start:Float,pivot:Float,delta:Float)=
            (pivot+(start-pivot)*ratio+delta).coerceIn(1f-next,0f)
        return PassportViewport(next,move(left,x,panX),move(top,y,panY))
    }

    fun fit(t:Float):PassportViewport {
        if(t>=1f)return PassportViewport()
        if(t<=0f || zoom<=1f)return this
        val next=zoom.pow(1f-t)
        val ratio=(next-1f)/(zoom-1f)
        return PassportViewport(next,left*ratio,top*ratio)
    }

    fun focus(page:PassportProjection):PassportFocus? {
        if(zoom<=1.001f)return null
        val x=(.5f-left)/zoom*PassportProjection.WIDTH
        val y=(.5f-top)/zoom*PassportProjection.HEIGHT
        return PassportFocus(page.location(x,y),zoom)
    }
}

/** Translate the piece of paper under the report center into an actual
 * geographic camera when the user then opens the full map. */
internal data class PassportFocus(val place:Point,val zoom:Float) {
    private val cosine=cos(Math.toRadians(place.lat)).coerceAtLeast(.38).toFloat()
    fun globe(home:GlobePose):GlobePose {
        val r=home.width*PassportProjection.SCALE*zoom*180f/PI.toFloat()/PassportProjection.WIDTH/cosine
        // The paper can show more than a hemisphere. Keep some of
        // the user's enlargement even for a low-latitude close-up.
        return home.copy(center=place,r=max(home.r*sqrt(zoom),r))
    }
    fun chart(home:ChartPose,factor:Float):ChartPose {
        val scale=max(home.pixels*sqrt(zoom),home.width*PassportProjection.SCALE*zoom/PassportProjection.WIDTH/factor)
        return home.copy(
            x=home.x+wrapped(home.center.lon-place.lon).toFloat()*scale*factor,
            y=home.y+(place.lat-home.center.lat).toFloat()*scale,pixels=scale)
    }
}

internal val LocalPassportFocus=compositionLocalOf<PassportFocus?>{ null }

/** The report owns its camera outside the lazily recycled map item.
 * Returning from statistics or a larger map restores the same piece of
 * paper. A new year or a different person's passport starts at world fit. */
internal class PassportCamera(initial:PassportViewport=PassportViewport()) {
    var view by mutableStateOf(initial)
    val moved by derivedStateOf{view.zoom>1.001f}

    companion object {
        val saver=listSaver<PassportCamera,Float>(
            save={with(it.view){listOf(zoom,left,top)}},
            restore={PassportCamera(PassportViewport(it[0],it[1],it[2]))})
    }
}

@Composable internal fun rememberPassportCamera(book:LogBook):PassportCamera =
    rememberSaveable(book.year,book.member,saver=PassportCamera.saver){PassportCamera()}

@Composable internal fun PrintedMap(
    book:LogBook, print:PrintedPassport?, camera:PassportCamera, open:()->Unit
) {
    val motion=rememberMapReset(camera)
    fun fit(){
        val origin=camera.view
        motion.start(268){camera.view=origin.fit(it)}
    }
    fun enlarge(x:Float,y:Float) {
        val origin=camera.view
        motion.start(225){camera.view=origin.transform(x,y,0f,0f,2f.pow(it))}
    }
    val gestures=Modifier.mapGestures(camera,false,onTap={open()},allowPan={camera.moved},
        onDoubleTap={point,size->
            if(camera.moved)fit()
            else if(size.width>0 && size.height>0)enlarge(point.x/size.width,point.y/size.height)
        }){point,pan,scale,size->
        if(size.width>0 && size.height>0){
            motion.stop()
            camera.view=camera.view.transform(point.x/size.width,point.y/size.height,
                pan.x/size.width,pan.y/size.height,scale)
        }
    }
    Box(Modifier.fillMaxWidth().clipToBounds()){
        PassportMap(book,Modifier.fillMaxWidth().then(gestures).semantics {
            onClick("Expand map"){open();true}
            customActions=if(camera.moved)listOf(CustomAccessibilityAction("Fit passport map"){fit();true})
                else listOf(CustomAccessibilityAction("Zoom into passport map"){enlarge(.5f,.5f);true})
        },print=print,camera=camera)
        if(camera.moved) Box(Modifier.align(Alignment.TopEnd).padding(end=10.dp,top=5.dp)) {
            RoundIcon(Icons.Rounded.ZoomOutMap,"Fit passport map",{fit()},size=34,
                fill=Color(0xcf150840),fg=Color.White)
        }
    }
}
