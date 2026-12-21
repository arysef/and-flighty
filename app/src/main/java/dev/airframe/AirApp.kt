package dev.airframe

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.time.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

enum class Section(val title: String, val icon: ImageVector) {
    TRIPS("My Flights", Icons.Rounded.Flight),
    FRIENDS("Friends", Icons.Rounded.PeopleAlt),
    PASSPORT("Passport", Icons.Rounded.Book),
}

sealed interface Page {
    data object Home : Page

    data object Search : Page

    data class Alternatives(val f:Flight):Page

    data class Report(val year:Int,val type:ReportType,val member:String?=null) : Page
    data class FriendPassports(val member:String=""):Page
    data class People(val member:String=""):Page

    data object Profile : Page
    data object Invitations : Page
    class Incoming(val share:SharedInput):Page
    class ReceivedInvitation(val code:String):Page
    data object Settings : Page
    data class GateStatus(val key:String?=null) : Page

    data object Connect : Page

    data object Airports : Page
    data object AirportLookup : Page

    data object Archive : Page

    data object Alerts : Page
    data object FriendAlerts : Page
    data object LiveProgress : Page
    data object WhatsNew : Page
    data object Appearance : Page
    data object MapPreferences : Page

    data object About : Page
    data object Calendars:Page
    data object Forwarding:Page
    data object ImportGuides:Page
    data object TripIt:Page
    data object AccountData:Page
    data class Widgets(val lock:Boolean):Page
    data class CalendarSearch(val number:String,val date:String,val asFriend:Boolean=false,
        val fromCity:Boolean=false,val toCity:Boolean=false,val confirmDate:Boolean=false):Page
    data object Units : Page
    data object IconsPage : Page

    data class Manual(
        val number: String = "",
        val from: String = "",
        val to: String = "",
        val date: String = "",
    ) : Page

    data class AirportPage(val airport:Airport,val trip:Detail?=null,val departing:Boolean=false,
        val compareArrival:Boolean=false,val weatherFirst:Boolean=false) : Page
    data class AirportBoard(val airport:Airport,val out:Boolean): Page

    data class Detail(val original: Flight,val inboundOf:String?=null) : Page
    data class TransferGuide(val arriving:String,val departing:String):Page

    data class Field(val port:Airport,val terminal:String="",val gate:String="",val departing:Boolean?=null,val tripKey:String?=null,val locate:Boolean=false,val inboundOf:String?=null) : Page

    data class MapView(val flights: List<Flight>, val airport: Airport? = null, val passport: Boolean = false,val aircraft:Boolean=false,val inboundOf:String?=null,
        val friendsOwner:String?=null) : Page
}

// Keep navigation across configuration changes. Avoid placing full flight records in Bundles.
data class Entry(
    val page: Page,
    val id: String = java.util.UUID.randomUUID().toString(),
    // The presenting layer owns this entry's saveable state for its lifetime.
    // Saving a search preview removes intermediate screens, but moving the
    // detail into Home during that animation would mount the same key twice.
    val homeDetail: Boolean = false
) {
    // One transient manual viewport, carried by this visit only. Never
    // a saved location, a navigation argument or a gate selection.
    internal var fieldCamera:FieldCamera?=null
    // Shared by this flight's map and its two airport views. No provider key.
    internal var filedPreview by mutableStateOf<PlanPreview?>(null)
    internal var darkBottom by mutableStateOf(false)
}

class ScreenStack : androidx.lifecycle.ViewModel() {
    var tab by mutableStateOf(Section.TRIPS)
    internal val homeStop = mutableStateOf(HomeStop.MIDDLE)
    var justAdded by mutableStateOf<String?>(null)
    internal var traveller by mutableStateOf<TravellerTarget?>(null)
    internal val friendChooser=FriendChooser()
    var livePreview by mutableStateOf<String?>(null)
    internal val homeGlobe = SavedGlobe()
    internal val passportGlobe = SavedGlobe()
    internal val globeHistory = GlobeHistory()
    internal val charts = TabCharts()
    internal val mapRestoration = MapRestoration()
    val entries = mutableStateListOf(Entry(Page.Home, "home"))
}

@Stable
class Navigation(
    val repo: Repository,
    val scope: CoroutineScope,
    private val screens: ScreenStack,
    private val holder: SaveableStateHolder,
) {
    var tab: Section
        get() = screens.tab
        set(value) {
            if(value!=screens.tab)snackbar.currentSnackbarData?.dismiss()
            screens.tab = value
        }

    // A single tap preserves the map, panel height and reading position.
    // A deliberate hold on the selected tab returns to the route.
    internal val mapContacts=MapContacts()
    internal val backToMap=kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity=1)
    internal fun returnToMap() {
        if(page!=Page.Home)return
        if(tab==Section.PASSPORT)passportGlobe.returnToRoute() else homeGlobe.returnToRoute()
        backToMap.tryEmit(Unit)
    }
    internal val homeStop get() = screens.homeStop
    internal val homeGlobe get() = screens.homeGlobe
    internal val passportGlobe get() = screens.passportGlobe
    internal val globeHistory get() = screens.globeHistory
    internal val homePlanets=if(android.os.Build.VERSION.SDK_INT>=33)HomePlanets() else null
    internal val charts get() = screens.charts
    internal val mapRestoration get() = screens.mapRestoration
    internal val covers=AnnualCovers()
    internal val passports=PassportPreparation()

    val stack
        get() = screens.entries

    val page
        get() = stack.last().page

    val snackbar = SnackbarHostState()
    internal var receiptOptions by mutableStateOf<SnackbarData?>(null)
    internal var movingFrom by mutableStateOf<Section?>(null)

    // One unplaced, already measured itinerary. Only opening that exact
    // journey from the presenting list transfers its identity to the stack.
    internal var prepared:Entry?=null
    internal var upcomingField by mutableStateOf<Entry?>(null)
        private set

    internal fun offerField(entry:Entry){
        upcomingField?.let {releaseField(it)}
        upcomingField=entry
    }

    internal fun releaseField(entry:Entry) {
        if(upcomingField===entry) {
            upcomingField=null
            holder.removeState(entry.id)
        }
    }

    fun go(p: Page) = push(p,null)

    internal fun openField(p:Page.Field,camera:FieldCamera?) = push(p,camera.takeUnless{p.locate})

    private fun push(p:Page, camera:FieldCamera?) {
        if (page != p) {
            mapContacts.cancelPending()
            snackbar.currentSnackbarData?.dismiss()
            val warm=prepared?.takeIf{page==Page.Home && p is Page.Detail &&
                (it.page as? Page.Detail)?.original?.key==p.original.key}
            if(warm!=null)prepared=null
            val field=upcomingField?.takeIf{page is Page.Detail && p is Page.Field && it.page==p}
            if(field!=null)upcomingField=null
            val next=field?:warm?.copy(page=p)?:Entry(p,homeDetail=page==Page.Home && p is Page.Detail)
            next.fieldCamera=camera
            stack.add(next)
        }
    }

    fun back() {
        mapContacts.cancelPending()
        if (stack.size > 1) {
            snackbar.currentSnackbarData?.dismiss()
            holder.removeState(stack.removeAt(stack.lastIndex).id)
            // If an aircraft was replaced while its airport was full screen,
            // the prior leg underneath is unavailable for the same reason.
            // One Back returns to the trip that owns the assignment.
            val prior=page as? Page.Detail
            if(prior?.inboundOf!=null && stack.size>1 && prior.resolveIn(repo.ui.value.library.visible)==null)
                holder.removeState(stack.removeAt(stack.lastIndex).id)
        }
    }

    fun home(section: Section = tab) {
        mapContacts.cancelPending()
        tab = section
        while (stack.size > 1) back()
    }

    internal val chooser get()=screens.friendChooser
    internal fun findFriend(edit:Boolean,selected:String="") {
        snackbar.currentSnackbarData?.dismiss()
        chooser.request=FriendPanel(repo.ui.value.library.cloud.accountId,stack.last().id,edit,selected)
    }

    internal val traveller get()=screens.traveller
    internal fun revealTraveller(owner:String,mark:MapTraveller):Boolean {
        val ui=repo.ui.value
        val target=TravellerTarget(owner,mark.key)
        val hit=ui.library.resolveTraveller(target,ui.settings.showMeInFriends,System.currentTimeMillis())
        if(hit?.filter!=mark.filter || !ui.settings.mapRoutes || tab!=Section.FRIENDS)return false
        if(page!=Page.Home && (page as? Page.MapView)?.friendsOwner!=owner)return false
        screens.justAdded=null
        screens.traveller=target
        homeStop.value=HomeStop.MIDDLE
        homeGlobe.returnToRoute()
        home(Section.FRIENDS)
        return true
    }

    internal fun travellerShown(target:TravellerTarget) {
        if(screens.traveller==target)screens.traveller=null
    }

    private fun destinationFor(f:Flight) = when {
        !f.mine -> Section.FRIENDS
        !f.onTripList(System.currentTimeMillis()) -> Section.PASSPORT
        else -> Section.TRIPS
    }

    fun revealAdded(f:Flight,moved:Boolean=false) {
        screens.traveller=null
        homeStop.value=HomeStop.MIDDLE
        screens.justAdded=f.key
        val target=destinationFor(f)
        home(target)
        scope.launch {
            if(page!=Page.Home || tab!=target)return@launch
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(FlightReceipt(f.key,f.mine,moved))
        }
    }

    var livePreview:String?
        get()=screens.livePreview
        set(value){screens.livePreview=value}
    val justAdded get()=screens.justAdded
    fun revealed(key:String) {
        if(screens.justAdded==key) screens.justAdded=null
    }

    /** Change the owner in the open detail in place, retaining its scroll, menu and route. */
    fun adopt(saved: Flight) {
        val current = stack.last()
        val detail = current.page as? Page.Detail ?: return
        if (detail.original.id != saved.id) return
        tab = destinationFor(saved)
        screens.justAdded = saved.key
        while (stack.size > 2) holder.removeState(stack.removeAt(1).id)
        stack[stack.lastIndex] = current.copy(page=Page.Detail(saved))
    }

    fun alternatives(f:Flight) = go(Page.Alternatives(f))

    fun detail(f: Flight) {
        val prior=if(f.user.isBlank() && !f.manual)repo.ui.value.library.existingTrip(f) else null
        go(Page.Detail(prior?:f))
    }

    fun port(p: Airport) {
        go(Page.AirportPage(p))
    }

    fun message(text: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text, duration = SnackbarDuration.Short)
        }
    }

    fun run(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(
                    if (e is AccessProblem) e.reason.text
                    else "Couldn’t finish that action. Try again."
                )
            }
        }
    }

    fun prefs(change: (Settings) -> Settings) = run { repo.settings(change) }

    // Project only alert switches. The worker and permission checks still
    // read committed preferences. Never let a delayed edit follow a sign-out.
    private class AlertEdit(val owner:String,val set:(Settings)->Settings)
    private val alertEdits=mutableStateListOf<AlertEdit>()
    internal fun shownAlerts(display:DisplayState):Settings {
        val owner=display.library.cloud.accountId
        val saved=repo.ui.value
        if(!display.connected || !saved.connected || saved.library.cloud.accountId!=owner)
            return display.settings
        return alertEdits.fold(saved.settings){current,edit->
            if(edit.owner==owner)edit.set(current) else current
        }
    }

    internal fun editAlerts(owner:String,change:(Settings)->Settings){
        val edit=AlertEdit(owner,change)
        alertEdits.add(edit)
        run {
            try {
                repo.settings { previous ->
                    val saved=repo.ui.value
                    if(!saved.connected || saved.library.cloud.accountId!=owner || previous.sample)
                        throw AccessProblem(AccessProblem.Reason.IDENTITY)
                    edit.set(previous)
                }
            }finally{alertEdits.remove(edit)}
        }
    }
}

private val LocalNav = staticCompositionLocalOf<Navigation> { error("Missing navigation") }
private val LocalDisplay = compositionLocalOf<DisplayState> { error("State") }
// A new gate, baggage belt or connection state must not invalidate every
// composable that only reads a formatting, units or appearance preference.
private val LocalPreferences = compositionLocalOf<Settings> { error("Settings") }
private val LocalTimeMs = compositionLocalOf { 0L }
val nav
    @Composable get() = LocalNav.current
val state
    @Composable get() = LocalDisplay.current
val now
    @Composable get() = LocalTimeMs.current
val prefs
    @Composable get() = LocalPreferences.current
/** Avoid updating covered premeasured surfaces in the frame in which a
 * live change needs to reach the passenger. Invalidate the snapshot as soon
 * as a page is selected or the profile changes, even before the next draw. */
@Composable internal fun WarmPanel(hidden:Boolean,after:Long,content:@Composable ()->Unit){
    val live=state
    val time=now
    var frame by remember(hidden,live.library.cloud.accountId,live.connected,live.settings.sample){
        mutableStateOf<Pair<DisplayState,Long>?>(null)
    }
    val current=if(hidden)frame else null
    if(hidden){
        if(current==null)SideEffect {frame=live to time}
        else LaunchedEffect(live,time) {
            if(current.first!==live || current.second!=time){
                delay(after)
                frame=live to time
            }
        }
    }
    CompositionLocalProvider(LocalDisplay provides (current?.first?:live),
        LocalTimeMs provides (current?.second?:time),content=content)
}

val night
    @Composable get() = MaterialTheme.colorScheme.background.red < 0.3f
val ink
    @Composable get() = MaterialTheme.colorScheme.onSurface
val secondary
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val tint
    @Composable get() = MaterialTheme.colorScheme.primary
val paper
    @Composable get() = MaterialTheme.colorScheme.surface
val canvas
    @Composable get() = MaterialTheme.colorScheme.background
val divider
    @Composable get() = MaterialTheme.colorScheme.outlineVariant
val jade
    @Composable get() = if (night) Color(0xff0dd68b) else Color(0xff087c55)
val amber
    @Composable get() = if (night) Color(0xffffbd65) else Color(0xffb75a00)
val red
    @Composable get() = if (night) Color(0xffff9188) else Color(0xffcf353a)

private val light =
    lightColorScheme(
        primary = Color(0xff0068ef),
        background = Color(0xfff2f3f7),
        surface = Color.White,
        onSurface = Color(0xff12151d),
        onBackground = Color(0xff12151d),
        onSurfaceVariant = Color(0xff666e7e),
        outline = Color(0xff9ca6b6),
        outlineVariant = Color(0xffe4e6ed),
        surfaceVariant = Color(0xffeaedf3),
    )
private val dark =
    darkColorScheme(
        primary = Color(0xff47adff),
        onPrimary = Color(0xff061c32),
        onPrimaryContainer = Color(0xffd1e7ff),
        primaryContainer = Color(0xff193b5f),
        background = Color(0xff17171b),
        surface = Color(0xff232327),
        onSurface = Color(0xfff3f6ff),
        onBackground = Color(0xfff3f6ff),
        onSurfaceVariant = Color(0xffafafb8),
        outline = Color(0xff657385),
        outlineVariant = Color(0xff36363b),
        surfaceVariant = Color(0xff2c2c31),
    )

private data class Destination(val page:Page, val key:String, val tab:Section, val depth:Int,val flight:Entry?=null)

internal val Settings.globeEnabled get()=android.os.Build.VERSION.SDK_INT>=33 && mapStyle!="Flat"

// The same route can put a light sheet, a dark full-screen map or a
// scrolled report behind Android's system buttons. Only the current entry
// owns the bottom edge, even while the previous view is still animating.
@Composable internal fun DarkNavigationEdge() {
    val entry=nav.stack.last()
    DisposableEffect(entry){
        entry.darkBottom=true
        onDispose{entry.darkBottom=false}
    }
}

@Composable private fun SystemButtons(entry:Entry,light:Boolean,lightStatus:Boolean){
    val activity=LocalActivity.current ?: return
    val view=LocalView.current
    val lightBottom=light && !entry.darkBottom
    val bars=remember(activity,view) {
        androidx.core.view.WindowCompat.getInsetsController(activity.window,view)
    }
    SideEffect {
        if(android.os.Build.VERSION.SDK_INT<29){
            // Android 9 chooses a fixed bar scrim at launch. The icon flag
            // alone would put white system buttons over an almost white band.
            @Suppress("DEPRECATION")
            activity.window.navigationBarColor=if(lightBottom)0xe6ffffff.toInt() else 0x99000000.toInt()
        }
        bars.isAppearanceLightStatusBars=lightStatus
        bars.isAppearanceLightNavigationBars=lightBottom
    }
}

@Composable
fun AirApp(repo: Repository, s: DisplayState, requested: String?, handled: () -> Unit) {
    val scope = rememberCoroutineScope()
    val screens = androidx.lifecycle.viewmodel.compose.viewModel<ScreenStack>()
    val holder = rememberSaveableStateHolder()
    val n = remember(screens, holder) { Navigation(repo, scope, screens, holder) }
    val isDark =
        when (s.settings.appearance) {
            "Light" -> false
            "Dark" -> true
            else -> isSystemInDarkTheme()
        }
    // The moment we receive a gate update counts. A timestamp a few seconds
    // newer than the last clock tick must not look like a future event.
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val tick by produceState(System.currentTimeMillis(),lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while(isActive) {
                value=System.currentTimeMillis()
                delay(10_000L-value%10_000L)
            }
        }
    }
    // Commit a change and its effective timestamp in the very same frame.
    // Restarting the timer on each update can first show a future event as
    // still pending, then immediately rebuild the whole screen a second time.
    val clock=remember(tick,s.library){System.currentTimeMillis()}
    val screen = n.page
    val section = n.tab
    val printed=remember(s.library.visible,s.library.cloud.accountId,s.settings.sample){PassportPages()}
    LaunchedEffect(n,s.ready,s.library,clock) {
        if(s.ready) {
            val edition=n.passports.warm(s.library,clock)
            n.covers.prepare(s.library.cloud.accountId,edition)
        }
    }
    LaunchedEffect(s.connected,s.settings.sample,s.library.cloud.accountId) {
        if(!s.connected || s.settings.sample)n.livePreview=null
    }
    LaunchedEffect(screen,section,s.connected,s.online) {
        if(screen==Page.Home && s.connected && s.online && !s.settings.sample)
            repo.refresh(manual=false,minAge=25_000L)
    }
    val preferencesVisible=n.stack.getOrNull(1)?.page==Page.Settings && n.stack.drop(2).all{it.page.preferencesPane}
    val shade = preferencesVisible || screen==Page.Settings || screen==Page.Search || screen is Page.CalendarSearch || screen is Page.Alternatives ||
        screen is Page.FriendPassports || screen is Page.Report && screen.type != ReportType.AIRCRAFT || screen is Page.MapView || screen is Page.Field || screen is Page.Airports || screen is Page.AirportPage || screen is Page.AirportBoard || screen is Page.Home && (section == Section.PASSPORT || s.settings.globeEnabled) || screen is Page.Detail || screen is Page.TransferGuide
    val fullGlobe=screen is Page.MapView && screen.airport==null && (screen.aircraft || s.settings.globeEnabled)
    SystemButtons(n.stack.last(),light=!isDark && !fullGlobe,lightStatus=if(screen is Page.Report)
        screen.type==ReportType.AIRCRAFT else !isDark && !shade)
    LaunchedEffect(requested, s.ready) {
        if (requested != null && s.ready) {
            when(requested) {
                FlightShortcut.Gate.action -> n.go(Page.GateStatus())
                FlightShortcut.Next.action -> {
                    val next=nextPersonalTrip(s.library.visible,System.currentTimeMillis())
                    if(next!=null)n.detail(next)
                    else {n.home(Section.TRIPS);n.message("No upcoming flights")}
                }
                FlightShortcut.Search.action -> n.go(Page.Search)
                FlightShortcut.Passport.action,OPEN_PASSPORT -> n.home(Section.PASSPORT)
                OPEN_HOME -> n.home(Section.TRIPS)
                else -> ShareInbox.take(requested)?.let{n.go(Page.Incoming(it))}
                    ?:s.library.visible.firstOrNull{it.key==requested}?.let {
                    n.home(if(it.mine)Section.TRIPS else Section.FRIENDS)
                    n.detail(it)
                } ?: n.home(Section.TRIPS)
            }
            handled()
        }
    }
    BackHandler(n.stack.size > 1 || n.tab != Section.TRIPS) {
        if (n.stack.size > 1) n.back() else n.home(Section.TRIPS)
    }
    MaterialTheme(colorScheme = if (isDark) dark else light) {
        CompositionLocalProvider(
            LocalNav provides n,
            LocalPassportPages provides printed,
            LocalDisplay provides s,
            LocalPreferences provides s.settings,
            LocalTimeMs provides clock,
            LocalContentColor provides ink,
        ) {
            Box(Modifier.fillMaxSize().background(canvas).observeMapContacts(n.mapContacts)) {
                if (!s.ready) {
                    if (s.failure)
                        Text(s.issue.orEmpty(), Modifier.align(Alignment.Center).padding(32.dp))
                    else CircularProgressIndicator(Modifier.align(Alignment.Center))
                } else {
                    val modal=when{
                        preferencesVisible->SheetRoute(n.stack.last(),n.stack.size-2,true)
                        screen is Page.Field && n.stack.size>1->SheetRoute(n.stack.last())
                        n.stack.size==2 && n.stack.first().page==Page.Home && (screen==Page.Search || screen is Page.Report)
                            -> SheetRoute(n.stack.last())
                        screen==Page.AirportLookup && n.stack.getOrNull(n.stack.lastIndex-1)?.page==Page.Airports
                            -> SheetRoute(n.stack.last())
                        else->null
                    }
                    val depth=n.stack.size-(modal?.let{it.level+1}?:0)
                    val presenter=n.stack[depth-1]
                    val base=presenter.page
                    val trip=presenter.takeIf{it.homeDetail}
                    val destination=if(base==Page.Home || trip!=null || presenter.tabMap(depth))
                        Destination(Page.Home,"home-"+s.settings.sample,section,1,trip)
                        else Destination(base,presenter.id,section,depth)
                    val presenting=remember{MutableTransitionState(false)}
                    val airportCover=modal?.entry?.page is Page.Field
                    presenting.targetState=modal!=null && !airportCover
                    val airportMotion=updateTransition(airportCover,label="Airport")
                    // The previous camera and scroll survive a map visit. Once
                    // covered, stop submitting the itinerary's drawing commands.
                    AnimatedContent(
                        targetState=destination, contentKey={it.key},
                        modifier=Modifier.fillMaxSize().layout{content,bounds->
                            val page=content.measure(bounds)
                            layout(page.width,page.height){
                                if(!airportCover || airportMotion.isRunning || !airportMotion.currentState)page.place(0,0)
                            }
                        }.then(if(modal!=null || n.chooser.request!=null)Modifier.clearAndSetSemantics{} else Modifier)
                            .semantics{if(n.receiptOptions!=null)hideFromAccessibility()},
                        label="Flight screens",
                        transitionSpec={
                            val from=initialState.page
                            val to=targetState.page
                            val closing=initialState.depth>targetState.depth
                            val change = when {
                                from==Page.Connect || to==Page.Connect ->
                                    EnterTransition.None togetherWith ExitTransition.None
                                // The tabs share a continuous globe camera. Replacing the
                                // panel directly avoids drawing two sets of labels during travel.
                                from==Page.Home && to==Page.Home ->
                                    EnterTransition.None togetherWith ExitTransition.None
                                closing -> (
                                    (fadeIn(tween(155)) + scaleIn(tween(230),initialScale=.977f)) togetherWith
                                        (slideOutVertically(tween(232,easing=FastOutSlowInEasing)){it/3} + fadeOut(tween(176)))
                                ).apply { targetContentZIndex=-1f }
                                else -> (slideInVertically(tween(255,easing=LinearOutSlowInEasing)) {
                                        if(to==Page.Search) it/3 else it/6
                                    } + fadeIn(tween(145))) togetherWith
                                        (scaleOut(tween(217),targetScale=.979f) + fadeOut(tween(184)))
                            }
                            change.using(null)
                        }) { entry ->
                        if(entry.page==Page.Home)HomeVisit(holder,entry.key,entry.tab,entry.flight)
                        else holder.SaveableStateProvider(entry.key) {
                            Box(Modifier.fillMaxSize().background(canvas)) {
                                PageContent(entry.page,entry.tab)
                            }
                        }
                    }
                    PresentedSheet(modal?.takeUnless{airportCover},holder,presenting)
                    AirportVisit(modal?.entry?.takeIf{airportCover},holder,airportMotion)
                    FriendChooserHost()
                }
                ReceiptBarrier()
                SnackbarHost(
                    n.snackbar,
                    Modifier.align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(
                            start = 14.dp,end = 14.dp,top = 12.dp,
                            bottom = if (screen == Page.Home) 92.dp else 12.dp,
                        ),
                ) { notice ->
                    // Non-actionable messages must not swallow a tap on the content underneath.
                    val receipt=notice.visuals as? FlightReceipt
                    if(receipt!=null) ReceiptPill(receipt,notice)
                    else if(notice.visuals.actionLabel!=null)Snackbar(
                        notice,shape=RoundedCornerShape(20.dp),containerColor=paper,contentColor=ink,actionColor=tint
                    ) else Box(Modifier.widthIn(max=400.dp)
                        .shadow(7.dp,RoundedCornerShape(21.dp)).background(paper,RoundedCornerShape(21.dp))
                        .border(.7.dp,divider,RoundedCornerShape(21.dp))
                        .padding(vertical=13.dp,horizontal=18.dp)
                        .semantics{liveRegion=LiveRegionMode.Polite}) {
                        Text(notice.visuals.message,color=ink,fontWeight=FontWeight.Medium,
                            fontSize=15.sp,lineHeight=19.sp,textAlign=TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
fun BigMap(m: Page.MapView,close:(()->Unit)?=null) {
    val n = nav
    val lib=state.library
    val allowMe=m.friendsOwner!=null && prefs.showMeInFriends
    val flights=remember(m,lib,allowMe) {
        val rows=when(m.friendsOwner) {
            null -> lib.visible
            lib.cloud.accountId -> lib.friendsFlights("",allowMe,false)
            else -> emptyList()
        }
        m.resolveIn(rows,lib.cloud.refreshedAt)
    }
    if(flights.isEmpty() && m.flights.isNotEmpty()){
        FlightUnavailable(m.inboundOf!=null)
        return
    }
    val focus=flights.firstOrNull()
    val active=n.page==m || n.page is Page.TransferGuide && LocalPanelVisible.current
    val position=if(!m.passport)rememberPosition(focus,active) else null
    var zoomIn by rememberSaveable(m){mutableStateOf(m.aircraft)}
    val aircraftCamera=rememberAircraftCamera(focus?.key,position)
    val closeUp=zoomIn && (position?.active!=null || aircraftCamera.adjusted) && focus!=null && prefs.radarProduct==-1
    if(!closeUp)SideEffect { aircraftCamera.clear() }
    val exploring=closeUp && (aircraftCamera.world || position?.active==null)
    val locate=closeUp && position?.active!=null && (exploring || aircraftCamera.outside)
    val photo=rememberRegionalPhoto(position,closeUp)
    val permission=rememberTrafficPermission(focus?.key)
    val traffic=if(closeUp && position?.active!=null)rememberTraffic(TrafficArea.around(position.active,now),
        flight=focus,exclude=position?.key?.call,permission=permission) else null
    val density=LocalDensity.current
    var footer by remember { mutableIntStateOf(with(density){145.dp.roundToPx()}) }
    val reserved=animateIntAsState(footer,tween(200),label="Aircraft card")
    Box(Modifier.fillMaxSize()) {
        if(closeUp)PlaneMap(position!!,photo,focus!!,Modifier.fillMaxSize(),true,traffic,footer={reserved.value},camera=aircraftCamera){}
        else RouteMap(
            n.repo.map,
            flights,
            now,
            Modifier.fillMaxSize(),
            m.airport,
            passport = m.passport,
            night = night,
            interactive = true,
            topSpace = 75f,
            bottomSpace = 86f,position=position,
            travellers=if(m.friendsOwner==null)null else rememberTravellerDots(flights,now),
        )
        val handoff=LocalMapTravel.current
        // The first frame belongs to the sheet. Leave the hidden controls
        // out of its initial composition, measurement and layout. Restoring
        // an already open map still puts all controls in the first frame.
        if(handoff!=null) {
            var prepared by remember(handoff){mutableStateOf(handoff.sheet.value>0f)}
            if(!prepared){
                LaunchedEffect(handoff){withFrameNanos{};prepared=true}
                return@Box
            }
        }
        // Leave a short interval between the two sets of header icons.
        val controls=if(handoff==null)Modifier else Modifier.graphicsLayer {
            alpha=((handoff.sheet.value-.35f)/.54f).coerceIn(0f,1f)
        }
        Box(Modifier.fillMaxSize().then(controls).safeMapSides()) {
            ExpandedMapControls(m,focus,position,closeUp && !locate,closeUp && photo!=null && !exploring,traffic.takeUnless{exploring},
                displayedFlights=flights.size,onFooter={footer=it},close=close?:{if(n.page==m)n.back()},locate={if(locate)aircraftCamera.locate() else zoomIn=!zoomIn})
        }
    }
}

/** Shared controls in both standalone maps and the flight's expanding map. */
@Composable internal fun BoxScope.ExpandedMapControls(
    m:Page.MapView,focus:Flight?,position:PositionDisplay?,closeUp:Boolean,photograph:Boolean,
    traffic:TrafficLayer?,onFooter:(Int)->Unit,close:()->Unit,locate:()->Unit,
    expansion:()->Float={1f},
    displayedFlights:Int=m.flights.size,
    filed:Boolean=false,
) {
    TrafficHost(traffic,"Around "+focus?.code.orEmpty()){openTraffic->
        RoundIcon(
            Icons.Rounded.Close,
            "Close map",
            close,
            Modifier.statusBarsPadding().padding(14.dp),
        )
        if(!m.passport) {
            var options by remember{mutableStateOf(false)}
            if(state.connected)RadarLegend(true)
            Column(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(14.dp),
                verticalArrangement=Arrangement.spacedBy(9.dp)){
                RoundIcon(Icons.Rounded.Layers,"Map layers",{options=true},size=43,fill=Color(0xe539393f),fg=Color.White)
                if(state.connected) RadarButton()
                if(position?.active!=null && prefs.radarProduct==-1) RoundIcon(
                    if(closeUp)Icons.Rounded.Route else Icons.Rounded.MyLocation,
                    if(closeUp)"Show flight route" else "Locate aircraft",locate,
                    size=43,fill=Color(0xe539393f),fg=Color.White)
            }
            if(options)MapOptions{options=false}
        }
        if(!state.online && !m.passport)OfflineBadge(Modifier.align(Alignment.TopCenter)
            .statusBarsPadding().padding(top=if(prefs.radarProduct==-1)16.dp else 79.dp))
        if(traffic!=null && focus!=null){
            TrafficButton(traffic,openTraffic,Modifier.align(Alignment.TopStart).statusBarsPadding()
                .padding(top=69.dp,start=14.dp,end=81.dp))

        }
        if(position!=null) {
            if(state.online && prefs.radarProduct==-1) PositionNumbers(position,Modifier.align(Alignment.TopCenter)
                .statusBarsPadding().padding(top=18.dp,start=69.dp,end=69.dp))
        }
        Column(Modifier.align(Alignment.BottomCenter).graphicsLayer {
            val reveal=((expansion()-.805f)/.195f).coerceIn(0f,1f)
            alpha=reveal
            translationY=(1f-reveal)*size.height
        }.onSizeChanged { onFooter(it.height) }
            .navigationBarsPadding().padding(16.dp),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            PositionMark(position,Modifier,photograph)
            Surface(shape=RoundedCornerShape(22.dp),color=paper) {
                if(traffic?.selected!=null)ChosenAircraft(traffic)
                else {
                    val label=when {
                        m.passport -> "Passport · "+displayedFlights.flightCountText()
                        m.airport!=null -> m.airport.name
                        focus==null -> "World map"
                        !focus.hasRoute -> "Diversion airport pending"
                        else -> {
                            val context=when {
                                focus.divertedTo!=null -> "Diverted"
                                filed -> PLAN_LABEL
                                else -> milesText(focus.miles)
                            }
                            focus.from.code+" → "+focus.destination.code+"  ·  "+context
                        }
                    }
                    Text(label,Modifier.padding(horizontal=18.dp,vertical=12.dp),fontWeight=FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun milesText(miles: Int) =
    if (prefs.kilometers) "${(miles*1.609344+0.5).toInt().usNumber()} km"
    else "${miles.usNumber()} mi"

@Composable
fun RoundIcon(
    icon: ImageVector,
    name: String,
    click: () -> Unit,
    modifier: Modifier = Modifier,
    size: Int = 44,
    fill: Color = paper,
    fg: Color = ink,
) {
    // Set the visible circle independently of the minimum hit area. A
    // Material icon button can otherwise paint a 48dp halo outside a 38dp
    // layout slot. Compose expands small click targets into the free space.
    val frame = modifier
            .size(size.dp)
            .mapPress(click)
            .shadow(
                5.dp,
                CircleShape,
                ambientColor = Color(0x310a1732),
                spotColor = Color(0x40061944),
            )
            .background(fill, CircleShape)
    Box(frame,contentAlignment=Alignment.Center) {
        Icon(icon, name, tint = fg, modifier = Modifier.size((size * 0.52f).dp))
    }
}

@Composable
fun SheetCard(
    modifier: Modifier = Modifier,
    click: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val r = RoundedCornerShape(22.dp)
    Column(
        modifier
            .fillMaxWidth()
            .shadow(2.dp, r, ambientColor = Color(0x1c23334b), spotColor = Color(0x1823334b))
            .background(paper, r)
            .clip(r)
            .then(if (click != null) Modifier.clickable(onClick = click) else Modifier),
        content = content,
    )
}

@Composable
fun Label(text: String, modifier: Modifier = Modifier, color: Color = secondary) {
    Text(
        text,
        modifier,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = color,
        lineHeight = 16.sp,
    )
}

@Composable
fun SectionTitle(title: String, action: String? = null, click: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            Modifier.weight(1f),
            fontWeight = FontWeight.Bold,
            fontSize = 20.sp,
            letterSpacing = (-.4).sp,
        )
        if (action != null && click != null)
            Text(
                action,
                Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = click).padding(6.dp),
                color = tint,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            )
    }
}

@Composable
fun Line(
    icon: ImageVector,
    title: String,
    detail: String? = null,
    value: String? = null,
    color: Color = tint,
    click: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (click != null) Modifier.clickable(onClick = click) else Modifier)
            .padding(horizontal = 17.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 20.sp)
            if (!detail.isNullOrBlank())
                Text(
                    detail,
                    Modifier.padding(top = 3.dp),
                    fontSize = 13.sp,
                    color = secondary,
                    lineHeight = 18.sp,
                )
        }
        if (!value.isNullOrBlank()) Text(value, color = secondary, fontSize = 14.sp)
        if (click != null)
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                null,
                Modifier.size(19.dp),
                tint = secondary,
            )
    }
}

@Composable
fun Rule(start: Int = 18) {
    HorizontalDivider(Modifier.padding(start = start.dp), thickness = 0.6.dp, color = divider)
}

@Composable
fun Chip(text: String, color: Color, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Row(
        modifier
            .clip(RoundedCornerShape(30.dp))
            .background(color.copy(alpha = 0.11f))
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(14.dp), tint = color)
        Text(
            text,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
            lineHeight = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun Switcher(items: List<String>, selected: Int, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().background(divider, RoundedCornerShape(14.dp)).padding(3.dp)) {
        items.forEachIndexed { i, label ->
            val current = selected == i
            Box(
                Modifier.weight(1f)
                    .heightIn(min = 41.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (current) paper else Color.Transparent)
                    .clickable { change(i) }
                    .semantics{this.selected=current}
                    .padding(horizontal = 3.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 14.sp,
                    color = if (current) ink else secondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
fun Action(text: String, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) {
    Button(
        onClick,
        Modifier.fillMaxWidth().heightIn(min = 52.dp),
        enabled,
        shape = RoundedCornerShape(17.dp),
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
}

@Composable
fun PageBar(title: String, action: (@Composable () -> Unit)? = null) {
    if(LocalPreferencePane.current){PreferenceTitle(title,action);return}
    val n = nav
    Row(
        Modifier.fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton({ n.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Text(
            title,
            Modifier.weight(1f).padding(start = 5.dp),
            fontSize = 23.sp,
            letterSpacing = (-.7).sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        action?.invoke()
    }
}

@Composable
fun PageColumn(
    title: String,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        PageBar(title, action)
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            content()
            Spacer(Modifier.height(30.dp))
        }
    }
}

@Composable
fun Blank(
    icon: ImageVector,
    title: String,
    body: String,
    action: String? = null,
    click: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxWidth().padding(26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Icon(icon, null, Modifier.size(37.dp), tint = tint)
        Text(title, fontWeight = FontWeight.Bold, fontSize = 20.sp, textAlign = TextAlign.Center)
        Text(
            body,
            fontSize = 14.sp,
            color = secondary,
            textAlign = TextAlign.Center,
            lineHeight = 20.sp,
        )
        if (action != null) FilledTonalButton(click) { Text(action) }
    }
}

@Composable
fun Flight.color() =
    when {
        cancelled || phase(now) in setOf(Phase.CANCELLED, Phase.DIVERTED) -> red
        phase(now).flying -> tint
        phase(now)==Phase.SCHEDULED && dep.boarding=="Gate closed" -> red
        phase(now)==Phase.BOARDING && dep.boardingUrgent -> amber
        phase(now) == Phase.UNCONFIRMED -> secondary
        phase(now) == Phase.SCHEDULED && (dep.gateTime.asOf(now).liveDelta ?: 0) > 0 -> amber
        phase(now) == Phase.SCHEDULED && dep.gateTime.estimate == null -> secondary
        else -> jade
    }

@Composable internal fun FlightUnavailable(aircraftChanged:Boolean=false) {
    val n=nav
    PageColumn("Flight unavailable"){
        if(aircraftChanged) Blank(Icons.Rounded.Flight,"Aircraft assignment updated",
            "This flight is no longer linked to the trip. Check the latest aircraft details.","Go back"){n.back()}
        else Blank(Icons.Rounded.Flight,"Trip no longer available",
            "This flight has been removed or is no longer shared with you.","Back to flights"){n.home()}
    }
}

@Composable internal fun PageContent(screen:Page,tab:Section) {
    val n=nav
    val s=state
    when (screen) {
        Page.Home -> HomeTabs(tab)
        Page.Search -> SearchScreen()
        is Page.Alternatives -> SearchScreen(screen.f)
        is Page.Report -> ReportScreen(screen)
        is Page.FriendPassports -> FriendCards(screen.member)
        is Page.People -> FriendDirectory(screen.member)
        Page.Profile -> ProfileEditor()
        Page.Invitations -> InvitationPage()
        is Page.ReceivedInvitation -> InvitationPage(screen.code)
        is Page.Incoming -> SharedInputPage(screen.share)
        Page.Settings -> SettingsScreen()
        is Page.GateStatus -> GateStatusScreen(screen.key)
        Page.Connect -> ConnectScreen()
        Page.Archive -> ArchiveScreen()
        Page.Alerts -> AlertsScreen()
        Page.FriendAlerts -> AlertsScreen(true)
        Page.LiveProgress -> LiveProgressScreen()
        Page.WhatsNew -> WhatsNewScreen()
        Page.Appearance -> AppearanceScreen()
        Page.MapPreferences -> MapPreferences()
        Page.About -> AboutScreen()
        Page.Calendars -> CalendarScreen()
        Page.Forwarding -> ForwardingScreen()
        Page.ImportGuides -> ImportServiceScreen()
        Page.TripIt -> TripItScreen()
        Page.AccountData -> AccountDataScreen()
        is Page.Widgets -> WidgetsPage(screen.lock)
        is Page.CalendarSearch -> SearchScreen(suggested=screen)
        Page.Units -> UnitsScreen()
        Page.IconsPage -> IconPicker()
        Page.Airports -> AirportsScreen()
        Page.AirportLookup -> AirportSearch(n::back)
        is Page.AirportPage -> AirportScreen(screen)
        is Page.AirportBoard -> BoardScreen(screen.airport,screen.out)
        is Page.Manual -> ManualScreen(screen)
        is Page.TransferGuide -> TransferPage(screen)
        is Page.Detail -> {
            // Only the local Remove confirmation can arm this short-lived
            // exit. Never restore a withdrawn share, changed inbound leg or
            // another account's ticket. The transition disposes this state.
            val account=s.library.cloud.accountId
            var departing by remember(screen,account,s.connected,s.settings.sample) {
                mutableStateOf<Flight?>(null)
            }
            val current=screen.resolveIn(s.library.visible,s.library.cloud.refreshedAt)
            val displayed=current ?: departing
            if(displayed!=null) key(displayed.id) {
                val closing=current==null
                val shield=if(!closing)Modifier else Modifier.clearAndSetSemantics{}.pointerInput(Unit){
                    awaitPointerEventScope {
                        while(true)awaitPointerEvent(PointerEventPass.Initial).changes.forEach{it.consume()}
                    }
                }
                Box(Modifier.fillMaxSize().then(shield)) {
                    CompositionLocalProvider(LocalPanelVisible provides (!closing && LocalPanelVisible.current)) {
                        DetailScreen(displayed,screen.inboundOf,closing) { leaving ->
                            departing=leaving?.takeIf { row ->
                                screen.inboundOf==null && !row.sharedTraveler &&
                                    (row.user==account || s.library.local.any{it.key==row.key})
                            }
                        }
                    }
                }
            } else if(n.page==screen) FlightUnavailable(screen.inboundOf!=null)
        }
        is Page.MapView -> BigMap(screen)
        is Page.Field -> FieldScreen(screen)
    }
}
