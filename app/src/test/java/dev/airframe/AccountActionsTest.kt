package dev.airframe

import com.google.protobuf.Timestamp
import dev.airframe.wire.Wire.*
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.*
import org.junit.Assert.*

class AccountActionsTest {
    private val server=MockWebServer()
    private val t=1_800_000_000_000L
    private val owner="test-owner"
    private val placeholder="synthetic-test-session"
    private val mail="case+air@example.invalid"
    private val index=CoreTest.shared
    private val row=Flight("one","AA","104","American",Stop(index["JFK"]!!,Times(t)),
        Stop(index["LHR"]!!,Times(t+6*HOUR)),user=owner,recordId="one",addedAt=t-45*MINUTE)
    private val other=row.copy(id="old",recordId="old",addedAt=t-2*DAY,mine=false,archived=true)
    private val friend=other.copy(user="friend",recordId="different",sharedTraveler=true)
    private val snapshot=Snapshot(accountId=owner,flights=listOf(row,other,friend))
    private val pending=ForwardingAddress("address",mail,0,t)
    private val verified=pending.copy(status=1)
    private val link=TripLink("link","demo",0,t)
    private lateinit var api:FlightService

    @Before fun open(){
        server.start()
        api=FlightService(index,server.url("/"),"ws://localhost:${server.port}/ws",now={t})
    }
    @After fun close(){server.shutdown()}
    private fun ok()=server.enqueue(MockResponse().setResponseCode(204))
    private fun refused(code:()->Unit){
        val e=runCatching{code()}.exceptionOrNull()
        assertTrue(e.toString(),e is AccessProblem)
    }
    private fun last()=checkNotNull(server.takeRequest(3,TimeUnit.SECONDS))
    @Test fun csvContainsOnlyMyFlightsAndStripsPrivateColumnsByDefault(){
        val saved=row.copy(airline="=HYPERLINK(1)",ticket=Ticket("6C","Business","line 1,\"a\"\nline 2","ABCDEF"))
        val lib=Library(cloud=snapshot.copy(flights=listOf(other,friend,saved)))
        fun data(show:Boolean)=java.io.StringWriter().also{writeHistory(it,lib.exportable(),show)}.toString()
        val public=data(false)
        assertTrue(public.contains("\"'=HYPERLINK(1)\""))
        assertFalse(public.contains("ABCDEF"))
        assertFalse(public.contains("Notes"))
        assertEquals(1,lib.exportable().size)
        val secure=data(true)
        assertTrue(secure.contains("ABCDEF"))
        val again=FlightCsv.parse(secure.reader(),index,emptyList()).flights.single()
        assertEquals(t,again.start)
        assertEquals(saved.ticket.note,again.ticket.note)
        assertEquals("",again.ticket.booking)
        assertEquals("6C",again.ticket.seat)
    }
    @Test fun currentAndDeletedLinksHaveDistinctStates() {
        fun address(id:String,status:Int,whenMs:Long,removed:Boolean=false):SyncResponseData.Builder =
            SyncResponseData.newBuilder().setRemoteEmailForwardingAddress(
                RemoteEmailForwardingAddress.newBuilder().setEmail(mail).setId(id).setStatus(status)
                    .setUpdated(stamp(whenMs)).apply{if(removed)setDeleted(stamp(whenMs))})
        val data=SyncResponseProto.newBuilder()
            .addData(SyncResponseData.newBuilder().setRemoteUser(RemoteUser.newBuilder().setId(owner)))
            .addData(address("address",0,t-MINUTE)).addData(address("address",1,t))
            .addData(address("old",1,t-HOUR)).addData(address("old",1,t,true))
            .addData(SyncResponseData.newBuilder().setRemoteTripitAccount(RemoteTripitAccount.newBuilder()
                .setId("link").setUsername("demo").setStatus(0).setUpdated(stamp(t))))
        server.enqueue(MockResponse().setBody(Buffer().write(data.build().toByteArray())))
        val result=api.sync(placeholder,owner)
        assertEquals(listOf(verified),result.forwarding)
        assertEquals(listOf(link),result.tripit)
        assertTrue(result.tripit.single().connected)
        assertTrue(result.forwarding.single().active)
    }
    @Test fun senderActionsAreExplicitAndVersionChecked(){
        val enrolled=snapshot.copy(forwarding=listOf(pending))
        val active=snapshot.copy(forwarding=listOf(verified))
        val add=AccountRequest(owner,MailKind.LINK,mail)
        assertFalse(add.matches(snapshot))
        assertTrue(add.matches(enrolled))
        assertTrue(add.matches(active))
        val resend=AccountRequest(owner,MailKind.RESEND,mail,original=pending)
        val drop=AccountRequest(owner,MailKind.UNLINK,mail,original=verified)
        val trip=UnlinkTrip(owner,link)
        for((request,s) in listOf(add to snapshot,resend to enrolled,drop to active)){
            ok()
            api.submitRequest(placeholder,request,s)
            val item=last()
            assertEquals("POST",item.method)
            assertEquals("/v1/sync/full",item.path)
            val body=SyncRequestProto.parseFrom(item.body.readByteArray()).changesList.single()
            when(request.type) {
                MailKind.LINK->assertEquals(mail,body.emailForwardingAddAction.email)
                MailKind.RESEND->assertEquals(mail,body.resendVerificationEmail.email)
                MailKind.UNLINK->assertEquals(mail,body.emailForwardingRemoveAction.email)
                else->fail()
            }
        }
        refused{add.validate(enrolled)}
        refused{resend.validate(active)}
        refused{drop.validate(enrolled)}
        refused{drop.validate(active.copy(forwarding=listOf(verified.copy(revision=t+MINUTE))))}
        refused{drop.validate(active.copy(accountId="other"))}
        refused{drop.validate(active.copy(skipped=1))}
        refused{trip.change(snapshot,t)}
        val withTrip=snapshot.copy(tripit=listOf(link))
        assertTrue(trip.matches(snapshot))
        assertFalse(trip.matches(withTrip))
        ok()
        api.unlink(placeholder,trip,withTrip)
        assertTrue(SyncRequestProto.parseFrom(last().body.readByteArray()).changesList.single().hasDeleteTripitAccountAction())
        assertEquals(4,server.requestCount)
    }
    @Test fun guideAndExportAreOneShotAndMalformedInputNeverLeavesPhone(){
        assertTrue(mail.validAddress())
        for(bad in listOf("me", "email@", "@example.invalid","a..b@example.org","name@example.invalid\nBcc:someone@example.org"," hey@one.com","a@b..com","x@-bad.net","a@b.","a@b.com,x@a.com")) {
            assertFalse(bad,bad.validAddress())
            refused{api.submitRequest(placeholder,AccountRequest(owner,MailKind.EXPORT,bad),snapshot)}
        }
        assertEquals(0,server.requestCount)
        assertEquals(listOf(5,1,4,0,3,2,6),ImportProvider.entries.map{it.wire})
        for(provider in ImportProvider.entries){
            ok()
            api.submitRequest(placeholder,AccountRequest(owner,MailKind.IMPORT,mail,provider),snapshot)
            val request=last()
            assertEquals("POST",request.method)
            assertEquals("/v1/user/triggerBulkImport",request.path)
            val input=TriggerBulkImportRequestProto.parseFrom(request.body.readByteArray())
            assertEquals(mail,input.email)
            assertEquals(provider.wire,input.service)
        }
        val export=AccountRequest(owner,MailKind.EXPORT,mail)
        server.enqueue(MockResponse().setBody("""{"success":true}"""))
        api.submitRequest(placeholder,export,snapshot)
        val request=last()
        assertEquals("/v1/user/export",request.path)
        assertEquals(mail,TriggerExportRequestProto.parseFrom(request.body.readByteArray()).email)
        server.enqueue(MockResponse().setBody("""{"error":"invalid"}"""))
        refused{api.submitRequest(placeholder,export,snapshot)}
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location",server.url("/wrong")))
        refused{api.submitRequest(placeholder,export,snapshot)}
        assertEquals(10,server.requestCount)
    }
    @Test fun erasureRequiresTheRightScopeAndFreshConfirmation() {
        for(kind in EraseKind.entries){
            val action=EraseReview(snapshot,kind,t)
            assertTrue(action.ready)
            for(bad in listOf(snapshot.copy(accountId="another"),snapshot.copy(skipped=1),
                snapshot.copy(flights=listOf(row)), snapshot.copy(flights=listOf(other,friend,row.copy(ticket=Ticket(seat="4G")))))){
                refused{api.erase(placeholder,action,kind.phrase,bad)}
            }
            refused{api.erase(placeholder,action,"",snapshot)}
            refused{action.verify(snapshot,kind.phrase,t+6*MINUTE)}
            refused{action.verify(snapshot,kind.phrase,t-1)}
            ok()
            api.erase(placeholder,action,kind.phrase,snapshot)
            val item=last()
            if(kind==EraseKind.ACCOUNT){
                assertEquals("DELETE",item.method)
                assertEquals("/v1/user",item.path)
                assertEquals(0,item.bodySize)
            }else {
                assertEquals("POST",item.method)
                assertEquals("/v1/sync/full",item.path)
                val request=SyncRequestProto.parseFrom(item.body.readByteArray()).changesList.single()
                assertTrue(request.hasFlightDeleteBulkChangeAction())
                val batch=request.flightDeleteBulkChangeAction
                assertEquals(kind==EraseKind.RECENT,batch.hasSince())
                val remaining=if(kind==EraseKind.RECENT)listOf(other,friend) else listOf(friend)
                if(batch.hasSince())assertEquals(stamp(t-DAY),batch.since)
                assertFalse(action.confirmed(snapshot))
                assertTrue(action.confirmed(snapshot.copy(flights=remaining)))
            }
        }
        assertFalse(EraseReview(snapshot.copy(flights=listOf(row.copy(addedAt=null))),EraseKind.RECENT,t).ready)
        assertEquals(3,server.requestCount)
    }
}
