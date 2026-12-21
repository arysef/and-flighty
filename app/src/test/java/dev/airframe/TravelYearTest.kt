package dev.airframe

import dev.airframe.wire.Wire.*
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

internal class TravelYearTest {
    private val now=stamp("2027-01-01")
    private fun stamp(date:String)=LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()+12*HOUR
    private fun flight(date:String,a:String="JFK",b:String="LAX",tail:String="N-001X"):Flight {
        val t=stamp(date)
        return Flight(date,"XX","12","Test Air",
            Stop(CoreTest.shared[a]!!,Times(t,actual=t)),
            Stop(CoreTest.shared[b]!!,Times(t+3*HOUR,actual=t+3*HOUR)),carrierId="TEST-ID",
            equipment=Equipment("A320",tail,icao="A320"))
    }
    private fun year(f:List<Flight>,metric:Boolean=false,sample:Boolean=false):TravelYear {
        fun threshold(key:Int,at:Long,pct:Int)=CLIUserStatsDistributionsProtoMetricThresholds.newBuilder()
            .setMetric(key).addThresholds(CLIUserStatsDistributionsProtoThreshold.newBuilder().setTopPercent(pct).setValue(at))
        val bytes=CLIUserStatsDistributionsProto.newBuilder().setYear(2026)
            .setCalculationVersion(1).setSchemaVersion(1)
            .addThresholds(threshold(0,2,9)).addThresholds(threshold(1,1000,4))
            .addThresholds(threshold(2,1,2)).addThresholds(threshold(7,1,12))
            .addAirlineThresholds(CLIUserStatsDistributionsProtoAirline.newBuilder()
                .setAirlineId("test-id").addThresholds(threshold(0,2,5))).build().toByteArray()
        return TravelYear(LogBook(f,2026,now),f,Snapshot(),metric,AnnualRanks.decode(bytes,2026),sample,now)
    }
    private fun TravelYear.leaf(kind:LeafKind)=pages.single{it.kind==kind}

    @Test fun yearOverYearUsesOnlyTheOwnersActualJourneys() {
        val rows=listOf(flight("2025-02-02"),flight("2025-03-05","JFK","LHR").copy(mine=false),
            flight("2025-02-03","JFK","LHR").copy(cancelled=true),
            flight("2026-02-03","JFK","LHR","N001X"),flight("2026-02-04","LHR","JFK"),
            flight("2026-04-15","JFK","LAX").copy(mine=false),flight("2026-05-14").copy(cancelled=true))
        val y=year(rows)
        assertEquals("1 more than 2025",y.leaf(LeafKind.DEPARTURES).detail)
        assertEquals("February was busiest with 2 flights.",y.leaf(LeafKind.DEPARTURES).foot)
        assertEquals(listOf("LHR"),y.newPorts)
        assertEquals(listOf("GB"),y.newPlaces)
        assertEquals(2,y.reunited.size)
        assertEquals("2",y.leaf(LeafKind.REPEAT).value)
        assertEquals(9,y.leaf(LeafKind.DEPARTURES).percentile)
        assertEquals(5,y.leaf(LeafKind.CARRIER).percentile)
        assertEquals(12,y.leaf(LeafKind.NEW_AIRPORTS).percentile)
        assertEquals(4,y.leaf(LeafKind.DISTANCE).percentile)
        assertEquals(4,year(rows,true).leaf(LeafKind.DISTANCE).percentile)
        assertTrue(year(rows,sample=true).pages.all{it.percentile==null})
    }
    @Test fun onePerMonthAndUnknownTailsDoNotCreateFalseFavorites() {
        val y=year((1..3).map{flight("2026-0$it-01",tail="UNKNOWN").copy(airline="Air $it")})
        assertNull(y.peakMonth)
        assertEquals("One flight in each of 3 months.",y.leaf(LeafKind.DEPARTURES).foot)
        assertEquals("3 airlines tied with 1 flight each.",y.leaf(LeafKind.AIRLINES).foot)
        assertTrue(y.pages.none{it.kind in listOf(LeafKind.REPEAT,LeafKind.REUNION,LeafKind.CARRIER)})
        assertTrue(y.pages.none{it.kind in listOf(LeafKind.NEW_COUNTRIES,LeafKind.NEW_AIRPORTS)})
    }
    @Test fun partialClocksDoNotEarnTimeAward() {
        val recorded=flight("2026-02-01")
        val manual=flight("2026-03-02").copy(manual=true,arr=Stop(recorded.to,Times()))
        val mixed=year(listOf(manual,recorded))
        assertEquals(1,mixed.book.timedCount)
        assertNull(mixed.leaf(LeafKind.CLOCK).percentile)
        assertEquals("3h",mixed.leaf(LeafKind.CLOCK).value)
        assertTrue(year(listOf(manual)).pages.none{it.kind==LeafKind.CLOCK})
        assertEquals(1,year(emptyList()).pages.size)
    }
    @Test fun aPinchKeepsTheTouchedDetailUnderTheFingers(){
        for(frame in listOf(9f/16,.8f,1f)){
            val p=Placement(.32f)
            val zoom=p.transform(frame,1f,.1f,-.04f,.02f,.03f,1.5f,0f)
            assertEquals(.48f,zoom.size,.00001f)
            assertEquals(.12f,zoom.x+.15f,.00001f)
            assertEquals(-.01f,zoom.y-.06f,.00001f)
            val turn=p.transform(frame,1f,.1f,0f,.02f,.03f,1f,30f)
            assertEquals(.12f,turn.x+.08660254f,.00001f)
            assertEquals(.03f,turn.y+.05f*frame,.00001f)
            val back=turn.transform(frame,1f,.12f,.03f,-.02f,-.03f,1f,-30f)
            assertEquals(0f,back.x,.00001f)
            assertEquals(0f,back.y,.00001f)
        }
    }
    @Test fun continuingBeyondTheRotationOrZoomLimitDoesNotDrift(){
        val at=Placement(.15f,.02f,-.06f,45f)
        val still=at.transform(.8f,1f,.1f,.1f,0f,0f,.75f,10f)
        assertEquals(at.tilt,still.tilt,0f)
        assertEquals(at.size,still.size,0f)
        assertEquals(at.x,still.x,.00001f)
        assertEquals(at.y,still.y,.00001f)
        assertEquals(at,at.transform(.8f,1f,Float.NaN,0f,0f,0f,1f,0f))
    }
    @Test fun placementStaysWithinAllCanvasEdges() {
        for(shape in listOf(1f,LEAF_RATIO)){
            for(frame in listOf(9f/16,.8f,1f)){
                for(deg in -50..50){
                    val at=Placement(1.5f,-8f,3f,deg.toFloat()).constrain(frame,shape)
                    val a=at.tilt*Math.PI/180
                    val s=kotlin.math.abs(kotlin.math.sin(a))
                    val c=kotlin.math.cos(a)
                    assertTrue(kotlin.math.abs(at.x)+at.size*(c+s/shape)/2<=.50001)
                    assertTrue(kotlin.math.abs(at.y)+frame*at.size*(c/shape+s)/2<=.50001)
                }
            }
        }
    }
}
