package dev.airframe

import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*

class PublicPositionsTest {
    private val time=1_797_665_116_000L
    private val carriers=listOf(Carrier("c","ZX","Sample Air","SMP"))
    private val home=Airport("SEA","Seattle","Seattle","US",Point(47.45,-122.31),"America/Los_Angeles")
    private val away=Airport("MIA","Miami","Miami","US",Point(25.79,-80.29),"America/New_York")
    private val flight=Flight("internal-ident","ZX","2142","Sample Air",
        Stop(home,Times(scheduled=time-2*HOUR),Times(actual=time-121*MINUTE)),
        Stop(away,Times(scheduled=time+190*MINUTE)),equipment=Equipment(tail="N-123AB"),
        callsign="SMP2142",user="private-owner",ticket=Ticket(booking="PNR",note="private"))
    private val key=CommercialTrack.forFlight(flight,carriers,time)!!
    private val row="""{"flight":"SMP2142 ","type":"adsb_icao","r":"N123AB","lat":43.32,"lon":-100.5,"gs":541.1,"alt_baro":30950,"track":121.16,"seen_pos":0.374}"""
    private fun data(value:String=row,at:Long=time)="""{"ac":[$value],"now":$at}"""

    @Test fun callSignsAreCommercialAndBoundToAnAirborneLeg() {
        fun read(f:Flight)=CommercialTrack.forFlight(f,carriers,time)?.call
        assertEquals("SMP2142",read(flight.copy(callsign="")))
        assertEquals("SMP3DC",read(flight.copy(callsign="smp 3dc ")))
        assertEquals("SMP3",read(flight.copy(carrier="QQ",operatingCode="ZX 0003",callsign="")))
        assertNull(read(flight.copy(carrier="Q@/",callsign="../?")))
        assertNull(read(flight.copy(manual=true)))
        assertNull(read(flight.copy(cancelled=true)))
        assertNull(read(flight.copy(dep=flight.dep.copy(runway=Times()))))
        assertNull(CommercialTrack.forFlight(flight,carriers,time+30*HOUR))
        assertNull(CommercialTrack.forFlight(flight.copy(callsign="N123AB"),emptyList(),time))
    }
    @Test fun restoredSamplesNeverCrossAircraftTripsOrProfiles() {
        val obs=key.decodeFix(data(),time)!!
        val samples=Observations(listOf(obs.copy(time=time-DAY-5),obs))
        fun profile(f:Flight=flight,id:String=f.user)=Library(Snapshot(listOf(f),time,id,carriers=carriers))
        val book=FlightTrails().including(profile(),key,samples,time)
        assertEquals(listOf(obs),book.get(key.copy(due=key.due+30*MINUTE),time).samples)
        assertTrue(book.get(key.copy(tail="CHANGED"),time).samples.isEmpty())
        assertTrue(book.get(key.copy(off=time),time).samples.isEmpty())
        assertTrue(book.get(key,time+DAY).samples.isEmpty())
        assertTrue(book.retained(profile(id="new"),time).rows.isEmpty())
        assertTrue(book.retained(Library(),time).rows.isEmpty())
        val variations=listOf(flight.copy(id="new"),flight.copy(archived=true),flight.copy(cancelled=true),
            flight.copy(sharedTraveler=true),flight.copy(equipment=Equipment(tail="CHANGED")),
            flight.copy(arr=flight.arr.copy(runway=Times(actual=time))))
        for(f in variations)assertTrue(book.retained(profile(f),time).rows.isEmpty())
    }

    @Test fun undoableRemovalCannotEraseAnOfflineTrail() {
        val obs=key.decodeFix(data(),time)!!
        val source=Library(Snapshot(listOf(flight),time,flight.user,carriers=carriers))
        val delete=PendingChange(FlightEdit(flight.user,flight,ChangeKind.REMOVE),false,time)
        val waiting=source.copy(pendingChanges=listOf(delete))
        assertTrue(waiting.visible.isEmpty())
        val history=Observations(listOf(obs))
        val book=FlightTrails().including(source,key,history,time)
        assertEquals(history,book.retained(waiting,time).retained(source,time).get(key,time))
        assertEquals(book,book.including(waiting,key.copy(tail="CHANGED"),history,time))
        val missing=source.copy(cloud=source.cloud.copy(flights=emptyList()))
        assertTrue(book.retained(missing,time).rows.isEmpty())
        assertTrue(book.retained(source.copy(cloud=source.cloud.copy(flights=listOf(flight,flight))),time).rows.isEmpty())
    }

    @Test fun matchingAndUnits() {
        val obs=key.decodeFix(data(),time)!!
        assertEquals(Point(43.32,-100.5),obs.point)
        assertEquals(time-374,obs.time)
        assertEquals("623 mph   ·   30,950 ft",obs.direction(Settings()))
        assertEquals("1,002 km/h   ·   9,434 m",obs.direction(Settings(speedUnit="km/h",flightAltitudeUnit="m")))
        assertEquals("541 kt   ·   FL310",obs.direction(Settings(speedUnit="kt",flightAltitudeUnit="FL")))
        assertEquals("541 kt   ·   9.43 km",obs.direction(Settings(speedUnit="kt",flightAltitudeUnit="km")))
        assertTrue(obs.current(time+80_000))
        assertFalse(obs.current(time+91_000))
        assertEquals(obs,key.decodeFix(data(at=time/1000),time))
        assertTrue(obs.ahead!!.lat<obs.point.lat)
        assertTrue(obs.ahead!!.lon>obs.point.lon)
        assertEquals(1,Observations().include(obs).include(obs).samples.size)
        assertEquals(2,Observations().include(obs).include(obs.copy(point=obs.ahead!!,time=time+MINUTE)).samples.size)
        assertEquals(1,Observations().include(obs).include(obs.copy(point=away.pos!!,time=time+MINUTE)).samples.size)
    }

    @Test fun ambiguousStaleMismatchedAndMalformedNeverBecomeLive() {
        for(value in listOf(row+","+row,row.replace("N123AB","N234AC"),row.replace("2142","1142"),
            row.replace("0.374","105.12"),row.replace("43.32","-45.1"),row.replace("-100.5","0"),
            row.replace("30950","\"ground\""),row.replace("43.32","null"),"null","{}","",row.replace("adsb_icao","other"))) {
            assertNull(key.decodeFix(data(value),time))
        }
        assertNull(key.decodeFix(data(),time+100_000))
        assertNull(key.decodeFix(data(),time-10_000))
        assertNull(key.decodeFix("<html>",time))
        assertNull(key.decodeFix("{}",time))
    }

    @Test fun optingOutWhileWaitingNeverRepublishesInFlightObservations()=runBlocking {
        val seconds=java.util.concurrent.TimeUnit.SECONDS
        val release=java.util.concurrent.CountDownLatch(1)
        MockWebServer().use{server->
            server.dispatcher=object:okhttp3.mockwebserver.Dispatcher(){
                override fun dispatch(request:RecordedRequest):MockResponse {
                    release.await(5,seconds)
                    return MockResponse().setBody(data())
                }
            }
            val source=PublicPositions(server.url("/")){time}
            val request=async(Dispatchers.Default){source.update(key)}
            try {
                assertNotNull(server.takeRequest(4,seconds))
                source.clear()
            } finally {release.countDown()}
            assertTrue(request.await().samples.isEmpty())
            assertTrue(source.history(key).samples.isEmpty())
            assertEquals(1,source.update(key).samples.size)
            assertEquals(2,server.requestCount)
        }
    }

    @Test fun etaChangeReusesSamplesAndDoesNotResetTheMinuteLimit()=runBlocking {
        MockWebServer().use { server->
            var clock=time
            val source=PublicPositions(server.url("/")){clock}
            server.enqueue(MockResponse().setBody(data()))
            server.enqueue(MockResponse().setBody(data(row.replace("-100.5","-100.41"),time+MINUTE)))
            val a=source.update(key)
            val later=key.copy(due=key.due+15*MINUTE)
            clock+=18_000
            assertEquals(a,source.history(later))
            assertEquals(a,source.update(later))
            assertEquals(1,server.requestCount)
            clock+=42_000
            assertEquals(2,source.update(later).samples.size)
            assertEquals(2,server.requestCount)
            assertTrue(source.history(key.copy(tail="N456AB")).samples.isEmpty())
            assertTrue(source.history(key.copy(flightId="other-day")).samples.isEmpty())
            assertTrue(source.history(key.copy(to=home.pos!!)).samples.isEmpty())
        }
    }

    @Test fun drawingPreservesSignalGapsAndKeepsATimeEstimateOnTheCorrectLeg(){
        val a=key.decodeFix(data(),time)!!
        val b=a.copy(point=a.point.along(105.0,11.0),time=time+MINUTE)
        val c=b.copy(point=b.point.along(113.0,259.0),time=time+17*MINUTE)
        val d=c.copy(point=c.point.along(130.0,13.0),time=time+18*MINUTE)
        val readings=Observations().include(a).include(b).include(c).include(d)
        assertEquals(4,readings.samples.size)
        val layer=PositionDisplay(key,true,readings,d)
        val arc=layer.observedArc(flight,64)!!
        assertEquals(d.point,arc.points[arc.index.toInt()])
        assertFalse(arc.estimated)
        assertTrue(arc.breaks.size>=2)
        assertEquals(b.point,arc.points[arc.breaks.min()-1])
        assertEquals(c.point,arc.points[arc.breaks.max()])
        assertEquals(arc.last,arc.index.toInt())
        val projected=layer.copy(active=null,estimatedAt=time+29*MINUTE)
        val estimated=projected.observedArc(flight,64)!!
        val at=time+29*MINUTE
        assertNull(layer.estimateForMap(flight,time))
        assertNull(projected.copy(pastEstimate=true).estimateForMap(flight,at))
        assertNull(projected.estimateForMap(flight,time+4*HOUR))
        val aim=projected.estimateForMap(flight,at)!!
        assertTrue(distanceMiles(aim,estimated.points[estimated.index.toInt()])<150)
        assertTrue(distanceMiles(aim,d.point)>0)
        assertTrue(estimated.estimated)
        assertTrue(estimated.index>arc.last)
        assertTrue(estimated.index<estimated.points.lastIndex)
        assertNull(estimated.ahead)
        assertEquals(arc.points,estimated.points)
        assertEquals(arc.last,estimated.last)
        assertNull(projected.copy(permitted=false).observedArc(flight,64))
        assertNull(projected.observedArc(flight.copy(id="other"),64))
        val recovered=d.copy(point=d.point.along(115.0,168.0),time=time+30*MINUTE)
        val final=PositionDisplay(key,true,readings.include(recovered),recovered).observedArc(flight,84)!!
        assertFalse(final.estimated)
        assertEquals(recovered.point,final.points[final.last])
        assertEquals(recovered.ahead,final.ahead)
        assertTrue(final.last in final.breaks)
    }

    @Test fun anonymousDeduplicatedBoundedCallsAndSharedBackoff()=runBlocking {
        MockWebServer().use { server ->
            var clock=time
            val source=PublicPositions(server.url("/")){clock}
            server.enqueue(MockResponse().setBody(data()))
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After","300"))
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location",server.url("/must-not-visit")))
            server.enqueue(MockResponse().setBody(" ".repeat(200*1024)+data()))
            awaitAll(async{source.update(key)},async{source.update(key)}).forEach { assertNotNull(it.fresh(clock)) }
            assertEquals(1,server.requestCount)
            val request=server.takeRequest()
            assertEquals("/v2/callsign/SMP2142",request.path)
            assertEquals("GET",request.method)
            assertNull(request.getHeader("Cookie"))
            assertNull(request.getHeader("Authorization"))
            assertEquals(0L,request.bodySize)
            assertFalse(request.headers.toString().contains("private"))
            clock+=MINUTE
            source.update(key)
            clock+=2*MINUTE
            assertNull(source.update(key).fresh(clock))
            source.update(key.copy(call="SMP310"))
            assertEquals(2,server.requestCount)
            source.clear()
            assertTrue(source.history(key).samples.isEmpty())
            clock+=3*MINUTE
            assertTrue(source.update(key).samples.isEmpty())
            assertEquals(3,server.requestCount)
            clock+=MINUTE
            assertTrue(source.update(key).samples.isEmpty())
            assertEquals(4,server.requestCount)
        }
    }
}
