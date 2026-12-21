package dev.airframe

import android.os.Build
import android.app.ActivityManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics

internal val LocalPanelVisible=compositionLocalOf{true}
// A search sheet inside Passport covers the floating tab bar too.
internal val LocalHistorySheet=staticCompositionLocalOf<MutableState<Boolean>?>{null}

internal class TripLift(
    val reveal:State<Float>,val map:State<Float>,val travel:State<Float>,
) {
    var origin:GlobePose?=null
}
internal val LocalTripLift=compositionLocalOf<TripLift?>{null}

/** A flight entered directly from one of the tabs has the presenting list
 * underneath it. Keep the measured list and its camera so going back doesn't
 * have to rebuild them. A covered panel isn't placed or exposed to accessibility. */
@Composable internal fun HomeVisit(holder:SaveableStateHolder,homeKey:String,tab:Section,flight:Entry?) {
    val n=nav
    val view=LocalView.current
    val home=n.page==Page.Home
    val full=rememberHomeMapVisit()
    val history=remember{mutableStateOf(false)}
    val backdrop=if(Build.VERSION.SDK_INT>=31 && view.isHardwareAccelerated)rememberGraphicsLayer() else null
    var last by remember{mutableStateOf(flight)}
    val opening=flight!=null
    val transition=updateTransition(opening,label="Flight")
    val slide = transition.animateFloat(
        transitionSpec={if(targetState)tween(355,easing=CubicBezierEasing(.18f,.82f,.24f,1f))
            else tween(256,easing=CubicBezierEasing(.37f,.02f,.62f,.94f))},
        label="Travel"){if(it)1f else 0f}
    val map = transition.animateFloat(
        transitionSpec={if(targetState)tween(80,54) else tween(79,121)},
        label="Map"){if(it)1f else 0f}
    // Both scenes use a single pose during the handoff. Two fading maps in
    // different positions would briefly double the skyline, labels and arc.
    val travel=transition.animateFloat(
        transitionSpec={if(targetState)tween(363,134,CubicBezierEasing(.24f,.18f,.23f,1f))
            else tween(121,easing=FastOutSlowInEasing)},
        label="Camera"){if(it)1f else 0f}
    val outgoing=!opening && (transition.currentState || transition.isRunning)
    if(flight!=null || !outgoing)SideEffect{last=flight}
    val detail=flight?:last?.takeIf{outgoing}
    Box(Modifier.fillMaxSize().background(canvas)) {
        val hidden=if((home && !opening) || full?.showing==true)Modifier else Modifier.clearAndSetSemantics{}
        Box(Modifier.fillMaxSize().then(hidden).layout{body,bounds->
            val page=body.measure(bounds)
            layout(page.width,page.height){
                if(map.value<1f)page.place(0,0)
            }
        }) {
            CompositionLocalProvider(LocalPanelVisible provides (home && full==null), LocalHomeMap provides full,
                LocalHistorySheet provides history) {
                holder.SaveableStateProvider(homeKey) {
                    Box(Modifier.fillMaxSize().background(canvas).navigationBackdrop(backdrop)) { HomeTabs(tab) }
                }
                if(!history.value && (home || detail!=null || full!=null)) BottomBar(Modifier.align(Alignment.BottomCenter).dismissForMap(full),backdrop=backdrop)
            }
        }
        if(detail!=null) {
            // Capture otherwise empty space as well as controls, including the
            // exposed margin during a slide. Never send a tap to the old list.
            Box(Modifier.fillMaxSize().pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}})
        }
        val lift=remember{TripLift(slide,map,travel)}
        if(detail!=null)DisposableEffect(detail.id){
            lift.origin=n.globeHistory.last?.takeIf{n.globeHistory.tab==tab}
            onDispose {lift.origin=null}
        }
        FlightLayer(holder,tab,detail,lift)
    }
}

/** Warm only the first departure, once the initial frame has settled. A
 * measured page is not placed. It cannot take input, poll, or run the
 * automatic gate approach. On a different selection the slot is discarded. */
@Composable private fun FlightLayer(holder:SaveableStateHolder,tab:Section,detail:Entry?,lift:TripLift) {
    val n=nav
    val owner=LocalLifecycleOwner.current
    val activity=androidx.activity.compose.LocalActivity.current as? FlightsActivity
    val context=LocalView.current.context
    val capable=remember(context) {
        context.getSystemService(ActivityManager::class.java).let{!it.isLowRamDevice && it.memoryClass>=192}
    }
    var prepared by remember{mutableStateOf<Entry?>(null)}
    // A visit to the home map does not change the next departure. Keep
    // an already measured, unplaced preview rather than discarding it on
    // the map's first frame and rebuilding it just after Back.
    val keepPrepared=prepared!=null && n.stack.last().tabMap(n.stack.size)
    val preview=capable && detail==null && tab==Section.TRIPS && (n.page==Page.Home || keepPrepared)
    val next=if(preview){
        val library=state.library
        val time=now
        remember(library,time/MINUTE){
            library.visible.asSequence().filter{it.mine && it.onTripList(time)}.minByOrNull{it.start}
        }
    }else null
    LaunchedEffect(next?.key,owner){
        if(next!=null){
            delay(640L)
            withFrameNanos{}
            if(activity?.readyForLayout!=true || n.page!=Page.Home || n.tab!=tab || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                return@LaunchedEffect
            val entry=Entry(Page.Detail(next),homeDetail=true)
            n.prepared=entry
            prepared=entry
            try {awaitCancellation()} finally {
                if(n.prepared===entry) {
                    n.prepared=null
                    holder.removeState(entry.id)
                }
                if(prepared===entry)prepared=null
            }
        }
    }
    val entry=detail ?: prepared?.takeIf{preview && next?.key==(it.page as Page.Detail).original.key} ?: return
    val active=detail!=null && n.stack.last().id==entry.id
    val hidden=if(active)Modifier else Modifier.clearAndSetSemantics{}
    // The first frame changes ownership and starts the slide at zero. Keep
    // the invisible page out of that draw pass until it actually enters.
    val showing by remember(lift){derivedStateOf{lift.reveal.value>0f}}
    Box(Modifier.fillMaxSize().then(hidden).layout{body,bounds->
        val card=body.measure(bounds)
        layout(card.width,card.height) { if(detail!=null && showing)card.place(0,0) }
    }) {
        CompositionLocalProvider(LocalPanelVisible provides active,LocalTripLift provides lift) {
            WarmPanel(hidden=detail==null,after=96L){
                holder.SaveableStateProvider(entry.id){PageContent(entry.page,tab)}
            }
        }
    }
}
