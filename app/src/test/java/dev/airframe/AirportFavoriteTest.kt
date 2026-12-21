package dev.airframe

import dev.airframe.wire.Wire.*
import org.junit.Test
import org.junit.Assert.*

class AirportFavoriteTest {
    private val fresh=Snapshot(accountId="me",airportIds=mapOf("JFK" to "airport"))
    private val item=AirportFavorite("JFK","airport","record",0,1L)
    private val saved=fresh.copy(stars=mapOf("JFK" to item))
    @Test fun togglingOffBeforeNetworkAccessCancelsTheDraft() {
        val lib=Library(fresh).airportChange("JFK",1)
        assertEquals(listOf("JFK"),lib.starred)
        assertTrue(lib.cloud.stars.isEmpty())
        val packet=lib.airportEdits.single().prepare(fresh,1234)!!.changesList.single()
        assertTrue(packet.hasCreateFavoriteAirportAction())
        assertEquals("airport",packet.createFavoriteAirportAction.airportId)
        assertEquals(1,packet.createFavoriteAirportAction.notifications)
        val canceled=lib.airportChange("JFK",null)
        assertFalse(canceled.hasWrites())
        assertTrue(canceled.starred.isEmpty())
        assertFalse(Library(saved).airportChange("JFK",null).airportChange("JFK",0).hasWrites())
    }
    @Test fun updatesAndDeletesOnlyMatchTheRightAirportAndOwner() {
        val update=Library(saved).airportChange("JFK",1)
        val entry=update.airportEdits.single()
        assertFalse(entry.satisfied(saved))
        assertTrue(entry.prepare(saved,10)!!.changesList.single().hasUpdateFavoriteAirportAction())
        val response=saved.copy(stars=mapOf("JFK" to item.copy(notifications=1)))
        assertTrue(update.merge(response).airportEdits.isEmpty())
        val deletion=Library(saved).airportChange("JFK",null).airportEdits.single()
        assertTrue(deletion.prepare(saved,100)!!.changesList.single().hasDeleteFavoriteAirportAction())
        assertNull(deletion.prepare(fresh,100))
        for(s in listOf(response,saved.copy(skipped=1),saved.copy(accountId="friend"),
            saved.copy(airportIds=mapOf("JFK" to "other")),saved.copy(stars=mapOf("JFK" to item.copy(updated=2L))))) {
            assertThrows(AccessProblem::class.java){deletion.prepare(s,200)}
        }
        assertThrows(AccessProblem::class.java){entry.copy(attempted=true).prepare(saved,123)}
    }
    @Test fun deletionMarkerWinsRegardlessOfPageOrder() {
        val a=RemoteAirport.newBuilder().setIata("JFK").setId("airport")
        val one=RemoteFavoriteAirport.newBuilder().setAirport(a).setId("record").setUpdated(stamp(2000))
        val older=SyncResponseData.newBuilder().setRemoteFavoriteAirport(one).build()
        val newer=SyncResponseData.newBuilder().setRemoteFavoriteAirport(one.setDeleted(stamp(3000))).build()
        fun parse(vararg rows:SyncResponseData)=FlightMapping.snapshot(rows.toList(),"me",CoreTest.shared,5000L).stars
        assertEquals(0,parse(older)["JFK"]?.notifications)
        assertTrue(parse(older,newer).isEmpty())
        assertTrue(parse(newer,older).isEmpty())
    }
}
