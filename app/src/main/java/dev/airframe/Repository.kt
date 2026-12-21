package dev.airframe

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.*
import android.os.SystemClock.elapsedRealtime
import android.provider.CalendarContract
import androidx.work.*
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.WebSocket

data class DisplayState(
    val ready: Boolean = false,
    val settings: Settings = Settings(),
    val library: Library = Library(),
    val connected: Boolean = false,
    val online: Boolean = true,
    val syncing: Boolean = false,
    val saving: Boolean = false,
    val listening: Boolean = false,
    val monitoring: String? = null,
    val issue: String? = null,
    val failure: Boolean = false,
)

class Airframe : Application() {
    // App assets are immutable and have no account state. New repositories
    // still own their supplemental directory, active trips and caches.
    internal val baseDirectory by lazy { AirportIndex(assets.open("airports.tsv")) }
    internal val earth by lazy { Earth.read(assets.open("earth.bin"),assets.open("places.tsv")) }
    val repo by lazy { Repository(this) }

    override fun onCreate() {
        super.onCreate()
        repo.start()
    }
}

fun Context.repository(): Repository = (applicationContext as Airframe).repo

class Repository
internal constructor(
    private val app: Application,
    private val cache: Cache = Cache(app),
    private val serviceFactory: (AirportIndex) -> FlightService = { FlightService(it) },
    private val scheduler: WorkManager? = WorkManager.getInstance(app),
    internal val positions:PublicPositions=PublicPositions(quota=ObservationQuota(MapRequestCounts(app))),
    private val provider:CalendarStore=DeviceCalendars(app),
    atlasFactory:(Context)->AirportAtlas={AirportAtlas(it)},
    internal val satelliteTiles:SatelliteTiles?=if(scheduler!=null)SatelliteTiles() else null,
    internal val filedRoutes:FiledRouteSource=AeroApi,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val disk = Mutex()
    private val additionReceipts=AdditionReceipts()
    private val syncGate = Mutex()
    private val startup = CompletableDeferred<Unit>()
    private val mutable = MutableStateFlow(DisplayState())
    val ui = mutable.asStateFlow()
    internal val timetableRetry=scheduler?.let{TimetableRetry(app,it)}
    internal val calendars=CalendarSync(this,provider)
    private val bundled by lazy { (app as? Airframe)?.baseDirectory ?: AirportIndex(app.assets.open("airports.tsv")) }
    @Volatile private var directory:AirportIndex?=null
    private var supplemental:Map<String,Airport> = emptyMap()
    val index get()=directory ?: bundled
    private fun updateDirectory(snapshot:Snapshot) {
        if(supplemental==snapshot.additionalAirports)return
        supplemental=snapshot.additionalAirports
        val active=bundled.supplemented(supplemental)
        directory=active
        scope.launch(Dispatchers.Default){active.warmSearch()}
    }
    val map by lazy { (app as? Airframe)?.earth ?: Earth.read(app.assets.open("earth.bin"),app.assets.open("places.tsv")) }
    internal val textures = MutableStateFlow<PlanetTextures?>(null)
    internal val checkIn by lazy { CheckInDirectory(app.assets.open("checkin.tsv")) }
    internal val atlas by lazy { atlasFactory(app) }
    private var atlasRead:Pair<Int,Deferred<Boolean>>?=null
    /** Keep the one download alive across list, detail and map transitions.
     * Closing the presenting page cancels only that page's wait. */
    internal suspend fun updateAtlas():Boolean {
        val epoch=connection
        val task=synchronized(atlas) {
            atlasRead?.takeIf{it.first==epoch && it.second.isActive}?.second ?: scope.async {
                if(epoch!=connection || !ui.value.connected || !ui.value.online)false
                else atlas.refresh(this@Repository)
            }.also{atlasRead=epoch to it}
        }
        return task.await() && epoch==connection
    }
    internal val trafficRoutes by lazy {
        try {
            app.assets.openFd("routes.afr").use { fd ->
                fd.createInputStream().use { stream ->
                    TrafficRoutes(stream.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY,
                        fd.startOffset,fd.length))
                }
            }
        } catch (_:java.io.IOException) { null }
        catch (_:IllegalArgumentException) { null }
    }
    internal val world=BlueMarble {
        app.assets.open("surface.afi", android.content.res.AssetManager.ACCESS_RANDOM)
    }
    internal val globeDetail by lazy { GlobeDetailCache(world,regions,map.places) }
    internal val terrain=TerrainRenderer(world,MapNames{app.assets.open("map-names.tsv")})
    internal val regions by lazy { RegionAtlas { app.assets.open("regions.afm", android.content.res.AssetManager.ACCESS_RANDOM) } }
    internal val distributions by lazy { YearlyDistributions(app) }
    internal val imagery by lazy { AirportImagery(app) }
    internal val gateSurveys by lazy { GateSurveys(app.assets) }
    internal val weather by lazy { WeatherStore(app) }
    private val gateway by lazy { serviceFactory(bundled) }
    private val notices = NoticeCenter(app)
    private val publicConditions = ConditionsService()
    private val cm = app.getSystemService(ConnectivityManager::class.java)
    private val foreground = MutableStateFlow(false)
    @Volatile private var connection = 0
    @Volatile private var trails=FlightTrails()
    @Volatile private var archive=SavedTracks()
    // Scheduling and throttling are elapsed-time decisions. Network time can correct
    // the wall clock while traveling. Flight dates still use real UTC timestamps.
    @Volatile private var lastAttempt = -HOUR
    @Volatile private var pausedUntil = 0L
    @Volatile private var blocked = false
    private val routeVersion=MutableStateFlow(0L)
    internal val networkPath=routeVersion.asStateFlow()
    private val route=NetworkRoute<Network>()
    @Volatile private var activeRead:RouteRead?=null

    // Route changes invalidate only read-only refreshes. A socket loss can
    // leave a sent edit with an unknown outcome. Its journal owns that case.
    private fun retireRoute(){
        val old=synchronized(route){
            val batch=activeRead
            activeRead=null
            lastAttempt=-HOUR
            routeVersion.update{it+1}
            batch
        }
        old?.retire()
    }

    private fun NetworkCapabilities?.usable() =
        this!=null && hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            !hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)

    private fun isOnline() = cm.getNetworkCapabilities(cm.activeNetwork).usable()
    internal fun pathChanged(change:PathChange) {
        when(change) {
            PathChange.WAIT -> return
            PathChange.HANDOFF -> {
                // The old socket can silently stay open for up to a ping timeout.
                // Restart it on the replacement route without flashing Offline.
                retireRoute()
                if(ui.value.ready && ui.value.connected && ui.value.library.hasWrites())scope.launch {scheduleSaves()}
            }
            PathChange.OFFLINE -> {
                mutable.update { it.copy(online=false) }
                retireRoute()
            }
            PathChange.ONLINE -> mutable.update { it.copy(online=true) }
        }
    }

    private val connectivity =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network:Network) { route.available(network) }
            override fun onLost(network: Network) = pathChanged(route.lost(network))
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                pathChanged(route.capabilities(network,caps.usable()))
        }

    fun start() {
        cm.registerDefaultNetworkCallback(connectivity)
        // The read-only atlas can warm on its own while the local library opens.
        // Never hold a boarding pass behind optional GPU preparation.
        scope.launch(Dispatchers.Default) {
            textures.value=runCatching { PlanetTextures.load(app,map) }.getOrNull()
        }
        scope.launch {
            try {
                index
                map
                val prefs = cache.readSettings()
                val lib = loadProfile(prefs.sample)
                updateDirectory(lib.cloud)
                if(prefs.publicPositions && !prefs.sample) {
                    // An optional map cache must never block access to a ticket.
                    trails=runCatching{cache.trails()}.getOrDefault(FlightTrails())
                    if(prefs.recordTracks)archive=runCatching{cache.savedTracks()}.getOrElse{
                        runCatching{cache.discardTrackArchive()}
                        SavedTracks()
                    }
                    pruneTrails(lib,prefs)
                }
                mutable.value =
                    DisplayState(
                        true,
                        prefs,
                        lib,
                        !prefs.sample && cache.credential() != null,
                        route.online ?: isOnline(),
                    )
                schedule()
                startup.complete(Unit)
                scope.launch(Dispatchers.Default){index.warmSearch()}
                scope.launch { runCatching { cleanReports(app) } }
                scope.launch {
                    ui.map { Triple(it.online,it.connected,it.library.cloud.accountId) }
                        .distinctUntilChanged().collect { if(it.first && it.second) scheduleSaves() }
                }
                if(scheduler!=null) {
                    scope.launch { calendars.watch(app) }
                    scope.launch { TripWidgets.observe(app,this@Repository) }
                }
                manageListener()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.update {
                    it.copy(
                        failure = true,
                        issue = "Couldn’t open the encrypted library. No data was overwritten.",
                    )
                }
                startup.completeExceptionally(IllegalStateException("Library unavailable"))
            }
        }
    }

    internal suspend fun close() {
        positions.clear()
        satelliteTiles?.clear()
        cm.unregisterNetworkCallback(connectivity)
        activeRead?.retire()
        scope.coroutineContext.job.cancelAndJoin()
        cache.close()
    }

    private fun loadProfile(demo: Boolean): Library =
        cache.library(demo)
            ?: if (demo)
                Sample.library(index, System.currentTimeMillis()).also {
                    cache.saveLibrary(it, true)
                }
            else Library()

    fun foreground(active: Boolean) {
        if(active && !foreground.value)calendars.onForeground()
        foreground.value = active
    }

    private data class ListenKey(val active: Boolean, val user: String, val version: Int,val path:Long)

    private fun ListenKey.current():Boolean {
        val s=ui.value
        return active && version==connection && path==routeVersion.value &&
            s.connected && !s.settings.sample && s.online && s.library.cloud.accountId==user &&
            (foreground.value || s.monitoring!=null)
    }

    private suspend fun manageListener() {
        combine(ui, foreground, routeVersion) { s, visible, path ->
                ListenKey(
                    s.connected &&
                        s.online &&
                        !s.settings.sample &&
                        (visible || s.monitoring != null),
                    s.library.cloud.accountId,
                    connection,
                    path,
                )
            }
            .distinctUntilChanged()
            .collectLatest { key ->
                if (!key.current()) return@collectLatest
                while (currentCoroutineContext().isActive && key.current()) {
                    if (blocked || pausedUntil > elapsedRealtime()) {
                        delay(60_000)
                        continue
                    }
                    val token = cache.credential() ?: return@collectLatest
                    refresh(false)
                    // The retired HTTP call can return before collectLatest has
                    // cancelled this block. Never open a socket for that old key.
                    if (!key.current()) return@collectLatest
                    if (blocked || pausedUntil > elapsedRealtime()) continue
                    val lost = CompletableDeferred<Unit>()
                    var socket: WebSocket? = null
                    var pending: Job? = null
                    val signals =
                        kotlinx.coroutines.channels.Channel<Long>(
                            kotlinx.coroutines.channels.Channel.CONFLATED
                        )
                    try {
                        coroutineScope {
                            pending = launch {
                                for (received in signals) {
                                    // Coalesce bursts without discarding the first signal after
                                    // sync.
                                    if (received < lastAttempt) continue
                                    delay(
                                        (lastAttempt + 10_000 - elapsedRealtime())
                                            .coerceIn(1200, 10_000)
                                    )
                                    if (received >= lastAttempt && key.current()) refresh(false, 0)
                                }
                            }
                            if(!key.current()){
                                pending?.cancel()
                                return@coroutineScope
                            }
                            socket =
                                gateway.listen(
                                    token,
                                    { if(key.current())signals.trySend(elapsedRealtime()) },
                                ) { ok ->
                                    if (key.current() && !lost.isCompleted)
                                        mutable.update { it.copy(listening = ok) }
                                    if (!ok) lost.complete(Unit)
                                }
                            while (!lost.isCompleted && key.current()) {
                                if (withTimeoutOrNull(60_000) { lost.await() } == null && key.current()) {
                                    val at=System.currentTimeMillis()
                                    val traveling=ui.value.library.visible.any{
                                        !it.cancelled && it.onTripList(at) && it.start-at < 6*HOUR
                                    }
                                    // Some server changes don't generate an event on this connection.
                                    refresh(false,if(traveling)55_000L else 175_000L)
                                }
                            }
                            pending?.cancel()
                        }
                    } finally {
                        lost.complete(Unit)
                        signals.close()
                        pending?.cancel()
                        socket?.cancel()
                        mutable.update { it.copy(listening = false) }
                    }
                    delay(60000)
                }
            }
    }

    suspend fun waitReady() = startup.await()

    private fun schedule() {
        val config = ui.value
        val manager = scheduler ?: return
        if (config.connected && config.settings.alerts) {
            val request =
                PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(
                        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                    )
                    .build()
            manager.enqueueUniquePeriodicWork(
                "flight_refresh",
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        } else manager.cancelUniqueWork("flight_refresh")
        if(config.connected && config.settings.calendars.active) {
            val check=PeriodicWorkRequestBuilder<CalendarWorker>(15,TimeUnit.MINUTES).build()
            manager.enqueueUniquePeriodicWork("calendar_sync",ExistingPeriodicWorkPolicy.KEEP,check)
        } else manager.cancelUniqueWork("calendar_sync")
        if(!config.connected || config.settings.sample || !config.settings.calendars.importing || !provider.canRead())
            timetableRetry?.disable()
        observeBookings(config)
    }

    // While this process is suspended or absent, let Android batch calendar
    // changes into a single wake-up. WorkManager content triggers are one-shot.
    // Keep the independent periodic check for reboot, deferred, or missed events.
    private fun observeBookings(config:DisplayState,afterChange:Boolean=false) {
        val manager=scheduler ?:return
        val unique="calendar_changed"
        if(!config.connected || config.settings.sample || !config.settings.calendars.importing ||
            !provider.canRead()){
            if(!afterChange)manager.cancelUniqueWork(unique)
            return
        }
        val batch=Constraints.Builder()
            // Do not spend a booking wake-up on a cold, offline process.
            // Android retains the change until lookup and readback can run.
            // The local foreground scan and periodic fallback stay independent.
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .addContentUriTrigger(CalendarContract.Events.CONTENT_URI,true)
            .setTriggerContentUpdateDelay(45,TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(3,TimeUnit.MINUTES)
            .build()
        val job=OneTimeWorkRequestBuilder<CalendarWorker>()
            .setConstraints(batch)
            .setInputData(workDataOf("changed" to true)).build()
        manager.enqueueUniqueWork(unique,
            if(afterChange)ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,job)
    }

    internal suspend fun keepWatchingBookings(afterChange:Boolean)=disk.withLock {
        observeBookings(ui.value,afterChange)
    }

    // Take the turn before dispatching to the IO pool. Otherwise two quick
    // toggles can reach the disk mutex in the opposite order to the taps.
    private val settingOrder=Mutex()
    suspend fun settings(change: (Settings) -> Settings) =
        settingOrder.withLock { applySettings(change) }

    private suspend fun applySettings(change: (Settings) -> Settings) =
        withContext(Dispatchers.IO) {
            disk.withLock {
                val old = ui.value.settings
                val requested=change(old)
                val s=if(!requested.publicPositions || requested.sample)requested.copy(keepFlightTracks=false) else requested
                if (old.sample != s.sample && ui.value.saving) throw AccessProblem(AccessProblem.Reason.SAVING)
                val next = if (old.sample != s.sample) loadProfile(s.sample) else ui.value.library
                val connected = !s.sample && cache.credential() != null
                cache.saveSettings(s)
                if(!s.publicPositions || s.sample)trails=FlightTrails()
                if(!s.recordTracks)archive=SavedTracks()
                if(old.publicPositions!=s.publicPositions || old.publicTraffic!=s.publicTraffic || old.sample!=s.sample) positions.clear()
                if(!s.onlineImagery || old.sample!=s.sample)satelliteTiles?.clear()
                if(old.publicTraffic && !s.publicTraffic)movementLabels.evictAll()
                if (old.sample != s.sample) {
                    updateDirectory(next.cloud)
                    additionReceipts.clear()
                    connection++
                    avatars.evictAll();movementLabels.evictAll()
                    stop()
                    notices.clearChanges()
                }
                mutable.update {
                    it.copy(
                        settings = s,
                        library = next,
                        connected = connected,
                        issue = if (old.sample != s.sample) null else it.issue,
                    )
                }
                if (old.alerts!=s.alerts || old.sample!=s.sample || old.calendars!=s.calendars) schedule()
            }
        }

    suspend fun connect(raw: String, requested: String) =
        withContext(Dispatchers.IO) {
            val token = raw.trim().removePrefix("Bearer ").trim()
            syncGate.withLock {
                val existing = cache.library(false) ?: Library()
                val id = requested.trim().ifBlank { existing.cloud.accountId }
                if (existing.cloud.accountId.isNotEmpty() && id != existing.cloud.accountId)
                    throw AccessProblem(AccessProblem.Reason.IDENTITY)
                val fresh = gateway.verifiedSync(token, id, existing.cloud)
                disk.withLock {
                    val settings = ui.value.settings.copy(sample = false)
                    val updated = (cache.library(false) ?: Library()).merge(fresh)
                    cache.saveConnection(token, updated, settings)
                    updateDirectory(updated.cloud)
                    positions.clear()
                    trails=FlightTrails()
                    pruneTrails(updated,settings)
                    additionReceipts.clear()
                    connection++
                    avatars.evictAll();movementLabels.evictAll()
                    lastAttempt = elapsedRealtime()
                    blocked = false
                    pausedUntil = 0
                    stop()
                    notices.clearChanges()
                    mutable.update {
                        it.copy(
                            settings = settings,
                            library = updated,
                            connected = true,
                            issue = null,
                            listening = false,
                        )
                    }
                    schedule()
                    scheduleSaves()
                }
            }
        }

    suspend fun disconnect() =
        withContext(Dispatchers.IO) {
            syncGate.withLock {
                disk.withLock {
                    val connectedLibrary = cache.library(false) ?: Library()
                    if (connectedLibrary.pendingChanges.isNotEmpty() || connectedLibrary.airportEdits.isNotEmpty())
                        throw AccessProblem(AccessProblem.Reason.PENDING)
                    clearConnectionLocked(connectedLibrary)
                }
            }
        }

    private fun clearConnectionLocked(connectedLibrary:Library) {
        val next = connectedLibrary.clearAccount()
        val s = ui.value.settings.copy(sample = false, alerts = false, publicPositions=false, keepFlightTracks=false, publicTraffic=false, calendars=CalendarConfig(),
            widgetHomeFriends=false,widgetLockFriends=false,widgetTicket=false,personalAlerts=true,friendAlerts=false,friendChoices=null,liveFriends=false)
        cache.saveConnection(null, next, s)
        updateDirectory(next.cloud)
        trails=FlightTrails()
        archive=SavedTracks()
        positions.clear()
        additionReceipts.clear()
        connection++
        avatars.evictAll();movementLabels.evictAll()
        scope.launch {atlas.clear();imagery.clear();weather.clear();distributions.clear()}
        stop()
        notices.clearChanges()
        mutable.update {
            it.copy(
                settings = s,
                library = next,
                connected = false,
                listening = false,
                issue = null,
            )
        }
        schedule()
    }

    suspend fun modify(change: (Library) -> Library) =
        withContext(Dispatchers.IO) { disk.withLock { commit(change(ui.value.library)) } }

    private fun pruneTrails(library:Library,prefs:Settings=ui.value.settings) {
        if(trails.rows.isEmpty() && archive.index.isEmpty())return
        val t=System.currentTimeMillis()
        val retained=trails.retained(library,t)
        val changes=if(prefs.recordTracks)archive.reconcile(library,trails,t)
            .takeIf{it.updated!=archive || it.writes.isNotEmpty()} else null
        if(retained==trails && changes==null)return
        // A disk error here must never invalidate or roll back the trip itself.
        runCatching{cache.saveTrails(retained,changes)}.onSuccess{
            trails=retained
            if(changes!=null)archive=changes.updated
        }
    }

    internal suspend fun savedTrack(leg:CommercialTrack):Observations?=withContext(Dispatchers.IO) {
        disk.withLock {
            val s=ui.value
            if(!s.connected || !s.settings.recordTracks)return@withLock null
            val owner=s.library.cloud.accountId
            val slot=archive.fileFor(owner,leg)?:return@withLock null
            val f=s.library.visible.singleOrNull{it.id==leg.flightId && it.user==owner}?:return@withLock null
            if(CommercialTrack.landed(f,s.library.cloud.carriers,System.currentTimeMillis())!=leg)return@withLock null
            val record=runCatching{cache.savedTrack(slot)}.getOrNull()?:return@withLock null
            if(record.identity!=leg.identity || record.samples.any{it.time !in leg.off..leg.due})return@withLock null
            Observations(record.samples).takeIf{it.observedMillis>0}
        }
    }

    internal fun positionsFor(track:CommercialTrack,remembered:Boolean,now:Long):Observations {
        val memory=positions.history(track)
        if(memory.samples.isNotEmpty() || !remembered || !ui.value.settings.publicPositions ||
            !ui.value.connected || ui.value.library.cloud.accountId!=trails.owner)return memory
        return trails.get(track,now)
    }

    internal suspend fun updatePositions(track:CommercialTrack,remembered:Boolean):Observations {
        val version=connection
        fun allowed():Boolean {
            val s=ui.value
            // Explicit preview may run without persistent tracking permission.
            return version==connection && s.connected && !s.settings.sample &&
                (!remembered || s.settings.publicPositions)
        }
        if(!allowed())return Observations()
        val previous=positionsFor(track,remembered,System.currentTimeMillis())
        val observed=positions.update(track,previous)
        if(!allowed())return Observations()
        if(remembered && observed.samples.isNotEmpty() && observed!=previous)withContext(Dispatchers.IO) {
            disk.withLock {
                val s=ui.value
                if(version==connection && s.connected && !s.settings.sample && s.settings.publicPositions) {
                    val next=trails.including(s.library,track,observed,System.currentTimeMillis())
                    if(next!=trails) {
                        trails=next
                        runCatching{cache.saveTrails(next)}
                    }
                }
            }
        }
        return if(allowed())observed else Observations()
    }

    private fun commit(data: Library) {
        cache.saveLibrary(data, ui.value.settings.sample)
        additionReceipts.committed(ui.value.library,data)
        updateDirectory(data.cloud)
        pruneTrails(data)
        mutable.update { it.copy(library = data) }
    }

    suspend fun resetDemo() = modify {
        if (ui.value.settings.sample) Sample.library(index, System.currentTimeMillis()) else it
    }

    // A failed all-trips download may coexist with a functioning low-bandwidth path.
    // Keep the old account timestamp. Never acknowledge queued operations from a poll.
    private var lastRecovery=-HOUR
    private suspend fun recoverTrip(auth:String,s:DisplayState,stamp:Int,batch:RouteRead):String? {
        val now=System.currentTimeMillis()
        if(batch!==activeRead || !ui.value.online || elapsedRealtime()-lastRecovery<55_000L)return null
        val base=s.recoveryCandidate(now) ?: return null
        lastRecovery=elapsedRealtime()
        val updated=gateway.poll(auth,s.library.cloud,base,batch)
        return disk.withLock {
            currentCoroutineContext().ensureActive()
            val current=ui.value
            if(batch!==activeRead || stamp!=connection || !current.connected || current.settings.sample || !current.online ||
                current.library.pendingChanges.any{it.edit.id==base.id})return@withLock null
            val next=current.library.mergeDetail(base,updated)
            if(next===current.library)return@withLock null
            val changes=next.changesAfter(current.library,current.settings,now)
            commit(next)
            for(alert in changes)notices.post(alert)
            updated.code
        }
    }

    suspend fun refresh(manual: Boolean = true, minAge: Long = 60000): Boolean =
        withContext(Dispatchers.IO) {
            syncGate.withLock {
                val s = ui.value
                val stamp = connection
                if (!s.connected || s.settings.sample || !s.online) return@withLock false
                if (blocked) return@withLock false
                val now = System.currentTimeMillis()
                val tick=elapsedRealtime()
                if (tick < pausedUntil || (!manual && tick - lastAttempt < minAge))
                    return@withLock false
                val auth = cache.credential() ?: return@withLock false
                val batch=RouteRead()
                synchronized(route){
                    if(!ui.value.online || stamp!=connection)return@withLock false
                    activeRead=batch
                    lastAttempt=tick
                }
                mutable.update { it.copy(syncing = true) }
                try {
                    val snap = try {
                        gateway.verifiedSync(auth, s.library.cloud.accountId, s.library.cloud,routeRead=batch)
                    } catch(e:AccessProblem) {
                        currentCoroutineContext().ensureActive()
                        if(batch!==activeRead)return@withLock false
                        if(stamp!=connection || e.reason!=AccessProblem.Reason.OFFLINE &&
                            !(e.reason==AccessProblem.Reason.SERVICE && e.status in listOf(502,503,504)))throw e
                        val recovered=try{recoverTrip(auth,s,stamp,batch)}catch(fallback:AccessProblem){
                            if(fallback.reason in listOf(AccessProblem.Reason.SESSION,AccessProblem.Reason.IDENTITY,
                                AccessProblem.Reason.LIMITED))throw fallback
                            null
                        } ?:throw e
                        if(batch===activeRead && stamp==connection)mutable.update {
                            it.copy(issue="Only $recovered was checked. Other trips may be out of date.")
                        }
                        return@withLock false
                    }
                    currentCoroutineContext().ensureActive()
                    if(batch!==activeRead)return@withLock false
                    // A locally followed search result is absent from a read-only account snapshot.
                    // Refresh only the explicitly monitored result, without subscribing it on the
                    // server.
                    val tracked =
                        s.library.local.firstOrNull { it.user == "saved" && it.key == s.monitoring }
                    val extra =
                        tracked
                            ?.takeIf { t ->
                                snap.flights.none { it.id == t.id && it.user == snap.accountId }
                            }
                            ?.let { gateway.detail(auth, snap, it, batch) }
                    disk.withLock {
                        if (batch===activeRead && stamp == connection && ui.value.connected) {
                            val base = ui.value.library
                            val synced = base.merge(snap)
                            val next =
                                if (extra == null) synced
                                else
                                    synced.copy(
                                        local =
                                            synced.local.map {
                                                if (it.key == extra.key) extra else it
                                            }
                                    )
                            val changes =
                                next.changesAfter(base,ui.value.settings,now)
                            commit(next)
                            lastRecovery=-HOUR
                            mutable.update { it.copy(issue = null) }
                            for (alert in changes) notices.post(alert)
                        }
                    }
                    batch===activeRead && stamp==connection
                } catch (e: CancellationException) {
                    if(batch===activeRead)lastAttempt=-HOUR
                    throw e
                } catch (e: Exception) {
                    if (batch===activeRead && stamp == connection) {
                        currentCoroutineContext().ensureActive()
                        val reason = (e as? AccessProblem)?.reason
                        if (reason == AccessProblem.Reason.LIMITED) pausedUntil = elapsedRealtime() + 15 * MINUTE
                        if (
                            reason == AccessProblem.Reason.SESSION ||
                                reason == AccessProblem.Reason.IDENTITY
                        )
                            blocked = true
                        mutable.update {
                            it.copy(
                                issue = reason?.text ?: "Sync failed. Saved flights are available."
                            )
                        }
                    }
                    false
                } finally {
                    synchronized(route){if(batch===activeRead)activeRead=null}
                    mutable.update { it.copy(syncing = false) }
                }
            }
        }

    private var calendarPass=BookingScan()
    internal suspend fun calendarHistory(owner:String,pass:BookingScan)=disk.withLock {
        calendarPass=pass
        cache.calendarState().takeIf{it.owner==owner}?:CalendarJournal(owner)
    }
    internal suspend fun commitCalendar(owner:String,config:CalendarConfig,pass:BookingScan,
                                        original:CalendarJournal,snapshot:CalendarJournal) =
        disk.withLock {
            val s=ui.value
            if(!s.connected || s.library.cloud.accountId!=owner || s.settings.calendars!=config ||
                snapshot.owner!=owner || pass!==calendarPass)throw CancellationException("Calendar changed")
            cache.saveCalendarState(pass.saving(original,snapshot,s.library.pendingChanges))
        }

    internal suspend fun enqueueCalendarRemoval(config:CalendarConfig,receipt:CalendarReceipt,row:Flight) {
        if(config!=ui.value.settings.calendars || !config.importing || !config.syncDeletions ||
            receipt.source.calendar !in config.sources || !ui.value.online)return
        enqueue(FlightEdit(row.user,row,ChangeKind.REMOVE,calendarDeletion=receipt))
    }

    /** Commit just the small journal first. The UI never waits for an HTTP response. */
    suspend fun enqueue(edit: FlightEdit) = submitEdit(edit)
    internal suspend fun confirmRemoval(review:RemovalReview) = submitEdit(
        FlightEdit(review.trip.user,review.trip,ChangeKind.REMOVE),review)

    private suspend fun submitEdit(edit: FlightEdit,review:RemovalReview?=null) = scope.async {
        disk.withLock {
            val ui = mutable.value
            if (ui.settings.sample || !ui.connected || ui.library.cloud.accountId != edit.account)
                throw AccessProblem(AccessProblem.Reason.IDENTITY)
            if (blocked) throw AccessProblem(AccessProblem.Reason.SESSION)
            val sync=ui.settings.calendars
            if(edit.calendarSource!=null && (!sync.importing || edit.calendarSource.calendar !in sync.sources))
                throw CancellationException("Import stopped")
            if(edit.calendarDeletion!=null && (!sync.importing || !sync.syncDeletions ||
                edit.calendarDeletion.source.calendar !in sync.sources ||
                edit.calendarDeletion !in ui.library.calendarReceipts))throw CancellationException("Deletion sync stopped")
            val verified=review?.let{additionReceipts.removal(it,ui.library)}?:edit
            val next = ui.library.enqueue(verified, System.currentTimeMillis())
            if (next !== ui.library) saveJournal(next)
        }
        if (edit.kind in listOf(ChangeKind.ARCHIVE, ChangeKind.REMOVE) &&
            ui.value.monitoring == edit.source.key) stop()
        scheduleSaves()
    }.await()

    private fun saveJournal(next: Library) {
        // Only a confirmed library update can invalidate a saved track.
        cache.saveOutbox(next.pendingChanges)
        mutable.update { it.copy(library=next) }
    }

    private val shipping = Mutex()

    private fun scheduleSaves() {
        val status = ui.value
        if (status.settings.sample || !status.connected ||
            !status.library.hasWrites()) return
        // WorkManager is the process-death and connectivity fallback, independent of alerts.
        scheduler?.enqueueUniqueWork("flight_outbox", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<SaveWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build())
        if (status.online) scope.launch { processOutbox() }
    }

    private class Superseded : Exception()

    internal suspend fun processOutbox(): Boolean = withContext(Dispatchers.IO) {
        shipping.withLock {
            var remaining = 24
            while (remaining-- > 0) {
                val state = ui.value
                if (state.settings.sample || !state.connected || blocked) return@withLock true
                if (!state.library.hasWrites()) return@withLock true
                if (!state.online || elapsedRealtime() < pausedUntil) return@withLock false
                if (state.library.pendingChanges.sendable()!=null) {
                    if (!processFirst()) return@withLock false
                } else if (!processAirport()) return@withLock false
            }
            !ui.value.library.hasWrites()
        }
    }

    suspend fun toggleAirport(code:String,alert:Boolean?=null) = withContext(Dispatchers.IO) {
        disk.withLock{
            val state=ui.value
            val lib=state.library
            if(state.settings.sample || !state.connected || lib.deviceAirport(code)) {
                if(alert==null && (index[code]!=null || code in lib.favorites))commit(lib.favorite(code))
                return@withLock
            }
            if(blocked)throw AccessProblem(AccessProblem.Reason.SESSION)
            if(code in lib.favorites && code !in lib.cloud.stars && alert==null){
                commit(lib.copy(favorites=lib.favorites-code))
                return@withLock
            }
            val next=when {
                alert!=null -> if(alert)0 else 1
                code in lib.starred -> null
                else -> lib.cloud.stars[code]?.notifications?:1
            }
            commit(lib.airportChange(code,next))
        }
        scheduleSaves()
    }

    suspend fun dismissAirport(edit:AirportEdit)=withContext(Dispatchers.IO){
        disk.withLock {
            if(ui.value.saving)throw AccessProblem(AccessProblem.Reason.SAVING)
            val lib=ui.value.library
            if(edit.owner!=lib.cloud.accountId)throw AccessProblem(AccessProblem.Reason.IDENTITY)
            commit(lib.copy(airportEdits=lib.airportEdits.filterNot{it.operation==edit.operation}))
        }
    }

    private suspend fun processAirport():Boolean=syncGate.withLock sync@{
        val edit=disk.withLock{
            val state=ui.value
            val e=state.library.airportEdits.firstOrNull{it.problem==null}?:return@sync true
            if(!state.connected || state.settings.sample || state.library.cloud.accountId!=e.owner)return@sync true
            mutable.update{it.copy(saving=true)}
            e
        }
        suspend fun check(message:String){
            disk.withLock{
                val lib=ui.value.library
                commit(lib.copy(airportEdits=lib.airportEdits.map{
                    if(it.operation==edit.operation)it.copy(problem=message) else it
                }))
            }
        }
        try{
            val auth=cache.credential()?:throw AccessProblem(AccessProblem.Reason.SESSION)
            fun fresh()=gateway.verifiedSync(auth,edit.owner,ui.value.library.cloud)
            val before=fresh()
            val at=System.currentTimeMillis()
            disk.withLock {
                val lib=ui.value.library
                if(lib.airportEdits.none{it.operation==edit.operation}) return@sync true
                val updated=lib.merge(before)
                if(edit.attempted || edit.satisfied(before)){ commit(updated) }
                else {
                    try{edit.prepare(before,at)}
                    catch(e:AccessProblem){commit(updated);throw e}
                    // The receipt and the fresh account are committed atomically before POST.
                    commit(updated.copy(airportEdits=updated.airportEdits.map{
                        if(it.operation==edit.operation)it.copy(attempted=true) else it
                    }))
                }
            }
            if(edit.satisfied(before))return@sync true
            if(edit.attempted){check("Favorite change unconfirmed. Review the account before trying again.");return@sync true}
            try{gateway.submitAirport(auth,edit,before,at)}
            catch(e:AccessProblem){
                if(e.reason==AccessProblem.Reason.SESSION || e.reason==AccessProblem.Reason.LIMITED)throw e
            }
            val after=fresh()
            disk.withLock{commit(ui.value.library.merge(after))}
            if(!edit.satisfied(after))check("Favorite change unconfirmed. Review the account before trying again.")
            true
        }catch(e:CancellationException){throw e}
        catch(e:AccessProblem){
            when(e.reason){
                AccessProblem.Reason.OFFLINE, AccessProblem.Reason.ROUTE, AccessProblem.Reason.DNS,
                AccessProblem.Reason.SERVICE -> false
                AccessProblem.Reason.LIMITED -> { pausedUntil=elapsedRealtime()+15*MINUTE;false }
                AccessProblem.Reason.SESSION -> {blocked=true;mutable.update{it.copy(issue=e.reason.text)};true}
                AccessProblem.Reason.CONFLICT -> {check("Airport favorites changed on another device. Review the current selection.");true}
                else -> {check(e.reason.text);true}
            }
        }catch(_:Exception){
            mutable.update{it.copy(issue="A favorite is waiting on this phone. Check Settings.")}
            false
        }finally{
            mutable.update{it.copy(saving=false)}
        }
    }

    private suspend fun processFirst(): Boolean = syncGate.withLock outer@ {
        val item = disk.withLock {
            val state = ui.value
            val first = state.library.pendingChanges.sendable() ?: return@outer true
            if (!state.connected || state.settings.sample || first.edit.account != state.library.cloud.accountId)
                return@outer true
            mutable.update { it.copy(saving = true) }
            first
        }
        val action = item.edit
        suspend fun review(message: String) {
            disk.withLock {
                val lib = ui.value.library
                if (lib.pendingChanges.any { it.operation == item.operation })
                    saveJournal(lib.copy(pendingChanges = lib.pendingChanges.map {
                        if(it.operation == item.operation) it.copy(problem=message) else it
                    }))
            }
        }
        try {
            val auth = cache.credential() ?: throw AccessProblem(AccessProblem.Reason.SESSION)
            if (item.attempted) {
                // If killed between send and acknowledgment, verification is always read-only.
                val snap = gateway.verifiedSync(auth, action.account, ui.value.library.cloud, action)
                disk.withLock { commit(ui.value.library.merge(snap)) }
                if (!action.matches(snap)) review(AccessProblem.Reason.UNVERIFIED.text)
                else mutable.update { it.copy(issue = null) }
                return@outer true
            }
            val calendarDelete=action.calendarDeletion
            if(calendarDelete!=null) {
                val s=ui.value
                val conf=s.settings.calendars
                if(!conf.importing || !conf.syncDeletions || calendarDelete.source.calendar !in conf.sources ||
                    calendarDelete !in s.library.calendarReceipts || action.source.isPast(System.currentTimeMillis()) ||
                    !provider.stillMissing(calendarDelete.source)) {
                    disk.withLock {
                        val lib=ui.value.library
                        saveJournal(lib.copy(pendingChanges=lib.pendingChanges.filterNot{it.operation==item.operation}))
                    }
                    return@outer true
                }
            }
            val outcome = sendFlightChange(gateway, auth, action, ui.value.online, System::currentTimeMillis, ui.value.library.cloud) { snap,p ->
                val automatic=action.calendarSource!=null || action.calendarDeletion!=null
                if(automatic && p?.attempted==true && !calendars.stillRequested(action)) {
                    disk.withLock {
                        val lib=ui.value.library
                        // If the user already dismissed this addition, preserve
                        // that choice even if the calendar reappears later.
                        if(lib.cloud.accountId!=action.account || lib.pendingChanges.none{it.operation==item.operation})
                            throw Superseded()
                        if(action.kind==ChangeKind.ADD && action.calendarSource!=null){
                            val old=cache.calendarState()
                            val next=calendarPass.release(old,item)
                            if(next!=old)cache.saveCalendarState(next)
                        }
                        saveJournal(lib.copy(pendingChanges=lib.pendingChanges.filterNot{it.operation==item.operation}))
                    }
                    throw Superseded()
                }
                disk.withLock {
                    val lib = ui.value.library
                    if (ui.value.settings.sample || lib.cloud.accountId != action.account ||
                        lib.pendingChanges.none { it.operation == item.operation }) throw Superseded()
                    val updated = if (snap == null) lib else lib.merge(snap)
                    val next = if (p == null) updated else updated.copy(pendingChanges =
                        updated.pendingChanges.map { if (it.operation == item.operation)
                            it.copy(attempted=p.attempted) else it })
                    if (snap == null) saveJournal(next) else {
                        commit(next)
                        lastAttempt = elapsedRealtime()
                        mutable.update { it.copy(issue=null) }
                    }
                }
            }
            when (outcome) {
                SaveState.DRAFT -> false
                SaveState.CHECK -> {
                    // A dropped connection can recover without exposing a temporary error.
                    // Leave the attempted receipt in the journal for one independent read.
                    // The next pass can verify, defer on network loss, or show a real conflict.
                    ui.value.online || ui.value.library.pendingChanges.none { it.operation == item.operation }
                }
                SaveState.CONFIRMED -> true
            }
        } catch (_: Superseded) {
            true
        } catch(e: AccessProblem) {
            when(e.reason) {
                AccessProblem.Reason.OFFLINE, AccessProblem.Reason.DNS,
                AccessProblem.Reason.ROUTE, AccessProblem.Reason.SERVICE -> false
                AccessProblem.Reason.LIMITED -> {
                    pausedUntil = elapsedRealtime()+15*MINUTE
                    false
                }
                AccessProblem.Reason.SESSION -> {
                    blocked = true
                    mutable.update { it.copy(issue=e.reason.text) }
                    true
                }
                else -> { review(e.reason.text); true }
            }
        } catch(e: CancellationException) {
            throw e
        } catch(_: Exception) {
            mutable.update { it.copy(issue="Flight changes are still on this phone. Check Settings.") }
            false
        } finally {
            mutable.update { it.copy(saving = false) }
        }
    }

    suspend fun retry(change: PendingChange) = withContext(Dispatchers.IO) {
        if (change.attempted) {
            refresh()
            return@withContext
        }
        disk.withLock {
            val lib = ui.value.library
            if (lib.cloud.accountId == change.edit.account && !ui.value.settings.sample)
                saveJournal(lib.copy(pendingChanges = lib.pendingChanges.map {
                    if(it==change) it.copy(problem=null) else it
                }))
        }
        scheduleSaves()
    }

    /** Clears just this phone's draft or receipt. No server call is made. */
    suspend fun forget(draft: PendingChange) = withContext(Dispatchers.IO) {
        syncGate.withLock {
            disk.withLock {
                val lib = ui.value.library
                if (lib.cloud.accountId == draft.edit.account && !ui.value.settings.sample)
                    saveJournal(lib.copy(pendingChanges = lib.pendingChanges.filterNot {
                        it.edit.id == draft.edit.id && it.time >= draft.time
                    }))
            }
        }
    }

    private suspend fun <T> online(block: (String, Snapshot) -> T): T =
        withContext(Dispatchers.IO) {
            val stamp = connection
            val state = ui.value
            if (!state.connected || state.settings.sample)
                throw AccessProblem(AccessProblem.Reason.SESSION)
            val auth = cache.credential() ?: throw AccessProblem(AccessProblem.Reason.SESSION)
            if (!state.online) throw AccessProblem(AccessProblem.Reason.OFFLINE)
            val result = block(auth, state.library.cloud)
            if (stamp != connection) throw CancellationException("Profile changed")
            result
        }

    private val peopleGate=Mutex()
    internal val photoRevision=MutableStateFlow(0L)
    private val avatars=object:android.util.LruCache<String,Pair<Long,ByteArray?>>(4*1024*1024){
        override fun sizeOf(key:String,value:Pair<Long,ByteArray?>)=(value.second?.size?:64).coerceAtLeast(1)
    }

    internal suspend fun avatar(id:String):ByteArray?=peopleGate.withLock{
        val account=ui.value.library.cloud
        if(!ui.value.connected || id.isBlank() || (id!=account.accountId && account.friends.none{it.id==id}))return@withLock null
        val key="$connection:${account.accountId}:$id"
        val time=System.currentTimeMillis()
        val initial=avatars.get(key)
        if(initial!=null && (time-initial.first in 0..15*MINUTE || !ui.value.online))return@withLock initial.second
        val image=online {auth,s->gateway.portrait(auth,s,id)}
        avatars.put(key,time to image)
        image
    }

    internal suspend fun shareFlights(selection:LiveSelection)=syncGate.withLock {
        online {auth,s->
            selection.urls(s)
            val fresh=gateway.verifiedSync(auth,selection.owner,s)
            selection.urls(fresh)
            gateway.shareFlights(auth,fresh,selection)
        }
    }

    internal suspend fun createInvitation() = syncGate.withLock {online {auth,_-> gateway.createInvitation(auth)}}
    internal suspend fun previewInvitation(raw:String) = online {auth,_->gateway.invitePreview(auth,raw)}

    // A permission change requires an online preflight, one explicit write, then a new account read.
    // It's never queued or retried, even when confirmation is interrupted.
    private suspend fun confirmedUpdate(owner:String,send:(String,Snapshot)->Unit,match:(Snapshot)->Boolean) =
        scope.async {
            syncGate.withLock {
                val version=connection
                val state=ui.value
                if(!state.connected || state.settings.sample || state.library.cloud.accountId!=owner)
                    throw AccessProblem(AccessProblem.Reason.IDENTITY)
                if(!state.online)throw AccessProblem(AccessProblem.Reason.OFFLINE)
                val auth=cache.credential()?:throw AccessProblem(AccessProblem.Reason.SESSION)
                suspend fun read():Snapshot{
                    val snapshot=gateway.verifiedSync(auth,owner,ui.value.library.cloud)
                    disk.withLock{
                        if(version!=connection || !ui.value.connected)throw AccessProblem(AccessProblem.Reason.IDENTITY)
                        commit(ui.value.library.merge(snapshot))
                    }
                    return snapshot
                }
                val before=read()
                if(match(before))return@withLock
                try {
                    send(auth,before)
                    if(!match(read()))throw AccessProblem(AccessProblem.Reason.UNVERIFIED)
                }catch(e:AccessProblem){
                    if(e.reason in setOf(AccessProblem.Reason.PEOPLE_CHANGED,AccessProblem.Reason.INVITE,
                            AccessProblem.Reason.SESSION,AccessProblem.Reason.IDENTITY,AccessProblem.Reason.LIMITED))throw e
                    throw AccessProblem(AccessProblem.Reason.UNVERIFIED)
                }
            }
        }.await()

    internal suspend fun sendFeedback(request:FlightFeedback) = syncGate.withLock {
        online { auth, s ->
            request.validate(s,index)
            val fresh=gateway.verifiedSync(auth,request.account,s)
            request.validate(fresh,index)
            try { gateway.feedback(auth,request,fresh,index) }
            catch(e:AccessProblem) {
                if(e.reason==AccessProblem.Reason.SESSION || e.reason==AccessProblem.Reason.LIMITED)throw e
                throw AccessProblem(AccessProblem.Reason.UNVERIFIED)
            }
        }
    }

    internal suspend fun accountRequest(action:AccountRequest) {
        if(action.affectsList) {
            confirmedUpdate(action.owner,{auth,s->gateway.submitRequest(auth,action,s)},action::matches)
            return
        }
        withContext(Dispatchers.IO) {
            syncGate.withLock{
                online {auth,s->
                    if(s.accountId!=action.owner)throw AccessProblem(AccessProblem.Reason.IDENTITY)
                    val fresh=gateway.verifiedSync(auth,action.owner,s)
                    action.validate(fresh)
                    ensureActive()
                    try {gateway.submitRequest(auth,action,fresh)}
                    catch(e:AccessProblem){
                        if(e.reason==AccessProblem.Reason.SESSION || e.reason==AccessProblem.Reason.LIMITED)throw e
                        throw AccessProblem(AccessProblem.Reason.UNVERIFIED)
                    }
                }
            }
        }
    }

    internal suspend fun unlink(action:UnlinkTrip) =
        confirmedUpdate(action.owner,{auth,s->gateway.unlink(auth,action,s)},action::matches)

    /** Only the typed confirmation screen invokes this. Never enqueue, schedule or retry. */
    internal suspend fun eraseAccountData(review:EraseReview,confirmation:String) = withContext(Dispatchers.IO) {
        syncGate.withLock{
            fun ready() {
                val s=ui.value
                if(!s.connected || s.settings.sample || s.library.cloud.accountId!=review.owner)
                    throw AccessProblem(AccessProblem.Reason.IDENTITY)
                if(!s.online)throw AccessProblem(AccessProblem.Reason.OFFLINE)
                if(s.library.pendingChanges.isNotEmpty() || s.library.airportEdits.isNotEmpty())
                    throw AccessProblem(AccessProblem.Reason.PENDING)
                if(s.settings.calendars.active)throw AccessProblem(AccessProblem.Reason.PEOPLE_CHANGED)
            }
            ready()
            review.verify(ui.value.library.cloud,confirmation,System.currentTimeMillis())
            val auth=cache.credential()?:throw AccessProblem(AccessProblem.Reason.SESSION)
            val before=gateway.verifiedSync(auth,review.owner,ui.value.library.cloud)
            disk.withLock{
                ready()
                commit(ui.value.library.merge(before))
                review.verify(before,confirmation,System.currentTimeMillis())
                ensureActive()
                try {
                    withContext(NonCancellable) {
                        gateway.erase(auth,review,confirmation,before)
                        if(review.kind==EraseKind.ACCOUNT)clearConnectionLocked(ui.value.library)
                        else {
                            val next=gateway.verifiedSync(auth,review.owner)
                            if(!review.confirmed(next))throw AccessProblem(AccessProblem.Reason.UNVERIFIED)
                            commit(ui.value.library.merge(next))
                            stop()
                            notices.clearChanges()
                        }
                    }
                }catch(e:AccessProblem){
                    if(e.reason==AccessProblem.Reason.SESSION || e.reason==AccessProblem.Reason.LIMITED)throw e
                    throw AccessProblem(AccessProblem.Reason.UNVERIFIED)
                }
            }
        }
    }

    internal suspend fun savePeople(change:PeopleChange) {
        val picture=change is PeopleChange.Profile && change.changedAvatar
        var sent=false
        confirmedUpdate(change.owner,{auth,s->
            gateway.changePeople(auth,change,s)
            sent=true
            if(picture) {
                val bytes=gateway.portrait(auth,s,change.owner)
                avatars.evictAll()
                photoRevision.value++
                if((bytes==null)!=change.remove)
                    throw AccessProblem(AccessProblem.Reason.UNVERIFIED)
            }
        },{after->(!picture || sent) && change.reflected(after)})
    }

    internal suspend fun followShared(owner:String,link:LiveFlightLink) {
        // Do not put private links in a persisted queue. Use one guarded
        // write, then check every returned flight on a fresh account read.
        var receipt:SharedReceipt?=null
        var previous:Snapshot?=null
        var attempted=false
        confirmedUpdate(owner,{auth,before->
            previous=before
            attempted=true
            try{receipt=gateway.followShared(auth,link,before)}
            catch(e:AccessProblem){
                if(e.reason !in setOf(AccessProblem.Reason.UNVERIFIED,AccessProblem.Reason.CHANGED,
                    AccessProblem.Reason.PARTIAL,AccessProblem.Reason.OFFLINE))throw e
            }
        },{s->
            if(attempted)receipt?.checked(s,previous)==true
            else s.flights.any{it.user==owner && it.inLog && link.matches(it)}
        })
    }

    internal suspend fun acceptInvitation(owner:String,preview:InvitePreview) =
        confirmedUpdate(owner,{auth,s-> gateway.join(auth,preview,s)},
            {s->s.friends.any{it.id==preview.personId && (it.receives || it.sends)}})

    internal suspend fun aircraft(registration:String,date:LocalDate)=online { auth,_ ->
        gateway.aircraft(auth,registration,date)
    }

    suspend fun search(query: Lookup, date: LocalDate) = online { auth, s ->
        gateway.search(auth, s, query, date)
    }

    internal suspend fun media(link:String,ext:String,limit:Int) =
        online {auth,_->gateway.media(auth,link,ext,limit)}
    internal suspend fun holidays(f:Flight) = online {auth,s->gateway.holidays(auth,s,f)}
    internal suspend fun travelEstimate(f:Flight,options:PlanOptions) =
        online {auth,s->gateway.estimate(auth,s,f,options)}
    internal suspend fun catalog() = online {auth,_->gateway.catalog(auth)}
    internal suspend fun radar() = online {auth,_->gateway.radar(auth)}

    suspend fun loadConditions(code: String): List<String> =
        withContext(Dispatchers.IO) {
            val stamp = connection
            val state = ui.value
            if (state.settings.sample || !state.online)
                return@withContext listOf("Connect to the internet to update.")
            val port = index[code] ?: return@withContext listOf("Airport unavailable.")
            val saved = state.library.conditions[port.code] ?: Conditions()
            val result = publicConditions.load(port, saved)
            disk.withLock {
                if (connection != stamp || ui.value.settings.sample)
                    throw CancellationException("Profile changed")
                if (result.data != saved) {
                    val library = ui.value.library
                    val reports =
                        (library.conditions + (port.code to result.data))
                            .entries
                            .sortedByDescending { it.value.latestCheck }
                            .take(128)
                            .associate { it.key to it.value }
                    commit(library.copy(conditions = reports))
                }
            }
            result.issues
        }

    @Volatile private var lastFeed:Pair<Int,AirportFeed>?=null
    private val airportGate=Mutex()
    internal fun quickAirports():AirportFeed?=lastFeed?.takeIf{it.first==connection}?.second
    internal suspend fun cachedAirports():AirportFeed?=withContext(Dispatchers.IO){
        if(!ui.value.connected || ui.value.settings.sample)return@withContext null
        quickAirports()?.let{return@withContext it}
        val stamp=connection
        val data=cache.airportFeed()?:return@withContext null
        if(stamp!=connection)return@withContext null
        lastFeed=stamp to data
        data
    }
    internal suspend fun airportHome(codes:List<String>,force:Boolean=false):AirportFeed=
        withContext(Dispatchers.IO){airportGate.withLock{
            val stamp=connection
            val current=quickAirports()
            if(!force && current!=null && current.requested==codes &&
                System.currentTimeMillis()-current.fetched in 0..(4*MINUTE))return@withLock current
            val result=online{auth,s->gateway.airportHome(auth,s,codes)}
            disk.withLock{
                if(connection!=stamp || !ui.value.connected || ui.value.settings.sample)
                    throw CancellationException("Account changed")
                cache.saveAirportFeed(result)
                lastFeed=stamp to result
            }
            result
        }}
    internal suspend fun airportMarkers(area:List<Point>)=online{auth,s->gateway.airportMarkers(auth,s,area)}

    suspend fun refreshAirport(port: Airport) {
        val stamp = connection
        val data = online { auth, s -> gateway.airport(auth, s, port) }
        // The bulk three-day boards have their own cache, so status and account refreshes stay small.
        modify { lib ->
            if (stamp != connection) lib else lib.copy(airports=(lib.airports+(port.code to data)).values
                .sortedByDescending{it.updated}.take(20).associateBy{it.airport.code})
        }
    }

    // Keep the most recent board warm while a flight opens. A newly selected
    // profile can never see the previous profile's rows.
    @Volatile private var lastBoard:Pair<Int,BoardSnapshot>?=null
    internal fun quickBoard(port:Airport,out:Boolean):BoardSnapshot?=lastBoard?.takeIf{
        it.first==connection && it.second.code==port.code && it.second.departures==out &&
            ui.value.connected && !ui.value.settings.sample
    }?.second

    suspend fun readBoard(port:Airport,out:Boolean):BoardSnapshot? = withContext(Dispatchers.IO) {
        val stamp=connection
        if(!ui.value.connected || ui.value.settings.sample) return@withContext null
        val data=cache.board(port.code+if(out)"-D" else "-A") ?:return@withContext null
        if(stamp!=connection || data.code!=port.code || data.departures!=out) null else data.also{lastBoard=stamp to it}
    }

    suspend fun board(port: Airport, out: Boolean):BoardSnapshot = withContext(Dispatchers.IO) {
        val stamp = connection
        val result=online { auth, s -> gateway.board(auth, s, port, out) }
        if(connection!=stamp || !ui.value.connected || ui.value.settings.sample)
            throw CancellationException("Profile changed")
        disk.withLock {
            if(connection!=stamp || !ui.value.connected || ui.value.settings.sample)
                throw CancellationException("Profile changed")
            cache.saveBoard(result)
            lastBoard=stamp to result
        }
        result
    }

    // An airport board spans three days. For traffic labels retain only
    // current movements, with no per-plane or per-position network requests.
    private val trafficGate=Mutex()
    private val movementLabels=android.util.LruCache<Pair<Int,String>,Pair<Long,TrafficSchedule?>>(6)
    internal fun trafficLabelCache(port:Airport,at:Long):TrafficSchedule? =
        movementLabels.get(connection to port.code)?.second?.takeIf{it.recent(at) &&
            ui.value.connected && !ui.value.settings.sample}

    internal suspend fun trafficLabels(port:Airport):TrafficSchedule? = withContext(Dispatchers.IO) {
        val stamp=connection
        val key=stamp to port.code
        fun allowed():Boolean {
            val s=ui.value
            return stamp==connection && s.connected && !s.settings.sample && s.online &&
                !s.library.cloud.airportIds[port.code].isNullOrBlank()
        }
        trafficGate.withLock {
            val at=System.currentTimeMillis()
            if(!allowed())return@withLock null
            val recent=movementLabels.get(key)
            if(recent!=null && elapsedRealtime()-recent.first in 0..(if(recent.second==null)2*MINUTE else 10*MINUTE))
                return@withLock recent.second?.takeIf{it.recent(at)}
            suspend fun timetable(out:Boolean):BoardSnapshot? {
                if(!allowed())return null
                val cached=try { quickBoard(port,out)?:readBoard(port,out) }
                    catch(e:CancellationException){throw e}catch(_:Exception){null}
                if(cached!=null && at-cached.fetched in -MINUTE..10*MINUTE)return cached
                currentCoroutineContext().ensureActive()
                if(!allowed())return null
                return online { auth,s->gateway.board(auth,s,port,out) }
            }
            val result=try {
                val departures=timetable(true)
                val arrivals=timetable(false)
                if(departures==null || arrivals==null || !allowed())null else
                    TrafficSchedule.fromBoards(port,departures,arrivals,ui.value.library.cloud.carriers,System.currentTimeMillis())
            }catch(e:CancellationException){throw e}catch(_:Exception){null}
            currentCoroutineContext().ensureActive()
            if(!allowed())return@withLock null
            movementLabels.put(key,elapsedRealtime() to result)
            result
        }
    }

    suspend fun refreshDetail(f: Flight) = syncGate.withLock {
        val stamp=connection
        val lib=ui.value.library
        // Never turn a pending seat, note, owner change or removal into a server acknowledgement.
        // The shared details endpoint returns operational data only. Start with the last committed
        // membership, then let the journal project any edits in front of the refreshed row.
        val accountRow=lib.cloud.flights.singleOrNull{it.key==f.key}
        val base=accountRow ?: lib.local.singleOrNull{it.key==f.key}
            ?: throw AccessProblem(AccessProblem.Reason.PENDING)
        val loaded=online {auth,s->gateway.detail(auth,s,base)}
        disk.withLock {
            if(stamp!=connection)throw CancellationException("Profile changed")
            val current=ui.value.library
            val updated=current.mergeDetail(base,loaded)
            if(updated===current)throw AccessProblem(AccessProblem.Reason.CONFLICT)
            commit(updated)
        }
    }

    fun monitor(f: Flight) {
        val intent = Intent(app, MonitorService::class.java).putExtra("flight", f.key)
        app.startForegroundService(intent)
    }

    fun stop() {
        val stopIntent = Intent(app, MonitorService::class.java)
        app.stopService(stopIntent)
        monitoring(null)
    }

    internal fun monitoring(key: String?) = mutable.update { it.copy(monitoring = key) }
}

class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val repo = applicationContext.repository()
        return try {
            repo.waitReady()
            if (repo.ui.value.settings.alerts) repo.refresh(false)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.failure()
        }
    }
}

class SaveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        val repo = applicationContext.repository()
        return try {
            repo.waitReady()
            if (repo.processOutbox()) Result.success() else Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
