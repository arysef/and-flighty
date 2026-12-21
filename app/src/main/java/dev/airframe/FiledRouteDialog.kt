package dev.airframe

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.*

internal const val PLAN_LABEL="Filed · FlightAware"

internal class PlanPreview(val leg:PlanLeg,val points:List<Point>,val loaded:Long) {
    fun appliesTo(current:PlanLeg?,at:Long)=leg==current && at-loaded in 0 until 30*MINUTE
}

internal fun Navigation.planOwner(f:Flight)=stack.lastOrNull {
    (it.page as? Page.Detail)?.original?.key==f.key
}

@Composable
internal fun rememberPlanLeg(f:Flight):PlanLeg? {
    val ui=state
    val t=now
    if(!ui.connected || ui.settings.sample || !ui.settings.mapRoutes || t>f.start ||
        f.phase(t) !in listOf(Phase.SCHEDULED,Phase.BOARDING))return null
    val carriers=ui.library.cloud.carriers
    return remember(f,carriers,t/MINUTE){f.planLeg(carriers,t)}
}

/** Deliberately one-shot. No automatic refresh, saved key, or navigation argument.
 * Removing the dialog from composition also cancels a lookup in progress. */
@Composable
internal fun FiledRouteDialog(leg:PlanLeg,close:()->Unit,show:(List<Point>)->Unit) {
    val source=nav.repo.filedRoutes
    val online=state.online
    val scope=rememberCoroutineScope()
    var credential by remember{mutableStateOf("")}
    var pending by remember{mutableStateOf(false)}
    var problem by remember{mutableStateOf<String?>(null)}
    val query=leg.query
    val onSuccess by rememberUpdatedState(show)
    AlertDialog(
        onDismissRequest=close,
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        title={Text("Filed route")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("${query.from} → ${query.to}  ·  ${query.ident}",style=MaterialTheme.typography.titleMedium)
                Text("FlightAware receives the flight number, departure window and your IP address. Up to two API requests may be billed, even if no plan is available.")
                Text("The route can change before takeoff. This preview lasts up to 30 minutes. Airframe won’t save your key.")
                OutlinedTextField(credential,{value->
                    if(value.length<=256){credential=value.trim();problem=null}
                },Modifier.fillMaxWidth(),enabled=!pending,singleLine=true,
                    label={Text("FlightAware AeroAPI key")},
                    visualTransformation=PasswordVisualTransformation(),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
                if(pending)LinearProgressIndicator(Modifier.fillMaxWidth())
                else if(!online)Text("Connect to the internet to check the route.")
                else problem?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            }
        },
        dismissButton={TextButton(close){Text("Cancel")}},
        confirmButton={
            TextButton(enabled=online && !pending && credential.isNotBlank(),onClick={
                if(pending)return@TextButton
                val key=credential
                pending=true
                problem=null
                scope.launch {
                    try {
                        val fixes=source.fetch(query,key)
                        ensureActive()
                        val points=leg.path(fixes)
                        if(points!=null)onSuccess(points)
                        else problem="The route is incomplete. The map is unchanged."
                    } catch(e:CancellationException){throw e}
                    catch(e:PlanUnavailable){problem=e.hint}
                    catch(_:Exception){problem="Couldn’t check the route. The map is unchanged."}
                    finally {pending=false}
                }
            }){Text("Load route")}
        }
    )
}
