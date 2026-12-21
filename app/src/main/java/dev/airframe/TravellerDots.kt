package dev.airframe

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.runtime.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.CustomAccessibilityAction
import kotlin.math.hypot

@Composable internal fun rememberTravellerDots(routes:List<Flight>,at:Long):TravellerDots? {
    if(routes.isEmpty() || !prefs.mapRoutes)return null
    val n=nav
    val library=state.library
    val me=prefs.showMeInFriends
    val marks=remember(routes,library,me,at){library.mapTravellers(routes,me,at)}
    if(marks.isEmpty())return null
    val photos=marks.map{mark->key(mark.portrait){rememberPortrait(mark.portrait)?.asAndroidBitmap()}}
    val owner=library.cloud.accountId
    return remember(n,owner,marks,photos) {
        TravellerDots(marks,photos) { mark -> n.revealTraveller(owner,mark) }
    }
}

/** The expanded map waits for a possible second tap before recentering.
 * A portrait has a single action. Resolve its hit on release immediately,
 * leaving both pan and pinch free to claim the gesture before then. */
@Composable internal fun Modifier.travellerTaps(pins:TravellerDots?):Modifier {
    if(pins==null)return this
    val current by rememberUpdatedState(pins)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false)
            val original=current
            val target=original.hit(down.position)?:return@awaitEachGesture
            val up=waitForUpOrCancellation()?:return@awaitEachGesture
            up.consume()
            // The globe can still be settling under a stationary fingertip.
            // Never transfer that tap to a different traveller or account.
            val latest=current
            if(target.acceptsRelease(latest.hit(up.position),latest.offers(target),
                    (up.position-down.position).getDistance(),viewConfiguration.touchSlop)){
                original.select(target) // rechecks ownership and sharing at release
            }
        }
    }
}

/** The tap target is the last painted portrait, using the same projection as
 * the route. Keep geometry out of Compose state to avoid a second draw pass
 * or a delayed touch target while the globe is moving. */
internal class TravellerDots(marks:List<MapTraveller>,photos:List<Bitmap?>,private val open:(MapTraveller)->Boolean) {
    private class Pin(val mark:MapTraveller,picture:Bitmap?) {
        val vector=mark.anchor.vector()
        val face=picture?.let{image->
            BitmapShader(image,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply{
                    setScale(28f/image.width,28f/image.height)
                    postTranslate(-14f,-14f)
                })
            }
        }
        var anchor=Offset.Zero
        var direction=-1
    }
    private val all=marks.mapIndexed{i,m->Pin(m,photos[i])}
    private val drawn=ArrayList<Pin>(4)
    private val slots=ArrayList<PortraitSlot>(4)
    private var dp=1f
    private val fill=LinearGradient(-7f,-14f,7f,14f,0xffb6a1fc.toInt(),0xff7652df.toInt(),Shader.TileMode.CLAMP)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply{
        textAlign=Paint.Align.CENTER
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        textSize=13f
        strokeCap=Paint.Cap.ROUND
    }

    val actions=marks.map{m->CustomAccessibilityAction(m.action){open(m)}}

    fun select(target:MapTraveller)=open(target)
    fun offers(target:MapTraveller)=all.any{it.mark==target}

    fun hit(pt:Offset):MapTraveller? {
        var best=-1
        var distance=24f*24f
        for(i in slots.indices) {
            val d=slots[i].distanceSquared(pt.x/dp,pt.y/dp)
            if(d<distance){distance=d;best=i}
        }
        return drawn.getOrNull(best)?.mark
    }

    fun clear() {
        slots.clear()
        drawn.clear()
    }

    fun plan(view:FlatViewport,density:Float,avoid:List<RectF>,
             project:(Point,Vector3)->Offset?) {
        dp=density
        clear()
        val pad=17.5f*dp
        for(pin in all) {
            val pt=project(pin.mark.anchor,pin.vector)?:continue
            val spot=view.portrait(pt.x/dp,pt.y/dp,pin.direction,slots){x,y->
                val a=x*dp
                val b=y*dp
                avoid.any{it.right>a-pad && it.left<a+pad && it.bottom>b-pad && it.top<b+pad}
            }?:continue
            pin.anchor=pt/dp
            pin.direction=spot.direction
            drawn.add(pin)
            slots.add(spot)
        }
        for(s in slots)view.occupy(s.x-18f,s.y-18f,s.x+18f,s.y+18f)
    }

    fun reserve(occupied:MutableList<RectF>) {
        for(s in slots)occupied.add(RectF((s.x-19)*dp,(s.y-19)*dp,(s.x+19)*dp,(s.y+19)*dp))
    }

    fun paint(c:Canvas,opacity:Float=1f) {
        if(drawn.isEmpty() || opacity<=0f)return
        if(opacity>=1f)c.save()
        else c.saveLayerAlpha(null,(opacity*255f).toInt())
        c.scale(dp,dp)
        val p=paint
        // Tiny stems end at the route dot. Paint all of them first so no
        // passenger's marker can cross the face of another nearby traveler.
        for(i in drawn.indices) {
            val a=drawn[i].anchor
            val s=slots[i]
            val dx=s.x-a.x
            val dy=s.y-a.y
            val r=4f/hypot(dx,dy)
            val x=a.x+dx*r
            val y=a.y+dy*r
            p.color=0x5525274a
            p.strokeWidth=2.75f
            c.drawLine(x,y,s.x,s.y,p)
            p.color=0xeef5f2ff.toInt()
            p.strokeWidth=1.45f
            c.drawLine(x,y,s.x,s.y,p)
        }
        for(i in drawn.indices) {
            val pin=drawn[i]
            val s=slots[i]
            c.save()
            c.translate(s.x,s.y)
            p.color=Color.WHITE
            p.setShadowLayer(3.1f,0f,1.2f,0x79051932)
            c.drawCircle(0f,0f,15.75f,p)
            p.clearShadowLayer()
            p.shader=pin.face?:fill
            c.drawCircle(0f,0f,14f,p)
            p.shader=null
            if(pin.face==null)c.drawText(pin.mark.initial,0f,-(p.ascent()+p.descent())*.5f,p)
            c.restore()
        }
        c.restore()
    }
}
