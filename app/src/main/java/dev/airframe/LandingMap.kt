package dev.airframe

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.*

/** The outgoing and incoming views both use north-up Web Mercator metres.
 * Match scale and center on frame zero, then ease the camera across octaves.
 * This never supplies or interpolates an aircraft location. */
internal data class LandingViewport(val center:WorldPoint,val span:Double) {
    fun camera(field:WorldPoint,goal:FieldCamera,fraction:Float):FieldCamera {
        val start=center.relativeTo(field)
        if(fraction<=0f)return FieldCamera(start.x,start.y,span)
        if(fraction>=1f)return goal
        val width=span*(goal.span/span).pow(fraction.toDouble())
        val left=if(abs(span-goal.span)<1e-5)1.0-fraction else (width-goal.span)/(span-goal.span)
        return FieldCamera(goal.x+(start.x-goal.x)*left,goal.y+(start.y-goal.y)*left,width)
    }

    /** The globe and the field overlap only after the globe has centered
     * on focus. Match metres per pixel and the vertical offset of the pivot
     * at every frame of that overlap, including tall and wide windows. */
    companion object {
        fun approach(focus:Point,width:Float,height:Float,density:Float,status:Float):LandingViewport {
            val scale=regionalScale(width,height)
            val pivot=regionalPivot(height,density,status)
            val center=focus.mercator()
            return LandingViewport(WorldPoint(center.x,center.y+(pivot-height*.5f)/scale),width.toDouble()/scale)
        }
    }
    fun opening(focus:Point,p:Float):LandingViewport {
        val ratio=AirborneApproach.regionalRatio(p)
        if(ratio>=1f)return this
        val anchor=focus.mercator()
        return LandingViewport(WorldPoint(center.x,anchor.y+(center.y-anchor.y)/ratio),span/ratio)
    }

    fun near(destination:WorldPoint):Boolean {
        val offset=destination.relativeTo(center)
        return span in 2000.0..260000.0 && hypot(offset.x,offset.y)<min(66000.0,span*.82)
    }
}

/** A reference to already rendered public geography, local to this visit.
 * No captured screen, live markers, passenger data, disk write or extra request. */
internal class LandingMemory {
    class Frame(val viewport:LandingViewport,val tile:RegionalTerrain?,val observation:Long,
                val intro:AirborneApproach?=null)
    var last:Frame?=null
    fun capture(tile:RegionalTerrain,center:WorldPoint,x:Float,y:Float,unit:Float,w:Float,h:Float,observation:Long){
        if(unit<=0f || !unit.isFinite())return
        val camera=WorldPoint(center.x+(w*.5-x)/unit,center.y+(y-h*.5)/unit)
        last=Frame(LandingViewport(camera,w.toDouble()/unit),tile,observation)
    }
}

internal class LandingMap(frame:LandingMemory.Frame) {
    private var initial:LandingMemory.Frame?=frame
    val progress=Animatable(0f)
    var done by mutableStateOf(false)
        private set
    fun finish(){done=true;initial=null}
    val intro get()=initial?.intro
    fun base()=initial?.tile?.takeIf{it.key.photo!=null}?.let{FieldPhoto(it.key.square,it.image)}
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    private val region=RectF()
    fun camera(field:WorldPoint,goal:FieldCamera):FieldCamera {
        val frame=initial?:return goal
        val start=frame.intro?.let { frame.viewport.opening(it.focus,it.fraction) }?:frame.viewport
        return start.camera(field,goal,progress.value)
    }
    fun blend(canvas:Canvas,w:Float,h:Float,field:WorldPoint?=null,camera:FieldCamera?=null) {
        val p=progress.value
        if(p>.81f)return
        val initial=initial?:return
        val tile=initial.tile?:return
        val origin=tile.center.relativeTo(field?:initial.viewport.center)
        val scale=w/(camera?.span?:initial.viewport.span)
        val x=w*.5+(origin.x-(camera?.x?:0.0))*scale
        val y=h*.5-(origin.y-(camera?.y?:0.0))*scale
        val half=tile.key.square.side*scale*.5
        region.set((x-half).toFloat(),(y-half).toFloat(),(x+half).toFloat(),(y+half).toFloat())
        val fade=((p-.21f)/.6f).coerceIn(0f,1f)
        paint.alpha=(255*(1f-fade*fade*(3f-2f*fade))).roundToInt()
        canvas.drawBitmap(tile.image,null,region,paint)
    }
}

@Composable internal fun rememberLanding(memory:LandingMemory,enabled:Boolean,destination:Point?,now:Long,
                                         ready:Boolean):LandingMap? {
    val map=remember(memory,enabled){
        val last=memory.last
        if(enabled && last!=null && destination!=null && now-last.observation in -15000L..90000L &&
            last.viewport.near(destination.mercator()) && ValueAnimator.areAnimatorsEnabled())
            LandingMap(last) else null
    }?:return null
    if(map.done)return null
    val loaded by rememberUpdatedState(ready)
    LaunchedEffect(map){
        // Give a cached terminal a few frames. Do not hold the user on a
        // previous flight view while waiting for a remote or unavailable field.
        if(!loaded)withTimeoutOrNull(360){snapshotFlow{loaded}.first{it}}
        // Contact can arrive while the globe is still moving. Keep that
        // same camera running, without retaining the airborne marker or
        // waiting for an aircraft feed. It already drives the field fade.
        map.intro?.let { camera->
            camera.ready.complete(Unit)
            if(!loaded){map.finish();return@LaunchedEffect}
            camera.ended.await()
            if(camera.fraction<1f){map.finish();return@LaunchedEffect}
        }
        if(loaded)map.progress.animateTo(1f,tween(1030,easing=CubicBezierEasing(.32f,.02f,.28f,1f)))
        else map.progress.animateTo(.82f,tween(220))
        map.finish()
    }
    return map
}

/** A pan or quick scale always wins over an automatic camera. */
internal fun Modifier.interruptLanding(map:LandingMap?):Modifier {
    if(map==null)return this
    return pointerInput(map){
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            map.finish()
        }
    }
}
