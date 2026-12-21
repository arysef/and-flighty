package dev.airframe

import com.google.protobuf.Timestamp
import dev.airframe.wire.Wire.*
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class PassportIdentityTest {
    private val airport=CoreTest.shared
    private val t=Instant.parse("2025-06-05T05:31:00Z").toEpochMilli()
    private val today=Instant.parse("2026-02-01T06:00:00Z").toEpochMilli()
    private val zone=ZoneId.of("America/Los_Angeles")
    private val day=LocalDate.of(2026,1,31)
    private fun flight(a:String,b:String,h:Int):Flight {
        val dep=t+h*HOUR
        return Flight("x$h","ZZ","123","Carrier",Stop(airport[a]!!,Times(dep)),
            Stop(airport[b]!!,Times(dep+2*HOUR)),user="owner")
    }

    @Test fun anIntermediateHubDoesNotBecomeHomeOnThePrintedPage() {
        val legs=listOf(flight("SEA","DEN",0),flight("DEN","AUS",3),flight("AUS","DEN",57),
            flight("DEN","SEA",62),flight("SEA","DEN",120),flight("DEN","ORD",123),
            flight("ORD","DEN",173),flight("DEN","LAX",176))
        val book=LogBook(legs.reversed(),0,today)
        assertEquals("DEN",book.airports.first().label)
        assertEquals("SEA",book.homeCode)
        assertEquals("SEA",passportBase(listOf(flight("SEA","LAX",1),flight("LAX","SEA",7))))
        assertEquals("AUS",passportBase(listOf(flight("AUS","JFK",0))))
        assertNull(passportBase(emptyList()))
        val end=flight("SEA","LAX",4).copy(divertedTo=airport["SFO"])
        assertTrue(listOf(end,flight("SFO","PHX",9)).shortTransfer(0))
        assertFalse(listOf(end,flight("SFO","PHX",20)).shortTransfer(0))
        assertFalse(listOf(end,flight("SFO","PHX",9).copy(user="guest")).shortTransfer(0))
    }

    private fun user(id:String,at:Long,removed:Boolean=false)=SyncResponseData.newBuilder()
        .setRemoteUser(RemoteUser.newBuilder().setId(id)
            .setCreated(Timestamp.newBuilder().setSeconds(at/1000)).apply{
                if(removed)setDeleted(Timestamp.newBuilder().setSeconds(today/1000))
            }).build()

    @Test fun membershipUsesTheOwnerCreationDateAndOmitsInvalidOrMissingData() {
        fun read(vararg data:SyncResponseData)=FlightMapping.snapshot(data.toList(),"owner",airport,today)
        assertEquals(t,read(user("guest",t-DAY),user("owner",t)).memberSince)
        assertNull(read(user("guest",t-DAY)).memberSince)
        assertNull(read(user("owner",0L)).memberSince)
        assertNull(read(user("owner",today+HOUR)).memberSince)
        assertNull(read(user("owner",t),user("owner",t,true)).memberSince)
    }

    @Test fun sharedPrintAndOwnerPrintDoNotMixDatesOrNames() {
        val snapshot=Snapshot(accountId="owner",memberSince=t,displayName="Dani",friends=listOf(
            TravelFriend("guest","Blair","Blair Quinn",true,false)))
        val f=flight("SEA","SFO",12)
        val guest=f.copy(mine=false,user="guest",sharedTraveler=true)
        val trips=listOf(f,guest)
        val own=LogBook(trips,0,today)
        val stamp=own.identity(snapshot,day,zone)
        assertTrue(stamp.stamp.contains("DANI<<MEMBER04JUN25"))
        assertTrue(stamp.spoken.contains("Member since June 4, 2025"))
        assertTrue(stamp.issue.startsWith("ISSUED31JAN26SEA"))
        assertFalse(own.identity(snapshot.copy(memberSince=null),day,zone).stamp.contains("MEMBER"))
        val other=LogBook(trips,0,today,"guest").identity(snapshot,day,zone)
        assertTrue(other.stamp.contains("BLAIR"))
        assertFalse(other.stamp.contains("DANI"))
        assertFalse(other.stamp.contains("MEMBER"))
        assertFalse(other.spoken.contains("Member since"))
    }
}
