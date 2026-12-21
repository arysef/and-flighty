package dev.airframe

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class LogBookTest {
    private val base=LocalDate.of(2025,12,31).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private val end=base+60*DAY
    private fun flight(id:String,from:String,to:String,time:Long,late:Int=0):Flight {
        val start=time
        val finish=time+2*HOUR
        val actual=finish+late*MINUTE
        return Flight(id,"XX","234","Sample",
            Stop(CoreTest.shared[from]!!,Times(start,actual=start),Times(actual=start+15*MINUTE)),
            Stop(CoreTest.shared[to]!!,Times(finish,actual=actual),Times(actual=actual-5*MINUTE)),
            equipment=Equipment("A320","TST","2023-10-10",icao="A320"))
    }
    @Test fun eightHoursIsTwoVisitsAndConnectionsAreDeduplicated() {
        val a=flight("a","JFK","SFO",base)
        for(gap in listOf(-MINUTE,0L,8*HOUR-MINUTE,8*HOUR,8*HOUR+MINUTE)) {
            val b=flight("b","SFO","SEA",a.end+gap)
            val visits=airportVisits(listOf(b,a))
            assertEquals(if(gap in 0L until 8*HOUR)1 else 2,visits.first{it.label=="SFO"}.flights.size)
        }
        val groups=countryGroups(listOf(a))
        assertEquals(1,groups.single().flights.size)
    }
    @Test fun cancelledFriendsAndFutureDoNotInflateHoursAndMissingActualsStayUnknown() {
        val a=flight("a","SEA","SFO",base,40)
        val b=flight("b","SFO","SEA",base+DAY,-21)
        val c=flight("c","SEA","YVR",base+4*DAY)
        val d=flight("d","YVR","SEA",base+6*DAY)
        val pending=d.copy(arr=d.arr.copy(gateTime=Times(d.end)))
        val rows=listOf(a,b,c,pending,a.copy(id="f",mine=false),a.copy(id="g",random=true),
            b.copy(id="h",cancelled=true),flight("future","SEA","JFK",end+DAY))
        val book=LogBook(rows,0,end)
        assertEquals(5,book.rows.size)
        assertEquals(4,book.count)
        assertEquals(1,book.cancelled)
        assertEquals(3,book.arrivals.size)
        assertEquals(1,book.delayed.size)
        assertEquals(40,book.stats.delayMinutes)
        assertEquals(19L,book.netDelay)
        assertEquals(2,book.domestic)
        assertEquals(2,book.international)
        assertEquals(4,book.aircraft.single().flights.size)
        assertEquals(4,book.tails.single().flights.size)
        assertEquals(40,book.averageDelay)
        assertEquals(1,book.arrivals.performance {it.carrier}.single().late)
        assertEquals(4,book.performance.sumOf{it.second})
        assertEquals(1,book.performance.first {it.first=="Canceled"}.second)
    }
    @Test fun yearUsesTheOriginLocalScheduledDateAndAgeAtThatTime() {
        val f=flight("a","SFO","JFK",base+DAY+3*HOUR)
        assertEquals(2025,f.travelDate.year)
        assertEquals(1,LogBook(listOf(f),2025,end).count)
        assertEquals(0,LogBook(listOf(f),2026,end).count)
        assertEquals(26,f.ageMonths)
        assertNull(f.copy(equipment=f.equipment.copy(firstFlight="2031-01-01")).ageMonths)
        assertNull(f.copy(equipment=Equipment()).ageMonths)
        assertEquals("1 month",ageString(1))
        assertEquals("0%",0.percentOf(2))
        assertEquals("—",0.percentOf(0))
    }
    @Test fun rankingSumsRecordedTimeAndPreservesDirection() {
        val a=flight("a","SEA","SFO",base,23)
        val b=flight("b","SFO","SEA",base+DAY,-13)
        val book=LogBook(listOf(a,b),0,end)
        assertEquals(2,book.topRoutes.size)
        assertEquals(250L,book.stats.minutes)
        assertEquals(210*MINUTE,book.airborne.sum())
        assertEquals(40*MINUTE,book.taxi.sum())
        assertEquals(250.0,book.flights.ranked(Measure.TIME){it.carrier}.single().value,.001)
        assertEquals(23.0,book.delayTotals.single().value,.001)
        assertEquals("25d 6h",gateTimeText(605*60+42L))
    }
    @Test fun invalidRunwayClocksDoNotTurnAnEntireTripIntoTaxiTime() {
        val a=flight("test","LAX","BOS",base)
        fun valid(key:String)=a.copy(id=key,
            dep=a.dep.copy(runway=Times(actual=base+17*MINUTE+5000L)),
            arr=a.arr.copy(runway=Times(actual=base+115*MINUTE+36000L)))
        val broken=a.copy(id="b",arr=a.arr.copy(runway=Times(actual=base+MINUTE)))
        val batch=LogBook(listOf(valid("aa"),valid("bb"),broken),0,end)
        assertEquals(3,batch.count)
        assertEquals(2,batch.airborne.size)
        assertEquals(197L,batch.airborne.sum()/MINUTE)
        assertEquals(42L,batch.taxi.sum()/MINUTE)
        val missing=a.copy(arr=a.arr.copy(gateTime=Times(a.end,estimate=a.end+10*MINUTE)))
        val estimated=LogBook(listOf(missing),0,end)
        assertEquals(10,estimated.stats.delayMinutes)
        assertEquals(1,estimated.delayed.size)
    }
    @Test fun compareRecordedClocksOnOneBasisBeforeUsingAnEstimate() {
        fun leg(k:Int,estimate:Int,land:Int):Flight {
            val a=flight("leg-$k","LAX","SEA",base+k*DAY)
            val gate=a.arr.gateTime.scheduled!!
            val runway=gate-40*MINUTE
            return a.copy(arr=a.arr.copy(gateTime=Times(gate,estimate=gate+estimate*MINUTE),
                runway=Times(runway,actual=runway+land*MINUTE)))
        }
        val a=leg(1,10,29)
        val b=leg(2,-13,0)
        val c=leg(3,41,-7).let{it.copy(arr=it.arr.copy(gateTime=it.arr.gateTime.copy(actual=it.originalEnd+6*MINUTE)))}
        assertEquals(29,a.arrivalDelta)
        assertEquals(0,b.arrivalDelta)
        assertEquals(6,c.arrivalDelta)
        assertEquals(10,a.arr.gateTime.delta)
        val book=LogBook(listOf(a,b,c),0,end)
        assertEquals(35L,book.netDelay)
        assertEquals(35,book.stats.delayMinutes)
        assertEquals(17,book.averageDelay)
        assertEquals(2,book.delayed.size)
        assertEquals(listOf(0,2,1,0,0,0,0),book.performance.map{it.second})
    }
    @Test fun reliabilityBinsIncludeExactQuarterHourThresholds() {
        val legs=listOf(-1,0,14,15,29,30,44,45,120).mapIndexed {i,m->flight("leg-$i","SEA","LAX",base+i*DAY,m)}
        assertEquals(listOf(1,2,2,2,2,0,0),LogBook(legs,0,end).performance.map{it.second})
    }
    @Test fun usesScheduledLengthForLongHaulAndScheduledConnectionForVisits() {
        val a=flight("origin","JFK","SEA",base).let {
            it.copy(arr=it.arr.copy(gateTime=Times(base+6*HOUR,actual=base+5*HOUR)))
        }
        val b=flight("transfer","SEA","YVR",base+10*HOUR).let {
            it.copy(dep=it.dep.copy(gateTime=Times(base+10*HOUR,actual=base+4*HOUR)))
        }
        val book=LogBook(listOf(a,b),0,end)
        assertEquals(1,book.longHaul)
        assertEquals(1,book.airports.first {it.label=="SEA"}.flights.size)
    }
    @Test fun mapsUseOneBasisAndTakeTheShortPathAcrossThePacific() {
        for(position in listOf(Point(-83.0,-179.9),Point(0.0,0.0),Point(45.0,179.0))) {
            val basis=Basis(position)
            assertEquals(0f,basis.forward.dot(basis.up),.00001f)
            assertEquals(0f,basis.forward.dot(basis.right),.00001f)
            assertEquals(1f,basis.fromScreen(0f,0f)!!.dot(basis.forward),.00001f)
            assertNull(basis.fromScreen(.92f,.92f))
        }
        val dateLine=greatCircle(Point(2.0,179.0),Point(2.0,-179.0),.5)
        assertEquals(180.0,kotlin.math.abs(dateLine.lon),.002)
        assertTrue(sunlight(LocalDate.of(2026,6,21).atTime(12,0).toInstant(ZoneOffset.UTC).toEpochMilli()).position().lat in 23.0..23.9)
    }
}
