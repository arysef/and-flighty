package dev.airframe

import org.junit.Assert.*
import org.junit.Test

class DriveTest {
    @Test fun optionalRouteOmitsAllPrivateFieldsAndRoundsCoordinates(){
        val a=PlanPlace(40.75482,-73.98311,"Example secret home",provider="private name")
        val b=PlanPlace(40.63993,-73.77869,"JFK")
        val request=StreetRouting.request(a,b)
        assertEquals("router.project-osrm.org",request.url.host)
        assertTrue(request.url.isHttps)
        assertEquals("/route/v1/driving/-73.983,40.755;-73.779,40.640",request.url.encodedPath)
        assertEquals(setOf("User-Agent"),request.headers.names())
        assertNull(request.body)
        assertFalse(request.url.toString().contains("private"))
        assertNull(StreetRouting.parse("""{"code":"NoRoute"}"""))
        val good="""{"code":"Ok","routes":[{"duration":1200.1,"distance":17000}],"waypoints":[{"distance":22},{"distance":921}]}"""
        assertEquals(25,StreetRouting.parse(good)?.minutes)
        assertNull(StreetRouting.parse(good.replace("921","2056")))
        assertNull(StreetRouting.parse(good.replace("1200.1","-1")))
        val place=CoreTest.shared.localize(a)
        assertEquals("America/New_York",place.zone)
        assertEquals("US",place.country)
    }
}
