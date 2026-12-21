package dev.airframe

import java.io.File
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

internal class CheckInTest {
    private val flightTime=Instant.parse("2026-12-18T15:00:00Z").toEpochMilli()
    private val index=CoreTest.shared
    private val depart=flightTime+4*HOUR
    private val input=File("src/main/assets/checkin.tsv")
    private val f=Flight("key","AA","3","American",
        Stop(index["JFK"]!!,Times(depart),checkInOpen=depart-DAY,checkInClose=depart-HOUR),
        Stop(index["LAX"]!!,Times(depart+6*HOUR)),ticket=Ticket(booking="MOCKCODE"))
    private val directory=CheckInDirectory(input.inputStream())

    @Test fun directoryUsesOnlyStaticHttpsDestinations() {
        for(row in input.readLines()) {
            val line=row.split('\t')
            val target=directory.targets(f.copy(carrier=line.first()),emptyList()).single()
            assertEquals("https://"+line[3],target.address)
            assertFalse(target.address.contains("MOCKCODE"))
            assertFalse(target.address.contains("JFK"))
        }
        assertEquals(input.readLines().size,input.readLines().map{it.substringBefore('\t')}.toSet().size)
        val options=directory.targets(f.copy(operatingCode="BA 975"),emptyList())
        assertEquals(listOf("BA","AA"),options.map{it.airline})
        assertEquals(listOf(CheckInPage.START,CheckInPage.TRIP),options.map{it.page})
        assertEquals(1,directory.targets(f.copy(operatingCode="AA 345"),emptyList()).size)
    }
    @Test fun unknownOperatorsCanOnlyOfferTheAirlineHomePage() {
        val local=f.copy(carrierId="id",carrier="T1")
        fun site(website:String)=directory.targets(local,listOf(Carrier("id","T1","Sample",website=website)))
        val link=site("www.airline.example/flights?name=reserved").single()
        assertEquals(CheckInPage.SITE,link.page)
        assertEquals("https://www.airline.example/",link.address)
        for(text in listOf("tel:555","javascript:alert(1)","intent://fake","http://127.0.0.1:8111",
            "https://one.example@another.test/","https://local","https://test.local",
            "bad host",".","https://10.0.0.1","https://a.test:8443")) assertTrue(text,site(text).isEmpty())
    }
    @Test fun exactBoundariesAndNoProjectedExtension() {
        assertEquals(CheckInState.EARLY,f.checkInWindow(depart-DAY-1)?.state)
        assertEquals(CheckInState.OPEN,f.checkInWindow(depart-DAY)?.state)
        assertEquals(CheckInState.ENDED,f.checkInWindow(depart-HOUR)?.state)
        assertNull(f.checkInWindow(depart))
        val delayed=f.copy(dep=f.dep.copy(gateTime=Times(depart,estimate=depart+HOUR)))
        assertEquals(depart-HOUR,delayed.checkInWindow(depart)?.highlight)
        assertEquals(CheckInState.ENDED,delayed.checkInWindow(depart)?.state)
        val partial=f.copy(dep=f.dep.copy(checkInOpen=null))
        assertEquals(CheckInState.DEADLINE,partial.checkInWindow(flightTime)?.state)
        val none=f.copy(dep=f.dep.copy(checkInOpen=null,checkInClose=null))
        assertNull(none.checkInWindow(flightTime)?.highlight)
        val invalid=f.copy(dep=f.dep.copy(checkInOpen=depart-1))
        assertEquals(CheckInState.UNKNOWN,invalid.checkInWindow(flightTime)?.state)
        for(row in listOf(f.copy(cancelled=true),f.copy(mine=false),f.copy(sharedTraveler=true),
            f.copy(dep=f.dep.copy(gateTime=Times(depart,actual=flightTime))),f.copy(random=true)))
            assertNull(row.checkInWindow(flightTime))
    }
}
