package dev.airframe

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.protobuf.Timestamp
import dev.airframe.wire.Wire.*
import java.net.InetAddress
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConnectedFlowsTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val account=UUID.randomUUID().toString()
    private val db="connected-check-$account.db"
    private val email="test@example.invalid"
    private val id=UUID.randomUUID().toString()
    private val codeshareId=UUID.randomUUID().toString()
    private val service=MockWebServer()
    private val actions=CopyOnWriteArrayList<String>()
    private val tails=CopyOnWriteArrayList<String>()
    private val sender=AtomicBoolean()
    private val areaRead=AtomicBoolean()
    private val airportReads=java.util.concurrent.atomic.AtomicInteger()
    private lateinit var repo:Repository
    private val time=System.currentTimeMillis()/1000
    private fun time(s:Long)=Timestamp.newBuilder().setSeconds(time+s)
    private fun line(code:String,name:String,icao:String)=RemoteAirline.newBuilder()
        .setId("company-"+code).setIata(code).setIcao(icao).setName(name).build()
    private val aa=line("AA","American Airlines","AAL")
    private val ba=line("BA","British Airways","BAW")
    private fun port(code:String)=RemoteAirport.newBuilder().setId("port-$code").setIata(code).build()
    private val operating=RemoteFlight.newBuilder().setId(id).setFlightNumber("178").setAirline(ba)
        .setDeparture(RemoteFlightDeparture.newBuilder().setAirport(port("JFK"))
            .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(time(4*3600+52*60))))
        .setArrival(RemoteFlightArrival.newBuilder().setScheduledAirport(port("LHR"))
            .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(time(12*3600)))).build()
    private val marketing=operating.toBuilder().setId(codeshareId).setAirline(aa).setFlightNumber("6939")
        .addCodeshares(RemoteFlightCodeshare.newBuilder().setAirline(ba).setFlightNumber("178").setOperatesAircraft(true))
        .build()

    private val shared=AtomicBoolean()
    private val group=AtomicBoolean()
    private val shareUrl="https://live.flighty.app/test-link"
    private fun follow()=RemoteUserFlight.newBuilder().setId("shared-membership").setUserId(account)
        .setFlight(marketing).setIsMine(false).setSharingUrl(shareUrl).setCreated(time(-30))
    private fun current():ByteArray{
        val result=SyncResponseProto.newBuilder()
            .addData(SyncResponseData.newBuilder().setRemoteUser(RemoteUser.newBuilder().setId(account)))
            .addData(SyncResponseData.newBuilder().setRemoteAirline(aa))
            .addData(SyncResponseData.newBuilder().setRemoteAirline(ba))
            .addData(SyncResponseData.newBuilder().setRemoteAircraftType(RemoteAircraftType.newBuilder()
                .setId("type-offline").setName("Airbus A350-900").setIcao("A359").setIata("359")))
            .addData(SyncResponseData.newBuilder().setRemoteTripitAccount(RemoteTripitAccount.newBuilder()
                .setId("only-link").setUsername("demo").setStatus(0)))
            .addData(SyncResponseData.newBuilder().setRemoteUserFlight(RemoteUserFlight.newBuilder()
                .setFlight(operating).setId("membership").setUserId(account).setIsMine(true)
                .setSharingUrl("https://live.flighty.app/operating").setCreated(time(-600))))
        if(group.get())result.addData(SyncResponseData.newBuilder()
            .setRemoteUserFlight(follow().setIsMine(true)))
        if(shared.get())result.addData(SyncResponseData.newBuilder().setRemoteUserFlight(follow()))
        for(code in listOf("JFK","LGA","LHR","LGW"))
            result.addData(SyncResponseData.newBuilder().setRemoteAirport(port(code)))
        for((key,name,airports) in listOf(Triple("NYC","New York City",listOf("JFK","LGA")),Triple("LON","London",listOf("LHR","LGW")))){
            result.addData(SyncResponseData.newBuilder().setRemoteMetroArea(RemoteMetroArea.newBuilder()
                .setIata(key).setName(name).addAllAirportId(airports.map{"port-$it"})))
        }
        if(sender.get())result.addData(SyncResponseData.newBuilder().setRemoteEmailForwardingAddress(
            RemoteEmailForwardingAddress.newBuilder().setId("email").setEmail(email).setStatus(0)))
        return result.build().toByteArray()
    }

    @Before fun start(){
        Assume.assumeTrue(app.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        service.dispatcher=object:Dispatcher(){
            override fun dispatch(request:RecordedRequest):MockResponse{
                if(request.path=="/v1/airport-status")airportReads.incrementAndGet()
                if(request.path=="/v1/share"){
                    actions+="CREATE_LINK"
                    return MockResponse().setBody("""{"url":"https://live.flighty.app/group-synthetic"}""")
                }
                if(request.path=="/v1/autocomplete/aircraftTypeFromTail"){
                    val q=AutocompleteAircraftTypeRequestProto.parseFrom(request.body.readByteArray())
                    tails+=q.tailNumber
                    val result=AutocompleteAircraftTypeResponseProto.newBuilder()
                        .setAircraftType(RemoteAircraftType.newBuilder().setId("returned-model")
                            .setName("Sample 789").setIcao("B789").setManufacturer("Example")).build()
                    return MockResponse().setBody(Buffer().write(result.toByteArray()))
                }
                if(request.path=="/v1/sync/full"){
                    if(request.bodySize>0){
                        val action=SyncRequestProto.parseFrom(request.body.readByteArray()).changesList.single()
                        actions+=action.changeCase.name
                        if(action.hasEmailForwardingAddAction() && action.emailForwardingAddAction.email==email)sender.set(true)
                        if(action.hasEmailForwardingRemoveAction() && action.emailForwardingRemoveAction.email==email)sender.set(false)
                    }
                    return MockResponse().setBody(Buffer().write(current()))
                }
                if(request.path=="/v1/flight/sharing/test-link/subscribe?source=SHARED_WITH_YOU&is_passenger=false" &&
                    request.method=="POST" && request.bodySize==0L){
                    actions+="share"
                    shared.set(true)
                    return MockResponse().setBody(Buffer().write(SharingSubscribeFlightResponseProto
                        .newBuilder().addUserFlight(follow()).build().toByteArray()))
                }
                if(request.path=="/v1/search"){
                    val r=SearchRequestProto.parseFrom(request.body.readByteArray()).routeSearchProto
                    if(r.origin.metro.id=="NYC" && r.destination.metro.id=="LON")areaRead.set(true)
                    val response=SearchResponseProtoResponse.newBuilder().addFlights(operating).addFlights(marketing)
                    return MockResponse().setBody(Buffer().write(SearchResponseProto.newBuilder().setResponse(response).build().toByteArray()))
                }
                if(request.path=="/v1/user/triggerBulkImport"){
                    val r=TriggerBulkImportRequestProto.parseFrom(request.body.readByteArray())
                    actions+="guide "+r.service+" "+r.email
                    return MockResponse().setResponseCode(204)
                }
                if(request.path=="/v1/user/export"){
                    actions+="export "+TriggerExportRequestProto.parseFrom(request.body.readByteArray()).email
                    return MockResponse().setResponseCode(204)
                }
                if(request.method=="DELETE" || request.path?.contains("subscribe")==true)actions+="unexpected"
                return MockResponse().setResponseCode(404)
            }
        }
        service.start(InetAddress.getByName("127.0.0.1"),0)
        val origin=service.url("/").newBuilder().host("127.0.0.1").build()
        repo=Repository(app,Cache(app,db),{ix->FlightService(ix,origin,"ws://127.0.0.1:${service.port}/ws")},null)
        repo.start()
        runBlocking{repo.waitReady();repo.connect("synthetic-test-user",account)}
        // Match the release Activity's resize policy when the keyboard comes up.
        ui.activityRule.scenario.onActivity{
            it.enableEdgeToEdge()
            it.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        ui.setContent{AirApp(repo,repo.ui.collectAsState().value,null){}}
    }
    @After fun finish(){
        if(!::repo.isInitialized)return
        runBlocking{repo.close()}
        service.shutdown()
        app.deleteDatabase(db)
        KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.deleteEntry("airframe-private-v1-$db")
    }

    private fun click(label:String){ui.onNodeWithText(label).performScrollTo().performClick()}
    private fun back(){ui.onNodeWithContentDescription("Back").performClick()}
    private fun open() {
        ui.onNodeWithContentDescription("Profile").performClick()
        ui.onNodeWithText("Settings").performClick()
    }
    private fun waitText(label:String) {
        ui.waitUntil(7000){ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
    }
    private fun render(name:String) {
        if(InstrumentationRegistry.getArguments().getString("render")!="yes")return
        ui.waitForIdle()
        android.os.SystemClock.sleep(425)
        val bitmap=requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val path=java.io.File(app.cacheDir,"route-samples").apply{mkdirs()}
        java.io.File(path,name+".png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,95,it)}
        bitmap.recycle()
    }

    @Test fun supplementaryAirportStaysLocalOnAConnectedAccount() {
        val baseline=repo.ui.value.library
        ui.onNodeWithContentDescription("Airports").performClick()
        ui.waitUntil(5000){airportReads.get()>0}
        val reads=airportReads.get()
        ui.onNodeWithContentDescription("Search airports").performClick()
        ui.onNodeWithTag("search-input").performTextInput("EDFE")
        ui.onNodeWithContentDescription("Favorite EDFE").performClick()
        ui.waitUntil(5000){"EDFE" in repo.ui.value.library.starred}
        ui.onNodeWithContentDescription("Remove EDFE from favorites").assertIsDisplayed()
        // The underlying panel must keep its rows while this device-only
        // favorite changes. No additional service request is necessary.
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(360)
        ui.waitForIdle()
        assertEquals("Airport refresh after saving a local favorite",reads,airportReads.get())
        ui.onNode(hasText("EDFE") and !hasSetTextAction()).performClick()
        ui.onNodeWithContentDescription("EDFE · Egelsbach").assertIsDisplayed()
        ui.onNodeWithText("Favorites stay here",substring=true).assertExists()
        ui.onNodeWithContentDescription("Remove EDFE from favorites").performClick()
        ui.waitUntil(5000){"EDFE" !in repo.ui.value.library.starred}
        assertEquals(baseline.airportEdits,repo.ui.value.library.airportEdits)
        assertEquals(baseline.favorites,repo.ui.value.library.favorites)
        assertEquals(baseline.cloud.stars,repo.ui.value.library.cloud.stars)
    }

    @Test fun friendSwitchesRespondInTapOrderEvenDuringADiskWrite(){
        runBlocking{repo.settings{it.enableAlerts(false,true).enableAlerts(true,true)}}
        open()
        click("Friends’ Flights")
        val personal=repo.ui.value.settings.personalChoices
        val entered=java.util.concurrent.CountDownLatch(1)
        val release=java.util.concurrent.CountDownLatch(1)
        val seconds=java.util.concurrent.TimeUnit.SECONDS
        val gates=ui.onNodeWithText("Gates and bags")
        gates.assertIsNotEnabled().assertIsOn()
        runBlocking {
            val blocker=launch(kotlinx.coroutines.Dispatchers.IO){
                repo.settings{value->
                    entered.countDown()
                    check(release.await(20,seconds))
                    value
                }
            }
            try{
                assertTrue(entered.await(4,seconds))
                click("Use My Flights settings")
                gates.assertIsEnabled()
                repeat(3){click("Gates and bags")}
                gates.assertIsOff()
                assertNull(repo.ui.value.settings.friendChoices)
            }finally{release.countDown();blocker.join()}
        }
        ui.waitUntil(5000){repo.ui.value.settings.friendChoices?.noticeGate==false}
        // The first and third taps both turn it off. Check the value after
        // all enqueued edits have left the ordered writer as well.
        runBlocking {repo.settings{it}}
        assertEquals(false,repo.ui.value.settings.friendChoices?.noticeGate)
        ui.waitForIdle()
        gates.assertIsEnabled().assertIsOff()
        assertEquals(personal,repo.ui.value.settings.personalChoices)
        back()
        click("Friends’ Flights")
        gates.assertIsEnabled().assertIsOff()
        assertTrue(actions.isEmpty())
    }

    @Test fun settingsKeepAlertPreferencesSeparateAndExposeLiveUpdates() {
        runBlocking{repo.settings{it.enableAlerts(false,true).enableAlerts(true,true)}}
        open()
        render("preferences")
        click("Friends’ Flights")
        ui.onNodeWithText("Gates and bags").assertIsNotEnabled()
        click("Use My Flights settings")
        ui.onNodeWithText("Gates and bags").assertIsEnabled()
        click("Gates and bags")
        ui.waitUntil(5000){repo.ui.value.settings.friendChoices?.noticeGate==false}
        assertTrue(repo.ui.value.settings.noticeGate)
        render("friends-alerts")
        back()
        click("My Flights")
        click("Flight alerts")
        ui.waitUntil(5000){!repo.ui.value.settings.personalAlerts}
        assertTrue(repo.ui.value.settings.alerts && repo.ui.value.settings.friendAlerts)
        back()
        click("Live Updates")
        ui.onNodeWithText("Open BA 178").performScrollTo().assertIsDisplayed()
        render("live-progress")
        back()
        click("Flight map")
        click("City labels")
        ui.waitUntil(5000){!repo.ui.value.settings.mapLabels}
        render("map-preferences")
        back()
        click("What’s New")
        ui.onNodeWithText("Personal Android build").assertExists()
        render("updates")
        back()
        ui.onNodeWithText("What’s New").assertIsDisplayed()
        render("preferences-more")
        assertTrue(actions.isEmpty())
    }

    private fun address(){
        ui.onNodeWithText("Review address").assertIsNotEnabled()
        ui.onNodeWithTag("account-email").performTextReplacement("invalid")
        ui.onNodeWithText("Review address").assertIsNotEnabled()
        ui.onNodeWithTag("account-email").performTextReplacement(email)
        click("Review address")
        ui.onNodeWithText(email).assertExists()
    }
    @Test fun sharingAGroupRequiresSelectionAndNeverSendsToRecipients(){
        group.set(true)
        assertTrue(runBlocking{repo.refresh(true)})
        ui.onNodeWithContentDescription("Share My Flights").performClick()
        click("Live Share")
        ui.onNodeWithText("Create one live link").assertIsNotEnabled()
        ui.onNodeWithTag("share-leg-"+id).performClick()
        ui.onNodeWithText("Share this flight").assertExists()
        ui.onNodeWithTag("share-leg-"+codeshareId).performClick()
        assertTrue(actions.isEmpty())
        ui.onNodeWithText("Create one live link").performClick()
        waitText("Share live link")
        ui.onNodeWithTag("share-leg-"+id).performClick()
        ui.onNodeWithText("Share live link").assertDoesNotExist()
        ui.onNodeWithContentDescription("Close live sharing").performClick()
        assertEquals(listOf("CREATE_LINK"),actions.toList())
        assertTrue(repo.ui.value.library.pendingChanges.isEmpty())
    }

    @Test fun tailTypeLookupNeedsAnExplicitChoiceAndNeverSavesTheTrip(){
        open()
        click("Add flight manually")
        click("More details")
        ui.onNodeWithTag("manual-type").performScrollTo().performTextReplacement("A350")
        ui.waitUntil(4200){ui.onNodeWithText("Airbus A350-900").isDisplayed()}
        ui.onNodeWithText("Airbus A350-900").assertIsDisplayed().performClick()
        ui.onNodeWithTag("manual-type").assert(hasText("Airbus A350-900"))
        ui.onNodeWithTag("manual-tail").performScrollTo().performTextReplacement("N123X")
        assertTrue(tails.isEmpty())
        ui.onNodeWithTag("lookup-type").performScrollTo().performClick()
        waitText("Use type")
        assertEquals(listOf("N123X"),tails.toList())
        ui.onNodeWithTag("manual-tail").performScrollTo().performTextReplacement("N124X")
        ui.onNodeWithText("Use type").assertDoesNotExist()
        ui.onNodeWithTag("lookup-type").performScrollTo().performClick()
        waitText("Use type")
        click("Use type")
        ui.onNodeWithTag("manual-type").performScrollTo().assert(hasText("Sample 789"))
        assertEquals(listOf("N123X","N124X"),tails.toList())
        assertTrue(actions.isEmpty())
        assertTrue(repo.ui.value.library.pendingChanges.isEmpty())
    }

    @Test fun feedbackRequiresReviewAndExplicitSubmission() {
        open()
        click("Send Feedback")
        click("Request an airport")
        ui.onNodeWithTag("request-name").performTextReplacement("Test International")
        ui.onNodeWithText("Email for updates (optional)").performTextReplacement("invalid")
        ui.onNodeWithText("Review report").assertIsNotEnabled()
        ui.onNodeWithText("Email for updates (optional)").performTextReplacement("test@example.invalid")
        click("Review report")
        ui.onNodeWithText("Test International",substring=true).assertExists()
        assertTrue(actions.isEmpty())
        click("Edit report")
        click("Review report")
        assertTrue(actions.isEmpty())
        click("Send to Flighty")
        waitText("Request submitted")
        click("Done")
        assertEquals(listOf("AIRPORT_SEARCH_FEEDBACK_ACTION"),actions.toList())
        assertTrue(repo.ui.value.library.pendingChanges.isEmpty())
    }

    @Test fun verifiesAndRemovesSyntheticSenderInIsolatedAccount() {
        open()
        click("Add Flights via Email")
        click("Get Started")
        address()
        assertTrue(actions.isEmpty())
        click("Send verification")
        waitText("Awaiting verification")
        assertTrue(sender.get())
        click("Remove")
        click("Remove address")
        waitText("Get Started")
        assertFalse(sender.get())
        assertEquals(2,actions.size)
        back()
        click("TripIt Sync")
        ui.onNodeWithText("Connected").assertExists()
        click("Disconnect TripIt")
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(2,actions.size)
    }

    @Test fun requestsGuideAndExportThenCancelsDestructiveActions() {
        open()
        click("Import Flights")
        click("OpenFlights")
        address()
        click("Send import guide")
        ui.waitUntil(6000){actions.size==1}
        ui.waitForIdle()
        back()
        click("Account Data")
        waitText("Export Your Flights")
        click("Export Your Flights")
        address()
        click("Request export")
        ui.waitUntil(6000){actions.size==2}
        ui.waitForIdle()
        val safe=listOf("guide 4 $email","export $email")
        assertEquals(safe,actions.toList())
        for((label,kind)in listOf("All Flights" to EraseKind.ALL,"Flights Added in Last 24 Hours" to EraseKind.RECENT,
            "Delete Your Account" to EraseKind.ACCOUNT)) {
            click(label)
            waitText("Review")
            ui.onNodeWithText("Review").assertIsNotEnabled()
            ui.onNodeWithTag("erase-confirmation").performTextReplacement(kind.phrase)
            ui.onNodeWithText("Review").assertIsEnabled().performClick()
            ui.onNodeWithText("Permanently delete").assertIsDisplayed()
            ui.onNodeWithText("Cancel").performClick()
            assertEquals(safe,actions.toList())
        }
        assertTrue(repo.ui.value.connected)
        assertEquals(id,repo.ui.value.library.cloud.flights.single().id)
    }

    @Test fun aSharedLinkIsReviewedThenFollowedExactlyOnce(){
        ui.onNodeWithContentDescription("Search").performClick()
        ui.onNodeWithTag("search-input").performTextInput(shareUrl)
        waitText("Shared with you")
        assertTrue(actions.isEmpty())
        click("Follow shared flights")
        waitText("Follow all flights on this link?")
        ui.onNodeWithText("Cancel").performClick()
        assertTrue(actions.isEmpty())
        click("Follow shared flights")
        ui.onNodeWithText("Follow").performClick()
        ui.waitUntil(7000){repo.ui.value.library.cloud.flights.any{it.id==codeshareId && !it.mine && it.user==account}}
        assertEquals(listOf("share"),actions.toList())
        assertTrue(repo.ui.value.library.cloud.flights.single{it.id==id}.mine)
        runBlocking{repo.followShared(account,LiveFlightLink.from(shareUrl)!!)}
        assertEquals(listOf("share"),actions.toList())
    }

    @Test fun alternativesHideTheSelectedServiceAndEveryCodeshare(){
        ui.onNodeWithContentDescription("Search").performClick()
        waitText("Return Flight")
        val resume=ui.onNodeWithText("Return Flight").fetchSemanticsNode().boundsInRoot.top
        val change=ui.onNodeWithText("Alternatives for My Next Flight")
        assertTrue(resume<change.fetchSemanticsNode().boundsInRoot.top)
        render("shortcuts")
        change.performClick()
        waitText("No other direct flights")
        ui.onNodeWithTag("result-$id").assertDoesNotExist()
        ui.onNodeWithTag("result-$codeshareId").assertDoesNotExist()
        ui.onNodeWithText("Alternate flights").assertIsDisplayed()
        assertTrue(actions.isEmpty())
        assertEquals(id,repo.ui.value.library.cloud.flights.single().id)
        render("no-other-flight")
    }

    @Test fun metroAndMarketingFiltersAreIndependentOfSelectedTripList() {
        ui.onNodeWithContentDescription("Search").performClick()
        ui.onNodeWithTag("search-input").performTextInput("NYC")
        ui.onNodeWithText("New York City").performClick()
        ui.onNodeWithTag("search-input").performTextInput("LON")
        ui.onNodeWithText("London").performClick()
        ui.onNodeWithText("Today").performClick()
        waitText("All Airlines")
        assertTrue(areaRead.get())
        ui.onNodeWithTag("result-$id").assertIsDisplayed()
        ui.onNodeWithTag("result-$codeshareId").assertDoesNotExist()
        ui.onNodeWithText("Codeshares").performClick()
        ui.onNodeWithTag("result-$codeshareId").assertIsDisplayed()
        ui.onNodeWithText("Codeshares").performClick()
        ui.onNodeWithText("All Airlines").performClick()
        ui.onNodeWithText("American Airlines").performClick()
        ui.onNodeWithTag("result-$codeshareId").assertIsDisplayed()
        ui.onNodeWithTag("result-$id").assertDoesNotExist()
        ui.onNodeWithTag("search-destination").assert(hasText("My Flights",substring=true))
        assertTrue(actions.isEmpty())
    }
}
