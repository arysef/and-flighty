package dev.airframe

import org.junit.Assert.*
import org.junit.Test

class NetworkRouteTest {
    @Test fun wifiToMobileHandlesBothCallbackOrderings() {
        val route=NetworkRoute<Int>()
        route.available(10)
        assertEquals(PathChange.ONLINE,route.capabilities(10,true))
        route.available(11)
        assertEquals(PathChange.WAIT,route.lost(10))
        assertEquals(PathChange.WAIT,route.capabilities(10,false))
        assertEquals(PathChange.HANDOFF,route.capabilities(11,true))
        assertEquals(PathChange.WAIT,route.capabilities(11,true))
        assertEquals(PathChange.WAIT,route.lost(10))
        assertEquals(true,route.online)
        assertEquals(PathChange.OFFLINE,route.lost(11))
        route.available(12)
        assertEquals(PathChange.ONLINE,route.capabilities(12,true))
        route.available(13)
        assertEquals(PathChange.HANDOFF,route.capabilities(13,true))
        assertEquals(PathChange.WAIT,route.lost(12))
    }

    @Test fun captivePortalsNeedAUsablePathAndDuplicateCallbacksAreHarmless() {
        val route=NetworkRoute<String>()
        route.available("phone")
        assertEquals(PathChange.ONLINE,route.capabilities("phone",true))
        route.available("airport")
        assertEquals(PathChange.OFFLINE,route.capabilities("airport",false))
        assertEquals(false,route.online)
        assertEquals(PathChange.WAIT,route.capabilities("airport",false))
        assertEquals(PathChange.WAIT,route.capabilities("phone",true))
        assertEquals(PathChange.ONLINE,route.capabilities("airport",true))
        assertEquals(PathChange.WAIT,route.capabilities("airport",true))
    }
}
