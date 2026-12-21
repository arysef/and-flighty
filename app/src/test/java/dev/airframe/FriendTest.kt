package dev.airframe

import dev.airframe.wire.Wire.*
import org.junit.Assert.*
import org.junit.Test

class FriendTest {
    private val index=CoreTest.shared
    private val owner="mine"
    private val id="them"
    private val contact=TravelFriend(id,"Taylor","Taylor B.",true,true)
    private val own=Flight("flight","UA","100","Carrier",Stop(index["JFK"]!!,Times(4000L)),
        Stop(index["LHR"]!!,Times(9000L)),user=owner)
    private val theirs=own.copy(user=id,mine=false,owner=contact.first,sharedTraveler=true,recordId="share",archived=true)
    private val followed=own.copy(id="follow",user=owner,mine=false,owner="Following")
    @Test fun sharedHistoryAndAllFlightsNeverAlterThePersonalLog() {
        val lib=Library(cloud=Snapshot(flights=listOf(own,theirs,followed),accountId=owner,friends=listOf(contact)))
        assertEquals("Taylor",lib.travelFriends().single().first)
        assertEquals(listOf(followed),lib.friendsFlights("",false,false))
        assertEquals(listOf(own,followed),lib.friendsFlights("",true,false))
        assertEquals(emptyList<Flight>(),lib.friendsFlights(id,true,false))
        assertEquals(listOf(own),lib.friendsFlights(id,true,true))
        val time=30*HOUR
        val shared=LogBook(lib.visible,0,time,id)
        assertEquals(listOf(theirs),shared.flights)
        assertFalse(shared.flights.single().mine)
        assertEquals(1,shared.stats.flights)
        assertEquals(1,LogBook(lib.visible,0,time).count)
    }
    @Test fun friendOrderBelongsOnlyToThisProfileAndReconcilesMembership(){
        val alpha=contact.copy(id="a",first="Alex",name="Alex A.")
        val beta=contact.copy(id="b",first="Bea",name="Bea B.")
        val second=contact.copy(id="c",first="Taylor",name="Taylor C.")
        val set=listOf(beta,second,contact,alpha)
        val lib=Library(Snapshot(accountId=owner,friends=set))
        val start=lib.travelFriends().map{it.id}
        assertEquals(listOf("a","b",id,"c"),start)
        val draft=start.moveFriend("c",0).moveFriend(id,1)
        assertEquals(listOf("c",id,"a","b"),draft)
        assertSame(draft,draft.moveFriend("absent",0))
        assertSame(draft,draft.moveFriend("a",-1))
        assertSame(lib,lib.reorderFriends("changed",draft))
        val changed=lib.reorderFriends(owner,draft+listOf("missing",id))
        assertEquals(draft,changed.travelFriends().map{it.id})
        assertEquals(draft,changed.friendOrder)
        assertEquals(emptyList<String>(),changed.clearAccount().friendOrder)
        assertEquals(start,changed.reorderFriends(owner,emptyList()).travelFriends().map{it.id})
        val next=changed.merge(changed.cloud.copy(friends=listOf(beta,second,alpha.copy(first="Zoe"),contact.copy(id="new"))))
        assertEquals(listOf("c","a","b"),next.friendOrder)
        assertEquals(listOf("c","a","b","new"),next.travelFriends().map{it.id})
        val hidden=changed.copy(cloud=changed.cloud.copy(friends=set-contact+contact.copy(incomingHidden=true)))
        assertFalse(id in hidden.reorderFriends(owner,draft).friendOrder)
        assertTrue(changed.pendingChanges.isEmpty())
    }
    @Test fun relationsHaveSeparatePrivacyDirectionsAndProfileFallbacks() {
        val a=RemoteConnectedFriendRelationship.newBuilder().setSenderUserId(id).setReceiverUserId(owner)
            .setSenderProfile(RemoteProfile.newBuilder().setId(id).setFullName("Taylor B."))
            .setReceiverFirstName("Morgan").setDelegatesAccess(true)
        val b=RemoteConnectedFriendRelationship.newBuilder().setSenderUserId(owner).setReceiverUserId(id)
            .setSenderHidingFlights(true)
        fun source(r:RemoteConnectedFriendRelationship.Builder)=SyncResponseData.newBuilder()
            .setRemoteConnectedFriendRelationship(r).build()
        val first=FlightMapping.snapshot(listOf(source(a),source(b)),owner,index,30*HOUR)
        assertEquals("M",first.initial)
        val person=first.friends.single()
        assertTrue(person.accessible)
        assertTrue(person.incomingManaging)
        assertFalse(person.outgoingManaging)
        assertTrue(person.outgoingHidden)
        assertEquals("Taylor",person.first)
        val second=FlightMapping.snapshot(listOf(source(a.setSenderHidingFlights(true)),source(b)),owner,index,30*HOUR)
        assertFalse(second.friends.single().accessible)
        val last=FlightMapping.snapshot(listOf(source(b)),owner,index,30*HOUR)
        assertFalse(last.friends.single().receives)
    }
}
