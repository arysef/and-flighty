package dev.airframe

import com.google.protobuf.Timestamp
import dev.airframe.wire.Wire.*
import org.junit.Assert.*
import org.junit.Test

class AirportDirectoryTest {
    private val index=CoreTest.shared
    private val time=1_797_665_116_000L
    private fun record(id:String,icao:String,iata:String="",deleted:Boolean=false):SyncResponseData {
        val port=RemoteAirport.newBuilder().setId(id).setIcao(icao).setIata(iata)
        if(icao=="ZQYW")port.setName("Test Range").setCity("Sampletown").setTimezone("Europe/Amsterdam")
            .setCountryCode("NL").setLocation(RemoteLocation.newBuilder().setLatitude(52.45).setLongitude(4.5))
        if(deleted)port.setDeleted(Timestamp.newBuilder().setSeconds(time/1000))
        return SyncResponseData.newBuilder().setRemoteAirport(port).build()
    }
    private fun snapshot(vararg rows:SyncResponseData)=FlightMapping.snapshot(rows.toList(),"me",index,time)

    @Test fun regionalFieldsRemainUsefulWithoutAnAccountId() {
        val egelsbach=checkNotNull(index["edfe"])
        assertEquals("Europe/Berlin",egelsbach.zoneName)
        assertTrue(egelsbach.canCheckWeather())
        assertEquals("EDFE",index.search("egelsbach").first().code)
        assertTrue(index.search("Schonhagen").any{it.code=="EDAZ"})
        assertEquals("GB",index["EGTR"]!!.country)
        assertFalse(index["EGLM"]!!.canCheckWeather())
        val airstrips=RunwayIndex{java.io.File("src/main/assets/"+it).inputStream()}
        assertEquals(2,airstrips.forAirport(egelsbach).size)
        val cloud=snapshot(record("london","EGLL","LHR"),record("frankfurt","EDDF","FRA"))
        val lib=Library(cloud)
        assertTrue(lib.deviceAirport("EDFE"))
        assertFalse(lib.deviceAirport("FRA"))
        val search=SearchCatalog(cloud,index)
        assertTrue(search.supportsRoute(search.detect("EGLL EDDF")!!))
        assertFalse(search.supportsRoute(search.detect("LHR EDFE")!!))
    }

    @Test fun fourLetterIdentifiersWorkOnTheirOwnAndAsAliases() {
        val snapshot=snapshot(record("only","ZQYW"),record("new-york","KJFK"),record("london","EGLL","LHR"))
        assertEquals(mapOf("ZQYW" to "only","JFK" to "new-york","LHR" to "london"),snapshot.airportIds)
        assertEquals(setOf("ZQYW"),snapshot.additionalAirports.keys)
        val directory=index.supplemented(snapshot.additionalAirports)
        assertEquals(index.size+1,directory.size)
        assertEquals("JFK",directory["kjfk"]!!.code)
        assertEquals("ZQYW",directory.search("Sampletown").first().code)
        val dest=directory["zqyw"]!!
        assertEquals("Europe/Amsterdam",dest.zoneName)
        val restored=FlightMapping.from(snapshot,index).port(RemoteAirport.getDefaultInstance(),"only")
        assertEquals(dest,restored)
        val search=SearchCatalog(snapshot,directory)
        assertEquals(Lookup.Route("JFK","LHR"),search.detect("KJFK to EGLL"))
        assertEquals(Lookup.Route("JFK","ZQYW"),search.detect("JFK → ZQYW"))
        assertEquals(Lookup.Route("ZQYW","LHR"),search.detect("ZQYW EGLL"))
        assertNull(search.detect("KJFK JFK"))
        val request=Library(snapshot).airportChange("ZQYW",0).airportEdits.single().prepare(snapshot,time)!!
        assertEquals("only",request.changesList.single().createFavoriteAirportAction.airportId)
        assertNull(index["ZQYW"])
    }

    @Test fun noOpaqueCodeNoWrongTargetAndNoResurrection() {
        val snapshot=snapshot(record("one","ZQYW"),record("two","ZQYW"),record("bad","-..-"),
            record("deleted","ZQYY"),record("deleted","ZQYY",deleted=true),record("empty",""))
        assertTrue(snapshot.additionalAirports.isEmpty())
        assertTrue(snapshot.airportIds.isEmpty())
        assertNull(index["INVALID"])
    }
}
