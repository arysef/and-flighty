package dev.airframe

import android.app.Application
import com.google.protobuf.Timestamp
import dev.airframe.wire.Wire.*
import java.net.InetAddress
import java.util.UUID
import java.io.File
import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import okio.Buffer

/** Used only in a separate, temporary Android emulator app. Normal
 * CalendarSync, WorkManager and outbox. Only the service is simulated. */
internal object ProbeProvider {
    private val owner = id("calendar-probe-owner")
    private val scope=CoroutineScope(Dispatchers.IO+SupervisorJob())
    private lateinit var dir:File
    private val grouped by lazy { File(dir,"grouped").isFile }
    private val numbers by lazy { if(grouped)listOf("413","416","418","419") else listOf("413","416","418") }
    private fun id(n:String)=UUID.nameUUIDFromBytes("fixture$n".toByteArray()).toString()
    private fun stamp(ms:Long)=Timestamp.newBuilder().setSeconds(ms/1000)
    private fun saved(n:String)=File(dir,"confirmed-$n")
    @Synchronized fun mark(text:String){File(dir,"trial.log").appendText("${System.currentTimeMillis()} ${android.os.Process.myPid()} $text\n")}
    private fun runServer():MockWebServer {
        val times=File(dir,"departures").readLines().map{it.toLong()}
        val carrier=RemoteAirline.newBuilder().setIata("ZX").setName("Trial Air").setId("zx").build()
        val trips=numbers.mapIndexed{i,n->
            val connection=grouped && n=="418"
            val length=if(connection)90*MINUTE else 7*HOUR
            RemoteFlight.newBuilder().setId(id(n)).setFlightNumber(n).setAirline(carrier)
                .setDeparture(RemoteFlightDeparture.newBuilder().setAirport(RemoteAirport.newBuilder()
                    .setIata(if(connection)"LHR" else "JFK"))
                    .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(stamp(times[i]))))
                .setArrival(RemoteFlightArrival.newBuilder().setScheduledAirport(RemoteAirport.newBuilder()
                    .setIata(if(connection)"CDG" else "LHR"))
                    .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(stamp(times[i]+length)))).build()
        }
        fun sync():ByteArray {
            val value=SyncResponseProto.newBuilder()
                .addData(SyncResponseData.newBuilder().setRemoteUser(RemoteUser.newBuilder().setId(owner)))
                .addData(SyncResponseData.newBuilder().setRemoteAirline(carrier))
            for(t in trips)if(saved(t.flightNumber).isFile)
                value.addData(SyncResponseData.newBuilder().setRemoteUserFlight(RemoteUserFlight.newBuilder()
                    .setFlight(t).setId(id("membership"+t.flightNumber)).setIsMine(true).setUserId(owner)))
            return value.build().toByteArray()
        }
        val api=MockWebServer()
        api.dispatcher=object:Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse {
                if(request.path=="/v1/sync/full" && request.bodySize==0L){
                    mark("readback "+numbers.count{saved(it).isFile})
                    return MockResponse().setBody(Buffer().write(sync()))
                }
                if(request.path=="/v1/search"){
                    val q=SearchRequestProto.parseFrom(request.body.readByteArray())
                    val f=trips.singleOrNull{it.flightNumber==q.flightNumberSearch.flightNumber}
                    mark("lookup "+(f?.flightNumber?:"unmatched"))
                    val out=SearchResponseProtoResponse.newBuilder()
                    if(f?.flightNumber=="416" && File(dir,"service-busy").delete()){
                        mark("busy 416")
                        return MockResponse().setResponseCode(503).setHeader("Retry-After","150")
                    }
                    if(f?.flightNumber=="416" && File(dir,"late-schedule").delete()){
                        mark("unavailable 416")
                    }else if(f!=null)out.addFlights(f)
                    return MockResponse().setBody(Buffer().write(SearchResponseProto.newBuilder().setResponse(out).build().toByteArray()))
                }
                for(t in trips)if(request.path=="/v1/flight/"+t.id+"/subscribe?is_passenger=true"){
                    mark("save "+t.flightNumber)
                    saved(t.flightNumber).writeText("saved")
                    // In the disposable probe only, lose the client after acceptance
                    // and before any bytes of the successful reply can be read.
                    if(t.flightNumber=="416" && File(dir,"interrupt-save").delete()){
                        mark("accepted-no-reply 416")
                        android.os.Process.killProcess(android.os.Process.myPid())
                        error("The isolated probe should have exited")
                    }
                    return MockResponse()
                }
                return MockResponse().setResponseCode(404)
            }
        }
        api.start(InetAddress.getByName("127.0.0.1"),0)
        return api
    }
    fun open(app:Application):Repository{
        check(app.packageName=="dev.airframe.personal.calendarprobe" && android.os.Build.HARDWARE=="ranchu")
        dir=app.filesDir
        val starts=File(dir,"departures")
        if(!starts.exists()){
            val first=System.currentTimeMillis()/60000*60000+2*DAY
            val urgent=File(dir,"late-schedule").exists()
            starts.writeText(numbers.indices.joinToString("\n"){
                when {
                    urgent && it==1 -> first-2*DAY+2*HOUR
                    grouped && it==2 -> first+DAY+9*HOUR
                    else -> first+it*DAY
                }.toString()
            })
        }
        mark("process")
        return Repository(app,serviceFactory={index->
            val s=runServer()
            val u=s.url("/").newBuilder().host("127.0.0.1").build()
            FlightService(index,u,"ws://127.0.0.1:"+s.port+"/ws")
        })
    }
    fun prepare(app:Application,repo:Repository){
        scope.launch {
            repo.waitReady()
            if(!File(dir,"configured").exists()){
                val cal=repo.calendars.lists().single{it.ref.account=="airframe-check@example.invalid" && it.ref.type=="LOCAL"}.ref
                if(!repo.ui.value.connected)repo.connect("synthetic-test-user",owner)
                repo.settings{it.copy(alerts=false,calendars=CalendarConfig(sources=setOf(cal),importFlights=true,includePastImports=false))}
                File(dir,"configured").writeText("ok")
                mark("configured")
            }
            check(repo.ui.value.connected && repo.ui.value.settings.calendars.importing)
            check(!repo.ui.value.settings.calendars.includePastImports && !repo.ui.value.settings.alerts)
            check(!repo.calendars.permitted(export=true))
            launch {
                repo.calendars.status.collect { v->
                    mark("scan busy="+v.busy+" linked="+v.linked+" waiting="+v.waiting+" error="+(v.error!=null))
                    if(!v.busy && v.nextCheck!=null)mark("eligible "+v.nextCheck)
                }
            }
            if(File(dir,"regrant").exists())launch {
                // Observe the real work database without creating or dispatching work.
                androidx.work.WorkManager.getInstance(app)
                    .getWorkInfosForUniqueWorkFlow("calendar_changed").collect { work ->
                        mark("change-watch pending="+work.count{!it.state.isFinished})
                    }
            }
            var last=""
            repo.ui.collect{ui->
                val activity=ui.library.latestCalendarImport(ui.settings.calendars)
                val current="account="+ui.library.cloud.flights.size+" queued="+ui.library.pendingChanges.size+" verified="+ui.library.calendarReceipts.size+
                    (activity?.let{" latest="+it.flight.number+" confirmed="+it.time}?:"")
                if(current!=last){
                    if(grouped){
                        val receipts=ui.library.calendarReceipts
                        for(item in receipts){
                            val code=numbers.single{item.flightId==id(it)}
                            mark("receipt $code at="+item.confirmedAt)
                        }
                        val parts=receipts.filter{it.source.grouped}
                        if(parts.size==2 && parts.map{it.source.eventId}.distinct().size==1 &&
                            parts.map{it.source.slot}.distinct().size==2)mark("one event two legs")
                    }
                    last=current
                    mark(current)
                }
            }
        }
    }
}
