package dev.airframe

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*
import kotlinx.coroutines.*

import android.content.Context
import android.location.Geocoder
import android.Manifest.permission
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

/** Address lookup only begins after Search. No contact lookup, telemetry or background location. */
internal fun coordinatePlace(input:String):PlanPlace? {
    val pieces=input.trim().split(',').map{it.trim().toDoubleOrNull()?:return null}
    if(pieces.size!=2)return null
    val (lat,lon)=pieces
    return PlanPlace(lat,lon,String.format(Locale.US,"%.5f, %.5f",lat,lon),source=3).takeIf{it.valid}
}

@Suppress("DEPRECATION")
private suspend fun searchPlaces(context:Context,query:String,index:AirportIndex):List<PlanPlace> = withContext(Dispatchers.IO) {
    val text=query.trim().take(200)
    if(text.length<2)return@withContext emptyList()
    coordinatePlace(text)?.let{return@withContext listOf(index.localize(it))}
    val airports=index.search(text,5).mapNotNull { a ->
        a.pos?.let{ PlanPlace(it.lat,it.lon,a.name+" ("+a.code+")",a.zoneName,a.country,quality=2) }
    }
    if(airports.firstOrNull()!=null && text.length==3 && index[text.uppercase(Locale.ROOT)]!=null)
        return@withContext airports
    val rows=try {
        if(!Geocoder.isPresent())emptyList() else
            Geocoder(context,Locale.getDefault()).getFromLocationName(text,6).orEmpty().mapNotNull { a ->
                if(!a.hasLatitude() || !a.hasLongitude())null else {
                    val name=(if(a.maxAddressLineIndex>=0)a.getAddressLine(0)else null)
                        ?:a.featureName?:a.locality?:text
                    PlanPlace(a.latitude,a.longitude,name,country=a.countryCode.orEmpty(),quality=1)
                        .takeIf{it.valid}?.let{index.localize(it)}
                }
            }
    }catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
    (rows+airports).distinctBy{it.name}
}

private suspend fun currentPlace(context:Context):PlanPlace? {
    val loc=requestCurrentFix(context)?:return null
    return PlanPlace(loc.latitude,loc.longitude,"Current location",source=2,quality=1,
        accuracy=loc.accuracy.takeIf{loc.hasAccuracy() && it.isFinite() && it>0}?.roundToInt()).takeIf{it.valid}
}

@Composable internal fun StartingPoint(pick:(PlanPlace)->Unit,cancel:()->Unit) {
    val ctx=LocalContext.current
    val n=nav
    val scope=rememberCoroutineScope()
    var query by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var choices by remember{mutableStateOf(emptyList<PlanPlace>())}
    val focus=LocalFocusManager.current
    fun selectCurrent(){
        if(busy)return
        busy=true
        focus.clearFocus()
        error=""
        scope.launch{
            try{
                val p=currentPlace(ctx)
                if(p==null)error="Location is unavailable. Try entering an address."
                else pick(withContext(Dispatchers.Default){n.repo.index.localize(p)})
            }finally{busy=false}
        }
    }
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){ grants->
        if(grants.values.any{it})selectCurrent() else error="Location access is off. You can search for a place instead."
    }
    Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
        .padding(horizontal=16.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(11.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically){
            IconButton(cancel){Icon(Icons.AutoMirrored.Rounded.ArrowBack,"Back to plan")}
            Text("Starting Location",fontWeight=FontWeight.Bold,fontSize=22.sp)
        }
        SearchField(query,{query=it.take(200);choices=emptyList();error=""},"Address, airport or coordinates",tag="plan-origin")
        Action(if(busy)"Finding location…" else "Search",!busy && query.trim().length>=2,Icons.Rounded.Search){
            val original=query
            focus.clearFocus()
            busy=true
            error=""
            scope.launch {
                try{
                    val places=searchPlaces(ctx,original,n.repo.index)
                    if(query==original){
                        choices=places
                        if(places.isEmpty())error="No matches. Try a full address or latitude, longitude."
                    }
                }catch(e:CancellationException){throw e}catch(_:Exception){
                    error="Couldn’t look up that address. You can use latitude, longitude."
                }finally{busy=false}
            }
        }
        if(error.isNotEmpty())Text(error,color=amber,fontSize=14.sp)
        if(choices.isNotEmpty())SheetCard {
            choices.forEach {place->
                Line(Icons.Rounded.Place,place.name,place.country) {
                    focus.clearFocus()
                    pick(place)
                }
            }
        }
        TextButton({
            permissions.launch(arrayOf(permission.ACCESS_COARSE_LOCATION,permission.ACCESS_FINE_LOCATION))
        },enabled=!busy){
            Icon(Icons.Rounded.MyLocation,null,Modifier.size(20.dp))
            Text("  Use current location")
        }
        Label("Address search uses Android’s geocoder. Coordinates stay here until you request an estimate or save a driving plan to Flighty.")
        Spacer(Modifier.height(18.dp))
    }
}
