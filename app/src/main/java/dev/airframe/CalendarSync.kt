package dev.airframe

import android.content.Context
import android.database.ContentObserver
import android.provider.CalendarContract
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable internal enum class BookingIssue { REVIEW, MISSING, MULTIPLE, TIME_OR_ROUTE, AIRLINE, ITINERARY }

/** Keep the date selected by the detector. With no origin code a booking's
 * own time zone can put it on another day than the phone. A review item
 * needs no calendar account, provider id, title, notes or attendee data. */
internal data class BookingReview(
    val code:String, val from:String, val to:String, val at:Long,
    val day:java.time.LocalDate, val issue:BookingIssue, val leg:ItineraryLeg?=null
)

internal fun FlightCandidate.review(issue:BookingIssue)=BookingReview(
    source.flightCode,source.from,source.to,source.time,day,issue,leg)

@Serializable internal data class SeenCalendarFlight(
    val source:CalendarSource,val flightId:String,val checked:Long,val missingSince:Long=0,
    // Duplicates on two calendars can point to the same unsent addition.
    val pendingOperation:String="",
    // Count only successful searches with no published departures. Unknown
    // airlines, conflicts and ambiguous schedules retain the daily interval.
    val emptyChecks:Int=0,
    val issue:BookingIssue=BookingIssue.REVIEW,
    // A row can disappear from a group without the calendar event being
    // deleted. Do not retire that trip when a later, different group vanishes.
    val detached:Boolean=false,
) {
    // Limit extra wakes to the first two empty searches for an imminent
    // departure that still has time for a retry. Never schedule a review
    // item, an old journal entry or a trip that has already been saved.
    fun urgentCheck(now:Long,offline:Boolean=false):Long? {
        if(flightId.isNotEmpty() || issue!=BookingIssue.MISSING || emptyChecks !in 1..2 ||
            checked>now || source.time-now !in 1L..3*HOUR)return null
        // A local pass while offline is not a search. Keep the same
        // network-constrained retry after it becomes eligible. Otherwise
        // that pass cancels the only outstanding request for a wake.
        return (checked+12*MINUTE).takeIf{(offline || it>now) && it<source.time}
    }
    fun waitForSchedule(now:Long):Boolean {
        val until=source.time-now
        val interval=when {
            emptyChecks<=0 || until<0 -> DAY
            // Calendar changes and the 15-minute job run on separate
            // clocks. Leave room for the change job's 3-minute batching
            // window so an eligible periodic scan can use its first wake.
            until<=3*HOUR -> if(emptyChecks<=2)12*MINUTE else 30*MINUTE
            until<=12*HOUR -> HOUR
            until<=3*DAY -> 3*HOUR
            until<=7*DAY -> 6*HOUR
            else -> DAY
        }
        return now-checked in 0L until interval
    }
}

@Serializable internal data class CalendarCopy(
    val target:CalendarRef,val flightKey:String,val marker:String,val eventId:Long?,
    val appointment:FlightAppointment,val held:Boolean=false,
)

/** Shared by the provider observer, cold worker and foreground. Keep
 * only timing in the existing account journal. A network change may
 * recover a transport failure but cannot shorten a service pause. */
@Serializable internal data class CalendarPause(
    val checked:Long,val resumeAt:Long,val failures:Int,val limited:Boolean,val requested:Boolean
) {
    val canChangeRoute get()=!limited && !requested
    val targeted get()=failures<=2 && !limited && resumeAt-checked<=30*MINUTE
    fun waitAt(now:Long,anotherRoute:Boolean=false)=
        now in checked until resumeAt && !(anotherRoute && canChangeRoute)
    val message get()=if(limited)AccessProblem.Reason.LIMITED.text
        else "Couldn’t check the flight schedule. Airframe will try again."
}

internal fun AccessProblem.calendarPause(now:Long,previous:CalendarPause?):CalendarPause? {
    val limited=reason==AccessProblem.Reason.LIMITED
    if(!limited && !retryCalendarOnHandoff())return null
    val recent=previous?.takeIf{now-it.checked in 0L..HOUR && !it.limited}
    val failures=if(limited)1 else 1+(recent?.failures?:0).coerceIn(0,2)
    val base=when {
        limited || failures>=3 -> 15*MINUTE
        failures==1 -> 2*MINUTE
        else -> 6*MINUTE
    }
    val wait=maxOf(base,retryAfterMs?:0L)
    val until=if(now>Long.MAX_VALUE-wait)Long.MAX_VALUE else now+wait
    return CalendarPause(now,until,failures,limited,(retryAfterMs?:0L)>0L)
}

@Serializable internal data class CalendarJournal(
    val owner:String="",val seen:List<SeenCalendarFlight> = emptyList(),
    val copies:List<CalendarCopy> = emptyList(),val checked:Long=0,
    val pause:CalendarPause?=null,
)

/** Accessed only under the repository's disk lock. A preflight can finish
 * before or after the scan writes its matches. Keep a withdrawn, unsent
 * addition out of both the saved journal and the rest of that scan. */
internal class BookingScan {
    private data class Withdrawn(val id:String,val source:CalendarSource,val operation:String)
    private val withdrawn=mutableSetOf<Withdrawn>()

    fun release(journal:CalendarJournal,draft:PendingChange):CalendarJournal {
        val source=draft.edit.calendarSource?:return journal
        if(draft.attempted || draft.edit.kind!=ChangeKind.ADD)return journal
        withdrawn.add(Withdrawn(draft.edit.id,source,draft.operation))
        if(journal.owner!=draft.edit.account)return journal
        return journal.copy(seen=journal.seen.filterNot{
            it.flightId==draft.edit.id && (it.source==source || it.pendingOperation==draft.operation)
        })
    }

    fun saving(start:CalendarJournal,next:CalendarJournal,queue:List<PendingChange>):CalendarJournal {
        val pending=queue.filter{!it.attempted && it.edit.kind==ChangeKind.ADD && it.edit.calendarSource!=null}
            .associateBy{it.edit.id}
        if(withdrawn.isEmpty() && pending.isEmpty() && next.seen.none{it.pendingOperation.isNotEmpty()})return next
        val stable=start.seen.associateBy{it.source}
        return next.copy(seen=next.seen.mapNotNull{link->
            val old=stable[link.source]?.takeIf{it.flightId==link.flightId}
            // Preserve an older match intentionally removed by the traveler.
            if(withdrawn.any { it.id==link.flightId && (old==null || it.source==link.source ||
                    old.pendingOperation==it.operation) })return@mapNotNull null
            val addition=pending[link.flightId]?.takeIf{old==null || old.pendingOperation==it.operation}
            val marker=addition?.operation.orEmpty()
            if(marker==link.pendingOperation)link else link.copy(pendingOperation=marker)
        })
    }
}

// A new path can recover a failed lookup, even if Android never
// reported an offline interval. A refusal or rate limit still stands.
internal fun AccessProblem.retryCalendarOnHandoff()=when(reason) {
    AccessProblem.Reason.OFFLINE,AccessProblem.Reason.DNS,AccessProblem.Reason.ROUTE -> true
    AccessProblem.Reason.SERVICE -> status in listOf(502,503,504)
    else -> false
}

internal data class CalendarStatus(
    val busy:Boolean=false,val time:Long=0,val linked:Int=0,val exported:Int=0,
    val unmatched:List<BookingReview> = emptyList(),val waiting:Int=0,val conflicts:Int=0,
    val error:String?=null,val nextCheck:Long?=null,val failedPath:Long?=null,
)

private data class CalendarKey(val owner:String,val config:CalendarConfig)

internal class CalendarSync(
    private val repo:Repository,private val storage:CalendarStore,
    private val clock:()->Long=System::currentTimeMillis,
) {
    private val lock=Mutex()
    private val refresh=MutableSharedFlow<Unit>(extraBufferCapacity=1)
    fun onForeground(){ refresh.tryEmit(Unit) }
    private val mutable=MutableStateFlow(CalendarStatus())
    val status=mutable.asStateFlow()
    fun lists():List<TripCalendar> = storage.lists()
    fun permitted(export:Boolean=false):Boolean = if(export)storage.canWrite() else storage.canRead()
    private fun key(s:DisplayState):CalendarKey? {
        val prefs=s.settings.calendars
        if(!s.connected || s.settings.sample || !prefs.active || s.library.cloud.accountId.isBlank())return null
        return CalendarKey(s.library.cloud.accountId,prefs)
    }

    /** On-device preview. No journal, lookup, or membership mutation. */
    suspend fun preview(sources:Set<CalendarRef>):ImportPreview=withContext(Dispatchers.IO){
        val state=repo.ui.value
        require(state.connected && !state.settings.sample && state.library.cloud.accountId.isNotBlank())
        val selectable=storage.lists().mapTo(hashSetOf()){it.ref}
        require(sources.isNotEmpty() && selectable.containsAll(sources))
        val at=clock()
        val detector=CalendarDetector(repo.index,state.library.cloud.carriers)
        val options=mutableListOf<FlightCandidate>()
        for(source in sources){
            ensureActive()
            for(event in storage.events(source,true)){
                ensureActive()
                if(event.app!=storage.packageName && !event.notes.endsWith("Updated by Airframe"))
                    options.addAll(detector.bookings(event))
            }
        }
        importPreview(options,state.library,at)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal suspend fun watch(context:Context) {
        repo.ui.map(::key).distinctUntilChanged().collectLatest{profile->
            mutable.value=CalendarStatus()
            if(profile==null)return@collectLatest
            // Reattach on return in case permission was restored outside the
            // app or changes were coalesced while the process was suspended.
            // Restoring READ_CALENDAR in system settings need not restart
            // this process. A scan alone would leave the content job canceled
            // after the app was opened without permission. KEEP never replaces
            // a live job or a change batch that is already waiting for a network.
            // The initial registration is handled by Repository.schedule().
            val signals=refresh.onEach {
                if(profile.config.importing)repo.keepWatchingBookings(afterChange=false)
            }.onStart{emit(Unit)}.flatMapLatest {
                callbackFlow {
                    val watcher=object:ContentObserver(null){
                        override fun onChange(selfChange:Boolean){trySend(Unit)}
                    }
                    val provider=context.contentResolver
                    val ok=profile.config.importing && storage.canRead() && runCatching {
                        provider.registerContentObserver(CalendarContract.Events.CONTENT_URI,true,watcher)
                    }.isSuccess
                    trySend(Unit)
                    awaitClose{ if(ok)runCatching{provider.unregisterContentObserver(watcher)} }
                }
            }
            val account=repo.ui.map{s->Pair(s.online,s.library.cloud.flights)}.distinctUntilChanged().drop(1).map{Unit}
            // Compare both streams. The old request can fail on either
            // side of the Wi-Fi to cellular callback. Retry the scan so
            // consent and the original event are checked again first.
            val handoff=combine(repo.networkPath,status){path,stage->
                stage.failedPath?.takeIf{it!=path}?.let{path}
            }.distinctUntilChanged().filterNotNull().map{Unit}
            merge(account,signals,handoff).conflate().collect {
                delay(1400)
                sync()
            }
        }
    }

    // Re-check a queued edit after the network read and just before dispatch. A scan or
    // a network outage can outlive the original event, a permission, or a sync preference.
    internal suspend fun stillRequested(edit:FlightEdit):Boolean {
        val profile=key(repo.ui.value)?:return false
        val cfg=profile.config
        val source=edit.calendarSource?:edit.calendarDeletion?.source?:return false
        if(!cfg.importing || source.calendar !in cfg.sources || edit.account!=profile.owner ||
            !storage.canRead())return false
        val eventDetector=CalendarDetector(repo.index,repo.ui.value.library.cloud.carriers)
        if(edit.calendarSource!=null) {
            if(edit.kind==ChangeKind.TICKET && repo.ui.value.library.calendarReceipts.none{
                it.source==source && it.flightId==edit.id && it.membership==edit.source.recordId
            })return false
            val row=storage.source(source)?:return false
            val candidate=eventDetector.bookings(row).singleOrNull{it.source==source}?:return false
            return (edit.kind!=ChangeKind.ADD || cfg.includePastImports || candidate.end>=clock()) &&
                candidate.automatic && candidate.matches(edit.source) && key(repo.ui.value)==profile
        }
        val s=repo.ui.value
        if(!cfg.syncDeletions || edit.calendarDeletion !in s.library.calendarReceipts ||
            edit.source.isPast(clock()) || s.library.localPlans.containsKey(edit.source.key) ||
            s.library.edits.containsKey(edit.source.key) || !storage.stillMissing(source))return false
        val available=storage.lists().map{it.ref}.toSet()
        // A provider can issue a fresh id when moving an event between calendars.
        for(ref in cfg.sources) {
            if(ref !in available)return false
            if(storage.events(ref,true).asSequence().filter { it.app!=storage.packageName &&
                !it.notes.endsWith("Updated by Airframe") }.flatMap{eventDetector.bookings(it).asSequence()}
                    .any { it.matches(edit.source) })return false
        }
        return key(repo.ui.value)==profile
    }

    suspend fun sync(retry:Boolean=false) = withContext(Dispatchers.IO) {
        lock.withLock {
            val profile=key(repo.ui.value)?:return@withLock
            val path=repo.networkPath.value
            val rerouted=mutable.value.failedPath?.let{it!=path}==true
            mutable.update{it.copy(busy=true,error=null,failedPath=null)}
            try {
                val result=run(profile,retry,path,rerouted)
                if(key(repo.ui.value)==profile) {
                    repo.timetableRetry?.request(result.nextCheck)
                    mutable.value=result
                }
            } catch(e:CancellationException){throw e}
            catch(_:SecurityException) {
                mutable.update{it.copy(error="Calendar access is off. Grant access to resume syncing.")}
            } catch(e:AccessProblem) {
                if(key(repo.ui.value)==profile)mutable.update{it.copy(error=e.reason.text,
                    failedPath=path.takeIf{e.retryCalendarOnHandoff()})}
            } catch(_:Exception){
                mutable.update{it.copy(error="Couldn’t finish calendar sync. Check the selected calendars.")}
            } finally { mutable.update{it.copy(busy=false)} }
        }
    }

    private suspend fun run(profile:CalendarKey,retry:Boolean,path:Long,rerouted:Boolean):CalendarStatus {
        val owner=profile.owner
        val cfg=profile.config
        val at=clock()
        suspend fun verify(){
            currentCoroutineContext().ensureActive()
            if(key(repo.ui.value)!=profile)throw CancellationException("Calendar selection changed")
        }
        if(!storage.canRead())throw SecurityException()
        val pass=BookingScan()
        val journal=repo.calendarHistory(owner,pass)
        val lists=storage.lists()
        val enabled=if(cfg.importing)cfg.sources else emptySet()
        val sources=enabled.filterTo(linkedSetOf()){ref->lists.any{it.ref==ref}}
        val missing=enabled.size-sources.size
        val target=cfg.target?.takeIf{ref->cfg.exporting && storage.canWrite() && lists.any{it.ref==ref && it.writable}}
        // Pausing an unavailable work calendar or losing export permission
        // must not block new Gmail bookings. Never infer a deletion or
        // create a potentially duplicate export from an incomplete scan.
        val problem=when{
            missing>0 && sources.isEmpty()->"The import calendars are unavailable. Choose calendars again."
            missing>0->"A calendar is unavailable. Other calendars are still checked."
            cfg.exporting && target==null && !storage.canWrite()->"Allow calendar writes to resume export."
            cfg.exporting && target==null->"The export calendar is unavailable. Choose it again."
            else->null
        }
        if(sources.isEmpty() && target==null)return CalendarStatus(time=journal.checked,error=problem)
        val selected=sources+listOfNotNull(target)
        val cutoff=at.takeUnless{cfg.includePastImports || cfg.syncDeletions}
        val data=selected.associateWith{c->storage.events(c,c in sources,cutoff)}
        val current=data.values.flatten()
        val seen=journal.seen.associateBy{it.source.slot}.toMutableMap()
        val copies=journal.copies.associateBy{it.target to it.flightKey}.toMutableMap()
        var dirty=false
        var pause=journal.pause
        var held:CalendarPause?=null
        suspend fun save(finished:Boolean=false){
            verify()
            repo.commitCalendar(owner,cfg,pass,journal,CalendarJournal(owner,seen.values.toList(),copies.values.toList(),
                if(finished)at else journal.checked,pause))
            dirty=false
        }
        val detector=CalendarDetector(repo.index,repo.ui.value.library.cloud.carriers)
        val recognized=current.asSequence().filter{it.calendar in sources && it.app!=storage.packageName &&
            !it.notes.endsWith("Updated by Airframe")}.flatMap{detector.bookings(it).asSequence()}
            // An untimed connection must stay after leg one in Review.
            // For an incomplete group use the shared start as the stable
            // sort key, preserving the order in the itinerary.
            .sortedWith(compareBy<FlightCandidate>{it.end<at}.thenBy{
                when {
                    it.end<at -> -it.end
                    !it.automatic -> it.leg?.start?:it.source.time
                    else -> it.source.time
                }
            }).toList()
        var waiting=0
        var conflicts=0
        var budget=20
        // Reuse the same result across copies on several calendars. Each
        // copy must still satisfy its own time, airport and preflight checks.
        val timetables=mutableMapOf<Pair<Lookup.Number,java.time.LocalDate>,List<Flight>?>()
        suspend fun timetable(query:Lookup.Number,day:java.time.LocalDate):List<Flight>? {
            val key=query to day
            if(key in timetables)return timetables[key]
            if(timetables.isNotEmpty())delay(380)
            verify()
            val rows=try{repo.search(query,day)}catch(e:AccessProblem){
                if(e.reason!=AccessProblem.Reason.UNKNOWN_AIRLINE)throw e
                null
            }
            timetables[key]=rows
            return rows
        }
        val unmatched=linkedSetOf<BookingReview>()
        val lib=repo.ui.value.library
        val already=lib.visible.filter{it.user==owner || it.user=="saved"}.toMutableList()
        events@ for(candidate in recognized){
            if(!cfg.includePastImports && candidate.end<at)continue
            verify()
            val source=candidate.source
            val event=source.slot
            val last=seen[event]
            if(last?.source==source && last.flightId.isNotEmpty()){
                if(last.missingSince>0){seen[event]=last.copy(missingSince=0);dirty=true}
                continue
            }
            val saved=already.firstOrNull{candidate.matches(it)}
            if(saved!=null) {
                seen[event]=SeenCalendarFlight(source,saved.id,at)
                dirty=true
                continue
            }
            if(!candidate.automatic || (last?.source==source && !retry && last.waitForSchedule(at))) {
                val reason=when {
                    candidate.automatic -> last?.issue?:BookingIssue.REVIEW
                    source.grouped -> BookingIssue.ITINERARY
                    else -> BookingIssue.REVIEW
                }
                unmatched+=candidate.review(reason)
                continue
            }
            // An observer and a cold worker can both receive one change.
            // Keep successful matches above and never spend a second search
            // on a failed connection, even if the process has restarted.
            val offline=!repo.ui.value.online
            val prior=pause
            if(held!=null || prior!=null && (prior.waitAt(at,rerouted || retry) ||
                offline && prior.targeted && at-prior.checked in 0L..HOUR)) {
                held=prior
                waiting++
                continue
            }
            if(offline || budget<=0){waiting++;continue}
            var matched:Flight?=null
            var issue=BookingIssue.MISSING
            for(day in candidate.possibleDays()){
                val routes=try { timetable(candidate.query,day) }
                catch(e:AccessProblem) {
                    pause=e.calendarPause(clock(),pause)?:throw e
                    held=pause
                    dirty=true
                    waiting++
                    continue@events
                }
                if(pause!=null){pause=null;dirty=true}
                if(routes==null){issue=BookingIssue.AIRLINE;break}
                if(routes.isNotEmpty())issue=BookingIssue.TIME_OR_ROUTE
                val options=routes.filter(candidate::matches).distinctBy{it.id}
                if(options.isNotEmpty()){
                    matched=options.singleOrNull()
                    if(matched==null)issue=BookingIssue.MULTIPLE
                    break
                }
            }
            budget--
            if(matched==null){
                unmatched+=candidate.review(issue)
                val checks=if(issue==BookingIssue.MISSING){
                    val previous=last?.takeIf{it.source==source}?.emptyChecks?:0
                    1+previous.coerceIn(0,2)
                }else 0
                seen[event]=SeenCalendarFlight(source,"",at,emptyChecks=checks,issue=issue)
                dirty=true
                continue
            }
            verify()
            val freshEvent=storage.source(source)?:continue
            if(detector.bookings(freshEvent).none{it.automatic && it.source==source && it.matches(matched)})continue
            val fresh=repo.ui.value.library
            if(fresh.existingTrip(matched)==null &&
                !fresh.pendingChanges.any{it.edit.id==matched.id}){
                repo.enqueue(FlightEdit(owner,matched,ChangeKind.ADD,calendarSource=source))
                already.add(matched)
            }
            seen[event]=SeenCalendarFlight(source,matched.id,at)
            dirty=true
            save()
        }
        if(held!=null) {
            // Never infer deletions or replace an export on a partial pass.
            // One retry covers all remaining candidates. The next scan
            // checks the active account, source and booking from scratch.
            if(dirty)save()
            val failed=held
            return mutable.value.copy(busy=false,error=failed.message,waiting=waiting,
                unmatched=unmatched.toList(),nextCheck=failed.resumeAt.takeIf{failed.targeted},
                failedPath=path.takeIf{failed.canChangeRoute})
        }
        // Never translate a disabled provider, a moved calendar, an expired permission or
        // an empty partial query into a deletion. Require two observations 15 minutes apart,
        // a direct recheck by provider ID and a verified receipt for an add made here.
        val receipts=repo.ui.value.library.calendarReceipts
        val eligible=recognized.asSequence().filter{it.automatic}.map{it.source}.toHashSet()
        for(receipt in receipts) {
            val source=receipt.source
            if(source.calendar !in sources)continue
            val key=source.slot
            val record=seen[key]?.takeIf{it.source==source && it.flightId==receipt.flightId}?:continue
            val event=data[source.calendar]?.firstOrNull{it.id==source.eventId}
            val removed=event==null || event.canceled
            if(!removed || !cfg.syncDeletions || missing>0 || record.detached){
                val changed=if(!removed)source !in eligible else record.detached
                if(record.missingSince!=0L || record.detached!=changed){
                    seen[key]=record.copy(missingSince=0,detached=changed)
                    dirty=true
                }
                continue
            }
            if(record.missingSince==0L || record.missingSince>at) {
                seen[key]=record.copy(missingSince=at);dirty=true
                continue
            }
            if(at-record.missingSince<15*MINUTE || !repo.ui.value.online)continue
            val fresh=repo.ui.value.library
            val row=fresh.cloud.own(receipt.flightId)?:continue
            if(row.isPast(at) || fresh.pendingChanges.any{it.edit.id==row.id} ||
                recognized.any{it.matches(row)})continue
            if(!receipt.canRemove(row,owner) || fresh.localPlans.containsKey(row.key) ||
                fresh.edits.containsKey(row.key)){
                conflicts++
                continue
            }
            verify()
            if(!storage.stillMissing(source))continue
            repo.enqueueCalendarRemoval(cfg,receipt,row)
        }
        if(dirty)save()

        if(target!=null && missing==0) {
            val rows=data.getValue(target)
            val snapshot=repo.ui.value.library.cloud
            val blocked=repo.ui.value.library.pendingChanges.mapTo(hashSetOf()){it.edit.id}
            val accepted=snapshot.flights.filter{it.mine || cfg.includeFriends}.associateBy{it.key}
            val relevant=accepted.keys+copies.keys.filter{it.first==target}.map{it.second}
            for(flightKey in relevant){
                verify()
                val record=target to flightKey
                val old=copies[record]
                val f=accepted[flightKey]
                if(f!=null && f.id in blocked || f==null && flightKey.substringAfter('|') in blocked)continue
                // Stop updating excluded friend records. Keep existing entries when export is paused.
                if(f==null && snapshot.flights.any{it.key==flightKey})continue
                if(f!=null && old==null && (f.archived || f.end<at) && !cfg.history)continue
                if(f!=null && old==null && f.mine && recognized.any{it.source.calendar==target && it.matches(f)})continue
                if(f!=null && old==null && f.sharedTraveler && !cfg.includeFriends)continue
                val desired=f?.appointment(cfg.reservations,at)
                if(old==null) {
                    if(desired==null)continue
                    val id=AIRFRAME_EVENT+UUID.randomUUID().toString()
                    val planned=CalendarCopy(target,flightKey,id,null,desired)
                    copies[record]=planned
                    save()
                    verify()
                    val inserted=storage.insert(target,id,desired)
                    copies[record]=planned.copy(eventId=inserted)
                    save()
                    continue
                }
                val event=rows.singleOrNull{it.marker==old.marker && it.app==storage.packageName &&
                    (old.eventId==null || old.eventId==it.id)}
                if(event==null || event.canceled){
                    // A missing/edited export or interrupted insert is held, never duplicated.
                    if(!old.held){copies[record]=old.copy(held=true);dirty=true}
                    conflicts++
                    continue
                }
                if(desired!=null && desired.sameDetails(event)){
                    if(old.eventId==null || old.held || old.appointment!=desired){
                        copies[record]=old.copy(eventId=event.id,held=false,appointment=desired)
                        dirty=true
                    }
                    continue
                }
                if(!old.appointment.sameDetails(event)){
                    conflicts++
                    continue
                }
                if(desired==null && (snapshot.skipped>0 || !repo.ui.value.online))continue
                if(repo.ui.value.library.cloud!==snapshot)break
                if(!storage.replace(event,desired)){conflicts++;continue}
                if(desired==null)copies.remove(record)
                else copies[record]=old.copy(eventId=event.id,appointment=desired,held=false)
                dirty=true
            }
        }
        save(finished=true)
        // Duplicate entries on several calendars still describe one flight.
        // A removed event or an old journal entry is not a current match.
        val library=repo.ui.value.library
        val known=library.visible.filter { it.user==owner || it.user=="saved" }.mapTo(hashSetOf()){it.id}
        val linked=recognized.asSequence().filter{cfg.includePastImports || it.end>=at}.mapNotNull { candidate->
            val s=candidate.source
            seen[s.slot]?.takeIf{it.source==s && it.flightId in known}?.flightId
        }.distinct().count()
        val offline=!repo.ui.value.online
        val next=recognized.asSequence().filter{it.automatic}.mapNotNull { candidate->
            val s=candidate.source
            seen[s.slot]?.takeIf{it.source==s}?.urgentCheck(at,offline)
        }.minOrNull()
        return CalendarStatus(time=at,linked=linked,nextCheck=next,
            exported=copies.values.count{it.target==target && it.eventId!=null && !it.held},
            unmatched=unmatched.toList(),waiting=waiting,conflicts=conflicts,error=problem)
    }
}

class CalendarWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params) {
    override suspend fun doWork():Result {
        val repo=applicationContext.repository()
        return try {
            repo.waitReady()
            val s=repo.ui.value
            if(!s.connected || !s.settings.calendars.active)return Result.success()
            if(inputData.getBoolean("timetable",false)) {
                if(s.settings.sample || !s.settings.calendars.importing || !repo.calendars.permitted(false))
                    return Result.success()
                if(!s.online)return Result.retry()
                repo.calendars.sync()
                return Result.success()
            }
            val change=inputData.getBoolean("changed",false)
            // A provider event needs a local scan. Only the scheduled pass
            // needs to refresh the entire account to update exports.
            if(!change && s.online && s.settings.calendars.exporting)repo.refresh(false)
            repo.calendars.sync()
            repo.keepWatchingBookings(change)
            Result.success()
        }catch(e:CancellationException){throw e}catch(_:Exception){Result.retry()}
    }
}
