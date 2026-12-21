package dev.airframe

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import kotlin.math.*

/** Sample the distance back to the preview at draw time. Only the
 * closing transition needs it, so a drag never recomposes the tab. */
internal class MapReturnTiming {
    var extraMs=0
        private set
    fun record(preview:Float,expanded:Float) {
        val stops=if(preview>0f && expanded>0f)abs(log2(expanded/preview)) else 0f
        extraMs=((stops-.8f)*76f).coerceIn(0f,232f).roundToInt()
    }
}

/** The tab and its measured list stay mounted while a map is open.
 * Take the original camera once, before the sheet starts moving. */
internal class HomeMapVisit(
    val entry:Entry, val showing:Boolean,
    val sheet:State<Float>, val cover:State<Float>, val travel:State<Float>, val timing:MapReturnTiming
)
internal val LocalHomeMap = compositionLocalOf<HomeMapVisit?> { null }

internal fun Entry.tabMap(depth:Int):Boolean {
    val map=page as? Page.MapView ?:return false
    return depth==2 && map.airport==null && map.inboundOf==null && !map.aircraft
}

@Composable internal fun rememberHomeMapVisit():HomeMapVisit? {
    val n=nav
    return rememberExpandedMap(n.stack.last().takeIf{it.tabMap(n.stack.size)})
}

@Composable internal fun rememberExpandedMap(current:Entry?):HomeMapVisit? {
    var previous by remember{mutableStateOf<Entry?>(null)}
    val timing=remember(current?:previous){MapReturnTiming()}
    // Freeze the duration at dismissal. The returning map continues to
    // draw until its lettering gives way to the preview.
    val extra=remember(current){if(current==null)timing.extraMs else 0}
    val transition=updateTransition(current!=null,label="Full map")
    val slide=transition.animateFloat(transitionSpec={
        if(targetState)tween(338,easing=CubicBezierEasing(.21f,.73f,.23f,1f))
        else tween(284+extra*3/4,easing=CubicBezierEasing(.17f,.73f,.28f,1f))
    },label="Sheet"){if(it)1f else 0f}
    // Start the sheet and header first. Bringing up both Earth layers
    // on the first moving frame also makes the GPU compile the shaders
    // for both translucent control groups on that same frame.
    val cover=transition.animateFloat(transitionSpec={
        if(targetState)tween(64,43) else tween(66,211+extra)
    },label="Map labels"){if(it)1f else 0f}
    val travel=transition.animateFloat(transitionSpec={
        if(targetState)tween(317,95,CubicBezierEasing(.28f,.14f,.18f,1f))
        else if(extra==0)tween(213,easing=CubicBezierEasing(.24f,.13f,.23f,1f))
        else tween(213+extra,easing=CubicBezierEasing(.32f,.06f,.28f,1f))
    },label="Map perspective"){if(it)1f else 0f}
    val closing=transition.currentState || transition.isRunning
    val entry=current?:previous?.takeIf{closing}
    SideEffect{previous=entry}
    return remember(entry,current) { entry?.let{HomeMapVisit(it,current!=null,slide,cover,travel,timing)} }
}

/** Never expose obscured panels or buttons to touch or accessibility. */
internal fun Modifier.dismissForMap(visit:HomeMapVisit?,header:Boolean=false,panel:MapSheet?=null):Modifier {
    if(visit==null)return this
    return clearAndSetSemantics{}.layout{item,bounds->
        val page=item.measure(bounds)
        layout(page.width,page.height) {
            val t=visit.sheet.value
            if(t<1f)page.placeWithLayer(0,0) {
                val distance=page.height-(panel?.distance?:0)
                // Only move the existing preview controls and sheet by
                // whole screen pixels. Fractional offsets resample their
                // icons and text for the very first sliding frame.
                val offset=if(header)-t*16f*density else distance.coerceAtLeast(0)*t
                translationY=offset.roundToInt().toFloat()
                alpha=if(header)(1f-t*3.1f).coerceAtLeast(0f) else 1f
            }
        }
    }.pointerInput(Unit) {
        awaitPointerEventScope {
            while(true)awaitPointerEvent(PointerEventPass.Initial).changes.forEach{it.consume()}
        }
    }
}

/** Leave the original map and scroll state alive without drawing the hidden surface. */
internal fun Modifier.previewUnderMap(visit:HomeMapVisit?):Modifier {
    if(visit==null)return this
    return clearAndSetSemantics{}.layout{item,bounds->
        val page=item.measure(bounds)
        layout(page.width,page.height){ if(visit.cover.value<1f)page.place(0,0) }
    }
}

internal data class ChartPose(val width:Float,val center:Point,val x:Float,val y:Float,val pixels:Float) {
    fun mix(target:ChartPose,t:Float):ChartPose {
        if(width!=target.width || center!=target.center || t>=1f)return target
        if(t<=0f)return this
        val ratio=if(pixels>0f)target.pixels/pixels else 1f
        val delta=if(ratio>0f && (ratio>1.6f || ratio<1f/1.6f))
            (ratio.pow(t)-1f)/(ratio-1f) else t
        return copy(x=x+(target.x-x)*delta,y=y+(target.y-y)*delta,pixels=pixels+(target.pixels-pixels)*delta)
    }
}

internal class MapTravel(
    private val progress:State<Float>,val sheet:State<Float>,val opening:Float,
    val globe:GlobePose?,val chart:ChartPose?,val adjusted:Boolean,val detail:GlobeDetailState?=null,
    val timing:MapReturnTiming=MapReturnTiming()
) {
    val at get()=progress.value
    // Only the station tags are exclusive to the expanded map. The
    // surface crossfade already hands city names back to the preview.
    // Fading those twice leaves a gap with no geography on either map.
    val stationOpacity get()=mapFade(at*5f)
    fun shift(height:Float)=height*.464f-opening.coerceIn(.28f*height,.86f*height)*.5f
    fun globeTarget(home:GlobePose,height:Float):GlobePose {
        val start=globe?.takeIf{it.width==home.width && adjusted}?:return home
        // A simple vertical shift can leave half the display above the
        // horizon. Tilt around the geographic center of the exposed area
        // while preserving radius, heading and the user's point of interest.
        val preferred=start.y+shift(height)
        val middle=height*.464f
        val lowered=min(preferred,max(start.r+height*.12f,middle-start.r*.86f))
        val before=(preferred-middle)/start.r
        val after=(lowered-middle)/start.r
        if(preferred==lowered || abs(before)>.98f || abs(after)>.98f)return start.copy(y=preferred)
        val turn=Math.toDegrees(asin(before.toDouble())-asin(after.toDouble()))
        val latitude=start.center.lat+turn
        if(abs(latitude)>89.8)return start.copy(y=preferred)
        return start.copy(y=lowered,center=start.center.copy(lat=latitude))
    }
    fun chartTarget(home:ChartPose,height:Float):ChartPose {
        val start=chart?.takeIf{it.width==home.width && it.center==home.center && adjusted}?:return home
        return start.copy(y=start.y+shift(height))
    }
}
internal val LocalMapTravel=compositionLocalOf<MapTravel?>{null}

internal fun GlobeHistory.travel(progress:State<Float>,sheet:State<Float>,opening:Float,
    timing:MapReturnTiming,valid:Boolean=true)=MapTravel(progress,sheet,opening,
        last?.takeIf{valid},chart?.takeIf{valid},valid && adjusted,
        detail?.get()?.takeIf{valid && adjusted && last!=null},timing)

@Composable internal fun FullTabMap(
    visit:HomeMapVisit?, sheet:MapSheet, status:Dp,
    connection:GlobeHistory?=null,close:(()->Unit)?=null
) {
    if(visit==null)return
    val n=nav
    val dp=LocalDensity.current
    val entry=visit.entry
    val bridge=remember(entry.id) {
        val last=connection?:n.globeHistory
        val offset=with(dp){status.toPx()}+sheet.distance+if(connection!=null)sheet.visible else 0
        last.travel(visit.travel,visit.sheet,offset,visit.timing,connection!=null || last.tab==n.tab)
    }
    val page=entry.page as Page.MapView
    val closing=if(visit.showing)Modifier else Modifier.clearAndSetSemantics{}
    Box(Modifier.fillMaxSize().graphicsLayer{alpha=visit.cover.value}.then(closing)) {
        CompositionLocalProvider(LocalPanelVisible provides visit.showing, LocalMapTravel provides bridge) {
            BigMap(page,close=close?:{if(n.stack.last().id==entry.id)n.back()})
        }
    }
}
