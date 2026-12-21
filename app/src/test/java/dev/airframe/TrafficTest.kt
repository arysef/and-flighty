package dev.airframe

import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import org.junit.Test
import org.junit.Assert.*

class TrafficTest {
    private val now=1_797_671_775_000L
    private val field=CoreTest.shared["JFK"]!!
    private val area=TrafficArea.airport(field)!!
    private val ground="""{"flight":"AAL1234 ","type":"adsb_icao","r":"N123AA","t":"A21N","alt_baro":"ground","lat":40.6449,"lon":-73.78,"seen_pos":1.5,"gs":0.0}"""
    private val air="""{"flight":"DAL123 ","type":"adsb_icao","t":"A223","alt_baro":1875,"lat":40.628,"lon":-73.76,"seen_pos":0.974,"gs":144.5,"track":210}"""
    private fun reply(records:String="$ground,$air",time:Long=now)="""{"now":$time,"ac":[$records]}"""
    private val lines=listOf(Carrier("airline","AA","American Airlines","AAL"))
    private val flight=Flight("saved","AA","1234","American Airlines",
        Stop(field,Times(scheduled=now+21*MINUTE)),Stop(CoreTest.shared["LAX"]!!,Times(now+6*HOUR)),
        callsign="AAL1234",equipment=Equipment(tail="N-123AA"))

    @Test fun recentAircraftIncludeTaxiAndStandButNeverAssumeAHeading() {
        val read=area.decodeTraffic(reply(),now)!!
        assertEquals(2,read.points.size)
        val parked=read.points.single{it.ground}
        assertEquals("AAL1234",parked.call)
        assertNull(parked.fix.track)
        assertNull(parked.fix.altitudeFt)
        assertEquals(0.0,parked.fix.knots!!,.001)
        assertEquals(1875,read.points.single{!it.ground}.fix.altitudeFt)
        assertEquals(1,read.fresh(now+75_000).size)
        assertTrue(read.fresh(now+91_000).isEmpty())
        assertNull(area.decodeTraffic(reply(time=now-91_000),now))
        assertNull(area.decodeTraffic(reply(time=now+8_000),now))
        assertNull(area.decodeTraffic("not data",now))
        assertEquals(2,area.decodeTraffic(reply(time=now/1000),now)!!.points.size)
    }

    @Test fun rejectAmbiguousPrivateAndOutOfAreaTransponders() {
        for(bad in listOf("null","{}",ground+","+ground,ground.replace("AAL1234","N123AA"),
            ground.replace("N123AA","AAL1234"),air.replace("0.974","99"),
            air.replace("40.628","-40.628"),ground.replace("adsb_icao","mode_s"),
            ground.replace("40.6449","91"),ground.replace("-73.78","null"))){
            assertEquals(0,area.decodeTraffic(reply(bad),now)!!.points.size)
        }
        val read=area.decodeTraffic(reply(),now)!!
        val expected=flight.airfieldTarget(field,lines,now)!!
        assertEquals("AAL1234",expected.identify(read.points)?.call)
        assertNull(expected.copy(tail="NXXX").identify(read.points))
        assertNull(expected.identify(read.points+read.points))
        assertNull(flight.airfieldTarget(flight.to,lines,now))
        assertNull(flight.copy(cancelled=true).airfieldTarget(field,lines,now))
        assertNull(flight.copy(manual=true).airfieldTarget(field,lines,now))
        assertNull(flight.copy(callsign="").copy(equipment=Equipment()).airfieldTarget(field,lines,now))
        assertNull(flight.airfieldTarget(field,lines,now-3*HOUR))
    }

    @Test fun oneAreaResponseCanSupplyBothLayersWithoutLeakingAnotherCallsign()=runBlocking {
        val key=CommercialTrack("fixture","DAL123","N123AL",field.pos!!,flight.to.pos!!,
            now-8*MINUTE,now+6*HOUR)
        val position=PlaneFix(Point(40.62,-73.78),now,null,null,null)
        val first=TrafficArea.around(position,now)!!
        val next=TrafficArea.around(position.copy(point=Point(40.64,-73.76)),now)!!
        assertNotEquals(first,next)
        var clock=now
        MockWebServer().use {server->
            val source=PublicPositions(server.url("/")){clock}
            repeat(36){step->
                val point=air.replace("\"t\":","\"r\":\"N123AL\",\"t\":")
                server.enqueue(MockResponse().setBody(reply(point,clock)))
                val center=if(step%2==0)first else next
                assertEquals(1,source.traffic(center)?.points?.size)
                clock+=3_000L
                val observed=source.update(key)
                assertEquals(step+1,observed.samples.size)
                assertEquals(1875,observed.fresh(clock)?.altitudeFt)
                assertEquals(60_000L,source.positionDelay(key))
                assertEquals(57_250L,source.areaDelay(center))
                assertNotNull(source.traffic(if(step%2==0)next else first))
                assertEquals(step+1,server.requestCount)
                assertTrue(server.takeRequest().path!!.startsWith("/v2/point/"))
                clock+=57_250L
            }
        }
    }

    @Test fun nearbyReuseRejectsOldBatchesWrongRegistrationsAndGroundReports()=runBlocking {
        val key=CommercialTrack("fixture","DAL123","N123AL",field.pos!!,flight.to.pos!!,
            now-8*MINUTE,now+6*HOUR)
        val area=TrafficArea.around(PlaneFix(field.pos!!,now,null,null,null),now)!!
        val ok=air.replace("\"t\":","\"r\":\"N123AL\",\"t\":")
        val cases=listOf(air,ok.replace("N123AL","N001"),ok.replace("1875","\"ground\""),
            ok.replace("0.974","32.0"),ok+","+ok)
        MockWebServer().use{server->
            var clock=now
            val source=PublicPositions(server.url("/")){clock}
            for(value in cases){
                server.enqueue(MockResponse().setBody(reply(value,clock)))
                server.enqueue(MockResponse().setBody(reply("",clock)))
                assertNotNull(source.traffic(area))
                assertNull(source.update(key).fresh(clock))
                assertTrue(server.takeRequest().path!!.startsWith("/v2/point/"))
                assertEquals("/v2/callsign/DAL123",server.takeRequest().path)
                clock+=MINUTE
            }
        }
    }

    @Test fun followUsesOneConfirmedGroundLegWithTheAssignedRegistration() {
        val out=flight.copy(dep=flight.dep.copy(gateTime=Times(actual=now-4*MINUTE)))
        val arriving=flight.copy(arr=flight.arr.copy(gateTime=Times(estimate=now+6*MINUTE),runway=Times(actual=now-2*MINUTE)))
        val target=out.taxiTarget(field,lines,now)!!
        val row=area.decodeTraffic(reply(),now)!!.points.first{it.ground}
        assertNotNull(target.match(listOf(row),now))
        assertNull(target.match(listOf(row.copy(tail="")),now))
        assertNull(target.match(listOf(row.copy(tail="SWAPPED")),now))
        assertNull(target.match(listOf(row.copy(ground=false)),now))
        assertNull(target.match(listOf(row,row),now))
        assertNull(target.match(listOf(row),now+80_000L))
        assertNull(flight.taxiTarget(field,lines,now))
        assertNull(out.taxiTarget(flight.to,lines,now))
        assertNull(out.taxiTarget(field,lines,now+2*HOUR))
        assertNull(out.copy(cancelled=true).taxiTarget(field,lines,now))
        assertNull(out.copy(dep=out.dep.copy(runway=Times(actual=now))).taxiTarget(field,lines,now))
        assertNotNull(arriving.taxiTarget(arriving.to,lines,now))
        val early=arriving.copy(arr=arriving.arr.copy(gateTime=Times(scheduled=now+82*MINUTE)))
        assertNotNull("A confirmed landing wins over the stale gate estimate",
            early.taxiTarget(early.to,lines,now))
        val overdue=arriving.copy(arr=arriving.arr.copy(gateTime=Times(scheduled=now-42*MINUTE)))
        assertNotNull(overdue.taxiTarget(overdue.to,lines,now))
        val stale=early.copy(arr=early.arr.copy(runway=Times(actual=now-100*MINUTE)))
        assertNull(stale.taxiTarget(stale.to,lines,now))
        assertNull(arriving.taxiTarget(field,lines,now))
        assertNull(arriving.copy(arr=arriving.arr.copy(gateTime=Times(actual=now))).taxiTarget(arriving.to,lines,now))
    }

    @Test fun groundTraceStopsOnReassignmentGapsAndImplausibleJumps() {
        val out=flight.copy(dep=flight.dep.copy(gateTime=Times(actual=now-4*MINUTE)))
        val target=out.taxiTarget(field,lines,now)!!
        val row=area.decodeTraffic(reply(),now)!!.points.first{it.ground}
        val one=TaxiTrace.next(null,target,row)
        assertNull(one.heading)
        assertSame(one,TaxiTrace.next(one,target,row))
        fun moved(seconds:Long,km:Double)=row.copy(fix=row.fix.copy(
            point=row.fix.point.along(270.0,km),time=row.fix.time+seconds*1000,knots=12.0))
        val two=TaxiTrace.next(one,target,moved(20,.12))
        assertEquals(2,two.samples.size)
        assertEquals(270.0,two.heading!!,.01)
        assertEquals(1,TaxiTrace.next(two,target,moved(40,2.0)).samples.size)
        assertEquals(1,TaxiTrace.next(two,target,moved(75,.21)).samples.size)
        assertEquals(1,TaxiTrace.next(two,target.copy(flight="other"),moved(40,.21)).samples.size)
        assertEquals(1,TaxiTrace.next(two,target,moved(40,.21).copy(tail="OTHER")).samples.size)
        val layout=FieldLayout(field)
        assertEquals(two.fix.point.lat,WorldPoint(layout.center.x+layout.taxiCamera(two).x,
            layout.center.y+layout.taxiCamera(two).y).geographic().lat,.0000001)
        var latest=two
        for(i in 2L..48L)latest=TaxiTrace.next(latest,target,moved(20*i,.12))
        assertTrue(latest.samples.size<=31 && latest.samples.size>25)
        assertNull(latest.heading)
        val feed=PublicPositions()
        feed.observeTaxi(target,row)
        assertEquals(2,feed.observeTaxi(target,moved(20,.12)).samples.size)
        feed.clear()
        assertEquals(1,feed.observeTaxi(target,moved(40,.24)).samples.size)
    }

    @Test fun taxiIntervalIsLimitedToTheAirportAndPreservesTheDailyReserve()=runBlocking{
        val ledger=object:ObservationLedger {
            var counts=ObservationLimit(now/DAY,298)
            override fun read()=counts
            override fun commit(value:ObservationLimit):Boolean{counts=value;return true}
        }
        var clock=now
        MockWebServer().use{server->
            val feed=PublicPositions(server.url("/"),ObservationQuota(ledger)){clock}
            server.enqueue(MockResponse().setBody(reply()))
            assertNotNull(feed.traffic(area,true))
            assertEquals(20_250L,feed.areaDelay(area,true))
            assertEquals(60_250L,feed.areaDelay(area,false))
            clock+=19_999L
            assertNotNull(feed.traffic(area,true))
            assertEquals(1,server.requestCount)
            clock+=1
            server.enqueue(MockResponse().setBody(reply(time=clock)))
            assertNotNull(feed.traffic(area,true))
            assertEquals(300,ledger.read().used)
            clock+=20_000
            assertNotNull(feed.traffic(area,true))
            assertEquals(2,server.requestCount)
            assertEquals(40_250L,feed.areaDelay(area,true))
            clock+=40_000
            server.enqueue(MockResponse().setBody(reply(time=clock)))
            assertNotNull(feed.traffic(area,true))
            assertEquals(60_250L,feed.areaDelay(area,true))
            assertEquals(3,server.requestCount)
        }
    }

    @Test fun sendsOnlyRoundedPublicRegionAndHonorsBackoff()=runBlocking {
        MockWebServer().use { server->
            var clock=now
            val source=PublicPositions(server.url("/")){clock}
            val fix=PlaneFix(Point(40.647654,-73.769121),now,null,null,null)
            val region=TrafficArea.around(fix,now)!!
            assertEquals("v2/point/40.75/-73.75/60",region.path)
            assertNull(TrafficArea.around(fix,now+96_000L))
            server.enqueue(MockResponse().setBody(reply()))
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After","300"))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location",server.url("/elsewhere")))
            awaitAll(async{source.traffic(area)},async{source.traffic(area)}).forEach{assertEquals(2,it!!.points.size)}
            assertEquals(1,server.requestCount)
            val req=server.takeRequest()
            assertEquals("/"+area.path,req.path)
            assertNull(req.getHeader("Cookie"))
            assertNull(req.getHeader("Authorization"))
            assertEquals(0L,req.bodySize)
            assertFalse(req.path!!.contains("AAL"))
            clock+=MINUTE
            assertNull(source.traffic(region))
            clock+=MINUTE
            assertNull(source.traffic(area))
            assertEquals(2,server.requestCount)
            source.clear()
            assertNull(source.cachedArea(area))
            clock+=5*MINUTE
            assertNull(source.traffic(area))
            assertEquals(3,server.requestCount)
        }
    }
}
