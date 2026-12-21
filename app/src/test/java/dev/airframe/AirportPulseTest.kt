package dev.airframe

import com.google.protobuf.Timestamp
import dev.airframe.wire.Wire.*
import org.junit.Assert.*
import org.junit.Test

class AirportPulseTest {
    @Test fun homeFeedUsesFractionsAndMinuteDelays() {
        val mapper=FlightMapping.from(Snapshot(),CoreTest.shared)
        val remote=RemoteAirportsHomeResponseProtoAirportData.newBuilder()
            .setAirport(RemoteAirport.newBuilder().setId("hub").setIata("JFK").setWebsite("https://example.org"))
            .setDepartureCurrentOnTimePercentage(10.0/14).setDepartureCurrentDelay(7)
            .setArrivalCurrentDelay(113).setArrivalCurrentCancelledPercentage(1.0/9)
            .setDepartureTodayOnTime(RemoteAirportsHomeResponseProtoAirportDataTodayValue.newBuilder().setAbsolute(578))
            .setDepartureTodayDelayed(RemoteAirportsHomeResponseProtoAirportDataTodayValue.newBuilder().setAbsolute(12))
            .setDepartureTodayCanceled(RemoteAirportsHomeResponseProtoAirportDataTodayValue.newBuilder().setAbsolute(44))
        val feed=RemoteAirportsHomeResponseProto.newBuilder().addAirports(remote)
            .addSections(RemoteAirportsHomeResponseProtoSection.newBuilder().setName("North America").addAirportIds("hub"))
            .build().feed(mapper,0,listOf("JFK"))
        val signal=feed.rows.single()
        assertEquals("https://example.org",signal.port.website)
        assertEquals("JFK",feed.regions.single().codes.single())
        assertEquals(listOf("71%","7m","0%"),signal.departures.cells(false).map{it.first})
        assertEquals(listOf("0%","1h 53m","11%"),signal.arrivals.cells(false).map{it.first})
        assertEquals(listOf("91%" to "578","2%" to "12","7%" to "44"),signal.departures.cells(true))
        assertEquals("—",signal.arrivals.cells(true).first().first)
        assertEquals("—",0.percent(0))
        assertEquals("—",Double.NaN.airportPercent())
    }

    @Test fun forecastsKeepTheCurrentSampleSeparate() {
        fun value(second:Long,n:Int)=RemoteAirportCardResponseProtoCurrentStatusChartChartValue.newBuilder()
            .setTime(Timestamp.newBuilder().setSeconds(second)).setValue(n)
        val info=RemoteAirportCardResponseProto.newBuilder().setDepartureCurrentStatusChart(
            RemoteAirportCardResponseProtoCurrentStatusChart.newBuilder().addPast(value(700,5))
                .addNow(value(900,6)).addFuture(value(1100,90)))
            .setShareLink("javascript:alert(1)").build().extended()
        assertEquals(6,info.departureTrend?.current?.delay)
        assertEquals(900_000L,info.departureTrend?.current?.at)
        assertEquals(listOf(0,1,2),info.departureTrend?.values?.map{it.phase})
        assertTrue(info.link.isEmpty())
        assertNull(info.arrivalTrend)
    }

    @Test fun boardWallHoursMatchAirportTimeAcrossZonesAndDaylightSaving() {
        fun block(stamp:String)=BoardHour(java.time.Instant.parse(stamp).toEpochMilli(),5,4,3,2,1)
        val raw=listOf(block("2026-12-19T00:00:00Z"),block("2026-12-19T08:00:00Z"),block("2026-12-20T03:00:00Z"))
        for(code in listOf("DFW","JFK","NRT","LHR","DEL")) {
            val a=CoreTest.shared[code]!!
            val hours=raw.atAirport(a,java.time.LocalDate.parse("2026-12-19"))
            assertEquals(listOf("00:00","08:00"),hours.map{a.clock(it.at,true)})
            assertEquals(15,hours.last().total)
        }
        val jfk=CoreTest.shared["JFK"]!!
        val spring=java.time.LocalDate.parse("2026-03-08")
        assertTrue(listOf(block("2026-03-08T02:00:00Z")).atAirport(jfk,spring).isEmpty())
        val repeat=List(2){block("2026-11-01T01:00:00Z")}.atAirport(jfk,java.time.LocalDate.parse("2026-11-01"))
        assertEquals(HOUR,repeat[1].at-repeat[0].at)
    }

    @Test fun codeshareOpensExistingTripWithoutJoiningDifferentLegs() {
        val s=CoreTest.shared
        val a=Flight("operating","AF","11","Air France",Stop(s["JFK"]!!,Times(1700L)),Stop(s["CDG"]!!,Times(30000L)),"user")
        val partner=a.copy(id="marketing",user="",carrier="VS",number="6707",operatingCode="AF 11")
        assertTrue(partner.partnerOnly)
        assertFalse(a.partnerOnly)
        val library=Library(cloud=Snapshot(listOf(a),accountId="user"))
        assertEquals(a,library.existingTrip(partner))
        assertNull(library.existingTrip(partner.copy(dep=partner.dep.copy(gateTime=Times(75000L)))))
        assertNull(library.existingTrip(partner.copy(arr=partner.arr.copy(airport=s["LHR"]!!))))
        assertNull(library.existingTrip(partner.copy(operatingCode="")))
        assertNull(Library(cloud=Snapshot(listOf(a),accountId="someoneElse")).existingTrip(partner))
    }

    @Test fun weatherFooterAgesWhileOfflineAndKeepsUnitsSeparate() {
        val message="METAR · Reported <pastRelativeTime>1797659460</pastRelativeTime> ago"
        val stamp=1_797_659_460_000L
        assertEquals("METAR · Reported 52m ago",message.airportText(stamp+52*MINUTE))
        assertEquals("METAR · Reported 1h 34m ago",message.airportText(stamp+94*MINUTE))
        assertEquals("8 mph",windLabel(7,false))
        assertEquals("13 km/h",windLabel(7,true))
        assertEquals(listOf(null,3,2,1,1,0),listOf(null,499,500,1000,3000,3001).map(::ceilingCategory))
        assertEquals(listOf(null,3,2,1,1,0),listOf(null,.5,1.0,3.0,5.0,5.1).map(::visibilityCategory))
    }

    @Test fun mapCentersAcrossDateLineWithoutGlobalQueries() {
        val point=focusOnAirports(listOf(Point(35.0,179.0),Point(30.0,-179.0)))!!
        assertEquals(180.0,kotlin.math.abs(point.lon),.5)
        assertTrue(viewportBounds(point,4.0,4.0).isEmpty())
        assertEquals(4,viewportBounds(Point(8.0,37.0),10.0,8.0).size)
    }
}
