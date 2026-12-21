package dev.airframe

import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalContext
import android.os.Build
import kotlinx.coroutines.*
import kotlin.math.*

/** Coordinate the globe and the Mercator camera in metres. The overlap is small
 * enough for the two projections to agree closely at the chosen airport. */
internal const val TRANSFER_SPAN=790_000.0
internal const val TRANSFER_PROGRESS=.254f
internal data class ApproachPath(val focus:Point,val target:FieldCamera) {
    fun camera(p:Float):FieldCamera {
        if(p>=1f)return target
        val z=(p-TRANSFER_PROGRESS)/(1f-TRANSFER_PROGRESS)
        val span=TRANSFER_SPAN*(target.span/TRANSFER_SPAN).pow(z.toDouble())
        return target.copy(span=span)
    }
    fun radius(width:Float)=(width*WORLD_M/(2*PI*TRANSFER_SPAN*
        cos(Math.toRadians(focus.lat)).coerceAtLeast(.15))).toFloat()
}

internal fun FieldLayout.pathTo(target:FieldCamera)=ApproachPath(
    WorldPoint(center.x+target.x,center.y+target.y).geographic(),target)

internal fun FieldLayout.approachFrames(camera: FieldCamera): List<AirfieldSquare> =
    listOf(1_000_000.0,70_000.0,9500.0,3200.0,1250.0)
        .mapNotNull { AirfieldSquare.forField(this,camera.center,it) }
        .distinct().filter { it.side>camera.span*1.44 }

/** Keep the next trip's gate, alternate airport and route transition available
 * across navigation. Never use a user's position or private HTTP client here. */
@Composable
internal fun PrepareTripMap(f:Flight?) {
    val screen=state
    if(f==null || !screen.connected || screen.settings.sample || f.cancelled ||
        f.start-now>DAY || f.end-now < -3*HOUR) return
    val repo=nav.repo
    val phase=f.phase(now)
    if(phase==Phase.CANCELLED || phase==Phase.DIVERTED)return
    val arrival=phase.flying || phase==Phase.ARRIVED
    val online=screen.online
    val photos=screen.settings.airfieldImagery
    val dep=f.dep.airfield(true)
    val arr=f.arr.airfield(false)
    val depId=screen.library.cloud.airportIds[f.from.code]
    val arrId=screen.library.cloud.airportIds[f.destination.code]
    LaunchedEffect(dep,arr,depId,arrId,arrival,online,photos){
        val first=if(arrival)arr else dep
        val second=if(arrival)dep else arr
        suspend fun fetch(p:Page.Field,overview:Boolean) {
            val key=if(p.departing==true)depId else arrId
            val field=repo.atlas.load(p.port,key)?.forAssignment(p.terminal,p.gate) ?:return
            if(!photos || field.terminals.isEmpty() && field.diagram==null)return
            val camera=field.camera(p.terminal,p.gate)
            val square=AirfieldSquare.forField(field,camera.center,camera.span) ?:return
            val store=repo.imagery
            coroutineScope {
                launch {
                    val base=store.fetch(square,online)
                    if(online && base?.detailed==false && field.findGate(p.terminal,p.gate)!=null)
                        store.refine(square)
                }
                if(overview && !store.lowMemory)launch {
                    field.approachFrames(camera).forEach { spec ->
                        ensureActive()
                        store.fetch(spec,online)
                    }
                }
            }
        }
        try {
            if(online && (arrId!=null || depId!=null)) {
                try {repo.updateAtlas()} catch(e:CancellationException){throw e} catch(_:Exception){}
            }
            coroutineScope {
                launch {fetch(first,true)}
                launch {fetch(second,false)}
            }
        }catch(e:CancellationException){throw e}catch(_:Exception){
            // Optional. A failed prefetch must not affect the list or the live data channel.
        }
    }
}

/** Resolve a manual airport change before replacing the current scene.
 * A cold terminal lookup used to show Route for one or more frames.
 * A newer selection, reassignment or navigation discards the old request. */
@Composable internal fun rememberMapPick(
    stops:List<Page.Field?>,enabled:Boolean,select:(Int)->Unit
):(Int)->Unit {
    val n=nav
    val ui=state
    val entry=n.stack.last().id
    val visible=enabled && LocalPanelVisible.current
    val commit by rememberUpdatedState(select)
    var pending by remember(entry,stops,visible){mutableStateOf<Int?>(null)}
    fun key(p:Page.Field)=if(ui.connected)ui.library.cloud.airportIds[p.port.code] else null
    fun show(index:Int,page:Page.Field,field:FieldLayout?) {
        if(!visible || n.stack.last().id!=entry)return
        if(field==null || field.allPoints.isEmpty()) {
            // Airports without a terminal plan still have an interactive
            // geographic view. Do not silently select the route instead.
            n.openField(page,null)
        } else commit(index)
    }
    val index=pending
    if(index!=null) {
        val page=stops[index]!!
        val id=key(page)
        LaunchedEffect(entry,stops,index,id) {
            val field=try {n.repo.atlas.load(page.port,id)}
                catch(e:CancellationException){throw e}catch(_:Exception){null}
            ensureActive()
            if(pending==index) {
                pending=null
                show(index,page,field)
            }
        }
    }
    return { target->
        val page=stops.getOrNull(target)
        val ready=page?.let{n.repo.atlas.peek(it.port,key(it))}
        pending=if(visible && page!=null && ready==null)target else null
        if(visible && pending==null) {
            if(page==null)commit(target) else show(target,page,ready)
        }
    }
}

/** Wait for the itinerary to settle, then index the two local maps while
 * the traveler reads the card. No account lookup, imagery request or
 * location access. A change of assignment cancels the previous pair. */
@Composable internal fun PrepareAirportViews(stops:List<Page.Field?>,visible:Boolean) {
    if(!visible || !LocalPanelVisible.current)return
    val n=nav
    val ui=state
    val ids=if(ui.connected)ui.library.cloud.airportIds else emptyMap()
    val dep=stops.firstOrNull()?.let{ids[it.port.code]}
    val arr=stops.getOrNull(1)?.let{ids[it.port.code]}
    val diagrams=(ui.settings.sample || !ui.settings.airfieldImagery) && !n.repo.imagery.lowMemory
    val atlas=n.repo.atlas
    LaunchedEffect(stops,dep,arr,diagrams) {
        delay(580)
        withContext(Dispatchers.Default) {
            stops.forEachIndexed { index,stop->
                if(stop==null)return@forEachIndexed
                ensureActive()
                try {
                    val field=atlas.load(stop.port,if(index==0)dep else arr)
                        ?.forAssignment(stop.terminal,stop.gate)?:return@forEachIndexed
                    // Both hit testing and drawing require the same unambiguous labels.
                    field.labeled
                    ensureActive()
                    if(diagrams)field.diagram?.let{atlas.ink.load(it)}
                }catch(e:CancellationException){throw e}catch(_:Exception) {
                    // The normal preview can still load the local data on demand.
                }
            }
        }
    }
}

internal class GateApproach(
    val path:ApproachPath,
    val levels:List<FieldPhoto>,
    val progress:Animatable<Float,AnimationVector1D>,
    val finish:()->Unit,
) {
    val transfer get()=levels.size>=2
    val fraction get()=progress.value
    val fieldOpacity get()=if(transfer)((fraction-.215f)/.072f).coerceIn(0f,1f)
        else ((fraction-.46f)/.54f).coerceIn(0f,1f)
    val globeFraction get()=if(transfer)(fraction/TRANSFER_PROGRESS).coerceIn(0f,1f) else fraction*.6f
    fun camera(steady:FieldCamera): FieldCamera {
        val p=fraction
        if(p>=1f)return steady
        return if(transfer)path.camera(p) else steady.copy(span=steady.span*3.4.pow((1f-p).toDouble()))
    }
}

@Composable
internal fun rememberApproach(
    key:String,field:FieldLayout?,target:Page.Field?,allowed:Boolean
):GateApproach? {
    if(!LocalPanelVisible.current)return null
    val ctx=LocalContext.current
    val repo=nav.repo
    val ready=field!=null && target!=null && field.terminals.isNotEmpty()
    val enabled=allowed && Build.VERSION.SDK_INT>=33 && prefs.mapStyle!="Flat" &&
        remember(ctx) {android.animation.ValueAnimator.areAnimatorsEnabled()}
    var complete by rememberSaveable(key){mutableStateOf(!enabled)}
    // An in-flight transition belongs to this visit. Do not replay on back or rotation.
    var ended by remember(key){mutableStateOf(complete)}
    if (ended || !enabled || !ready)return null
    val usePhotos=prefs.airfieldImagery && !prefs.sample
    val plan=remember(field,target){
        val layout=field!!
        val goal=layout.camera(target!!.terminal,target.gate)
        val photos=if(usePhotos && !repo.imagery.lowMemory)layout.approachFrames(goal)
            .mapNotNull{repo.imagery.peek(it)} else emptyList()
        val connected=photos.takeIf {it.firstOrNull()?.square?.side==1_835_008 &&
            it.any{p->p.square.side in 6_000..24_000}}.orEmpty()
        GateApproach(layout.pathTo(goal),connected,Animatable(0f)){ended=true;complete=true}
    }
    LaunchedEffect(plan) {
        complete=true
        delay(if(plan.transfer)510L else 270L)
        plan.progress.animateTo(1f,animationSpec=tween(if(plan.transfer)1980 else 680,
            easing=CubicBezierEasing(.32f,.02f,.28f,1f)))
        plan.finish()
    }
    return plan
}

/** A touch anywhere takes priority over the automatic camera. */
internal fun Modifier.interruptApproach(flight:GateApproach?): Modifier {
    if(flight==null)return this
    return pointerInput(flight) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            flight.finish()
        }
    }
}
