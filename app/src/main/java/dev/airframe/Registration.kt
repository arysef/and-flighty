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


/** Aircraft registrations are re-used. A type is a suggestion for one date, not a permanent match. */
private val registrationPattern=Regex("[A-Z0-9]{1,5}(?:-[A-Z0-9]{1,9})?|[A-Z0-9]{6,12}")
internal fun String.validRegistration():String? = trim().uppercase(Locale.ROOT).takeIf{
    it.length in 3..14 && it.matches(registrationPattern) && it.any{c->c in 'A'..'Z'}
}

internal val aircraftTypeSaver=listSaver<Equipment?,String>(
    save={it?.let{e->listOf(e.model,e.modelId,e.manufacturer,e.icao,e.statsName,e.iata)}?:emptyList()},
    restore={if(it.size==6)Equipment(it[0],manufacturer=it[2],icao=it[3],statsName=it[4],modelId=it[1],iata=it[5]) else null}
)

@Composable internal fun RegistrationLookup(tail:String,day:LocalDate,choose:(Equipment)->Unit){
    val n=nav
    val online=state.online
    val registration=tail.validRegistration()?:return
    key(registration,day) {
        // Changing either field detaches the old scope. A late response can
        // neither replace the selected type nor apply to the new registration.
        val scope=rememberCoroutineScope()
        var checking by remember{mutableStateOf(false)}
        var result by remember{mutableStateOf<Equipment?>(null)}
        var status by remember{mutableStateOf("")}
        if(result!=null){
            val model=result!!
            SheetCard{
                Line(Icons.Rounded.AirplanemodeActive,model.model,
                    listOf(registration,model.icao,day.toString()).filter{it.isNotBlank()}.joinToString(" · "),
                    value="Use type"){
                    choose(model)
                    result=null
                }
            }
        } else {
            TextButton({
                if(!checking){
                    checking=true
                    status=""
                    scope.launch{
                        try{
                            val found=n.repo.aircraft(registration,day)
                            ensureActive()
                            if(found==null)status="No aircraft type was returned. You can still save the tail number."
                            else result=found
                        } catch(e:CancellationException){throw e}
                        catch(e:AccessProblem){status=e.reason.text}
                        catch(_:Exception){status="Couldn’t look up this aircraft."}
                        finally{checking=false}
                    }
                }
            },enabled=!checking && online,modifier=Modifier.testTag("lookup-type")) {
                Icon(Icons.Rounded.Search,null,Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(if(checking)"Looking up $registration…" else "Look up type for $registration")
            }
            Label(when{
                !online->"Lookup is offline. You can still enter a tail number."
                status.isNotEmpty()->status
                else->"Flighty can check this tail number on the departure date."
            })
        }
    }
}
