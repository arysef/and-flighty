package dev.airframe

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class RegionalTrackTest {
    private val now=1_790_000_000_000L
    private fun fix(lon:Double,time:Long=now,track:Double?=null)=
        PlaneFix(Point(32.0,lon),time,422.0,14800,track)
    private val previous=fix(179.95,now-MINUTE)
    private val current=fix(-179.95)
    private val recent=Observations(listOf(previous,current))

    @Test fun courseUsesRecentNearbyMovementOrRemainsUnknown() {
        assertEquals(90f,current.flightDirection(recent)!!,.001f)
        val west=Observations(listOf(current.copy(time=now-MINUTE),previous.copy(time=now)))
        assertEquals(270f,west.samples.last().flightDirection(west)!!,.001f)
        assertEquals(239f,current.copy(track=239.0).flightDirection(recent)!!,0f)
        assertNull(current.flightDirection(Observations(listOf(current))))
        assertNull(current.flightDirection(Observations(listOf(previous.copy(time=now-OBSERVATION_GAP-1)))))
        assertNull(current.flightDirection(Observations(listOf(fix(-179.950002,now-MINUTE)))))
        assertEquals(361f,nearestCourse(359f,1f),.001f)
        assertEquals(-1f,nearestCourse(1f,359f),.001f)
        assertEquals(-361f,nearestCourse(-359f,359f),.001f)
    }

    @Test fun onlyDrawTheDateLineCrossingOnItsOwnSideOfTheGlobe() {
        val center=current.point.mercator()
        val line=RegionalTrack(recent, Point(32.0,179.0),center)
        assertEquals(1,line.legs.size)
        val leg=line.legs.single()
        assertTrue(leg.measured)
        assertEquals(0.0,leg.start.x,.01)
        assertTrue(abs(leg.end.x)<11500)
        assertTrue(line.lead.size in 3..10)
        assertTrue(RegionalTrack(recent,null,Point(32.0,0.0).mercator()).legs.isEmpty())
    }

    @Test fun missingSamplesAreDashedAndConfinedToTheRegionalSquare() {
        val older=previous.copy(time=now-OBSERVATION_GAP-1)
        val line=RegionalTrack(Observations(listOf(older,current)),null,current.point.mercator())
        assertFalse(line.legs.single().measured)
        assertTrue(line.lead.isEmpty() && line.ahead.isEmpty())
        val lost=RegionalTrack(Observations(listOf(older,fix(-173.0))),null,current.point.mercator())
        assertTrue(lost.legs.size>1 && lost.legs.none{it.measured})
        assertEquals(REGIONAL_SIDE*.5,lost.legs.first().start.x,.001)
        assertEquals(older.point.mercator().relativeTo(current.point.mercator()),lost.legs.last().end)
        val empty=RegionalTrack(Observations(),previous.point,current.point.mercator(),current.point)
        assertTrue(empty.legs.isEmpty() && empty.lead.isEmpty() && empty.ahead.isEmpty())
    }

    @Test fun longHistoryKeepsEveryNearbyFixAndConnectsTheTrueEndpoints() {
        val day=Observations(List(1440){i->fix(-75.8+i*.001,now+i*MINUTE)})
        val center=Point(32.0,-75.0).mercator()
        val origin=Point(32.0,-75.95)
        val destination=Point(32.0,-74.1)
        val line=RegionalTrack(day,origin,center,destination)
        assertEquals(1439,line.legs.size)
        assertTrue(line.legs.all{it.measured})
        assertEquals(day.samples.first().point.mercator().relativeTo(center),line.lead.first())
        assertEquals(origin.mercator().relativeTo(center),line.lead.last())
        assertEquals(day.samples.last().point.mercator().relativeTo(center),line.ahead.first())
        assertEquals(destination.mercator().relativeTo(center),line.ahead.last())
    }

    @Test fun greatCircleCrossesTheTileEvenWhenBothFixesAreOutside() {
        val west=fix(-85.0,now-2*HOUR)
        val east=fix(-65.0)
        val center=Point(32.0,-75.0).mercator()
        val line=RegionalTrack(Observations(listOf(west,east)),null,center)
        assertTrue(line.legs.size>2 && line.legs.none{it.measured})
        assertEquals(REGIONAL_SIDE*.5,line.legs.first().start.x,.001)
        assertEquals(-REGIONAL_SIDE*.5,line.legs.last().end.x,.001)
        assertTrue("The path should bow north",line.legs.all{it.start.y>10000})
        assertTrue(line.legs.zipWithNext().all{(a,b)->a.end==b.start})
    }

    @Test fun dashedPathsCrossTheDateLineOnlyNearTheAircraft() {
        val one=Observations(listOf(current))
        val to=Point(32.0,169.0)
        val nearby=RegionalTrack(one,previous.point,current.point.mercator(),to)
        assertEquals(WorldPoint(0.0,0.0),nearby.ahead.first())
        assertTrue(nearby.ahead.size>2)
        assertEquals(-REGIONAL_SIDE*.5,nearby.ahead.last().x,.001)
        val remote=RegionalTrack(one,previous.point,Point(32.0,0.0).mercator(),to)
        assertTrue(remote.lead.isEmpty() && remote.ahead.isEmpty())
        val missing=RegionalTrack(Observations(listOf(previous.copy(time=now-HOUR),current)),null,Point(32.0,0.0).mercator())
        assertTrue(missing.legs.isEmpty())
    }
}
