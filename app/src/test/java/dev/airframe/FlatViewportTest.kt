package dev.airframe

import org.junit.Test
import org.junit.Assert.*

class FlatViewportTest {
    @Test fun landscapeMarkersClearTheToolbarAndSystemButtonsOnEitherSide() {
        for(rtl in listOf(false,true))for(right in listOf(0f,48f)) {
            val left=48f-right
            val map=FlatViewport(780f,193f,24f,home=true,sample=true,
                sides=MapSides(left,right,across=true,rtl=rtl))
            val x=if(rtl)left+118f else 780f-right-118f
            assertTrue(map.blocked(x,56f,8f,6f))
            assertFalse(map.blocked(x,109f,8f,6f))
            assertTrue(map.blocked(if(left>0f)19f else 758f,137f,8f,6f))
            val badge=map.station(x,74f)
            assertNotNull(badge)
            assertTrue(badge!!.top>=82f)
        }
    }

    @Test fun crowdedFriendsChartRetainsBothEndpointCodesAndAPortrait(){
        val v=FlatViewport(360f,171f,24f,home=true,sample=true,font=1.32f,portraits=true)
        val x=v.leftMargin
        val y=132f
        v.occupy(x-4,y-3,x+4,y+3)
        assertNotNull(v.station(x,y))
        assertNotNull(v.station(276f,118f))
        val badge=v.portrait(x,y,-1,emptyList()){_,_->false}
        assertNotNull(badge)
    }

    @Test fun compactFlightLabelsAvoidBothTheSourceAndTheRouteSwitch() {
        val v=FlatViewport(360f,205f,24f,detail=true,position=true,font=1.32f)
        val start=v.station(276f,68f)!!
        val end=v.station(47f,111f)!!
        assertTrue(start.right<303f)
        assertTrue(start.bottom<135f)
        assertTrue(end.bottom<152f)
        assertFalse(start.overlaps(end))
    }

    @Test fun smallHomeHasRoomBetweenTheBadgesForALongRoute() {
        val v=FlatViewport(360f,171f,24f,home=true,sample=true,position=true,font=1.32f)
        for(i in 0..24) {
            val x=115f+i*4.9f
            val y=104f-i*.85f
            v.occupy(x-4f,y-3f,x+4f,y+3f)
        }
        val east=v.station(232f,83.6f)!!
        val west=v.station(115f,104f)!!
        assertTrue(east.right<303f)
        assertTrue(west.bottom<119f)
        assertTrue(west.top>77f)
        assertFalse(east.overlaps(west))
        assertTrue(v.centerY in 87f..105f)
    }

    @Test fun panningCannotStrandLabelsAlongTheWrongEdge(){
        val v=FlatViewport(360f,764f,28f,full=true,position=true,navbar=24f)
        assertNull(v.station(-1f,205f))
        assertNull(v.station(361f,205f))
        assertNull(v.station(170f,-2f))
        assertNull(v.station(170f,680f))
        val x=v.station(8f,252f,32f)!!
        val y=v.station(350f,280f,32f)!!
        assertTrue(x.left>0)
        assertTrue(y.right<360f)
        assertFalse(v.blocked(174f,308f,32f,12f))
    }
}
