package dev.airframe

import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AeroApiTest {
    @get:Rule val server=MockWebServer()
    private val source by lazy { AeroRouteClient(server.url("/aeroapi/")) }
    private val scheduled="2026-10-02T00:10:00Z"
    private val query=RouteQuery("SWA1542","BOS","DAL",Instant.parse(scheduled).toEpochMilli())
    private val key="fixture-only"
    private val id="SWA1542-1234567890-airline-0001"
    private val row="""{
        "ident_icao":"SWA1542","fa_flight_id":"$id","cancelled":false,"diverted":false,
        "position_only":false,"blocked":false,"actual_out":null,"actual_off":null,
        "origin":{"code_iata":"BOS"},"destination":{"code_iata":"DAL"},"scheduled_out":"$scheduled"
    }"""
    private val fix="""{"type":"Waypoint","latitude":41.7,"longitude":-72.5}"""
    private val second="""{"type":"VOR","latitude":40.9,"longitude":-74.2}"""
    private fun page(rows:String=row)="""{"num_pages":1,"links":null,"flights":[$rows]}"""
    private fun route(points:String="$fix,$second")="""{"fixes":[$points]}"""
    private fun reply(data:String)=server.enqueue(MockResponse().setBody(data))

    private suspend fun unavailable(flight:RouteQuery=query,credential:String=key) {
        try {
            source.fetch(flight,credential)
            fail("Expected a rejected lookup")
        } catch(e:PlanUnavailable) {
            assertFalse(e.hint.contains(key))
            assertNull(e.cause)
        }
    }

    @Test fun exactLegAcrossMidnightAndJustTwoIsolatedReads()=runBlocking {
        val other=row.replace("DAL","HOU").replace(id,"other-leg")
        reply(page("$other,$row"))
        reply(route())
        assertEquals(listOf(Point(41.7,-72.5),Point(40.9,-74.2)),source.fetch(query,key))
        assertEquals(2,server.requestCount)
        val first=server.takeRequest()
        val last=server.takeRequest()
        for(request in listOf(first,last)) {
            assertEquals("GET",request.method)
            assertEquals(0L,request.bodySize)
            assertEquals(key,request.getHeader("x-apikey"))
            assertNull(request.getHeader("Authorization"))
            assertNull(request.getHeader("Cookie"))
            assertFalse(request.path!!.contains(key))
        }
        val url=first.requestUrl!!
        assertEquals("/aeroapi/flights/SWA1542",url.encodedPath)
        assertEquals(4,url.querySize)
        assertEquals("designator",url.queryParameter("ident_type"))
        assertEquals("2026-10-01T23:10:00Z",url.queryParameter("start"))
        assertEquals("2026-10-02T01:10:00Z",url.queryParameter("end"))
        assertEquals("1",url.queryParameter("max_pages"))
        assertEquals("/aeroapi/flights/$id/route",last.path)
    }

    @Test fun rejectUnsafeInputsBeforeConnecting()=runBlocking {
        for(credential in listOf("","x\nheader","Bearer test","first.second.third","a".repeat(257)))
            unavailable(credential=credential)
        for(flight in listOf(query.copy(ident="SWA/1542"),query.copy(ident="WN1542"),
            query.copy(from="KBOS"),query.copy(to="BOS"),query.copy(scheduled=0)))
            unavailable(flight)
        assertEquals(0,server.requestCount)
    }

    @Test fun stopAfterOneReadIfIdentityOrStatusIsUncertain()=runBlocking {
        val pages=listOf(
            page(""), page("$row,$row"),page("$row,"+row.replace("DAL","AUS")),
            page(row.replace("SWA1542","UAL1542")), page(row.replace("BOS","JFK")),
            page(row.replace("DAL","DFW")),page(row.replace("00:10","00:11")),
            page(row.replace(scheduled,"yesterday")),page(row.replace(id,"../other")),
            page(row.replace("actual_out\":null","actual_out\":\"$scheduled\"")),
            page().replace("pages\":1","pages\":2"),
            page().replace("links\":null","links\":{\"next\":\"/next\"}"),
        ) + listOf("cancelled","diverted","blocked","position_only").map {
            page(row.replace("$it\":false","$it\":true"))
        }
        for((index,data) in pages.withIndex()) {
            reply(data)
            unavailable()
            assertEquals(index+1,server.requestCount)
        }
    }

    @Test fun neverBridgeMissingOrUnknownFixes()=runBlocking {
        for(data in listOf(
            route(""),"{}",route("$fix,null,$second"),
            route("$fix,"+fix.replace("Waypoint","UNKNOWN")+",$second"),
            route(fix.replace("41.7","null")),route(fix.replace("41.7","91")),
            route(fix.replace("-72.5","-181")),route(fix.replace("41.7","\"41.7\"")),
            route(List(257){ fix }.joinToString(","))
        )) {
            reply(page())
            reply(data)
            unavailable()
        }
    }

    @Test fun noRedirectRetryOrRawErrorDisclosure()=runBlocking {
        for(response in listOf(
            MockResponse().setResponseCode(302).setHeader("Location",server.url("/wrong")),
            MockResponse().setResponseCode(503).setHeader("Retry-After","0"),
            MockResponse().setResponseCode(403).setBody(key),
            MockResponse().setResponseCode(429),
            MockResponse().setBody("bad json $key"),
            MockResponse().setBody(" ".repeat(256*1024)+page()),
            MockResponse().setChunkedBody(" ".repeat(256*1024)+page(),8192)
        )) {
            val before=server.requestCount
            server.enqueue(response)
            unavailable()
            assertEquals(before+1,server.requestCount)
        }
    }

    @Test fun cancellingLookupDoesNotStartTheRouteRequest()=runBlocking {
        server.enqueue(MockResponse().setBody(page()).setHeadersDelay(250,TimeUnit.MILLISECONDS))
        val job=launch(start=CoroutineStart.UNDISPATCHED) { source.fetch(query,key) }
        assertNotNull(server.takeRequest(3,TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(1,server.requestCount)
    }
}
