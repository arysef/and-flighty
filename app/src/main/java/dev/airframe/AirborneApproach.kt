package dev.airframe

import android.animation.ValueAnimator
import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.*

/** Both renderers share the projected scale and the position of the aircraft
 * at the handoff. The flight panel can move independently of either map. */
internal const val REGIONAL_SIDE=458752
internal fun regionalScale(width:Float,height:Float) =
    max(max(width,height)*1.64f/REGIONAL_SIDE,width/140000f)
internal fun regionalPivot(height:Float,dp:Float,status:Float):Float =
    (min(height*.31f,status+46f*dp)+max(height*.68f,height-48f*dp))*.5f

internal class AirborneApproach(
    val focus:Point,val status:Float,val finish:()->Unit
) {
    private val progress=Animatable(0f)
    val ready=CompletableDeferred<Unit>()
    val ended=CompletableDeferred<Unit>()
    val fraction get()=progress.value
    val opacity get()=opacityAt(fraction)

    suspend fun play() {
        // Let the open gesture finish. Never wait on a network request.
        delay(470)
        if(withTimeoutOrNull(1450){ready.await()}!=null)
            progress.animateTo(1f,tween(1420,easing=CubicBezierEasing(.38f,.03f,.36f,1f)))
        finish()
    }

    companion object {
        private const val CROSSING=.815f
        private const val START_SCALE=.48f
        fun centering(p:Float)=(p/CROSSING).coerceIn(0f,1f)
        fun regionalRatio(p:Float)=START_SCALE.pow(((1f-p)/(1f-CROSSING)).coerceIn(0f,1f))
        fun opacityAt(p:Float):Float {
            val u=((p-CROSSING)/.145f).coerceIn(0f,1f)
            return u*u*(3f-2f*u)
        }
        fun globeRadius(p:Float,origin:Float,unit:Float,latitude:Double):Float {
            val projected=(unit*WORLD_M/(2*PI*cos(Math.toRadians(latitude)).coerceAtLeast(.075))).toFloat()
            if(p>=CROSSING)return projected*regionalRatio(p)
            return origin*(projected*START_SCALE/origin).pow(centering(p))
        }
    }
}

/** An approach belongs to an opening, never to the arrival of another fix. */
@Composable internal fun rememberAirborneApproach(
    key:String,focus:Point?,eligible:Boolean,status:Float
):AirborneApproach? {
    var seen by rememberSaveable(key){mutableStateOf(false)}
    var finished by remember(key){mutableStateOf(seen)}
    if(finished || !LocalPanelVisible.current)return null
    if(!eligible || Build.VERSION.SDK_INT<33 || prefs.mapStyle=="Flat" || !ValueAnimator.areAnimatorsEnabled()){
        SideEffect{finished=true;seen=true}
        return null
    }
    if(focus==null){
        // Late reception must not unexpectedly fly away from the route.
        LaunchedEffect(key){delay(2700);finished=true;seen=true}
        return null
    }
    val approach=remember(key){AirborneApproach(focus,status){finished=true;seen=true}}
    LaunchedEffect(approach){
        seen=true
        try{approach.play()}finally{approach.ended.complete(Unit)}
    }
    return approach
}

internal fun Modifier.interruptFlightCamera(movement:AirborneApproach?):Modifier {
    if(movement==null)return this
    return pointerInput(movement) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            movement.finish()
        }
    }
}
