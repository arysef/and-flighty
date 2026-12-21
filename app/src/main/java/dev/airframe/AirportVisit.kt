package dev.airframe

import android.app.ActivityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/** Share the measured airport between the preview and the full-screen visit.
 * Only the map already being shown is eligible. No location or network work
 * is started by the hidden view, which also has no input or accessibility. */
@Composable internal fun PrepareAirport(next:Page.Field?) {
    val n=nav
    if(next==null || next.locate || !LocalPanelVisible.current || n.page !is Page.Detail)return
    val owner=LocalLifecycleOwner.current
    val activity=LocalActivity.current as? FlightsActivity
    val context=LocalContext.current
    val id=n.stack.last().id
    LaunchedEffect(next,id,owner) {
        delay(672)
        withFrameNanos{}
        val manager=context.getSystemService(ActivityManager::class.java)
        if(activity?.readyForLayout!=true || n.stack.last().id!=id ||
            !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            manager.isLowRamDevice || manager.memoryClass<192)return@LaunchedEffect
        val entry=Entry(next)
        n.offerField(entry)
        try { awaitCancellation() } finally { n.releaseField(entry) }
    }
}

@Composable internal fun AirportVisit(
    entry:Entry?,holder:SaveableStateHolder,motion:Transition<Boolean>
) {
    val n=nav
    val active=entry!=null
    BackHandler(active){n.back()}
    val slide=motion.animateFloat(transitionSpec={
        if(targetState)tween(225,easing=LinearOutSlowInEasing)
        else tween(216,easing=FastOutSlowInEasing)
    },label="Terminal slide"){if(it)0f else 1f}
    val fade=motion.animateFloat(transitionSpec={tween(if(targetState)128 else 168)},
        label="Terminal fade"){if(it)1f else 0f}
    var last by remember{mutableStateOf(entry)}
    val leaving=!active && (motion.currentState || motion.isRunning)
    if(active || !leaving)SideEffect{last=entry}
    val show=entry ?: last?.takeIf{leaving} ?: n.upcomingField?.takeIf{n.page is Page.Detail} ?: return
    val top=show.page as Page.Field
    key(show.id) {
        val hidden=if(active)Modifier else Modifier.clearAndSetSemantics{}
        Box(Modifier.fillMaxSize().then(hidden).layout{body,bounds->
            val panel=body.measure(bounds)
            layout(panel.width,panel.height){
                if(active || leaving)panel.placeWithLayer(0,0){
                    alpha=fade.value
                    translationY=slide.value*size.height/10f
                }
            }
        }) {
            CompositionLocalProvider(LocalPanelVisible provides active) {
                holder.SaveableStateProvider(show.id){
                    PullToDismiss("field-page",rounded=false,entryId=show.id,close={
                        if(n.stack.last().id==show.id)n.back()
                    }){FieldScreen(top,show.fieldCamera)}
                }
            }
        }
    }
}
