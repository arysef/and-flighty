package dev.airframe

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sign

/** Distance from the second press, with a small dead zone for finger jitter.
 * Use ratios so speed is independent of refresh rate, event coalescing and DPI. */
internal class OneHandZoom(private val slop:Float, density:Float, upToZoomIn:Boolean) {
    // Seven drags on the reference phone gave about 140 points per
    // doubling after touch slop. Android's system slop is in pixels.
    private val distance=(if(upToZoomIn)-140f else 140f)*density
    private var previous=0f
    fun step(dy:Float):Float {
        val next=dy.sign*(abs(dy)-slop).coerceAtLeast(0f)
        val result=2f.pow(((next-previous)/distance).coerceIn(-8f,8f))
        previous=next
        return result
    }
}

/** Recenter at display cadence. A pan or pinch can catch the moving map
 * and continue at the last visible camera without waiting for the animation. */
internal class MapReset(private val scope:kotlinx.coroutines.CoroutineScope) {
    private var run:Job?=null
    fun stop(){run?.cancel();run=null}
    fun start(duration:Int=318,apply:(Float)->Unit) {
        stop()
        apply(0f)
        run=scope.launch { animate(0f,1f,animationSpec=tween(duration)){fraction,_->apply(fraction)} }
    }
}
@Composable internal fun rememberMapReset(key:Any?):MapReset {
    val scope=rememberCoroutineScope()
    val reset=remember(key){MapReset(scope)}
    DisposableEffect(reset){ onDispose{reset.stop()} }
    return reset
}

/**
 * A map will never see a subsequent press that hits a button or the sheet.
 * Count starts on the way down the hit path, before a child can handle one.
 * Only the UI thread reads this counter. It never invalidates composition.
 */
internal class MapContacts {
    var count=0L
        private set
    fun pressed(){count++}
    // Back and other non-touch navigation can consume a gesture without
    // delivering a new press. Invalidate the pending action and its match.
    fun cancelPending(){count+=2}
}

internal fun Modifier.observeMapContacts(contacts:MapContacts)=pointerInput(contacts) {
    awaitPointerEventScope {
        while(true) {
            val event=awaitPointerEvent(PointerEventPass.Initial)
            if(event.type==PointerEventType.Press)contacts.pressed()
        }
    }
}

private data class MapTap(val point:Offset,val at:Long,val contact:Long)

/**
 * The preview and expanded maps own the whole sequence. A pair of independent
 * tap and pan detectors will either open the map on tap one, or steal tap two
 * as soon as the finger starts to move. Buttons and portrait markers still
 * get priority. An accessibility click opens the map immediately.
 */
@Composable internal fun Modifier.mapGestures(
    key:Any?, expanded:Boolean, onTap:(Offset)->Unit, onDoubleTap:((Offset,IntSize)->Unit)?=null,
    allowPan:()->Boolean={true},
    onTransform:(anchor:Offset,pan:Offset,scale:Float,size:IntSize)->Unit,
):Modifier {
    val upToZoomIn=prefs.dragUpToZoomIn
    val visible=LocalPanelVisible.current
    val tap by rememberUpdatedState(onTap)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    val transform by rememberUpdatedState(onTransform)
    val panEnabled by rememberUpdatedState(allowPan)
    if(!visible)return this
    val contacts=nav.mapContacts
    val window=LocalWindowInfo.current
    return pointerInput(key,expanded,upToZoomIn,contacts) {
        val threshold=viewConfiguration.touchSlop
        val timeout=viewConfiguration.doubleTapTimeoutMillis
        val separation=threshold*8f
        coroutineScope {
            var pending:MapTap?=null
            var action:Job?=null
            awaitEachGesture {
                val down=awaitFirstDown()
                val anchor=down.position
                val contact=contacts.count
                val first=pending?.takeIf{contact-it.contact in 0L..1L}
                pending=null
                action?.cancel()
                val second=first!=null && down.uptimeMillis-first.at in 0..timeout &&
                    (first.point-anchor).getDistance()<=separation
                down.consume()
                var quick=second
                var zoom:OneHandZoom?=null
                var multiple=false
                var dragging=false
                var totalPan=Offset.Zero
                var totalScale=1f
                while(true){
                    val event=awaitPointerEvent()
                    if(event.changes.any{it.isConsumed})break
                    val change=event.changes.first()
                    if(event.changes.size>1){
                        quick=false
                        multiple=true
                    }
                    // Android can deliver the last change of position with
                    // ACTION_UP, particularly after a long display frame.
                    if(quick && (change.pressed || change.changedToUp())) {
                        val delta=change.position-anchor
                        if(zoom==null && abs(delta.y)>threshold && abs(delta.y)>=abs(delta.x)*.65f)
                            zoom=OneHandZoom(threshold,density,upToZoomIn)
                        else if(zoom==null && abs(delta.x)>threshold)quick=false
                        val one=zoom
                        if(one!=null) {
                            dragging=true
                            val step=one.step(delta.y)
                            if(step!=1f)transform(anchor,Offset.Zero,step,size)
                        }
                    }
                    if(event.changes.none{it.pressed}){
                        if(dragging && change.changedToUp())change.consume()
                        if(!dragging && !multiple && change.changedToUp() &&
                            (change.position-anchor).getDistance()<=threshold &&
                            change.uptimeMillis-down.uptimeMillis<viewConfiguration.longPressTimeoutMillis) {
                            change.consume()
                            val point=change.position
                            val bounds=size
                            if(second){
                                val reset=doubleTap
                                if(reset!=null)reset(anchor,bounds)
                                else action=launch{
                                    var last=0f
                                    animate(0f,1f,animationSpec=tween(225)){progress,_->
                                        transform(anchor,Offset.Zero,2f.pow(progress-last),bounds)
                                        last=progress
                                    }
                                }
                            }else{
                                pending=MapTap(point,change.uptimeMillis,contact)
                                action=launch{
                                    delay(timeout)
                                    pending=null
                                    // A drag or a button press elsewhere should win,
                                    // even if this map is still in composition.
                                    if(contacts.count==contact && window.isWindowFocused)tap(point)
                                }
                            }
                        }
                        break
                    }
                    if(!quick){
                        // An unzoomed map printed in a scrollable report
                        // passes a normal drag to the page. A pinch or
                        // second press still belongs to the map.
                        if(!multiple && !dragging && !panEnabled() &&
                            (change.position-anchor).getDistance()>threshold)break
                        val pan=event.calculatePan()
                        val scale=event.calculateZoom()
                        if(!dragging){
                            totalPan+=pan
                            totalScale*=scale
                            dragging=totalPan.getDistance()>threshold ||
                                abs(1f-totalScale)*event.calculateCentroidSize(false)>threshold
                        }
                        if(dragging && (pan!=Offset.Zero || scale!=1f)){
                            val center=event.calculateCentroid(useCurrent=false)
                            if(center!=Offset.Unspecified)transform(center,pan,scale,size)
                        }
                    }
                    if(dragging)event.changes.forEach{if(it.positionChanged())it.consume()}
                }
            }
        }
    }
}
