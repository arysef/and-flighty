package dev.airframe

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*

/** Large title follows the scroll, while the close control stays reachable. */
@Composable private fun SettingsSheet(content:@Composable ColumnScope.()->Unit){
    val n=nav
    val density=LocalDensity.current
    val list=rememberScrollState()
    val compact=with(density){LocalWindowInfo.current.containerSize.height.toDp()<530.dp}
    val fade=with(density){32.dp.toPx()}
    PullToDismiss("settings-sheet",close=n::back){
        Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
            Box(Modifier.fillMaxWidth().testTag("settings-title").pullTitle()
                .height(if(compact)48.dp else 57.dp).padding(horizontal=13.dp)) {
                if(compact)Text("Settings",Modifier.align(Alignment.Center),fontWeight=FontWeight.Bold,
                    fontSize=18.sp)
                else Text("Settings",Modifier.align(Alignment.Center).clearAndSetSemantics{}
                    .graphicsLayer{alpha=(list.value/fade-0.33f).coerceIn(0f,1f)},
                    fontWeight=FontWeight.Bold,fontSize=18.sp)
                RoundIcon(Icons.Rounded.Close,"Back",n::back,Modifier.align(Alignment.CenterEnd),size=39,fill=divider)
            }
            Column(Modifier.fillMaxSize().testTag("settings-list").verticalScroll(list)
                .padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
                if(!compact) Text("Settings",Modifier.fillMaxWidth().semantics{heading()},
                    fontSize=35.sp,letterSpacing=(-1.1).sp,fontWeight=FontWeight.Bold)
                content()
                Spacer(Modifier.height(25.dp))
            }
        }
    }
}

@Composable
fun SettingsScreen() {
    val n = nav
    val config = prefs
    val ui = state
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Imported?>(null) }
    var feedback by remember{mutableStateOf(false)}
    if(feedback)FeedbackSheet(RequestForm(RequestKind.GENERAL)){feedback=false}
    var importing by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf("") }
    var reset by remember { mutableStateOf(false) }
    val showSample = config.sample
    val importer =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                importing = true
                report = ""
                scope.launch {
                    try {
                        val list = n.repo.ui.value.library.visible
                        pending =
                            withContext(Dispatchers.IO) {
                                context.contentResolver
                                    .openInputStream(uri)
                                    ?.bufferedReader()
                                    ?.use { FlightCsv.parse(it, n.repo.index, list) }
                                    ?: throw IllegalArgumentException(
                                        "Can’t open the selected file."
                                    )
                            }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: IllegalArgumentException) {
                        report = e.message ?: "Choose a valid Flighty CSV."
                    } catch (_: Exception) {
                        report = "Unable to import this file. Choose an original Flighty CSV."
                    } finally {
                        importing = false
                    }
                }
            }
        }
    fun switchLibrary() {
        n.run {
            n.repo.settings { it.copy(sample = !showSample) }
            n.home(Section.TRIPS)
            n.go(Page.Settings)
        }
    }
    SettingsSheet {
        if(ui.connected) {
            val record=ui.library.cloud
            if(record.activeAccess && (record.accessUntil ?: Long.MAX_VALUE)>now) {
                val limit=record.accessUntil?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)) }
                val hue=if(night)androidx.compose.ui.graphics.Color(0xffcd64ff) else androidx.compose.ui.graphics.Color(0xff7532bb)
                Row(Modifier.fillMaxWidth().drawWithContent {
                    drawContent()
                    drawLine(hue.copy(.22f),androidx.compose.ui.geometry.Offset.Zero,androidx.compose.ui.geometry.Offset(size.width,0f))
                    drawLine(hue.copy(.22f),androidx.compose.ui.geometry.Offset(0f,size.height),androidx.compose.ui.geometry.Offset(size.width,size.height))
                }.padding(vertical=17.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(13.dp)) {
                    Text("PRO",Modifier.background(hue.copy(.15f),RoundedCornerShape(5.dp)).padding(horizontal=6.dp,vertical=2.dp),
                        fontSize=11.sp,fontWeight=FontWeight.Bold,color=hue)
                    Column(Modifier.weight(1f)){
                        Text("Flighty Pro",fontSize=19.sp,lineHeight=24.sp,color=hue,fontWeight=FontWeight.SemiBold)
                        Text(limit?.let{"Access through $it"}?:"Active at last sync",color=hue,fontSize=15.sp,lineHeight=20.sp)
                    }
                }
            }
            PendingSaves()
            if(ui.issue!=null)Label(ui.issue, color=amber)
        }
        PreferenceGroup("Alerts") {
            PreferenceRow(Icons.Rounded.Person,"My Flights",if(config.alerts && config.personalAlerts && !showSample)"On" else null) {n.go(Page.Alerts)}
            PreferenceRow(Icons.Rounded.PeopleAlt,"Friends’ Flights",if(config.alerts && config.friendAlerts && !showSample)"On" else null,last=true) {n.go(Page.FriendAlerts)}
        }
        if(ui.connected && !showSample) {
            PreferenceGroup("Automations") {
                PreferenceRow(Icons.Rounded.CalendarMonth,"Calendar Sync",calendarSummary(config.calendars)){n.go(Page.Calendars)}
                PreferenceRow(Icons.Rounded.SyncAlt,"TripIt Sync",if(ui.library.cloud.tripit.any{it.connected})"On" else null){n.go(Page.TripIt)}
                PreferenceRow(Icons.Rounded.MailOutline,"Add Flights via Email",if(ui.library.cloud.forwarding.any{it.active})"On" else null,last=true){n.go(Page.Forwarding)}
            }
        }
        PreferenceGroup("Extensions") {
            PreferenceRow(Icons.Rounded.TrackChanges,"Live Updates",if(ui.monitoring!=null)"Tracking" else null){n.go(Page.LiveProgress)}
            PreferenceRow(Icons.Rounded.LockClock,"Lock Screen Widgets"){n.go(Page.Widgets(true))}
            PreferenceRow(Icons.Rounded.Widgets,"Home Screen Widgets",last=true){n.go(Page.Widgets(false))}
        }
        PreferenceGroup("Customize") {
            PreferenceRow(Icons.Rounded.Apps,"App Icon"){n.go(Page.IconsPage)}
            PreferenceRow(Icons.Rounded.Tune,"Units"){n.go(Page.Units)}
            PreferenceRow(Icons.Rounded.Contrast,"Appearance"){n.go(Page.Appearance)}
            PreferenceRow(Icons.Rounded.Public,"Flight map",last=true){n.go(Page.MapPreferences)}
        }
        PreferenceGroup("Manage") {
            if(ui.connected) PreferenceRow(Icons.Rounded.MoveToInbox,"Import Flights"){n.go(Page.ImportGuides)}
            PreferenceRow(Icons.Rounded.FolderOpen,"Account Data"){n.go(Page.AccountData)}
            val count=ui.library.visible.count{it.archived && !it.random}
            PreferenceRow(Icons.Rounded.Archive,"Archived flights",if(count>0)count.toString() else null,last=true){n.go(Page.Archive)}
        }
        PreferenceGroup("Help Center") {
            PreferenceRow(Icons.AutoMirrored.Rounded.HelpOutline,"FAQ"){launchHelp(context,n,"")}
            PreferenceRow(Icons.Rounded.Feedback,"Send Feedback"){feedback=true}
            PreferenceRow(Icons.Rounded.AutoAwesome,"What’s New"){n.go(Page.WhatsNew)}
            PreferenceRow(Icons.Rounded.Info,"About Airframe",last=true){n.go(Page.About)}
        }
        if(ui.connected || config.sample) PreferenceGroup("Account") {
            if(ui.connected) PreferenceRow(Icons.Rounded.AccountCircle,"Edit Profile"){n.go(Page.Profile)}
            PreferenceRow(Icons.Rounded.PeopleAlt,"Flight Friends",last=true){n.go(Page.People())}
        }
        SectionTitle("Library")
        Switcher(listOf("My trips", "Sample trips"), if (config.sample) 1 else 0) {
            if ((it == 1) != showSample && !importing) switchLibrary()
        }
        if (config.sample) {
            SheetCard {
                Line(
                    Icons.Rounded.Explore,
                    "Exploring sample trips",
                    "Illustrative flights, airport conditions and alerts are kept separate from your travel history.",
                )
                Rule(54)
                Line(
                    Icons.Rounded.SwitchAccount,
                    "Use my own flights",
                    "Import a CSV or add flights manually",
                ) {
                    switchLibrary()
                }
                Rule(54)
                Line(
                    Icons.Rounded.RestartAlt,
                    "Reset sample trips",
                    "Start a fresh simulated flight",
                ) {
                    reset = true
                }
            }
        } else {
            SheetCard {
                Line(
                    Icons.Rounded.Flight,
                    if (ui.connected) "Flighty connected" else "Connect Flighty",
                    if (ui.connected) ui.library.cloud.let { snapshot ->
                        val own=snapshot.flights.count { it.user==snapshot.accountId }
                        val shared=snapshot.flights.size-own
                        "$own flight records"+if(shared>0) " · $shared shared" else ""
                    }
                    else "Use an existing authorized session",
                ) {
                    n.go(Page.Connect)
                }
                if (ui.connected) {
                    Rule(54)
                    Line(
                        Icons.Rounded.Sync,
                        if (ui.syncing) "Refreshing…" else "Refresh account",
                        ui.issue
                            ?: if (ui.listening) "Refresh signals connected"
                            else
                                "Synced " +
                                    Instant.ofEpochMilli(ui.library.cloud.refreshedAt)
                                        .atZone(ZoneId.systemDefault())
                                        .format(
                                            DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US)
                                        ),
                    ) {
                        if (!ui.syncing)
                            n.run {
                                n.message(
                                    if (n.repo.refresh()) "Library updated"
                                    else n.repo.ui.value.issue ?: "No connection available."
                                )
                            }
                    }
                }
                Rule(54)
                Line(
                    Icons.Rounded.FileOpen,
                    if (importing) "Checking CSV…" else "Import Flighty CSV",
                    "Preview before adding to this phone",
                ) {
                    if (!importing)
                        importer.launch(
                            arrayOf(
                                "text/*",
                                "application/csv",
                                "application/vnd.ms-excel",
                                "application/octet-stream",
                            )
                        )
                }
                Rule(54)
                Line(Icons.Rounded.Add, "Add flight manually") { n.go(Page.Manual()) }
            }
            if (report.isNotEmpty()) Text(report, color = amber, fontSize = 14.sp)
        }
    }
    if (reset)
        AlertDialog(
            onDismissRequest = { reset = false },
            title = { Text("Reset sample trips?") },
            text = {
                Text(
                    "This replaces only sample trips and sample edits. Your personal library stays intact."
                )
            },
            confirmButton = {
                TextButton({
                    reset = false
                    n.run {
                        n.repo.stop()
                        n.repo.resetDemo()
                        n.home(Section.TRIPS)
                    }
                }) {
                    Text("Reset samples")
                }
            },
            dismissButton = { TextButton({ reset = false }) { Text("Cancel") } },
        )
    pending?.let { batch ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Import flights?") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "${batch.flights.size} new  ·  ${batch.duplicates} duplicates  ·  ${batch.invalid} invalid"
                    )
                    if(batch.repeatedHours>0)Label(
                        if(batch.repeatedHours==1)"One skipped flight has a time that occurs twice. Add its UTC offset or enter the flight manually."
                        else "${batch.repeatedHours} skipped flights include times that occur twice. Add their UTC offsets or enter the flights manually.",
                        color=amber)
                    for (f in batch.flights.take(5)) Text(
                        "${f.code}   ${f.from.code} → ${f.to.code}   ${f.travelDate}",
                        fontSize = 13.sp,
                    )
                    Label(
                        "Existing flights are kept. Imported history and notes stay on this phone. Booking references are ignored."
                    )
                }
            },
            confirmButton = {
                TextButton(
                    {
                        pending = null
                        n.run {
                            n.repo.modify { lib ->
                                lib.copy(local = (lib.local + batch.flights).distinctBy { it.key })
                            }
                            n.home(Section.PASSPORT)
                            n.message("Added ${batch.flights.size.flightCountText()}")
                        }
                    },
                    enabled = batch.flights.isNotEmpty(),
                ) {
                    Text("Import")
                }
            },
            dismissButton = { TextButton({ pending = null }) { Text("Cancel") } },
        )
    }
}

@Composable
fun SettingSwitch(
    title: String,
    value: Boolean,
    enabled: Boolean = true,
    toggle: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min=55.dp)
            .toggleable(value=value,enabled=enabled,role=Role.Switch,onValueChange=toggle)
            .padding(horizontal = 17.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            Modifier.weight(1f),
            fontWeight = FontWeight.Medium,
            color = if (enabled) ink else secondary,
        )
        Spacer(Modifier.width(9.dp))
        PreferenceSwitch(value,enabled)
    }
}

@Composable
fun AlertsScreen(friends:Boolean=false) {
    val n = nav
    val context = LocalContext.current
    val owner=state.library.cloud.accountId
    val config=n.shownAlerts(state)
    val available = state.connected && !config.sample
    val request =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) n.editAlerts(owner){it.enableAlerts(friends,true)}
            else n.message("Notification permission is off.")
        }
    PageColumn(if(friends)"Friends’ Flights" else "My Flights") {
        if (!available) {
            SheetCard {
                Line(
                    Icons.Rounded.Notifications,
                    "Try lock-screen tracking",
                    "Open a current trip and tap Track on lock screen. Sample trips use simulated times.",
                )
                Rule(54)
                Line(
                    Icons.Rounded.CloudQueue,
                    "Connect for change alerts",
                    "Connect your Flighty account",
                ) {
                    n.go(Page.Connect)
                }
            }
        }
        SectionTitle("Changes")
        SheetCard {
            val enabled = available && config.alerts && (if(friends)config.friendAlerts else config.personalAlerts)
            SettingSwitch("Flight alerts",enabled,available) { on ->
                if (
                    on &&
                        Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) != PackageManager.PERMISSION_GRANTED
                )
                    request.launch(Manifest.permission.POST_NOTIFICATIONS)
                else n.editAlerts(owner){it.enableAlerts(friends,on)}
            }
            if(friends){
                Rule()
                SettingSwitch("Use My Flights settings",config.friendChoices==null,enabled){linked->
                    n.editAlerts(owner){it.copy(friendChoices=if(linked)null else it.personalChoices)}
                }
            }
            val options=config.choices(friends)
            val editable=enabled && (!friends || config.friendChoices!=null)
            fun edit(change:(AlertChoices)->AlertChoices){n.editAlerts(owner){it.changeAlerts(friends,change)}}
            Rule()
            SettingSwitch("Timing and status",options.noticeStatus,editable){on->edit{it.copy(noticeStatus=on)}}
            Rule()
            SettingSwitch("Gates and bags",options.noticeGate,editable){on->edit{it.copy(noticeGate=on)}}
            Rule()
            SettingSwitch("Aircraft changes",options.noticeAircraft,editable){on->edit{it.copy(noticeAircraft=on)}}
            Rule()
            SettingSwitch("Incoming aircraft",options.noticeInbound,editable){on->edit{it.copy(noticeInbound=on)}}
            Rule()
            SettingSwitch("Predictions",options.noticePredictions,editable){on->edit{it.copy(noticePredictions=on)}}
            Rule()
            SettingSwitch("Flight plan filed",options.noticePlan,editable){on->edit{it.copy(noticePlan=on)}}
        }
        if(friends && available)SheetCard{
            Line(Icons.Rounded.PeopleAlt,"Individual friends","Review sharing and per-person alerts"){n.go(Page.People())}
        }
        Text(
            "While you’re using the app or tracking a flight, Airframe listens for refresh signals. Otherwise Android schedules periodic checks. Battery restrictions and network conditions can delay alerts.",
            fontSize = 14.sp,
            color = secondary,
            lineHeight = 21.sp,
        )
        SectionTitle("Lock screen")
        Text(
            "A tracking session can run for up to 5 hours 45 minutes. Android may end it earlier. The plane’s position is estimated from times, even when a flight is connected.",
            fontSize = 14.sp,
            color = secondary,
            lineHeight = 21.sp,
        )
        if (state.monitoring != null) Action("Stop tracking") { n.repo.stop() }
    }
}

@Composable
fun ConnectScreen() {
    val n = nav
    val s = state
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val alreadySecure =
            window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (!alreadySecure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    // The form state is deliberately not saveable. No credentials in intents, logs, bundles or
    // backups.
    var token by remember { mutableStateOf("") }
    var identity by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var disconnect by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler(busy) {}
    PageColumn(if (s.connected) "Flighty account" else "Connect Flighty") {
        SheetCard {
            Line(
                Icons.Rounded.Lock,
                "Personal account",
                "This unofficial client contacts Flighty directly. Adding, moving, removing and editing synced flights updates your account across devices.",
            )
            Rule(54)
            Line(
                Icons.Rounded.Shield,
                "Private to this phone",
                "Saved session and trips are encrypted on this device. Disconnecting removes the synced copy.",
            )
        }
        Text(
            "Use an account token authorized for this client. A Pro purchase alone does not provide one. Never enter your Apple password, device PIN or booking reference.",
            color = secondary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )
        OutlinedTextField(
            value = token,
            onValueChange = { if (!busy) token = it.take(16384) },
            label = { Text("Flighty session token") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            keyboardOptions =
                KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().testTag("session-entry"),
            shape = RoundedCornerShape(15.dp),
        )
        EditField(identity, { identity = it.trim().take(100) }, "Flighty user ID (optional)")
        if (error.isNotBlank()) Text(error, color = red, fontSize = 14.sp)
        if (!s.online) Label("Connect to the internet to continue.", color = amber)
        Action(
            if (busy) "Connecting…"
            else if (s.connected) "Renew connection" else "Connect Flighty",
            token.isNotBlank() && !busy && s.online,
            Icons.Rounded.Sync,
        ) {
            busy = true
            error = ""
            scope.launch {
                try {
                    n.repo.connect(token, identity)
                    token = ""
                    identity = ""
                    n.home(Section.TRIPS)
                    n.message("Flighty connected")
                } catch (c: CancellationException) {
                    throw c
                } catch (e: AccessProblem) {
                    error = e.reason.text
                } catch (_: Exception) {
                    error = "Couldn’t save this session. No connection was made."
                } finally {
                    busy = false
                }
            }
        }
        if (s.connected)
            TextButton({ disconnect = true }, enabled = !busy) {
                Text("Disconnect and clear synced data", color = red)
            }
        else
            TextButton({
                n.run {
                    n.repo.settings { it.copy(sample = false) }
                    n.home(Section.TRIPS)
                    n.go(Page.Settings)
                }
            }) {
                Text("Use a Flighty CSV instead")
            }
    }
    if (disconnect)
        AlertDialog(
            onDismissRequest = { disconnect = false },
            title = { Text("Disconnect Flighty?") },
            text = {
                Text(
                    "This clears this phone’s session, synced flights, saved search results and their local edits. Manual entries and CSV imports remain."
                )
            },
            confirmButton = {
                TextButton({
                    disconnect = false
                    n.run {
                        n.repo.disconnect()
                        n.home(Section.TRIPS)
                    }
                }) {
                    Text("Disconnect", color = red)
                }
            },
            dismissButton = { TextButton({ disconnect = false }) { Text("Cancel") } },
        )
}

@Composable
fun AboutScreen() {
    val n=nav
    val context=LocalContext.current
    val browser=LocalUriHandler.current
    val account=state.library.cloud
    val version=remember(context) {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName,0).versionName.orEmpty()
    }
    val directory=listOf("Airports" to n.repo.index.size,"Metro areas" to account.metros.size,
        "Airlines" to account.carriers.size,"Aircraft types" to account.aircraft.size)
        .filter{it.second>0}.map{it.first to "%,d".format(Locale.getDefault(),it.second)}
    var file by rememberSaveable { mutableStateOf("") }
    val licenses=mapOf("flighty-mcp.LICENSE" to "Flighty MCP","airportsdata.LICENSE" to "airportsdata",
        "airline-tails.LICENSE" to "Airline Tails","flag-icons.LICENSE" to "Flag Icons")
    // The three bundled notices total under 14 KiB. Read them while the page
    // opens, before measuring a dialog. Preserve the exact files in the APK.
    val notices by produceState<Map<String,String>>(emptyMap(),context) {
        value=withContext(Dispatchers.IO) {
            licenses.keys.associateWith{path->
                context.assets.open(path).bufferedReader().use{reader->
                    reader.readLines().joinToString("\n"){it.trim()}
                }
            }
        }
    }
    fun open(url:String) {
        try {browser.openUri(url)} catch(_:Exception) {n.message("No browser is available.")}
    }
    PageColumn("About Airframe") {
        Text("Airframe",fontSize=32.sp,fontWeight=FontWeight.Bold,letterSpacing=(-1).sp)
        Label("Personal Android build · $version")
        Text("An independent client for Flighty. Confirm check-in, boarding and gate information with your airline.")
        SectionTitle("On this phone")
        SheetCard {
            Column(Modifier.padding(horizontal=17.dp).padding(bottom=16.dp)) {
                Facts(directory)
            }
        }
        Label("Directory entries available offline. Live coverage depends on the flight, airport and data provider.")
        SectionTitle("Flight information")
        Text("Schedules, flight changes, predictions and shared trips come from your connected Flighty account. The protocol model is based on flighty-mcp for Flighty 4.12.4. Access and compatibility can change.")
        Text("Public airport reports use NOAA Aviation Weather Center and FAA NAS Status. Aviation Weather Center receives the airport’s ICAO code.")
        SectionTitle("Maps")
        Text("Detailed online maps blend 2025 satellite imagery with roads and borders saved on your phone. The imagery is licensed for noncommercial use.")
        SatelliteCredits()
        Text("The globe uses NASA Blue Marble and VIIRS nighttime imagery. The offline flight map uses NASA’s 500 m Blue Marble mosaic from July 2004. Borders, roads and relief come from Natural Earth. Place names use Natural Earth and a filtered, rounded extract of GeoNames. Airport locations and time zones use airportsdata 20250909 and OurAirports. Runway data comes from OurAirports. US aerial imagery is from USGS and USDA.")
        Text("Close-ups at some gates use aerial photos that were cropped, reprojected and compressed for offline use. Parked aircraft and buildings reflect the date of each survey.")
        SheetCard {
            Line(Icons.Rounded.Public,"Boston · MassGIS 2025","Bureau of Geographic Information, Commonwealth of Massachusetts EOTSS") { open(MASS_SURVEY_URL) }
            Rule()
            Line(Icons.Rounded.Public,"JFK and LaGuardia · NYC OTI 2024","© City of New York, Office of Technology and Innovation") { open(NYC_SURVEY_URL) }
            Rule()
            Line(Icons.Rounded.Description,"New York aerial photo license","Creative Commons Attribution 4.0") { open(SURVEY_LICENSE_URL) }
        }
        Text("US airport diagrams include selected buildings, aprons and taxiways from FAA Aeronautical Information Services. These outlines are for passenger orientation only. Always follow airport signs and staff instructions.")
        Text("Where a terminal map is unavailable, Airframe uses an offline map from OpenStreetMap contributors (ODbL 1.0). Mapped gate positions are approximate. Airport displays and the airline provide your current gate assignment.")
        Text("Optional aircraft positions use public ADS-B observations. Coverage varies and gaps can occur on the ground and in flight. Route estimates use OSRM and OpenStreetMap.")
        SheetCard {
            Line(Icons.Rounded.Flight,"© adsb.lol contributors","Open Database License 1.0") {
                open("https://opendatacommons.org/licenses/odbl/1-0/")
            }
            Rule()
            Line(Icons.Rounded.LocationCity,"GeoNames","www.geonames.org · CC BY 4.0") {
                open("https://creativecommons.org/licenses/by/4.0/")
            }
            Rule()
            Line(Icons.Rounded.Public,"© OpenStreetMap contributors","Map credits and license") {
                open("https://www.openstreetmap.org/copyright")
            }
        }
        SectionTitle("Software and artwork")
        SheetCard {
            licenses.entries.forEachIndexed {index,(path,title)->
                if(index>0)Rule()
                Line(Icons.Rounded.Description,title,"View license") {file=path}
            }
        }
        Label("Flighty and the airline names and marks identify their respective services.")
    }
    licenses[file]?.let{title->
        val text=notices[file]?:return@let
        AlertDialog(onDismissRequest={file=""},title={Text(title)},text={
            Text(text,Modifier.verticalScroll(rememberScrollState()),fontSize=14.sp,lineHeight=20.sp)
        },confirmButton={TextButton({file=""}){Text("Done")}})
    }
}

@Composable
private fun PendingSaves() {
    val n = nav
    val ui = state
    var remove by remember { mutableStateOf<PendingChange?>(null) }
    val changes = ui.library.pendingChanges
    val airports=ui.library.airportEdits
    if(airports.isNotEmpty()) SectionTitle("Airport sync")
    for(edit in airports) {
        SheetCard {
            Line(Icons.Rounded.StarOutline,edit.code+" · "+when {
                edit.desired==null->"Remove favorite"
                edit.source==null->"Add favorite"
                else->"Change airport alerts"
            },edit.problem?:if(edit.attempted)"Checking the saved selection." else "Waiting for a connection.")
            Row(Modifier.padding(horizontal=14.dp,vertical=7.dp),horizontalArrangement=Arrangement.spacedBy(13.dp)){
                if(edit.attempted)TextButton({n.run { n.repo.refresh() }},enabled=ui.online && !ui.syncing && !ui.saving){
                    Text("Check Flighty")
                }
                TextButton({n.run{n.repo.dismissAirport(edit)}},enabled=!ui.saving){
                    Text(if(edit.attempted)"Dismiss" else "Discard change",color=red)
                }
            }
        }
    }
    if (changes.isEmpty()) return
    SectionTitle("Flight sync")
    for (entry in changes) {
        val action = entry.edit
        val f = action.source
        SheetCard {
            Line(
                if (entry.attempted) Icons.Rounded.SyncProblem else Icons.Rounded.CloudOff,
                "${action.caption} · ${f.code}",
                "${f.from.code} → ${f.to.code} · ${f.travelDate}",
            )
            Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 9.dp)) {
                Label(entry.problem ?: if (entry.attempted) "Checking Flighty for this change." else "Waiting to sync automatically.")
                Spacer(Modifier.height(9.dp))
                Action(
                    if (entry.attempted) "Check Flighty" else "Sync now",
                    ui.online && !ui.saving && !ui.syncing, Icons.Rounded.Sync,
                ) {
                    n.run {
                        if (!entry.attempted) n.repo.retry(entry)
                        else {
                            val done = n.repo.refresh()
                            val updated = n.repo.ui.value
                            n.message(when {
                                !done -> updated.issue ?: "Couldn’t check Flighty. Try again later."
                                action.matches(updated.library.cloud) -> "Change confirmed"
                                else -> "The account still differs. Review it before trying again."
                            })
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val live = ui.library.cloud.own(action.id)
                    if (live != null) TextButton({ n.detail(live) }) { Text("See flight") }
                    TextButton({ remove = entry }, enabled = !ui.saving && !ui.syncing) {
                        Text(if (entry.attempted) "Dismiss" else "Discard draft", color = red)
                    }
                }
            }
        }
    }
    remove?.let { item ->
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text(if (item.attempted) "Dismiss pending check?" else "Discard draft?") },
            text = { Text(if (item.attempted)
                "This removes the reminder on this phone. A change that reached Flighty will remain on your account."
                else "This clears the unsent change on this phone.") },
            confirmButton = { TextButton({ n.run { n.repo.forget(item) }; remove = null }) {
                Text(if (item.attempted) "Dismiss" else "Discard", color = red)
            } },
            dismissButton = { TextButton({ remove = null }) { Text("Cancel") } },
        )
    }
}
