package dev.airframe

import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class TrafficRoutesTest {
    companion object {
        private val routes by lazy {
            TrafficRoutes(ByteBuffer.wrap(File("src/main/assets/routes.afr").readBytes()))
        }
    }
    private val carriers=listOf(Carrier("a","AA","American","AAL"),Carrier("u","UA","United","UAL"))
    private val ports=CoreTest.shared

    @Test fun packedLabelsAreExactSingleLegs() {
        assertEquals("JFK" to "LAX",routes.lookup("AAL3"))
        assertEquals("FLL" to "EWR",routes.lookup("UAL1309"))
        assertEquals("MIA" to "LGA",routes.lookup("DAL1998"))
        assertEquals("DUB" to "JFK",routes.lookup("EIN105"))
        assertEquals("SFO" to "SIN",routes.lookup("UAL1"))
        assertEquals("DXB" to "LAX",routes.lookup("UAE215"))
        assertNull(routes.lookup("DAL1538"))
        assertNull(routes.lookup("123"))
        assertNull(routes.lookup("AA3"))
        assertNull(routes.lookup("AAL3X99Y"))
        assertNull(routes.lookup("AAla"))
        assertThrows(IllegalArgumentException::class.java){TrafficRoutes(ByteBuffer.allocate(21))}
    }

    @Test fun hintsRequireTrackAgreementAnAirlineAndBothAirports() {
        val fix=PlaneFix(Point(40.23,-74.65),1000L,240.0,15900,27.0)
        val target=TrafficPoint("UAL1309","A321",fix,false)
        fun match(row:TrafficPoint)=routes.candidates(listOf(row),carriers,ports)[row.call]
        assertEquals(TrafficJourney("FLL","EWR","UA",likely=true),match(target))
        assertNull(match(target.copy(ground=true)))
        assertNull(match(target.copy(fix=fix.copy(point=Point(41.0,-88.0)))))
        assertNull(match(target.copy(fix=fix.copy(track=209.0))))
        assertNull(match(target.copy(fix=fix.copy(track=null))))
        assertNull(match(target.copy(call="DAL1998")))
        assertNull(match(target.copy(journey=TrafficJourney("JFK","BOS","UA"))))
        assertTrue(routes.candidates(listOf(target),carriers,AirportIndex(emptyMap())).isEmpty())
        assertTrue(routes.candidates(listOf(target),carriers+Carrier("v","YX","Example","UAL"),ports).isEmpty())
    }

    @Test fun aDateLineRouteCanStillHaveDirectionAgreement() {
        val start=ports["SFO"]!!.pos!!
        val end=ports["SIN"]!!.pos!!
        val pt=greatCircle(start,end,.27)
        val fix=PlaneFix(pt,1000L,485.0,35000,283.0)
        val plane=TrafficPoint("UAL1","B789",fix,false)
        assertEquals("SFO–SIN",routes.candidates(listOf(plane),carriers,ports)["UAL1"]?.label)
    }

    @Test fun gateFallbackNeverEmbedsTheTripOrInventsALocation() {
        val airport=ports["LAX"]!!
        assertTrue(airport.terminalMap("T4")!!.endsWith("terminal4"))
        assertEquals(airport.terminalMap("4"),airport.terminalMap("Terminal 4"))
        assertEquals("https://www.flylax.com/map",airport.terminalMap("4?other"))
        assertNull(airport.copy(code="ZZZ").terminalMap("T4"))
    }
}
