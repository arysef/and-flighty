package dev.airframe

import android.Manifest.permission
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.coroutines.resume
import kotlin.math.*
import kotlinx.coroutines.*

private fun Context.allows(permission:String)=
    ContextCompat.checkSelfPermission(this,permission)==PackageManager.PERMISSION_GRANTED

/** Cancellable one-shot read. No background permission and no last-known
 * fallback. The gate map never persists this result or sends it to a service. */
@android.annotation.SuppressLint("MissingPermission")
internal suspend fun requestCurrentFix(context:Context):Location? = withTimeoutOrNull(16_000L) {
    val precise=context.allows(permission.ACCESS_FINE_LOCATION)
    if(!precise && !context.allows(permission.ACCESS_COARSE_LOCATION))return@withTimeoutOrNull null
    val manager=context.getSystemService(LocationManager::class.java)?:return@withTimeoutOrNull null
    val available=runCatching{manager.getProviders(true)}.getOrNull()?:return@withTimeoutOrNull null
    val provider=listOf("fused",LocationManager.GPS_PROVIDER,LocationManager.NETWORK_PROVIDER)
        .firstOrNull{it in available && (precise || it!=LocationManager.GPS_PROVIDER)}
        ?:return@withTimeoutOrNull null
    suspendCancellableCoroutine { cont ->
        val cancel=android.os.CancellationSignal()
        cont.invokeOnCancellation{cancel.cancel()}
        try {
            LocationManagerCompat.getCurrentLocation(manager,provider,cancel,ContextCompat.getMainExecutor(context)){loc->
                if(cont.isActive)cont.resume(loc?.takeIf{
                    val age=SystemClock.elapsedRealtimeNanos()-it.elapsedRealtimeNanos
                    age in 0..30_000_000_000L && it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0
                })
            }
        }catch(_:Exception){if(cont.isActive)cont.resume(null)}
    }
}

internal data class FieldSpot(val point:WorldPoint,val radius:Double,val meters:Int) {
    // Keep the accuracy circle and the gate in the same frame when possible.
    fun view(gate:WorldPoint?,aspect:Double):FieldCamera {
        val focus=gate?:point
        val width=abs(point.x-focus.x)+2*radius
        val height=abs(point.y-focus.y)+2*radius
        val size=max(width*1.65,height*1.85*aspect).coerceIn(410.0,48000.0)
        return FieldCamera((point.x+focus.x)/2,(point.y+focus.y)/2,size)
    }
}

internal fun FieldLayout.spot(position:Point,accuracy:Double):FieldSpot? {
    if(position.lat !in -85.0..85.0 || position.lon !in -180.0..180.0 || accuracy !in .01..1500.0)return null
    val scale=cos(Math.toRadians(position.lat))
    val p=position.mercator().relativeTo(center)
    // Don't pan the airport map to a home address or a different city.
    if(hypot(p.x,p.y)>max(radius*1.55,3500.0/scale) || max(abs(p.x),abs(p.y))>26000.0)return null
    return FieldSpot(p,accuracy/scale,ceil(accuracy).toInt())
}

/** With just runway data, frame the field and the reading together. A tight
 * crop around the blue dot could otherwise hide every geographic reference. */
internal fun FieldLayout.locationCamera(spot:FieldSpot,selection:Page.Field,aspect:Double):FieldCamera {
    val target=findGate(selection.terminal,selection.gate)?.gate?.position
        ?:terminal(selection.terminal)?.center()
    if(target!=null)return spot.view(target,aspect)
    val overview=camera("","")
    val located=spot.view(overview.center,aspect)
    val span=max(located.span,overview.span*max(1.0,aspect)+max(abs(spot.point.x-overview.x),
        abs(spot.point.y-overview.y)*aspect))
    return located.copy(span=span.coerceAtMost(48000.0))
}

internal data class Locator(val active:Boolean,val spot:FieldSpot?,val message:String,val toggle:()->Unit)

@Composable internal fun rememberLocator(field:FieldLayout,requestOnOpen:Boolean,visible:Boolean):Locator {
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current
    var enabled by remember(field.airport.code){mutableStateOf(false)}
    var reading by remember(field.airport.code){mutableStateOf<FieldSpot?>(null)}
    var message by remember(field.airport.code){mutableStateOf("")}
    var permissionOpen by rememberSaveable{mutableStateOf(false)}
    val permissionRequest=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){grants->
        permissionOpen=false
        enabled=grants.values.any{it}
        message=if(enabled)"" else "Location access is off. You can still explore the airport."
    }
    fun begin(){
        if(permissionOpen)return
        message=""
        if(context.allows(permission.ACCESS_COARSE_LOCATION) || context.allows(permission.ACCESS_FINE_LOCATION))enabled=true
        else{
            permissionOpen=true
            permissionRequest.launch(arrayOf(permission.ACCESS_COARSE_LOCATION,permission.ACCESS_FINE_LOCATION))
        }
    }
    var initial by rememberSaveable{mutableStateOf(requestOnOpen)}
    LaunchedEffect(visible,initial) {
        if(initial && visible){initial=false;begin()}
    }
    LaunchedEffect(enabled,visible,field,lifecycle){
        if(!enabled || !visible)return@LaunchedEffect
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try{
                while(isActive && enabled){
                    val loc=requestCurrentFix(context)
                    val accuracy=loc?.takeIf{it.hasAccuracy()}?.accuracy?.toDouble()
                    val spot=if(loc!=null && accuracy!=null)field.spot(Point(loc.latitude,loc.longitude),accuracy) else null
                    if(spot==null){
                        message=when {
                            loc==null -> "No recent location. Try again near a window."
                            accuracy==null || accuracy !in .01..1500.0 -> "Location is too approximate. Try with precise location."
                            else -> "Your location is outside the "+field.airport.code+" map."
                        }
                        enabled=false
                        break
                    }
                    reading=spot
                    val age=((SystemClock.elapsedRealtimeNanos()-loc!!.elapsedRealtimeNanos)/1_000_000).coerceAtLeast(0)
                    delay(min(7000L,(13_000-age).coerceAtLeast(1000L)))
                }
            }finally{reading=null}
        }
    }
    LaunchedEffect(message){
        if(message.isNotBlank()){delay(6500L);message=""}
    }
    return Locator(enabled,reading.takeIf{enabled && visible},message){
        if(enabled){enabled=false;reading=null;message=""}else begin()
    }
}
