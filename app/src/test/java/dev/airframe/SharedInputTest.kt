package dev.airframe

import dev.airframe.wire.Wire.*
import java.time.LocalDate
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

internal class SharedInputTest {
    private val day=LocalDate.of(2026,12,18)
    private val sample="https://live.flighty.app/fake-test"
    private fun read(s:String)=SharedInput.parse(s,day)
    @Test fun fourLetterRoutesKeepUnambiguousBoundaries() {
        assertEquals(listOf("KSEA EGLL"),read("KSEA→EGLL").codes)
        assertEquals(listOf("EDFE LHR"),read("edfe to LHR").codes)
        assertTrue(read("from-to gate-to-seat").empty)
        assertTrue(read("KSEA→ksea").empty)
    }
    @Test fun commonTimeAndAirportPairsAreNeverFlightNumbers() {
        val msg="AA 100 · Thu, Dec 10\nJFK 6:19 PM EST → LHR 6:16 AM GMT\nTerminal 3 · Gate AA 18\n$sample"
        val value=read(msg)
        assertEquals(listOf("AA100"),value.codes)
        assertEquals(day.minusDays(8),value.date)
        assertEquals("fake-test",value.live?.code)
        assertNull(value.invitation)
        val formatted=read("Flight U2 705, JFK 12:01 → LHR 5am. 24 December 2026. Reservation AS455")
        assertEquals(listOf("U2705"),formatted.codes)
        assertEquals("2026-12-24",formatted.date.toString())
        assertTrue(read("at 7 the meeting is in 30 minutes").empty)
        assertTrue(read("https://elsewhere.invalid/AA-100").empty)
        assertTrue(read("Gate BA 41. Seat AB 22. PNR AA 20").empty)
    }
    @Test fun sharedWebInputsAreDistinctAndScoped() {
        assertEquals("example-code",read("Join me on Flighty\nhttps://flighty.com/invite/example-code").invitation)
        for(text in listOf("http://live.flighty.app/fake-test","https://bad@live.flighty.app/fake-test",
            "https://flighty.com.evil.invalid/invite/test-link","$sample#track","$sample/subscribe","$sample?query=1","$sample%2fsubscribe",
            "https://flighty.com/flight/test-code","https://flighty.com/help/my-trips","https://live.flighty.app:9090/fake-test",
            "https://test.invalid/?next=$sample","https://live.flighty.app/x/../test-code","fake-test")) {
            val input=read(text)
            assertNull(text,input.live)
            assertNull(text,input.invitation)
        }
        assertNull(read("$sample\nhttps://live.flighty.app/another-link").live)
    }
    @Test fun unambiguousAndIncompleteMessagesAreReviewable() {
        assertEquals(listOf("AA100","BA5"),read("Flight AA100, BA5 or AA 100").codes)
        assertEquals(listOf("JFKSFO"),read("JFK → SFO tomorrow").codes)
        assertEquals(day.plusDays(1),read("JFK → SFO tomorrow").date)
        assertNull(read("BA281 on 12/11/2026").date)
        assertNull(read("AA100 on 2026-02-29").date)
        assertNull(read("AA100 from 2026-12-20 to 2026-12-21").date)
        val key=ShareInbox.offer(read("AF 034"))
        assertNull(ShareInbox.take("wrong-key"))
        assertEquals(listOf("AF034"),ShareInbox.take(key)?.codes)
        assertNull(ShareInbox.take(key))
    }
    @Test fun groupRequestsContainOnlyExistingPersonalLinks() {
        val a=Flight("trip-one","AA","100","Example",Stop(CoreTest.shared["JFK"]!!,Times(1000)),
            Stop(CoreTest.shared["LAX"]!!,Times(79000)),user="owner",recordId="member",
            ticket=Ticket(note="hidden",booking="ABC12"),sharingUrl=sample)
        val b=a.copy(id="two",recordId="other",sharingUrl="https://live.flighty.app/second")
        val s=Snapshot(accountId="owner",flights=listOf(a,b))
        val choice=LiveSelection("owner",s.flights)
        for(changed in listOf(b.copy(recordId="changed"),b.copy(archived=true),b.copy(sharedTraveler=true),
            b.copy(mine=false),b.copy(sharingUrl="https://live.flighty.app/updated"))){
            assertThrows(AccessProblem::class.java){choice.urls(s.copy(flights=listOf(a,changed)))}
        }
        for(legs in listOf(listOf(a),listOf(a,a),listOf(a,b.copy(user="friend")),
            listOf(a,b.copy(sharingUrl="https://other.invalid/fake")))){
            assertThrows(AccessProblem::class.java){LiveSelection("owner",legs).urls(s)}
        }
        MockWebServer().use{server->
            val api=FlightService(CoreTest.shared,server.url("/"),now={10000})
            val url="https://live.flighty.app/together"
            server.enqueue(MockResponse().setBody("""{"url":"$url"}"""))
            assertEquals(url,api.shareFlights("test-placeholder",s,choice))
            val request=server.takeRequest()
            assertEquals("application/json",request.getHeader("Content-Type"))
            assertEquals("/v1/share",request.path)
            assertEquals("""{"items":["$sample","https://live.flighty.app/second"]}""",request.body.readUtf8())
            assertEquals(1,server.requestCount)
            for(reply in listOf("ok","https://example.invalid/other","""{"error":true,"url":"$url"}""",
                """{"url":"$url","link":"$sample"}""","{}")){
                assertThrows(AccessProblem::class.java){readGroupLink(reply.encodeToByteArray())}
            }
        }
    }

    @Test fun subscriptionUsesOneBodylessRequestAndNeedsFullReadback(){
        val owner="sample-user"
        val profile=Snapshot(accountId=owner)
        val regular=RemoteUserFlight.newBuilder().setUserId(owner).setId("membership").setIsMine(false)
            .setFlight(RemoteFlight.newBuilder().setId("trip-one"))
        val manual=RemoteUserManualFlight.newBuilder().setUserId(owner).setId("trip-two").setIsMine(false)
        val result=SharingSubscribeFlightResponseProto.newBuilder().addUserFlight(regular).addManualFlights(manual).build()
        MockWebServer().use{server->
            val api=FlightService(CoreTest.shared,server.url("/"),now={10000})
            server.enqueue(MockResponse().setBody(Buffer().write(result.toByteArray())))
            val receipt=api.followShared("mock-account",read(sample).live!!,profile)
            val request=server.takeRequest()
            assertEquals("POST",request.method)
            assertEquals("/v1/flight/sharing/fake-test/subscribe?source=SHARED_WITH_YOU&is_passenger=false",request.path)
            assertEquals(0L,request.bodySize)
            val a=Flight("trip-one","AA","100","Airline",Stop(CoreTest.shared["JFK"]!!,Times(1000)),
                Stop(CoreTest.shared["LAX"]!!,Times(79000)),user=owner,recordId="membership",mine=false)
            val b=a.copy(id="trip-two",recordId="trip-two",manual=true)
            assertFalse(receipt.checked(profile.copy(flights=listOf(a))))
            assertFalse(receipt.checked(profile.copy(flights=listOf(a,b.copy(user="other")))))
            assertFalse(receipt.checked(profile.copy(flights=listOf(a,b),skipped=1)))
            assertTrue(receipt.checked(profile.copy(flights=listOf(a,b))))
            assertEquals(1,server.requestCount)
        }
        assertThrows(AccessProblem::class.java){SharedReceipt.read(result,"other")}
        assertThrows(AccessProblem::class.java){SharedReceipt.read(SharingSubscribeFlightResponseProto.getDefaultInstance(),owner)}
    }
}
