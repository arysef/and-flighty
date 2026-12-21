package dev.airframe

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class MapTravellerTest {
    private val index=CoreTest.shared
    private val t=500L*DAY
    private val owner="owner"
    private val friend=TravelFriend("guest","Zoe","Zoe F.",true,true)
    private val second=TravelFriend("other","Leo","Leo P.",true,false)
    private val mine=Flight("123","UA","123","Carrier",Stop(index["SFO"]!!,Times(t+HOUR)),
        Stop(index["JFK"]!!,Times(t+7*HOUR)),user=owner)
    private val sharing=mine.copy(mine=false,user=friend.id,owner=friend.first,sharedTraveler=true)
    private val followed=mine.copy(mine=false,user=owner,owner="Following",id="followed")
    private val also=sharing.copy(user=second.id,owner=second.first)
    private val hidden=friend.copy(incomingHidden=true)
    private fun library(rows:List<Flight>,people:List<TravelFriend> = listOf(friend,second))=
        Library(Snapshot(flights=rows,accountId=owner,friends=people,initial="J"))

    @Test fun stationaryTapFollowsItsOriginalPortraitWhileTheCameraSettles(){
        val rows=listOf(sharing,also)
        val (a,b)=library(rows).mapTravellers(rows,false,t)
        assertTrue(a.acceptsRelease(null,true,2f,8f))
        assertTrue(a.acceptsRelease(b,true,0f,8f))
        assertFalse(a.acceptsRelease(b,true,9f,8f))
        assertFalse(a.acceptsRelease(null,false,1f,8f))
        assertFalse(a.acceptsRelease(a,false,1f,8f))
    }

    @Test fun consentIdentityAndCurrentOwnershipControlJumpTargets() {
        val flights=listOf(mine,sharing,also,followed)
        val lib=library(flights)
        val all=lib.mapTravellers(flights,true,t)
        assertEquals(listOf("mine",friend.id,second.id),all.map{it.filter})
        assertEquals(listOf(owner,friend.id,second.id),all.map{it.portrait})
        assertEquals(listOf("J","Z","L"),all.map{it.initial})
        assertEquals(listOf(friend.id,second.id),lib.mapTravellers(flights,false,t).map{it.filter})
        assertEquals("Show Zoe F.’s flights, SFO to JFK",all[1].action)
        val target=TravellerTarget(owner,sharing.key)
        assertEquals(all[1],lib.resolveTraveller(target,false,t))
        assertNull(lib.resolveTraveller(target.copy(account="next-account"),true,t))
        assertNull(library(flights,listOf(hidden)).resolveTraveller(target,true,t))
        assertNull(library(flights,listOf(friend.copy(receives=false))).resolveTraveller(target,true,t))
        assertNull(library(flights,listOf(second)).resolveTraveller(target,true,t))
        assertNull(library(flights-sharing).resolveTraveller(target,true,t))
        assertNull(library(listOf(sharing.copy(sharedTraveler=false))).resolveTraveller(target,true,t))
        assertNull(lib.resolveTraveller(TravellerTarget(owner,mine.key),false,t))
        assertNull(lib.resolveTraveller(TravellerTarget(owner,followed.key),true,t))
    }

    @Test fun useTheLatestAirportAndRejectWithdrawnAndCompletedRoutes() {
        val target=TravellerTarget(owner,sharing.key)
        val diverted=sharing.copy(divertedTo=index["BOS"],arr=sharing.arr.copy(runway=Times(t,actual=t)))
        assertEquals(sharing.from.pos,library(listOf(sharing)).resolveTraveller(target,false,t)!!.anchor)
        assertEquals(diverted.destination.pos,library(listOf(diverted)).resolveTraveller(target,false,t)!!.anchor)
        assertNull(library(listOf(sharing.copy(cancelled=true))).resolveTraveller(target,false,t))
        assertNull(library(listOf(sharing.copy(archived=true))).resolveTraveller(target,false,t))
        val past=sharing.copy(arr=sharing.arr.copy(gateTime=Times(t-3*HOUR,actual=t-3*HOUR)))
        assertNull(library(listOf(past)).resolveTraveller(target,false,t+DAY))
    }

    @Test fun reserveSpaceForTheNextPersonEvenWithACrowdedPersonalSchedule() {
        val busy=(0..7).map{mine.copy(id="trip$it")}
        val flights=busy+listOf(sharing,followed,also)
        assertEquals(listOf(busy.first(),sharing,followed,also),friendsMapRoutes(flights,""))
        assertEquals(sharing,friendsMapRoutes(busy+sharing,friend.id).first())
        assertEquals(1,library(busy).mapTravellers(busy,true,t).size)
        val local=mine.copy(user="local")
        assertEquals(owner,Library(Snapshot(accountId=owner),listOf(local)).mapTravellers(listOf(local),true,t).single().portrait)
    }

    @Test fun sharedAirportKeepsFourDistinctTargetsAndAvoidsAnObstruction() {
        val map=FlatViewport(380f,262f,26f,home=true)
        val slots=mutableListOf<PortraitSlot>()
        repeat(4) {
            val next=map.portrait(140f,128f,-1,slots){_,_->false}!!
            assertTrue(slots.none{it.distanceSquared(next.x,next.y)<41f*41f})
            slots+=next
        }
        val prev=slots[1]
        val moved=map.portrait(150f,143f,prev.direction,emptyList()){_,_->false}!!
        assertEquals(prev.direction,moved.direction)
        assertEquals(10f,moved.x-prev.x,.001f)
        assertEquals(15f,moved.y-prev.y,.001f)
        val avoid=map.portrait(150f,143f,prev.direction,emptyList()){x,y->abs(x-moved.x)<4 && abs(y-moved.y)<4}!!
        assertNotEquals(prev.direction,avoid.direction)
        assertNull(map.portrait(-1f,120f,0,slots){_,_->false})
        assertNull(map.portrait(70f,5f,0,slots){_,_->false})
        assertNull(map.portrait(140f,128f,0,slots){_,_->true})
        assertNull(map.portrait(Float.NaN,128f,0,slots){_,_->false})
    }
}
