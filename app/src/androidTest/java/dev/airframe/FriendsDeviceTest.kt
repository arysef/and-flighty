package dev.airframe

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.airframe.wire.Wire.*
import java.net.InetAddress
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*

class FriendsDeviceTest {
    @get:Rule val ui=createComposeRule()
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val db="people-"+UUID.randomUUID()+".db"
    private val server=MockWebServer()
    private val writes=AtomicInteger(0)
    private val creates=AtomicInteger(0)
    private val owner="test-self"
    @Volatile private var hidden=false
    @Volatile private var drop=false
    private lateinit var repo:Repository

    private fun response():MockResponse {
        fun relationship(sender:String,receiver:String)=SyncResponseData.newBuilder()
            .setRemoteConnectedFriendRelationship(RemoteConnectedFriendRelationship.newBuilder()
                .setSenderUserId(sender).setReceiverUserId(receiver).setSenderHidingFlights(sender==owner && hidden))
        fun profile(id:String,name:String)=SyncResponseData.newBuilder()
            .setRemoteProfile(RemoteProfile.newBuilder().setId(id).setFullName(name).setFirstName(name))
        val data=SyncResponseProto.newBuilder()
            .addData(SyncResponseData.newBuilder().setRemoteUser(RemoteUser.newBuilder().setId(owner)))
            .addData(profile(owner,"Morgan")).addData(profile("traveller","Taylor"))
            .addData(relationship("traveller",owner)).addData(relationship(owner,"traveller")).build()
        return MockResponse().setBody(Buffer().write(data.toByteArray()))
    }

    @Before fun setup(){
        Assume.assumeTrue(app.packageName.endsWith(".debug"))
        server.dispatcher=object:Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse{
                if(request.path?.endsWith("/avatar")==true)return MockResponse().setResponseCode(404)
                if(request.path=="/v1/connected-friends/invite-links"){
                    creates.incrementAndGet()
                    return MockResponse().setBody(Buffer().write(ConnectedFriendsInviteLinkResponseProto.newBuilder()
                        .setInviteUrl("https://flighty.com/invite/test-only").build().toByteArray()))
                }
                if(request.path!="/v1/sync/full")return MockResponse().setResponseCode(404)
                if(request.bodySize==0L)return response()
                val item=SyncRequestProto.parseFrom(request.body.readByteArray()).changesList.single()
                writes.incrementAndGet()
                if(!item.hasConnectedFriendRelationshipHideChangeAction() ||
                    item.connectedFriendRelationshipHideChangeAction.otherUserId!="traveller")
                    return MockResponse().setResponseCode(400)
                hidden=item.connectedFriendRelationshipHideChangeAction.hidingMyFlights
                if(drop)return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                return MockResponse()
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"),0)
        val base=server.url("/").newBuilder().host("127.0.0.1").build()
        repo=Repository(app,Cache(app,db),{FlightService(it,base,"ws://127.0.0.1:${server.port}/ws")},null)
        repo.start()
        runBlocking {repo.waitReady();repo.connect("stub-account-only",owner)}
    }
    @After fun cleanup(){
        if(!::repo.isInitialized)return
        runBlocking{repo.close()}
        server.shutdown()
        app.deleteDatabase(db)
        KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
    }
    private fun click(text:String){
        ui.waitUntil(5000){ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()}
        ui.onAllNodesWithText(text).onFirst().performClick()
        ui.waitForIdle()
    }
    @Test fun openingReviewAndCancelingAccessNeverSubmitAnything(){
        ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
        ui.onNodeWithContentDescription("Profile").performClick()
        click("Manage Friends")
        click("Taylor")
        click("None")
        click("Cancel")
        assertEquals(0,writes.get())
        assertFalse(hidden)
        ui.onNodeWithContentDescription("Back").performClick()
        click("Add Friend")
        ui.onNodeWithTag("invitation").performTextInput("https://flighty.com/invite/demo")
        assertEquals(0,creates.get())
        assertEquals(0,writes.get())
        ui.onNodeWithText("Create invitation").performScrollTo().performClick()
        ui.waitUntil(5000){ui.onAllNodesWithText("Share invitation").fetchSemanticsNodes().isNotEmpty()}
        assertEquals(1,creates.get())
        assertEquals(0,writes.get())
    }
    @Test fun staleChoiceIsRejectedAndAnUnconfirmedWriteNeverRepeats() {
        fun change(hide:Boolean)=PeopleChange.Friend(owner,repo.ui.value.library.cloud.friends.single(),FriendChoice.Hidden(hide))
        fun current()=repo.ui.value.library.cloud.friends.single()
        val action=change(true)
        runBlocking{repo.savePeople(action)}
        assertTrue(hidden)
        assertTrue(current().outgoingHidden)
        assertTrue(current().accessible)
        assertEquals(1,writes.get())
        runBlocking{repo.savePeople(action)}
        assertEquals(1,writes.get())
        val restore=change(false)
        drop=true
        val error=runCatching{runBlocking{repo.savePeople(restore)}}.exceptionOrNull()
        assertEquals(AccessProblem.Reason.UNVERIFIED,(error as AccessProblem).reason)
        runBlocking{repo.processOutbox();repo.refresh();repo.savePeople(restore)}
        assertEquals(2,writes.get())
        assertFalse(hidden)
        assertFalse(current().outgoingHidden)
    }
}
