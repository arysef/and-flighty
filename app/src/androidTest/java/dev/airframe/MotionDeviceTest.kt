package dev.airframe

import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

// An opt-in window for screenrecord and real Android gestures. Compose
// would otherwise freeze the camera animation while adb drives the map.
internal fun androidx.compose.ui.test.junit4.ComposeTestRule.recordDepartureGestures():Boolean {
    if(InstrumentationRegistry.getArguments().getString("gateMotion")!="yes")return false
    InstrumentationRegistry.getInstrumentation().sendStatus(2,android.os.Bundle().apply {
        putString("motion","GateReady")
    })
    val start=SystemClock.uptimeMillis()
    var tick=0L
    while(tick<29_000) {
        val elapsed=SystemClock.uptimeMillis()-start
        if(elapsed>=tick+16) {
            val step=(elapsed-tick)/16*16
            mainClock.advanceTimeBy(step)
            tick+=step
        }
        SystemClock.sleep(5)
    }
    return true
}

/** Exercises the same airport, trip and report composables as a connected profile.
 * Data is generated locally. The test is deliberately restricted to the debug emulator. */
@RunWith(AndroidJUnit4::class)
class MotionDeviceTest {
    @get:Rule val ui=createAndroidComposeRule<FlightsActivity>()
    private val repo get()=ui.activity.repository()
    private val automation get()=InstrumentationRegistry.getInstrumentation().uiAutomation
    private var old:Library?=null
    private var before:Settings?=null
    private val capture=InstrumentationRegistry.getArguments().getString("render")=="yes"
    private fun text(value:String)=ui.onNodeWithText(value,useUnmergedTree=true)
    private val bounds get()=ui.onRoot().fetchSemanticsNode().boundsInRoot
    private val panel get()=ui.onNodeWithTag("trips-list").fetchSemanticsNode().boundsInRoot.top/bounds.height
    // Raw Text nodes can include a premeasured, unplaced detail. For drag
    // coordinates we need the text in the actual list, not its merged click area.
    private val tripText get()=ui.onNode(hasText("AA 3") and hasAnyAncestor(hasTestTag("trips-list")),useUnmergedTree=true)
    private val flightLeft get()=tripText.fetchSemanticsNode().boundsInRoot.left
    private fun shot(name:String){
        if(!capture)return
        ui.waitForIdle()
        SystemClock.sleep(450)
        val bitmap=requireNotNull(automation.takeScreenshot())
        val path=File(ui.activity.cacheDir,"route-samples").apply{mkdirs()}
        File(path,"$name.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,95,it)}
        bitmap.recycle()
    }
    private fun unlockSampleOnly(){
        Assume.assumeTrue(ui.activity.packageName=="dev.airframe.personal.debug" && Build.HARDWARE=="ranchu")
        val emulator=ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("getprop ro.kernel.qemu"))
            .bufferedReader().use{it.readText().trim()}
        Assume.assumeTrue(emulator=="1")
        runBlocking {repo.waitReady()}
        val s=repo.ui.value
        Assume.assumeTrue(!s.connected && s.settings.sample && s.library.cloud.accountId=="sample")
        old=s.library
        before=s.settings
    }
    private lateinit var trips:MotionTrips
    private fun leg(id:Int,route:String,departure:Long,number:Int)=trips.leg(id,route,departure,number=number)
    @Before fun start(){
        unlockSampleOnly()
        trips=MotionTrips(repo,old!!.visible.first().equipment)
        val calendar=trips.calendar()
        runBlocking {repo.modify{calendar}}
        ui.waitUntil(7000){ui.onAllNodesWithText("AA 3").fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
    }
    @After fun reset() {
        old?.let{lib->runBlocking{repo.modify{lib};before?.let{settings->repo.settings{settings}}}}
    }
    @Test fun flatMapPreservesSelectedLightingAcrossTripsAndPassport() {
        Assume.assumeTrue(Build.VERSION.SDK_INT>=33)
        fun press(name:String)=ui.onNodeWithContentDescription(name).performClick()
        fun expect(style:String) {
            ui.waitUntil(5000){repo.ui.value.settings.mapStyle==style}
            ui.waitForIdle()
        }
        press("Map layers")
        ui.onNodeWithText("Day").performScrollTo().performClick()
        expect("Day")
        press("Flat map")
        expect("Flat")
        ui.onNodeWithText("Passport").performClick()
        ui.waitUntil(5000){ui.onAllNodesWithContentDescription("Show globe").fetchSemanticsNodes().size==1}
        press("Show globe")
        expect("Day")
        press("Flat map")
        expect("Flat")
        ui.onNodeWithText("My Flights").performClick()
        ui.waitUntil(5000){ui.onAllNodesWithContentDescription("Show globe").fetchSemanticsNodes().size==1}
        press("Show globe")
        expect("Day")
        press("Map layers")
        ui.onNodeWithText("Day").assertIsSelected()
    }

    @Test fun taxiOutCardCountsDownThenSwitchesToLandingAndWithholdsEarlyBaggage() {
        val t=System.currentTimeMillis()
        val out=leg(199,"JFKLAX",t-4*MINUTE,3).copy(belt="T4C2")
        fun watch(s:String)=hasText(s,substring=true) and hasAnyAncestor(hasTestTag("trips-list"))
        fun seen(s:String){
            ui.waitUntil(7000){ui.onAllNodes(watch(s),true).fetchSemanticsNodes().isNotEmpty()}
            ui.onNode(watch(s),true).assertIsDisplayed()
        }
        runBlocking{repo.modify{it.copy(local=listOf(out))}}
        seen("Takeoff in ")
        seen("TAXIING")
        ui.onAllNodes(watch("Belt"),true).assertCountEquals(0)
        ui.onAllNodes(watch("Gate 43"),true).assertCountEquals(0)
        shot("taxi-out")
        ui.onNode(watch("AA 3"),true).performClick()
        ui.waitUntil(6000){ui.onAllNodesWithText("Taxiing to runway",true,true).fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        text("Taxiing to runway").assertIsDisplayed()
        shot("taxi-detail")
        val air=out.copy(dep=out.dep.copy(runway=Times(actual=t)))
        runBlocking{repo.modify{it.copy(local=listOf(air))}}
        ui.waitUntil(5000){ui.onAllNodesWithText("Took Off Just Now",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
        text("Took Off Just Now").assertIsDisplayed()
        ui.onNodeWithText("Landing in ",substring=true,useUnmergedTree=true).assertIsDisplayed()
        shot("takeoff-detail")
        ui.onNodeWithContentDescription("Close flight").performClick()
        seen("Landing in ")
        ui.onAllNodes(watch("TAXIING"),true).assertCountEquals(0)
        ui.onAllNodes(watch("Belt"),true).assertCountEquals(0)
        val touch=air.copy(arr=air.arr.copy(runway=Times(actual=t),
            gateTime=Times(estimate=t+8*MINUTE)))
        runBlocking{repo.modify{it.copy(local=listOf(touch))}}
        seen("Arriving in ")
        seen("Belt T4C2")
        shot("taxi-in")
    }

    @Test fun confirmedArrivalShowsTheBeltUntilSwipeToArchive() {
        val t=System.currentTimeMillis()
        val plane=leg(199,"JFKLAX",t-403*MINUTE,3).copy(belt="7A")
        val following=leg(202,"LAXSFO",t+51*MINUTE,171)
        val next=following.copy(dep=following.dep.copy(boarding="Last call",boardingUpdated=t-MINUTE))
        runBlocking{repo.modify{it.copy(local=listOf(plane,following))}}
        val belt=hasText("Belt 7A",substring=true) and hasAnyAncestor(hasTestTag("trips-list"))
        ui.waitUntil(5000){ui.onAllNodes(belt,true).fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        ui.onNode(belt,true).assertIsDisplayed()
        assertEquals(1,repo.ui.value.library.transfers.count{it.departure.id==next.id})
        assertEquals(0,LogBook(repo.ui.value.library.visible,0,t).rows.size)
        ui.onNodeWithTag("transfer-link").assertTextContains("to gate departure",substring=true)
        shot("arrival-belt")
        val x=bounds.width
        val y=tripText.fetchSemanticsNode().boundsInRoot.center.y
        ui.onRoot().performTouchInput{swipe(Offset(.91f*x,y),Offset(.22f*x,y),327)}
        ui.onNodeWithContentDescription("Archive flight").assertIsDisplayed()
        ui.onNodeWithContentDescription("Remove flight").assertIsDisplayed()
        shot("arrival-swipe")
        ui.onNodeWithContentDescription("Archive flight").performClick()
        ui.waitUntil(5000){repo.ui.value.library.visible.any{it.key==plane.key && it.archived}}
        ui.waitForIdle()
        ui.onAllNodes(belt,true).assertCountEquals(0)
        ui.onNode(hasText("AA 171") and hasAnyAncestor(hasTestTag("trips-list")),true).assertIsDisplayed()
        val saved=repo.ui.value.library
        assertEquals(1,LogBook(saved.visible,0,t).rows.size)
        assertTrue(saved.pendingChanges.isEmpty())
        assertEquals(2,saved.visible.size)
        runBlocking{repo.modify{it.add(next)}}
        ui.waitUntil(4000){ui.onAllNodes(hasText("Last call"),true).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("transfer-link").assertTextContains("Gate 1",substring=true)
        ui.onNode(hasText("Last call") and hasAnyAncestor(hasTestTag("trips-list")),true).assertIsDisplayed()
        shot("arrival-next")
        runBlocking{repo.modify{it.add(next.copy(dep=next.dep.copy(boarding="Gate closed",boardingUpdated=t)))}}
        ui.waitUntil(4000){ui.onAllNodes(hasText("Gate closed"),true).fetchSemanticsNodes().isNotEmpty()}
        val closed=ui.onNode(hasText("Gate closed") and hasAnyAncestor(hasTestTag("trips-list")),true)
        closed.assertIsDisplayed()
        ui.onNodeWithTag("transfer-link").assertTextContains("Gate closed",substring=true)
        shot("gate-closed")
        closed.performClick()
        ui.onNodeWithText("Reported ",substring=true,useUnmergedTree=true).assertIsDisplayed()
        shot("gate-closed-detail")
    }
    @Test fun connectionMapsKeepSeparateViewsWithoutRefittingMyFlights() {
        val first=leg(731,"LHRJFK",System.currentTimeMillis()+HOUR,number=101)
        val second=leg(732,"JFKAUS",first.end+70*MINUTE,number=823)
        val guide=Connection("sample",first.id,second.id,63,emptyList(),airport="JFK")
        val modes=if(Build.VERSION.SDK_INT>=33)listOf("Night","Flat") else listOf("Flat")
        runBlocking {repo.modify{Library(Snapshot(listOf(first,second),System.currentTimeMillis(),
            "sample",connections=listOf(guide)))}}
        val list=ui.onNodeWithTag("transfer-list")
        val close=ui.onNodeWithContentDescription("Close map")
        fun guideTop()=list.fetchSemanticsNode().boundsInRoot.top/bounds.height
        fun zoom(y:Float){
            val dy=ui.activity.resources.displayMetrics.density*134f
            ui.onRoot().performTouchInput {
                val p=Offset(width*.405f,height*y)
                click(p)
                advanceEventTime(78)
                down(p)
                advanceEventTime(94)
                for(i in 1..29)moveTo(p+Offset(0f,dy*i/29f),16)
                up()
            }
            ui.waitForIdle()
            SystemClock.sleep(493)
            close.assertDoesNotExist()
        }
        for(mode in modes){
            runBlocking {repo.settings{it.copy(appearance="Light",mapStyle=mode,mapLabels=true,mapRoutes=true,dragUpToZoomIn=false)}}
            ui.waitUntil(7500){mode=="Flat" || repo.textures.value!=null}
            val link=hasTestTag("transfer-link")
            ui.onNodeWithTag("trips-list").performScrollToNode(link)
            ui.waitForIdle()
            SystemClock.sleep(735)
            val top=panel
            val plain=routePatch(top*.25f,top*.65f)
            zoom(top*.54f)
            val home=routePatch(top*.25f,top*.65f)
            assertTrue("Home did not move",patchDifference(plain,home)>3f)
            shot("guide-$mode-home")
            ui.onNode(link).performClick()
            ui.waitForIdle()
            val high=guideTop()
            ui.onRoot().performTouchInput {
                swipe(percentOffset(.37f,high+.036f),percentOffset(.37f,.853f),634)
            }
            ui.waitForIdle()
            val low=guideTop()
            assertTrue("Expose more of the connection",low>.51f)
            val initial=routePatch()
            zoom(.209f)
            val adjusted=routePatch()
            assertTrue("Connection did not move",patchDifference(initial,adjusted)>3f)
            assertEquals(low,guideTop(),.014f)
            shot("guide-$mode-start")
            ui.onNodeWithContentDescription("Open connection map").performClick()
            ui.waitUntil(4000){close.isDisplayed()}
            ui.waitForIdle()
            SystemClock.sleep(531)
            list.assertDoesNotExist()
            val expanded=routePatch(.36f)
            navigationBar(mode=="Flat","$mode connection")
            shot("guide-$mode-full")
            ui.onRoot().performTouchInput{doubleClick(percentOffset(.467f,.45f))}
            ui.waitForIdle()
            SystemClock.sleep(526)
            val reset=patchDifference(expanded,routePatch(.36f))
            assertTrue("Map already reset the $mode connection ($reset)",reset>3f)
            ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
            ui.waitUntil(4000){list.isDisplayed()}
            ui.waitForIdle()
            SystemClock.sleep(491)
            assertEquals(low,guideTop(),.014f)
            navigationBar(true,"connection after Back")
            val drift=patchDifference(adjusted,routePatch())
            assertTrue("Connection moved on Back ($drift)",drift<3f)
            ui.onNodeWithContentDescription("Close connection").performClick()
            ui.waitForIdle()
            SystemClock.sleep(722)
            assertEquals(top,panel,.016f)
            val homeDrift=patchDifference(home,routePatch(top*.25f,top*.65f))
            shot("guide-$mode-return")
            assertTrue("Exploring a $mode connection reset My Flights ($homeDrift)",homeDrift<3f)
        }
    }

    @Test fun assistantFollowsNewTimingAndCanBePulledFromTheTitle(){
        val first=leg(701,"LHRJFK",System.currentTimeMillis()+HOUR,number=101).let{
            it.copy(arr=it.arr.copy(terminal="1",gate="",predictedGate="12",
                gateTime=it.arr.gateTime.copy(estimate=it.end)))
        }
        val second=leg(702,"JFKAUS",first.end+70*MINUTE,number=823).let{
            it.copy(dep=it.dep.copy(terminal="4",gate="B17",gateTime=it.dep.gateTime.copy(estimate=it.start)))
        }
        val guide=Connection("sample",first.id,second.id,67,emptyList(),airport="JFK",rangeMin=61,rangeMax=76,
            relaxedMin=125,stages=listOf(
                TransferStage("Passport control","International arrivals",StepPurpose.PASSPORT,10,21,true),
                TransferStage("Pick up and recheck bags","Baggage claim and bag drop",StepPurpose.RECHECK,8,15,true),
                TransferStage("Walk to the station","Follow signs to the rail link",StepPurpose.WALK,4,7,true),
                TransferStage("Change terminals","Terminal 1 to Terminal 4",StepPurpose.TRAIN,6,9,true),
                TransferStage("Security screening","After security, follow signs to your gate",StepPurpose.SECURITY,10,18,true)
            ))
        fun put(f:Flight){runBlocking{repo.modify{Library(Snapshot(listOf(f,second),System.currentTimeMillis(),
            "sample",connections=listOf(guide)))}}}
        put(first)
        ui.onNodeWithTag("trips-list").performScrollToNode(hasTestTag("transfer-link"))
        shot("transfer-entry")
        ui.onNodeWithTag("transfer-link").performClick()
        shot("transfer-open")
        ui.onNodeWithText("Tight connection").assertIsDisplayed()
        ui.onNodeWithText("3m above the minimum.",substring=true).assertIsDisplayed()
        shot("transfer")
        val list=ui.onNodeWithTag("transfer-list")
        val top=list.fetchSemanticsNode().boundsInRoot.top/bounds.height
        ui.onRoot().performTouchInput {
            swipe(Offset(width*.31f,height*(top+.04f)),Offset(width*.31f,height*.78f),657)
        }
        assertTrue(list.fetchSemanticsNode().boundsInRoot.top/bounds.height>.56f)
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        ui.waitForIdle()
        assertEquals(top,list.fetchSemanticsNode().boundsInRoot.top/bounds.height,.043f)
        put(first.copy(arr=first.arr.copy(gate="19",gateTime=first.arr.gateTime.copy(estimate=first.end+25*MINUTE))))
        ui.waitUntil(5500){ui.onAllNodesWithText("Connection at risk").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("22m below the minimum.",substring=true).assertIsDisplayed()
        ui.onNodeWithText("19").assertIsDisplayed()
        shot("transfer-delayed")
        list.performScrollToNode(hasText("Security screening"))
        ui.onNodeWithText("Security screening").assertIsDisplayed()
        shot("steps")
        list.performScrollToNode(hasText("B17"))
        ui.onNodeWithText("B17").assertIsDisplayed()
        list.performScrollToNode(hasText("Find alternatives"))
        ui.onNodeWithText("Find alternatives").assertIsDisplayed()
        ui.onNodeWithContentDescription("Close connection").performClick()
        ui.onNodeWithText("AA 101").performClick()
        ui.onNodeWithTag("detail-scroll").performScrollToNode(hasTestTag("transfer-link"))
        ui.onNodeWithTag("transfer-link").assertIsDisplayed()
    }

    @Test fun historyOrderingSurvivesThePassportList() {
        val query="longest flight this year"
        val rows=repo.ui.value.library.visible
        val t=System.currentTimeMillis()
        val leader=rows.filter{it.isPast(t) && it.travelDate.year==java.time.LocalDate.now().year}
            .maxWith(compareBy<Flight>{it.blockMinutes}.thenBy{it.originalStart})
        ui.onNodeWithContentDescription("Search").performClick()
        ui.onNodeWithTag("search-input").performTextInput(query)
        ui.onNodeWithTag("search-input").performImeAction()
        ui.onNodeWithText("Longest flights").assertIsDisplayed()
        ui.onNodeWithText(leader.code+" · ",substring=true).assertIsDisplayed()
        shot("search-ranked")
        ui.onNodeWithContentDescription("Close search").performClick()
        ui.onNodeWithText("Passport").performClick()
        val list=ui.onNodeWithTag("passport-list")
        list.performScrollToNode(hasContentDescription("Search saved flights"))
        ui.onNodeWithContentDescription("Search saved flights").performClick()
        val input=ui.onNodeWithTag("history-query")
        ui.waitUntil(5000){input.isDisplayed()}
        input.assertIsFocused()
        shot("past-open")
        input.performTextReplacement(query)
        // The user should see the answer before touching the results or
        // dismissing the keyboard, even at a large font on a small phone.
        val description=leader.code+"  "+leader.from.code+" → "+leader.destination.code
        ui.waitUntil(5000){ui.onNodeWithText(description).isDisplayed()}
        ui.onNodeWithText("Longest flights").assertIsDisplayed()
        assertTrue(ui.onNodeWithText(description).fetchSemanticsNode().boundsInRoot.top>=
            input.fetchSemanticsNode().boundsInRoot.bottom)
        ui.onNodeWithText("My Flights").assertDoesNotExist()
        shot("passport-ranked")
        input.performImeAction()
        ui.onNodeWithText(description).performClick()
        ui.onNodeWithContentDescription("Close flight").assertIsDisplayed().performClick()
        ui.waitUntil(5000){input.isDisplayed()}
        input.assertTextEquals(query)
        ui.onNodeWithText(description).assertIsDisplayed()
        ui.onNodeWithContentDescription("Close flight search").performClick()
        ui.waitUntil(5000){ui.onNodeWithContentDescription("Search saved flights").isDisplayed()}
    }

    @Test fun pastFlightSearchKeepsMatchesAboveTheKeyboardAndReturnsToTheSamePlace() {
        ui.onNodeWithText("Passport").performClick()
        val list=ui.onNodeWithTag("passport-list")
        val action=ui.onNodeWithContentDescription("Search saved flights")
        list.performScrollToNode(hasContentDescription("Search saved flights"))
        val anchor=action.fetchSemanticsNode().boundsInRoot
        action.performClick()
        val field=ui.onNodeWithTag("history-query")
        ui.waitUntil(5000){field.isDisplayed()}
        field.assertIsFocused().performTextInput("AA400")
        val newest=repo.ui.value.library.visible.first{it.number=="400"}
        val expected=newest.code+"  "+newest.from.code+" → "+newest.destination.code
        val row=ui.onNodeWithText(expected)
        ui.waitUntil(5000){row.isDisplayed()}
        ui.onNodeWithText("1 FLIGHT").assertIsDisplayed()
        shot("past-number")
        field.performImeAction()
        ui.onNodeWithContentDescription("Flight search filters").performClick()
        ui.onNodeWithTag("report-years").assertIsDisplayed()
        ui.onNodeWithContentDescription("Compact list").assertIsDisplayed()
        shot("past-options")
        ui.onNodeWithText("From").assertIsDisplayed().performClick()
        ui.onNodeWithText("From").assertIsDisplayed()
        row.assertIsDisplayed()
        field.performTextReplacement("zzzzz-no-scheduled-flight")
        ui.onNodeWithText("No matching flights").assertIsDisplayed()
        ui.onNodeWithContentDescription("Clear").performClick()
        assertEquals("",field.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
        field.performImeAction()
        val handle=ui.onNodeWithTag("history-handle").fetchSemanticsNode().boundsInRoot
        ui.onRoot().performTouchInput {
            val start=Offset(handle.center.x,handle.top+handle.height*.14f)
            swipe(start,start+Offset(0f,height*.48f),493)
        }
        ui.waitUntil(5000){action.isDisplayed()}
        val returned=action.fetchSemanticsNode().boundsInRoot
        assertEquals(anchor.center.y,returned.center.y,2f)
        ui.onNodeWithText("My Flights").assertIsDisplayed()
        shot("past-close")
        action.performClick()
        ui.waitUntil(5000){field.isDisplayed()}
        assertEquals("",field.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
        field.performImeAction()
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        ui.waitUntil(5000){action.isDisplayed()}
    }

    @Test fun predictedGateShowsBothClocksBeltAndGateThenYieldsToTheAirline() {
        val t=System.currentTimeMillis()
        val trip=leg(199,"JFKLAX",t-310*MINUTE,3)
        val scheduled=t+76*MINUTE
        val gate=Times(scheduled,prediction=scheduled-53*MINUTE)
        val air=trip.copy(belt="T4C2",dep=trip.dep.copy(gate="1",gateTime=Times(t-300*MINUTE,actual=t-310*MINUTE)),
            arr=trip.arr.copy(gateTime=gate,runway=Times(t+63*MINUTE,estimate=t+16*MINUTE)))
        fun put(f:Flight)=runBlocking{repo.modify{it.copy(local=listOf(f))}}
        fun verify(status:String) {
            ui.waitUntil(6000){ui.onAllNodesWithText(status,substring=true).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText(status,substring=true).performScrollTo().assertIsDisplayed()
            ui.onNode(hasText("T4C2") and hasContentDescription("Baggage claim")).assertIsDisplayed()
            ui.onNode(hasText("43") and hasContentDescription("Gate")).assertIsDisplayed()
        }
        put(air)
        tripText.performClick()
        verify("53m Early · Predicted")
        fun clock(ms:Long)=air.to.clock(ms,repo.ui.value.settings.clock24)
        ui.onNodeWithContentDescription("Arrival "+clock(scheduled-53*MINUTE)+
            ", originally scheduled for "+clock(scheduled)).assertIsDisplayed()
        shot("arrival-prediction")
        put(air.copy(arr=air.arr.copy(gateTime=gate.copy(estimate=scheduled+12*MINUTE))))
        verify("12m Late")
        ui.onNodeWithText("53m Early · Predicted",true,true).assertDoesNotExist()
        shot("arrival-revised")
    }

    @Test fun changedClocksAndLongGateSignsStayLegible() {
        val row=repo.ui.value.library.visible.single{it.id=="motion-199"}
        val future=row.copy(dep=row.dep.copy(gateTime=Times(row.start,row.start+38*MINUTE),gate="B109-A"),
            arr=row.arr.copy(gateTime=Times(row.end,row.end+9*MINUTE),gate="153-154 / 156",
                terminal="International"),belt="T4 Carousel 12")
        runBlocking {repo.modify{it.add(future)}}
        tripText.performClick()
        val list=ui.onNodeWithTag("detail-scroll")
        ui.onNodeWithContentDescription("Close flight").assertIsDisplayed()
        shot("gate-status")
        list.performScrollToNode(hasText("T4 Carousel 12"))
        ui.onRoot().performTouchInput { swipe(Offset(width*.40f,height*.71f),Offset(width*.42f,height*.47f),611) }
        ui.waitForIdle()
        fun legible(label:String) {
            val results=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            val copies=ui.onAllNodesWithText(label,useUnmergedTree=true)
            val count=copies.fetchSemanticsNodes().size
            assertTrue("No instance of $label",count>0)
            // The estimate can also appear in the update timeline. Check every
            // rendered copy, including the main arrival card.
            for(i in 0 until count) {
                val before=results.size
                copies[i].performSemanticsAction(
                    androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult
                ) { it(results) }
                assertTrue("No layout for $label at index $i",results.size>before)
            }
            val info=results.joinToString{ it.size.toString()+"w"+it.multiParagraph.width+"h"+it.multiParagraph.height+" over="+it.hasVisualOverflow+" ellip="+it.isLineEllipsized(0) }
            // The semantics action can return a paragraph with the parent's
            // full width even for wrap-content text. Check the actual lines.
            assertTrue(label+" "+info,results.isNotEmpty() && results.all { layout ->
                !layout.didOverflowHeight &&
                    layout.getLineEnd(layout.lineCount-1)==label.length &&
                    (0 until layout.lineCount).all { i ->
                        !layout.isLineEllipsized(i) &&
                            layout.getLineRight(i)-layout.getLineLeft(i)<=layout.size.width+1
                    }
            })
        }
        fun clock(stop:Stop,stamp:Long?)=stop.airport.clock(stamp,repo.ui.value.settings.clock24)
        shot("gate-long")
        legible("153-154 / 156")
        legible("T4 Carousel 12")
        legible(clock(future.arr,future.arr.gateTime.estimate))
        legible(clock(future.arr,future.arr.gateTime.scheduled))
    }
    @Test fun missingArrivalNeverShowsAnEarlyGateAndRecoversInPlace(){
        val t=System.currentTimeMillis()
        val leg=leg(199,"JFKLAX",t-401*MINUTE,3)
        val unconfirmed=leg.copy(arr=leg.arr.copy(gateTime=Times(t-5*MINUTE,estimate=t-11*MINUTE),
            runway=Times(t-22*MINUTE)))
        fun publish(f:Flight)=runBlocking{repo.modify{it.add(f)}}
        publish(unconfirmed)
        ui.waitUntil(6000){ui.onAllNodesWithText("Awaiting arrival").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("Awaiting arrival").assertIsDisplayed()
        ui.onNodeWithText("No recent position").assertIsDisplayed()
        ui.onNodeWithText("Estimated position").assertDoesNotExist()
        shot("awaiting-home")
        ui.onNodeWithText("AA 3").performClick()
        ui.onNodeWithText("Awaiting arrival update").assertIsDisplayed()
        ui.onNodeWithText("Arrives at gate",substring=true).assertDoesNotExist()
        ui.onNode(hasText("Last estimate ",substring=true) and hasAnyAncestor(hasTestTag("detail-status"))).assertIsDisplayed()
        shot("awaiting-detail")
        val taxi=unconfirmed.copy(arr=unconfirmed.arr.copy(runway=Times(t-22*MINUTE,actual=t-3*MINUTE)))
        publish(taxi)
        ui.waitUntil(6000){ui.onAllNodesWithText("Awaiting gate arrival").fetchSemanticsNodes().isNotEmpty()}
        ui.onNode(hasText("Landed at ",substring=true) and hasAnyAncestor(hasTestTag("detail-status"))).assertIsDisplayed()
        shot("landed-before-gate")
        publish(taxi.copy(arr=taxi.arr.copy(gateTime=Times(t-5*MINUTE,actual=t-MINUTE)),belt="14A"))
        ui.waitUntil(6000){ui.onAllNodesWithText("Baggage claim 14A").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("Awaiting gate arrival").assertDoesNotExist()
        ui.onNodeWithText("Baggage claim 14A").assertIsDisplayed()
        shot("arrival-confirmed")
    }

    @Test fun pullingDownOnTheExpandedAirportReturnsToTheSameLoweredFlight(){
        ui.onNodeWithText("AA 3").performClick()
        val close=ui.onNodeWithContentDescription("Close flight")
        val start=close.fetchSemanticsNode().boundsInRoot.center.y
        ui.onRoot().performTouchInput {
            swipe(Offset(.32f*width,start),Offset(.32f*width,height*.853f),485)
        }
        val low=close.fetchSemanticsNode().boundsInRoot.center.y
        assertTrue("Lower before opening airport",low>start+bounds.height*.11f)
        ui.onNodeWithText("JFK").performClick()
        ui.waitUntil(4000){ui.onAllNodesWithContentDescription("JFK airport map",substring=true).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithContentDescription("Open full screen map").performClick()
        val mapClose=ui.onNodeWithContentDescription("Close airport map")
        mapClose.assertIsDisplayed()
        close.assertDoesNotExist()
        ui.onNodeWithText("Gate 1 ·",substring=true).assertIsDisplayed()
        ui.onRoot().performTouchInput{swipe(Offset(width*.47f,height*.40f),Offset(width*.5f,height*.69f),391)}
        mapClose.assertIsDisplayed()
        ui.onNode(hasStateDescription("Exploring airport")).assertIsDisplayed()
        val button=mapClose.fetchSemanticsNode().boundsInRoot.center
        ui.onRoot().performTouchInput{swipe(button,button+Offset(0f,.375f*height),420)}
        mapClose.assertDoesNotExist()
        close.assertIsDisplayed()
        assertEquals("Height after airport pull",low,close.fetchSemanticsNode().boundsInRoot.center.y,2f)
        ui.onNodeWithContentDescription("JFK airport map",substring=true).assertIsDisplayed()
        shot("flight-after-airport")
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        assertEquals(start,close.fetchSemanticsNode().boundsInRoot.center.y,2f)
    }

    @Test fun airportPreviewStaysHiddenUntilChosenAndRestoresTheCorrectTerminal(){
        val first=repo.ui.value.library.visible.single{it.code=="AA 3"}
        val flight=first.copy(dep=first.dep.copy(gate="1",terminal="8"),
            arr=first.arr.copy(gate="154",terminal="TB"))
        runBlocking{repo.modify{it.add(flight)}}
        ui.onNodeWithText("AA 3").performClick()
        val close=ui.onNodeWithContentDescription("Close airport map")
        val expand=ui.onNodeWithContentDescription("Open full screen map")
        fun waitMap(name:String){
            ui.waitUntil(6000){ui.onAllNodesWithContentDescription(name,true).fetchSemanticsNodes().isNotEmpty()}
            ui.waitForIdle()
        }
        fun pausedPreview(name:String){
            waitMap(name)
            SystemClock.sleep(1070)
            ui.waitForIdle()
            close.assertDoesNotExist()
            ui.onNodeWithContentDescription("Recenter airport").assertDoesNotExist()
            expand.assertIsDisplayed()
        }
        ui.onNodeWithText("JFK").performClick()
        pausedPreview("JFK airport map")
        runBlocking{repo.modify{it.add(flight.copy(dep=flight.dep.copy(gate="A12",terminal="4")))}}
        pausedPreview("gate A12, approximate location")
        expand.performClick()
        waitMap("Close airport map")
        ui.onNodeWithText("Gate A12 ·",substring=true).assertIsDisplayed()
        ui.onNodeWithText("Gate 1 ·",substring=true).assertDoesNotExist()
        close.performClick()
        pausedPreview("JFK airport map")
        ui.onNodeWithText("LAX").performClick()
        waitMap("LAX airport map")
        expand.performClick()
        waitMap("Close airport map")
        ui.onNodeWithText("Gate 154 ·",substring=true).assertIsDisplayed()
        ui.activityRule.scenario.recreate()
        waitMap("Close airport map")
        ui.onNodeWithText("Gate 154 ·",substring=true).assertIsDisplayed()
        ui.onNodeWithText("Gate A12 ·",substring=true).assertDoesNotExist()
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        pausedPreview("LAX airport map")
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        ui.onNodeWithTag("trips-list").assertIsDisplayed()
        close.assertDoesNotExist()
    }

    @Test fun offlineTerminalsFollowTheAssignedGateAndKeepAmbiguousNumbersUnpinned(){
        val first=repo.ui.value.library.visible.single{it.code=="AA 3"}
        val row=first.copy(dep=first.dep.copy(gate="1",terminal="8"),
            arr=first.arr.copy(gate="154",terminal="TB"))
        runBlocking{repo.modify{it.add(row)}}
        ui.onNodeWithText("AA 3").performClick()
        fun gate(code:String,value:String){
            ui.onNodeWithText(code).performClick()
            ui.waitUntil(5000){ui.onAllNodesWithContentDescription(code+" airport map",substring=true).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithContentDescription("gate "+value+", approximate location",substring=true).assertIsDisplayed()
            ui.onNodeWithText("© OpenStreetMap",substring=true).assertIsDisplayed()
            shot("offline-"+code)
            ui.onNodeWithContentDescription("Open full screen map").performClick()
            ui.onNodeWithText("Gate "+value+" · Approximate location").assertIsDisplayed()
            ui.onNode(hasStateDescription("Following gate")).assertIsDisplayed()
            val terminal=if(code=="JFK")"Terminal 8" else "Terminal B"
            ui.onNodeWithText(code+" · "+terminal).assertIsDisplayed()
            ui.onNodeWithTag("terminal-options").assertDoesNotExist()
            shot("offline-"+code+"-full")
        }
        gate("JFK","1")
        ui.onNodeWithContentDescription("Close airport map").performClick()
        gate("LAX","154")
        runBlocking{repo.modify{it.add(row.copy(arr=row.arr.copy(gate="41",terminal="4")))}}
        ui.waitUntil(5000){ui.onAllNodesWithText("Gate 41 · Exact position unavailable").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("Gate changed from 154 to 41").assertIsDisplayed()
        ui.onNodeWithContentDescription("gate 154",substring=true).assertDoesNotExist()
        ui.onNode(hasStateDescription("Following gate")).assertDoesNotExist()
        shot("offline-ambiguous")
        ui.onNodeWithContentDescription("Close airport map").performClick()
        ui.onNodeWithText("No pin for gate 41").assertIsDisplayed()
        shot("ambiguous-preview")
        runBlocking{repo.modify{it.add(row)}}
        ui.waitUntil(5000){ui.onAllNodesWithText("No pin for gate 41").fetchSemanticsNodes().isEmpty()}
        ui.onNodeWithContentDescription("gate 154, approximate location",substring=true).assertIsDisplayed()
    }

    @Test fun arrivalGateStaysAssignedWhenAnotherGateIsTappedAndFollowsAChange(){
        val first=repo.ui.value.library.visible.single{it.code=="AA 3"}
        val stop=first.arr.copy(airport=repo.index["DAL"]!!,terminal="1",gate="18")
        val flight=first.copy(arr=stop)
        runBlocking{repo.modify{it.add(flight)}}
        ui.onNodeWithText("AA 3").performClick()
        ui.onNodeWithText("DAL").performClick()
        fun pin(number:String){
            val label="gate $number, approximate location"
            ui.waitUntil(5000){ui.onAllNodesWithContentDescription(label,true).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithContentDescription(label,true).assertIsDisplayed()
        }
        pin("18")
        ui.onNodeWithContentDescription("Open full screen map").performClick()
        ui.onNodeWithText("Gate 18 · Approximate location").assertIsDisplayed()
        ui.onNodeWithTag("terminal-options").assertDoesNotExist()
        val map=ui.onNode(hasStateDescription("Following gate"))
        val field=runBlocking{requireNotNull(repo.atlas.load(stop.airport,null))}
        val fit=field.camera("1","18")
        val other=requireNotNull(field.findGate("1","14")).gate.position
        map.performTouchInput{
            val scale=width/fit.span
            click(center+Offset(((other.x-fit.x)*scale).toFloat(),((fit.y-other.y)*scale).toFloat()))
        }
        ui.mainClock.advanceTimeBy(850)
        ui.waitForIdle()
        pin("18")
        ui.onNodeWithText("Reset").assertDoesNotExist()
        ui.onNodeWithText("Gate 18 · Approximate location").assertIsDisplayed()
        shot("dal-assigned")
        runBlocking{repo.modify{it.add(flight.copy(arr=stop.copy(gate="14")))}}
        pin("14")
        ui.onNodeWithText("Gate changed from 18 to 14").assertIsDisplayed()
        ui.onNodeWithContentDescription("Close airport map").performClick()
        pin("14")
    }

    @Test fun openingAirportByNameKeepsTheCorrectEndOfTheTrip(){
        val first=repo.ui.value.library.visible.single{it.code=="AA 3"}
        val f=first.copy(arr=first.arr.copy(terminal="TB",gate="154"))
        runBlocking{repo.modify{it.add(f)}}
        ui.onNodeWithText("AA 3").performClick()
        fun open(code:String,number:String) {
            ui.onNodeWithContentDescription("Open $code").performScrollTo().performClick()
            val pin="gate $number, approximate location"
            ui.waitUntil(5000){ui.onAllNodesWithContentDescription(pin,true).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithContentDescription("Expand airport map").performClick()
            ui.onNodeWithText("Gate $number · Approximate location").assertIsDisplayed()
            ui.onNodeWithTag("terminal-options").assertDoesNotExist()
            ui.onNodeWithContentDescription("Close airport map").performClick()
            ui.onNodeWithContentDescription("Close airport").performClick()
        }
        open("LAX","154")
        open("JFK","1")
    }

    @Test fun openingAWarmedFlightUsesTheNewestAssignmentImmediately(){
        val flight=repo.ui.value.library.visible.single{it.code=="AA 3"}
        // Allow both the detail preview and the Passport preview to warm up.
        ui.mainClock.advanceTimeBy(1550)
        ui.waitForIdle()
        val open=requireNotNull(ui.onNodeWithText("AA 3").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
        val corrected=flight.copy(dep=flight.dep.copy(gate="19Z",terminal="8"))
        val match=hasText("19Z") and hasContentDescription("Gate")
        ui.mainClock.autoAdvance=false
        try {
            runBlocking{repo.modify{it.add(corrected)}}
            // The current row updates before an idle premeasured card.
            ui.mainClock.advanceTimeByFrame()
            ui.runOnUiThread{assertTrue(open())}
            repeat(2){ui.mainClock.advanceTimeByFrame()}
            ui.waitForIdle()
            ui.onNode(match).assertExists()
            ui.onNode(hasText("1") and hasContentDescription("Gate")).assertDoesNotExist()
        }finally{ui.mainClock.autoAdvance=true}
        ui.onNode(match).performScrollTo().assertIsDisplayed()
        ui.onNode(match).performClick()
        ui.onNodeWithText("Gate 19Z",substring=true).assertIsDisplayed()
    }

    @Test fun openGateTracksAChangeWithdrawalAndCancellation(){
        val first=repo.ui.value.library.visible.single{it.code=="AA 3"}
        ui.onNodeWithText("AA 3").performClick()
        ui.onNode(hasText("1") and hasContentDescription("Gate")).performScrollTo().performClick()
        fun see(value:String){
            ui.waitUntil(5000){ui.onAllNodesWithText(value,substring=true).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText(value,substring=true).assertIsDisplayed()
        }
        see("Gate 1 ·")
        fun resetTop()=ui.onNodeWithContentDescription("Recenter airport").fetchSemanticsNode().boundsInRoot.top
        val controlY=resetTop()
        val corrected=first.copy(dep=first.dep.copy(gate="12B",terminal="4"))
        runBlocking{repo.modify{it.add(corrected)}}
        see("JFK · Terminal 4")
        see("Gate 12B ·")
        see("Gate changed from 1 to 12B")
        ui.onNodeWithText("Gate 1 ·",substring=true).assertDoesNotExist()
        shot("gate-changed")
        if(ui.activity.resources.configuration.screenHeightDp>=510)
            assertEquals(controlY,resetTop(),1f)
        runBlocking{repo.modify{it.add(first)}}
        see("Gate changed from 12B to 1")
        see("Gate 1 ·")
        ui.onNodeWithText("Gate 12B ·",substring=true).assertDoesNotExist()
        runBlocking{repo.modify{it.add(corrected)}}
        see("Gate changed from 1 to 12B")
        runBlocking{repo.modify{it.add(corrected.copy(dep=corrected.dep.copy(gate="")))}}
        see("Gate assignment removed")
        ui.onNodeWithText("Gate 12B ·",substring=true).assertDoesNotExist()
        shot("gate-withdrawn")
        runBlocking{repo.modify{it.add(corrected.copy(cancelled=true))}}
        see("Flight cancelled")
        ui.onNodeWithText("JFK · Terminal 4").assertDoesNotExist()
        ui.onNodeWithText("Gate 12B",substring=true).assertDoesNotExist()
        shot("gate-cancelled")
        runBlocking{repo.modify{it.drop(first.key)}}
        see("Trip no longer available")
        ui.onNodeWithContentDescription("Close airport map").assertDoesNotExist()
    }
    // Locate the visible lavender disk and white hairline in the recorded
    // pixels. Inject a real tap at that center, not an accessibility click.
    private fun touchPortrait(limit:Float,flat:Boolean=false) {
        ui.waitForIdle()
        // The Close button appears before the camera finishes expanding.
        // Read the same root that will receive the tap, and require two
        // consecutive frames with the portrait in the same place.
        val scale=ui.activity.resources.displayMetrics.density
        val root=ui.onRoot()
        var target:Offset?=null
        ui.waitUntil(8000) {
            val prior=target
            val bitmap=root.captureToImage().asAndroidBitmap()
            target=if(flat && !showsFlatChart(bitmap,limit)) {
                bitmap.recycle()
                null
            } else try {
                shownPortrait(bitmap,scale,limit).let{Offset(it.x,it.y)}
            } catch(_:IllegalStateException) {
                // No visible ring during the handoff. shownPortrait recycles its frame.
                null
            }
            val point=target
            prior!=null && point!=null && (point-prior).getDistance()<=2f*scale
        }
        // Retry only the observation. A missed tap must still fail the test.
        root.performTouchInput{click(requireNotNull(target))}
        ui.waitForIdle()
    }
    @Test fun mapPortraitFindsTheRightPassengerRaisesTheSheetAndHonorsRevocation(){
        val t=System.currentTimeMillis()+3*HOUR
        val friend=TravelFriend("shared-zoe","Zoe","Zoe Flynn",true,true)
        val contacts=listOf("Alex","Bailey","Cleo","Fatima","Noah","Rey").map{
            TravelFriend("shared-$it",it,it,true,false)
        }+friend
        val zoe=leg(180,"SFOJFK",t,817).copy(mine=false,owner="Zoe",user=friend.id,sharedTraveler=true)
        val alex=leg(181,"SFOLAX",t+HOUR,818).copy(mine=false,owner="Alex",user=contacts[0].id,sharedTraveler=true)
        val followed=leg(182,"SFOBOS",t+10*HOUR,819).copy(mine=false,owner="Following")
        val mine=leg(183,"LAXSFO",t+7*HOUR,820)
        val rows=listOf(zoe,alex,mine,followed)
        fun publish(values:List<Flight>,hide:Boolean=false)=runBlocking {
            repo.modify{lib-> lib.copy(local=values,cloud=lib.cloud.copy(
                initial="M",friends=if(hide)contacts.dropLast(1)+friend.copy(incomingHidden=true) else contacts))}
        }
        fun update(visible:Boolean,paths:Boolean=true,flat:Boolean=false)=runBlocking {
            repo.settings{it.copy(showMeInFriends=visible,showMeEverywhere=false,mapRoutes=paths,
                mapStyle=if(flat)"Flat" else "Globe",mapLabels=true)}
        }
        val actions=androidx.compose.ui.semantics.SemanticsActions.CustomActions
        val mapActions=SemanticsMatcher.keyIsDefined(actions)
        fun jumps()=ui.onAllNodes(mapActions,useUnmergedTree=true).fetchSemanticsNodes()
            .flatMap{it.config[actions]}.filter{it.label.startsWith("Show ") && it.label.contains("flights, ")}
        fun expect(vararg names:String){
            ui.waitUntil(8000){jumps().map{it.label}.sorted()==names.sorted()}
            ui.waitForIdle()
        }
        fun choose(name:String){
            val filter=ui.onNodeWithTag("friend-filter")
            filter.performScrollToNode(hasText(name))
            ui.onNode(hasText(name) and hasAnyAncestor(hasTestTag("friend-filter"))).performClick()
            ui.waitForIdle()
        }
        fun selected(name:String)=ui.onNode(hasText(name) and isSelected() and
            hasAnyAncestor(hasTestTag("friend-filter"))).assertIsDisplayed()
        val me="Show my flights, LAX to SFO"
        val friendA="Show Alex’s flights, SFO to LAX"
        val friendZ="Show Zoe Flynn’s flights, SFO to JFK"
        update(true)
        publish(rows)
        ui.onNodeWithText("Friends").performClick()
        expect(friendA,friendZ,me)
        shot("travellers-overlap")
        val delayed=jumps().single{it.label==friendZ}
        publish(rows,true)
        expect(friendA,me)
        ui.runOnIdle{assertFalse(delayed.action())}
        ui.onNodeWithText("AA 817").assertDoesNotExist()
        update(false)
        publish(listOf(zoe,mine,followed))
        expect(friendZ)
        shot("travellers-home")
        val height=panel
        ui.onRoot().performTouchInput{
            swipe(Offset(width*.41f,this.height*(height+.077f)),Offset(width*.41f,this.height*.875f),480)
        }
        assertTrue("Reveal the globe before tapping",panel>height+.08f)
        shot("travellers-low")
        touchPortrait(panel)
        selected("Zoe")
        assertEquals("Tap should reveal the list",height,panel,.035f)
        ui.onNodeWithText("AA 817").assertIsDisplayed()
        ui.onNodeWithText("AA 819").assertDoesNotExist()
        shot("travellers-selected")
        choose("Everyone")
        ui.onNodeWithContentDescription("Expand map").performClick()
        ui.waitUntil(2700){ ui.onNodeWithContentDescription("Close map").isDisplayed() }
        ui.onNodeWithContentDescription("Close map").assertIsDisplayed()
        shot("travellers-expanded")
        touchPortrait(.80f)
        ui.onNodeWithContentDescription("Close map").assertDoesNotExist()
        selected("Zoe")
        choose("Everyone")
        update(false,flat=true)
        expect(friendZ)
        shot("travellers-flat")
        touchPortrait(panel,flat=true)
        selected("Zoe")
        update(false,paths=false,flat=true)
        expect()
        choose("Everyone")
        update(true,flat=true)
        expect(friendZ,me)
        val action=jumps().single{it.label==me}
        ui.runOnIdle{assertTrue(action.action())}
        ui.waitForIdle()
        selected("Me")
        ui.onNodeWithText("AA 820").assertIsDisplayed()
        choose("Everyone")
        update(false)
        publish(listOf(zoe))
        expect(friendZ)
        ui.onNodeWithContentDescription("Expand map").performClick()
        ui.waitUntil(2700){ ui.onNodeWithContentDescription("Close map").isDisplayed() }
        ui.onNodeWithContentDescription("Close map").assertIsDisplayed()
        publish(listOf(zoe),true)
        ui.waitUntil(5000){ui.onAllNodesWithText("Trip no longer available").fetchSemanticsNodes().isNotEmpty()}
        expect()
    }
    @Test fun friendsPickerRestoresItsSearchAndDismissesWithoutReplacingTheSelection(){
        val names=listOf("Alex","Bea","Cam","Dee","Eli","Fatima","Gwen","Harper","Indy","Zoe")
        val people=names.map{TravelFriend("shared-$it",it,it+" Parker",true,false)}
        val next=leg(192,"SFOJFK",System.currentTimeMillis()+2*DAY,827)
            .copy(mine=false,user=people.first().id,owner="Alex",sharedTraveler=true)
        runBlocking{
            repo.settings{it.copy(showMeInFriends=false)}
            repo.modify{lib->lib.copy(local=listOf(next),cloud=lib.cloud.copy(friends=people))}
        }
        val everyone=ui.onNode(hasText("Everyone") and hasAnyAncestor(hasTestTag("friend-filter")))
        val panel=ui.onNodeWithTag("friend-chooser")
        fun open(){
            everyone.assertIsSelected().performTouchInput{longClick()}
            panel.assertIsDisplayed()
            ui.onNodeWithContentDescription("Customize Friends").assertDoesNotExist()
        }
        fun closed(){
            panel.assertDoesNotExist()
            everyone.assertIsSelected()
            ui.onNodeWithText("AA 827").assertIsDisplayed()
        }
        ui.onNodeWithText("Friends").performClick()
        open()
        ui.onNodeWithTag("jump-query").performTextInput("Zo")
        ui.activityRule.scenario.recreate()
        panel.assertIsDisplayed()
        ui.onNodeWithText("Zoe Parker").assertIsDisplayed()
        ui.onNodeWithText("Alex Parker").assertDoesNotExist()
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        closed()
        open()
        val pos=ui.onNodeWithTag("friend-grab").fetchSemanticsNode().boundsInRoot.center
        ui.onRoot().performTouchInput{swipe(pos,pos+Offset(0f,height*.37f),410)}
        closed()
        open()
        ui.onNodeWithTag("jump-list").performTouchInput{swipe(Offset(width*.5f,height*.19f),Offset(width*.5f,height*.76f),260)}
        closed()
        open()
        ui.onNodeWithContentDescription("Reorder Friends").performClick()
        ui.onNodeWithContentDescription("Reorder Alex Parker").performClick()
        ui.onNodeWithText("Move down").performClick()
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        closed()
        assertTrue(repo.ui.value.library.friendOrder.isEmpty())
    }

    @Test fun jumpFromTodayReorderByDragAndFindSomeoneOffScreen(){
        val t=System.currentTimeMillis()
        val people=listOf("Alex","Bea","Cam","Dee","Eli","Fatima","Gwen","Harper","Indy",
            "Jo","Kai","Leo","Mia","Noah","Rae","Sam","Tom","Val","Zoe").map{
            TravelFriend("shared-$it",it,it+" Parker",true,false)
        }
        val active=leg(190,"SFOJFK",t-HOUR,825).copy(mine=false,user=people.first().id,owner="Alex",sharedTraveler=true)
        val next=leg(191,"JFKMIA",t+2*DAY,826).copy(mine=false,user=people.last().id,owner="Zoe",sharedTraveler=true)
        runBlocking{
            repo.settings{it.copy(showMeInFriends=false)}
            repo.modify{lib->lib.copy(local=listOf(active,next),cloud=lib.cloud.copy(friends=people))}
        }
        fun strip(name:String)=ui.onNode(hasText(name) and hasAnyAncestor(hasTestTag("friend-filter")))
        fun picker(name:String)=ui.onNode(hasText(name) and hasAnyAncestor(hasTestTag("jump-list")))
        fun hold(name:String){
            ui.onNodeWithTag("friend-filter").performScrollToNode(hasText(name))
            strip(name).performTouchInput {longClick()}
            ui.onNodeWithText("Jump to Friend").assertIsDisplayed()
        }
        ui.onNodeWithText("Friends").performClick()
        strip("Today").assertIsSelected()
        ui.onNodeWithText("AA 825").assertIsDisplayed()
        ui.onNodeWithText("AA 826").assertDoesNotExist()
        hold("Today")
        shot("friends-jump")
        ui.onNodeWithTag("jump-query").performTextInput("Zo")
        picker("Zoe Parker").assertIsDisplayed().performClick()
        strip("Zoe").assertIsDisplayed().assertIsSelected()
        ui.onNodeWithText("AA 826").assertIsDisplayed()
        ui.onNodeWithText("AA 825").assertDoesNotExist()
        hold("Everyone")
        ui.onNodeWithContentDescription("Reorder Friends").performClick()
        val first=ui.onNodeWithContentDescription("Reorder Alex Parker").assertIsDisplayed()
        val second=ui.onNodeWithContentDescription("Reorder Bea Parker").assertIsDisplayed()
        val distance=second.fetchSemanticsNode().boundsInRoot.center.y-first.fetchSemanticsNode().boundsInRoot.center.y
        shot("friends-order")
        second.performTouchInput {swipe(center,center-Offset(0f,distance*1.36f),456)}
        ui.waitForIdle()
        second.assertIsDisplayed()
        first.assertIsDisplayed()
        assertTrue("Second friend should lead",second.fetchSemanticsNode().boundsInRoot.top<
            first.fetchSemanticsNode().boundsInRoot.top)
        shot("friends-sorted")
        assertTrue(repo.ui.value.library.friendOrder.isEmpty())
        ui.onNodeWithText("Done").performClick()
        ui.waitUntil(5000){repo.ui.value.library.friendOrder.firstOrNull()==people[1].id}
        assertTrue(repo.ui.value.library.pendingChanges.isEmpty())
        hold("Everyone")
        ui.onNodeWithContentDescription("Reorder Friends").performClick()
        // A new sheet has a new semantics tree. Do not reuse the handles
        // from the earlier drag after dismissing and opening the picker.
        fun alex()=ui.onNodeWithContentDescription("Reorder Alex Parker")
        fun bea()=ui.onNodeWithContentDescription("Reorder Bea Parker")
        alex().assertIsDisplayed().performClick()
        ui.onNodeWithText("Move up").performClick()
        ui.waitForIdle()
        alex().assertIsDisplayed()
        bea().assertIsDisplayed()
        assertTrue(alex().fetchSemanticsNode().boundsInRoot.top<bea().fetchSemanticsNode().boundsInRoot.top)
        ui.onNodeWithContentDescription("Cancel reordering").performClick()
        ui.onNodeWithContentDescription("Close friends").performClick()
        assertEquals(people[1].id,repo.ui.value.library.friendOrder.first())
        strip("Zoe").assertIsSelected()
    }

    @Test fun flightNumberInDetailCopiesWithoutDismissingTheTrip(){
        ui.onNodeWithText("AA 3").performClick()
        val title=ui.onNode(hasText("AA 3") and hasAnyAncestor(hasTestTag("detail-scroll")))
        title.assertHasClickAction().performTouchInput{click()}
        val clipboard=ui.activity.getSystemService(android.content.ClipboardManager::class.java)
        ui.runOnIdle{assertEquals("AA 3",clipboard.primaryClip?.getItemAt(0)?.text.toString())}
        ui.onNodeWithContentDescription("Close flight").assertIsDisplayed()
    }

    @Test fun revokedFriendDoesNotLeaveAStaleDetail(){
        val mine=repo.ui.value.library.visible.single{it.code=="AA 3"}
        val guest=mine.copy(user="guest-revoke",owner="Example",mine=false,sharedTraveler=true,
            number="817",dep=mine.dep.copy(gate="80X"))
        runBlocking{repo.modify{it.add(guest)}}
        ui.onNodeWithText("Friends").performClick()
        ui.onNodeWithText("AA 817").performClick()
        ui.onNode(hasText("80X") and hasContentDescription("Gate")).performScrollTo().assertIsDisplayed()
        runBlocking{repo.modify{it.drop(guest.key)}}
        ui.waitUntil(5000){ui.onAllNodesWithText("Trip no longer available").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("80X").assertDoesNotExist()
        ui.onNodeWithText("Back to flights").performClick()
        ui.onNodeWithText("My Flights").performClick()
        assertTrue(repo.ui.value.library.visible.any{it.key==mine.key})
        ui.onNodeWithText("AA 3").assertIsDisplayed()
    }
    @Test fun locationOnAnAirportMapIsExplicitTemporaryAndBoundToTheField(){
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("fieldLocation")=="JFK")
        ui.onNodeWithText("AA 3").performClick()
        fun gate(value:String,code:String){
            ui.onNode(hasText(value) and hasContentDescription("Gate")).performScrollTo().performClick()
            val find=hasContentDescription("Find me at "+code)
            ui.waitUntil(8000){ui.onAllNodes(find).fetchSemanticsNodes().isNotEmpty()}
            ui.onAllNodesWithText("Your location",substring=true).assertCountEquals(0)
            ui.onNode(find).assertIsDisplayed().performClick()
        }
        gate("1","JFK")
        val located=hasText("Your location · Accuracy",substring=true)
        ui.waitUntil(21500){ui.onAllNodes(located).fetchSemanticsNodes().isNotEmpty()}
        ui.onNode(hasContentDescription("showing your location",substring=true)).assertIsDisplayed()
        ui.onNode(hasContentDescription("FAA airport diagram",substring=true)).assertIsDisplayed()
        shot("field-near")
        ui.onNodeWithContentDescription("Hide my location").performClick()
        ui.onNode(located).assertDoesNotExist()
        ui.onNodeWithContentDescription("Close airport map").performClick()
        gate("43","LAX")
        val outside=hasText("Your location is outside the LAX map.")
        ui.waitUntil(21500){ui.onAllNodes(outside).fetchSemanticsNodes().isNotEmpty()}
        ui.onNode(located).assertDoesNotExist()
        ui.onNodeWithContentDescription("Find me at LAX").assertIsDisplayed()
        shot("field-away")
    }

    @Test fun checkInUsesTheScheduledDeadlineAndShowsTheOperatingAirline(){
        val row=repo.ui.value.library.visible.single{it.number=="3"}
        val changed=row.copy(operatingCode="BA 997",dep=row.dep.copy(
            checkInOpen=row.originalStart-DAY,checkInClose=row.originalStart-HOUR),
            ticket=Ticket(booking="SAMPLE"))
        runBlocking{repo.modify{it.copy(local=it.local.map{v->if(v.id==row.id)changed else v})}}
        ui.onNodeWithText("AA 3").performClick()
        ui.onNodeWithContentDescription("Flight menu").performClick()
        ui.onNodeWithText("Airline check-in").performClick()
        ui.onAllNodesWithText("SAMPLE").onLast().assertIsDisplayed()
        ui.onNodeWithText("Deadline").assertIsDisplayed()
        ui.onNodeWithText("www.britishairways.com").assertExists()
        ui.onNodeWithText("www.aa.com").assertExists()
        shot("check-in")
        ui.onNodeWithText("Copy").performClick()
        ui.onNodeWithText("Copied").assertIsDisplayed()
        val clipboard=ui.activity.getSystemService(android.content.ClipboardManager::class.java)
        assertEquals("SAMPLE",clipboard.primaryClip?.getItemAt(0)?.text.toString())
        assertTrue(clipboard.primaryClipDescription?.extras?.getBoolean("android.content.extra.IS_SENSITIVE")==true)
        clipboard.clearPrimaryClip()
        ui.onNodeWithContentDescription("Close check-in").performClick()
        ui.onNodeWithContentDescription("Flight menu").performClick()
        ui.onNodeWithText("Gate and status").performClick()
        ui.onNodeWithText("Check-in closes").performScrollTo().assertIsDisplayed()
        shot("day-of")
    }

    @Test fun divertedTripNeverShowsTheOriginalGateOrIssuesTransferDirections(){
        val t=System.currentTimeMillis()
        val row=leg(711,"JFKLAX",t-90*MINUTE,number=3)
        val pending=row.copy(arr=row.arr.copy(gate="OLDGATE",terminal="WRONGTERM",predictedGate="OLDPRED"),
            belt="OLDBELT",updates=listOf(Update(t-2*MINUTE,"status","Diverted",phase=Phase.DIVERTED)))
        fun put(f:Flight){runBlocking {repo.modify{ Library(local=listOf(f),cloud=Snapshot(accountId="sample",refreshedAt=t)) }}}
        fun noGate(){
            for(label in listOf("OLDGATE","WRONGTERM","OLDPRED","OLDBELT","Leave for the airport"))
                ui.onNodeWithText(label,substring=true,useUnmergedTree=true).assertDoesNotExist()
        }
        put(pending)
        text("Originally scheduled for LAX").assertIsDisplayed()
        noGate()
        shot("diversion-home")
        tripText.performClick()
        text("Diversion airport pending").performScrollTo().assertIsDisplayed()
        noGate()
        shot("diversion-wait")
        put(pending.copy(divertedTo=repo.index["DEN"]))
        text("Arrival time pending").performScrollTo().assertIsDisplayed()
        ui.onNode(hasText("Diverted to DEN") and hasAnyAncestor(hasTestTag("detail-scroll")),
            useUnmergedTree=true).assertExists()
        noGate()
        shot("diversion-detail")
        ui.onNodeWithContentDescription("Open full screen map").performClick()
        ui.waitUntil(5000){ui.onNodeWithText("JFK → DEN  ·  Diverted").isDisplayed()}
        ui.onNodeWithContentDescription("Close map").performClick()
        ui.waitUntil(5000){ui.onNodeWithContentDescription("Flight menu").isDisplayed()}
        ui.onNodeWithContentDescription("Flight menu").performClick()
        ui.onNodeWithText("Gate and status").performClick()
        text("Diverted to").assertIsDisplayed()
        text("DEN").assertIsDisplayed()
        noGate()
        shot("diversion-brief")
    }

    @Test fun gateDepartureTracksRemainingStopsAndKeepsTheTimelineAvailable(){
        val t=System.currentTimeMillis()
        val plane=Equipment(tail="N123XY",model="Airbus A321")
        val trip=leg(199,"JFKLAX",t+4*HOUR,3).copy(equipment=plane,
            updates=List(8){Update(t-it*MINUTE,"schedule","Changed gate time")})
        fun prior(id:Int,route:String,start:Long):Inbound {
            val f=leg(id,route,start,id)
            return Inbound(f.id,f.code,f.dep,f.arr,plane)
        }
        val last=prior(42,"BOSJFK",t+2*HOUR)
        val first=prior(41,"PHLBOS",t-25*MINUTE)
        val linked=trip.copy(inbound=listOf(last,first))
        fun put(f:Flight){
            runBlocking{repo.modify{it.copy(local=listOf(f))}}
            ui.waitForIdle()
        }
        fun status(label:String):SemanticsNodeInteraction {
            val match=hasText(label,substring=true) and hasAnyAncestor(hasTestTag("detail-status"))
            ui.waitUntil(7000){ui.onAllNodes(match).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithTag("status-updates").assertDoesNotExist()
            ui.onNodeWithText("Updates  8").assertDoesNotExist()
            return ui.onNode(match).assertIsDisplayed()
        }
        put(linked)
        tripText.performClick()
        status("Gate Departure in")
        status("Your plane is 2 stops away")
        shot("two-stops")
        val landed=first.copy(arrival=first.arrival.copy(runway=Times(actual=t-MINUTE)))
        put(linked.copy(inbound=listOf(last,landed)))
        status("Your plane is 1 stop away")
        text("Your plane is 2 stops away").assertDoesNotExist()
        shot("one-stop")
        put(linked.copy(dep=trip.dep.copy(gateTime=Times(trip.start,prediction=trip.start+12*MINUTE))))
        status("Predicted ")
        status(" · 2 stops away")
        put(linked.copy(dep=trip.dep.copy(boarding="Last call",boardingUpdated=t-MINUTE)))
        status("Last call")
        ui.onNodeWithText("stops away",substring=true).assertDoesNotExist()
        put(linked.copy(equipment=plane.copy(tail="N999ZZ")))
        status("Aircraft assignment updated")
        val air=last.copy(departure=last.departure.copy(runway=Times(actual=t-MINUTE)))
        put(linked.copy(inbound=listOf(air,first)))
        status("Flying from BOS · 1 stop away")
        put(linked.copy(inbound=listOf(last.copy(arrival=last.arrival.copy(runway=Times(actual=t))))))
        status("Your plane has landed at JFK")
        put(linked.copy(inbound=listOf(last.copy(arrival=last.arrival.copy(gateTime=Times(actual=t))))))
        status("Inbound aircraft has arrived")
        shot("plane-here")
        put(trip)
        status("Scheduled")
        ui.onNodeWithContentDescription("Flight menu").performClick()
        ui.onNodeWithText("All updates").performClick()
        ui.onAllNodesWithText("Changed gate time",substring=true).onFirst().assertIsDisplayed()
    }

    @Test fun tappingTheStopCountOpensTheAircraftForAFollowedFlight(){
        val t=System.currentTimeMillis()
        val f=leg(42,"BOSJFK",t+HOUR,42)
        val prior=Inbound(f.id,f.code,f.dep,f.arr,f.equipment)
        val followed=leg(199,"JFKLAX",t+4*HOUR,3).copy(mine=false,inbound=listOf(prior),
            updates=listOf(Update(t,"schedule","Gate changed")))
        runBlocking{repo.modify{it.copy(local=listOf(followed))}}
        ui.onNodeWithText("Friends").performClick()
        ui.waitUntil(6000){tripText.isDisplayed()}
        tripText.performClick()
        ui.onNodeWithText("Your plane is 1 stop away").assertIsDisplayed().performClick()
        ui.waitUntil(6000){text("Where’s My Plane?").isDisplayed()}
        text("Where’s My Plane?").assertIsDisplayed()
        text("INBOUND AIRCRAFT").assertIsDisplayed()
        shot("followed-plane")
    }

    @Test fun briefFollowsTheInboundLegAndHandlesADiversion(){
        val row=repo.ui.value.library.visible.single{it.number=="3"}
        val t=System.currentTimeMillis()
        val prior=leg(722,"BOSJFK",t-40*MINUTE,number=42)
        val inbound=Inbound(prior.id,prior.code,prior.dep,prior.arr.copy(gateTime=Times(t-10*MINUTE,t+5*MINUTE)))
        fun set(leg:Inbound){
            val updated=row.copy(inbound=listOf(leg),leaveAt=row.start-4*HOUR,dep=row.dep.copy(
                temperatureC=12,weather="Mostly cloudy",weatherUpdated=t,airportDelay=12,delayExpires=t+HOUR),
                arr=row.arr.copy(weather="Clear",weatherUpdated=t-5*HOUR,temperatureC=16),
                operations=listOf(
                    FlightNotice("Concourse work","Use the bridge",airport="LAX",starts=t+2*HOUR,ends=t+5*HOUR),
                    FlightNotice("Expired restriction",airport="JFK",ends=t-1)))
            runBlocking {repo.modify{it.add(updated)}}
        }
        set(inbound)
        tripText.performClick()
        ui.onNodeWithContentDescription("Flight menu").performClick()
        ui.onNodeWithText("Gate and status").performClick()
        ui.onNodeWithText("Flying in from BOS").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("JFK weather").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("LAX · Saved weather").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("LAX · Concourse work").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("JFK · Expired restriction").assertDoesNotExist()
        ui.onNodeWithText("Read flight status aloud").performScrollTo().assertIsDisplayed()
        shot("brief")
        // Never start audio on an emulator with an installed voice. On a stock
        // system image, verify the unsupported case and that the control recovers.
        val providers=ui.activity.packageManager.queryIntentServices(
            android.content.Intent(android.speech.tts.TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE),0)
        if(providers.isEmpty()){
            ui.onNodeWithText("Read flight status aloud").performClick()
            ui.waitUntil(10_000){ui.onAllNodesWithText("No installed English voice",substring=true)
                .fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("Stop reading").assertDoesNotExist()
            ui.onNodeWithText("Read flight status aloud").performScrollTo().assertIsDisplayed()
        }
        set(inbound.copy(divertedTo=repo.index["PHL"]))
        ui.onNodeWithText("Flying in from BOS").assertDoesNotExist()
        ui.onNodeWithText("JFK weather").assertExists()
        set(inbound.copy(arrival=inbound.arrival.copy(gateTime=Times(t-10*MINUTE,actual=t-1))))
        ui.onNodeWithText("Aircraft at JFK").performScrollTo().performClick()
        ui.onNodeWithText("AA 42",substring=true).assertExists()
    }

    @Test fun previousFlightUpdatesItsGateAndLosesTheMapAfterAnAircraftChange(){
        val t=System.currentTimeMillis()
        val plane=Equipment(tail="N123XY",model="Airbus A321")
        val row=repo.ui.value.library.visible.single{it.code=="AA 3"}.copy(equipment=plane)
        val prior=leg(729,"BOSJFK",t-55*MINUTE,number=42)
        val late=Inbound(prior.id,prior.code,prior.dep,prior.arr.copy(
            gateTime=Times(t+8*MINUTE,t-4*MINUTE),runway=Times(),terminal="8",gate="3"),plane)
        fun put(linked:Inbound,aircraft:Equipment=plane){
            runBlocking{repo.modify{it.add(row.copy(inbound=listOf(linked),equipment=aircraft))}}
            ui.waitForIdle()
        }
        fun see(title:String){
            ui.waitUntil(5000){ui.onAllNodesWithText(title,substring=true).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText(title,substring=true).assertIsDisplayed()
        }
        put(late)
        tripText.performClick()
        ui.onNodeWithTag("detail-scroll").performScrollToNode(hasText("Arrival unconfirmed"))
        text("Arrival unconfirmed").performScrollTo().assertIsDisplayed()
        text("12m early").assertDoesNotExist()
        text("IN THE AIR").assertDoesNotExist()
        shot("inbound-pending")
        val landed=late.copy(arrival=late.arrival.copy(runway=Times(actual=t-2*MINUTE)))
        put(landed)
        text("Landed · Gate arrival pending").performScrollTo().assertIsDisplayed()
        val atGate=landed.copy(arrival=landed.arrival.copy(gateTime=Times(t+8*MINUTE,actual=t-MINUTE)))
        put(atGate)
        text("9m early").performScrollTo().assertIsDisplayed()
        text("9m early").performClick()
        val gate=hasText("3") and hasContentDescription("Gate")
        ui.onNode(gate).performScrollTo().assertIsDisplayed()
        val sign=ui.onNode(gate).fetchSemanticsNode().boundsInRoot
        val actions=ui.onNodeWithTag("detail-actions").fetchSemanticsNode().boundsInRoot
        assertTrue("Gate $sign under the action bar $actions",sign.bottom<=actions.top)
        shot("inbound-arrived")
        ui.onNode(gate).performClick()
        see("Gate 3 ·")
        val corrected=atGate.copy(arrival=atGate.arrival.copy(gate="12B",terminal="4"))
        put(corrected)
        see("Gate changed from 3 to 12B")
        see("Gate 12B ·")
        shot("inbound-gate")
        put(corrected,plane.copy(tail="N830EX"))
        see("Aircraft assignment updated")
        ui.onNodeWithText("Gate 12B ·",substring=true).assertDoesNotExist()
        shot("inbound-reassigned")
        ui.onNodeWithText("Go back").performClick()
        ui.onNodeWithText("Go back").assertDoesNotExist()
        ui.onNodeWithTag("detail-scroll").performScrollToNode(hasText("AIRCRAFT CHANGE"))
        text("AIRCRAFT CHANGE").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("AA 42",substring=true).assertDoesNotExist()
    }

    @Test fun shareEditorKeepsTheChosenInkAndFramingWhenTheActivityReopens(){
        val year=repo.ui.value.library.visible.filter{it.isPast(System.currentTimeMillis())}.maxOf{it.travelDate.year}
        ui.onNodeWithText("Passport").performClick()
        ui.onNodeWithTag("passport-list").performScrollToNode(hasText("Your $year Passport"))
        ui.onNodeWithText("Your $year Passport").performClick()
        ui.onNodeWithTag("review-page-0").performTouchInput{longClick(center,760)}
        fun ready(){
            ui.waitUntil(6000){ui.onAllNodesWithTag("share-preview").fetchSemanticsNodes().isNotEmpty()}
            ui.waitForIdle()
        }
        fun shotPixels():Bitmap{
            ready()
            return ui.onNodeWithTag("share-preview").captureToImage().asAndroidBitmap()
        }
        fun different(a:Bitmap,b:Bitmap):Float{
            assertEquals(a.width,b.width)
            assertEquals(a.height,b.height)
            var changed=0
            var samples=0
            for(y in 4 until a.height-4 step 2)for(x in 4 until a.width-4 step 2){
                samples++
                val first=android.graphics.Color.red(a.getPixel(x,y))
                val second=android.graphics.Color.red(b.getPixel(x,y))
                if(kotlin.math.abs(first-second)>24)changed++
            }
            return changed/samples.toFloat()
        }
        ready()
        ui.onNodeWithText("Stamp").performClick()
        ui.onNodeWithText("Square").performClick()
        ui.onNodeWithText("Night").performClick()
        val start=shotPixels()
        val box=ui.onNodeWithText("Cutout").fetchSemanticsNode()
        val footer=ui.onNodeWithText("Save").fetchSemanticsNode().boundsInRoot.top
        val background=ui.onNodeWithText("Photo").fetchSemanticsNode()
        if(ui.activity.resources.configuration.fontScale<=1.35f){
            assertTrue("Cutout must be fully within the viewport",
                box.boundsInRoot.width>=box.size.width-2f)
            assertTrue("Photo must be clear of the action bar",
                background.boundsInRoot.height>=background.size.height-2f && background.boundsInRoot.bottom<footer)
        }
        ui.onNodeWithTag("share-preview").performTouchInput{
            swipe(Offset(width*.64f,height*.47f),Offset(width*.37f,height*.48f),481)
        }
        val changed=shotPixels()
        assertTrue("Dragging should visibly move the stamp",different(start,changed)>.022f)
        shot("share-position")
        ui.activityRule.scenario.recreate()
        ready()
        for(choice in listOf("Stamp","Night","Square"))ui.onNodeWithText(choice).assertIsSelected()
        val restored=shotPixels()
        assertTrue("Framing restored",different(changed,restored)<.012f)
        ui.onNodeWithContentDescription("Reset placement").performClick()
        assertTrue("Reset returns to centered stamp",different(start,shotPixels())<.012f)
        ui.onNodeWithContentDescription("Close sharing").performClick()
        ui.onNodeWithTag("review-page-0").assertIsDisplayed()
    }
    @Test fun annualTurnsShowBothLayersAndAllowSharing(){
        val year=repo.ui.value.library.visible.filter{it.isPast(System.currentTimeMillis())}.maxOf{it.travelDate.year}
        ui.onNodeWithText("Passport").performClick()
        ui.onNodeWithTag("passport-list").performScrollToNode(hasText("Your $year Passport"))
        ui.onNodeWithText("Your $year Passport").performClick()
        ui.onNodeWithTag("review-page-0").assertIsDisplayed()
        shot("year-cover")
        ui.onNodeWithTag("annual-pages").performTouchInput {
            swipe(Offset(width*.78f,height*.48f),Offset(width*.15f,height*.44f),515)
        }
        ui.onNodeWithTag("review-page-1").assertIsDisplayed()
        val navHeight=ui.activity.window.decorView.rootWindowInsets?.stableInsetBottom?:0
        val hint=ui.onNodeWithTag("review-hint").fetchSemanticsNode().boundsInRoot
        assertTrue("Page hint overlaps navigation ($hint, bottom $navHeight)",hint.bottom<=bounds.bottom-navHeight+1)
        shot("year-calendar")
        ui.onNodeWithContentDescription("Turn lights off").performClick()
        ui.onNodeWithContentDescription("Turn lights on").assertIsDisplayed()
        shot("year-uv")
        ui.onNodeWithContentDescription("Next page").performClick()
        ui.onNodeWithTag("review-page-2").assertIsDisplayed()
        shot("year-earth-uv")
        ui.onNodeWithTag("review-page-2").performTouchInput{longClick(center,760)}
        ui.waitUntil(6000){ui.onAllNodesWithTag("share-preview").fetchSemanticsNodes().isNotEmpty()}
        shot("year-share")
        ui.onNodeWithText("Stamp").performClick()
        ui.onNodeWithText("Cutout").performClick()
        ui.waitUntil(6000){ui.onAllNodesWithTag("share-preview").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("Transparent PNG").assertExists()
        shot("year-stamp")
        ui.onNodeWithText("Square").performClick()
        ui.onNodeWithTag("share-preview").performTouchInput{
            swipe(Offset(width*.6f,height*.5f),Offset(width*.35f,height*.3f),472)
        }
        ui.onNodeWithContentDescription("Reset placement").performClick()
        ui.onNodeWithContentDescription("Next stat").performClick()
        ui.onNodeWithContentDescription("Close sharing").performClick()
        ui.onNodeWithContentDescription("Previous page").performClick()
        ui.onNodeWithTag("review-page-1").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Turn lights off").assertIsDisplayed()
        ui.onNodeWithContentDescription("Close report").performClick()
        ui.onNodeWithTag("passport-list").assertIsDisplayed()
    }

    @Test fun sheetsFollowTheFingerCancelAndReturnToTheSamePlace(){
        val root=ui.onRoot()
        val h=bounds.height
        fun pull(tag:String){
            val title=ui.onNodeWithTag(tag+"-title")
            val origin=title.fetchSemanticsNode().boundsInRoot
            val start=Offset(origin.left+origin.width*.28f,origin.center.y)
            root.performTouchInput{
                down(start)
                moveTo(start+Offset(0f,h*.07f),70)
                moveTo(start+Offset(0f,h*.16f),106)
            }
            val moved=title.fetchSemanticsNode().boundsInRoot
            assertTrue(tag+" follows drag",(moved.center.y-start.y)/h in .103f.. .184f)
            shot(tag+"-holding")
            root.performTouchInput{
                moveTo(start+Offset(0f,h*.03f),150)
                advanceEventTime(150)
                up()
            }
            assertEquals(start.y,title.fetchSemanticsNode().boundsInRoot.center.y,3f)
            root.performTouchInput{swipe(start,start+Offset(0f,h*.51f),516)}
            ui.onNodeWithTag(tag+"-title").assertDoesNotExist()
        }
        val initial=panel
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Friends’ Flights").assertExists()
        shot("settings-open")
        val about=ui.onNodeWithText("About Airframe")
        about.performScrollTo()
        val beforeAbout=about.fetchSemanticsNode().boundsInRoot.center.y
        about.performClick()
        ui.onNodeWithText("Airframe").assertIsDisplayed()
        ui.onNodeWithText("On this phone").assertIsDisplayed()
        shot("about-top")
        val license=ui.onNodeWithText("Airline Tails")
        license.performScrollTo()
        shot("license-link")
        license.performClick()
        shot("license-open")
        ui.waitUntil(5000) {ui.onAllNodesWithText("Apache License",substring=true).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("Done").performClick()
        pull("preference")
        assertEquals(beforeAbout,about.fetchSemanticsNode().boundsInRoot.center.y,4f)
        about.performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("About Airframe").assertIsDisplayed()
        ui.onNodeWithTag("settings-list").performTouchInput {
            swipe(Offset(width*.65f,height*.20f),Offset(width*.66f,height*.65f),365)
        }
        ui.onNodeWithTag("settings-title").assertExists()
        pull("settings")
        assertEquals(initial,panel,.016f)
        ui.onNodeWithContentDescription("Airports").performClick()
        val ports=ui.onNodeWithTag("airports-list")
        val resting=ports.fetchSemanticsNode().boundsInRoot.top
        ui.onNodeWithContentDescription("Search airports").performClick()
        ui.onNodeWithTag("search-input").performTextInput("KJFK")
        ui.onNode(hasText("JFK") and !hasSetTextAction()).assertExists()
        pull("airport-search")
        assertEquals(resting,ports.fetchSemanticsNode().boundsInRoot.top,4f)
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        ui.onNodeWithText("Passport").performClick()
        val title="Your "+java.time.LocalDate.now().year+" Passport"
        val list=ui.onNodeWithTag("passport-list")
        list.performScrollToNode(hasText(title))
        val card=ui.onNodeWithText(title)
        val pos=card.fetchSemanticsNode().boundsInRoot
        card.performClick()
        pull("report")
        assertEquals(pos.center.y,card.fetchSemanticsNode().boundsInRoot.center.y,4f)
    }

    @Test fun quickAlternativesSkipAirborneTripsAndUseTheDepartureZone(){
        val at=System.currentTimeMillis()
        val flying=leg(307,"SFOJFK",at-120*MINUTE,165)
        val jfk=requireNotNull(repo.index["JFK"])
        val arrival=jfk.local(jfk.date(at).plusDays(1),java.time.LocalTime.of(12,0))
        val next=leg(308,"JFKLAX",arrival,3)
        val marketing=next.copy(id="partner",operatingCode="AA 3",carrier="BA",number="721")
        val later=leg(309,"JFKLAX",arrival+2*HOUR,77)
        runBlocking{repo.modify{it.copy(local=listOf(flying,next,marketing,later))}}
        ui.onNodeWithContentDescription("Search").performClick()
        ui.onNodeWithText("JFK → LAX · Tomorrow").assertIsDisplayed()
        ui.onNodeWithText("LAX → JFK").assertIsDisplayed()
        ui.onNodeWithText("Alternatives for My Next Flight").performClick()
        ui.onNodeWithText("Alternate flights").assertIsDisplayed()
        ui.onNodeWithTag("result-${next.id}").assertDoesNotExist()
        ui.onNodeWithTag("result-${marketing.id}").assertDoesNotExist()
        ui.onNodeWithTag("search-results").performScrollToNode(hasTestTag("result-${later.id}"))
        ui.onNodeWithTag("result-${later.id}").assertIsDisplayed()
        shot("alternate-choices")
    }

    @Test fun searchTabsWorkWhenKeyboardIsDismissed(){
        ui.onNodeWithContentDescription("Search").performClick()
        val input=ui.onNodeWithTag("search-input")
        val newSearch=ui.onNodeWithContentDescription("New search")
        fun hideKeyboard(){
            ui.waitUntil(4300){runCatching{input.assertIsFocused();true}.getOrDefault(false)}
            ui.activityRule.scenario.onActivity{activity->
                val window=activity.window
                androidx.core.view.WindowCompat.getInsetsController(window,window.decorView)
                    .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
            }
            ui.waitUntil(4800){newSearch.isDisplayed()}
        }
        input.performTextReplacement("AA 100")
        hideKeyboard()
        ui.onNodeWithText("Detected flight number").assertIsDisplayed()
        shot("search-no-keyboard")
        newSearch.performClick()
        input.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText,
            androidx.compose.ui.text.AnnotatedString(""))).assertIsFocused()
        input.performTextReplacement("AA 101")
        ui.onNodeWithText("Detected flight number").performClick()
        hideKeyboard()
        ui.onNodeWithText("Pick from Calendar").assertIsDisplayed()
        ui.onNodeWithText("Passport").assertIsDisplayed().performClick()
        val book=ui.onNodeWithTag("passport-list")
        ui.waitUntil(4800){!input.isDisplayed() && book.isDisplayed()}
        book.performScrollToNode(hasContentDescription("Search saved flights"))
        ui.onNodeWithContentDescription("Search saved flights").assertIsDisplayed()
    }

    @Test fun typedLeapDayAndYearJumpKeepTheSelectedOriginDate(){
        ui.onNodeWithContentDescription("Search").performClick()
        fun type(s:String)=ui.onNodeWithTag("search-input").performTextReplacement(s)
        type("AA100")
        ui.onNodeWithText("Detected flight number").performClick()
        type("2024-02-29")
        ui.onNodeWithText("Detected date").assertIsDisplayed()
        ui.onNodeWithText("Pick from Calendar").assertIsDisplayed().performClick()
        val calendar=ui.onNodeWithTag("flight-calendar")
        val leap=ui.onNodeWithTag("departure-2024-02-29")
        ui.waitUntil(3500){ui.onNodeWithTag("calendar-2024-02").isDisplayed()}
        calendar.performScrollToNode(hasTestTag("departure-2024-02-29"))
        leap.assertIsSelected()
        shot("calendar-leap")
        ui.onNodeWithTag("calendar-2024-02").performClick()
        ui.waitUntil(4500){ui.onNodeWithText("Choose year").isDisplayed()}
        shot("calendar-year")
        runBlocking {repo.modify{it.favorite("NRT")}}
        ui.waitForIdle()
        ui.onNodeWithText("Choose year").assertIsDisplayed()
        ui.onNodeWithTag("calendar-years").performScrollToNode(hasText("1900"))
        ui.onNode(hasText("1900") and hasAnyAncestor(isDialog())).performClick()
        ui.onNodeWithTag("calendar-years").assertDoesNotExist()
        calendar.performScrollToNode(hasTestTag("departure-1900-02-28"))
        ui.onNodeWithTag("departure-1900-02-28").assertExists()
        ui.onNodeWithTag("departure-1900-02-29").assertDoesNotExist()
        ui.onNodeWithTag("calendar-1900-02").performClick()
        ui.waitUntil(4500){ui.onNodeWithText("Choose year").isDisplayed()}
        ui.onNodeWithTag("calendar-years").performScrollToNode(hasText("2000"))
        ui.onNode(hasText("2000") and hasAnyAncestor(isDialog())).performClick()
        ui.onNodeWithTag("calendar-years").assertDoesNotExist()
        val target=ui.onNodeWithTag("departure-2000-02-29")
        calendar.performScrollToNode(hasTestTag("departure-2000-02-29"))
        target.assertIsDisplayed().performClick()
        ui.onNodeWithTag("selected-departure").assertIsDisplayed()
            .assertTextEquals("Feb 29, 2000")
            .assert(hasContentDescription("Tuesday, February 29, 2000",substring=true))
        // On a short display the final result row may be below the fold.
        ui.onNodeWithTag("search-results").performScrollToNode(hasText("February 29, 2000"))
        ui.onNodeWithText("February 29, 2000").assertIsDisplayed()
        shot("calendar-selected-year")
        ui.onNodeWithContentDescription("Previous step").performClick()
        ui.onNodeWithTag("search-input").assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.EditableText,androidx.compose.ui.text.AnnotatedString("")))
        ui.onNodeWithText("Pick from Calendar").performClick()
        ui.waitUntil(3500){ui.onNodeWithTag("calendar-2000-02").isDisplayed()}
        calendar.performScrollToNode(hasTestTag("departure-2000-02-29"))
        target.assertIsSelected()
        ui.onNodeWithText("Today").performClick()
        val date=java.time.LocalDate.now()
        ui.onNodeWithTag("departure-$date").assert(hasContentDescription("today",substring=true))
        target.assertDoesNotExist()
    }

    @Test fun calendarKeepsItsMonthAndSearchPullPreservesHome(){
        val root=ui.onRoot()
        val base=panel
        root.performTouchInput {
            swipe(Offset(width*.31f,height*(base+.071f)),Offset(width*.32f,height*.888f),526)
        }
        val low=panel
        assertTrue("My Flights moved from $base to $low",low>base+.12f)
        ui.onNodeWithContentDescription("Search").performClick()
        ui.onNodeWithTag("search-input").performTextInput("AA100")
        ui.onNodeWithText("Detected flight number").performClick()
        ui.onNodeWithText("Pick from Calendar").performClick()
        ui.onNodeWithTag("flight-calendar").assertIsDisplayed()
        shot("calendar")
        val tomorrow=java.time.LocalDate.now().plusDays(1)
        val next=tomorrow.withDayOfMonth(1).plusMonths(if(tomorrow.dayOfMonth==1)0 else 1)
        val month=next.month.getDisplayName(java.time.format.TextStyle.FULL,java.util.Locale.US)
        val days=java.time.format.DateTimeFormatter.ofPattern("EEEE, MMMM d, uuuu",java.util.Locale.US)
        ui.onNodeWithTag("flight-calendar").performScrollToNode(hasContentDescription(days.format(next.plusDays(14)),substring=true))
        ui.onNode(hasContentDescription("Jump to year") and hasText(month)).performClick()
        ui.waitUntil(4500){ui.onNodeWithText("Choose year").isDisplayed()}
        ui.onNodeWithText("Choose year").assertIsDisplayed()
        ui.onNode(hasText(month) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        val target=next.minusYears(1)
        ui.onNodeWithText(target.year.toString()).performClick()
        val description=java.time.format.DateTimeFormatter.ofPattern("EEEE, MMMM d, uuuu",java.util.Locale.US).format(target)
        ui.onNodeWithContentDescription(description,substring=true).assertIsDisplayed()
        val title=ui.onNodeWithTag("search-title")
        val start=title.fetchSemanticsNode().boundsInRoot.center
        val h=bounds.height
        root.performTouchInput {
            down(start)
            moveTo(start+Offset(0f,h*.078f),93)
            moveTo(start+Offset(0f,h*.15f),112)
        }
        val at=title.fetchSemanticsNode().boundsInRoot.center
        assertTrue("Header moved with the finger",(at.y-start.y)/h in .100f.. .166f)
        shot("calendar-pull")
        root.performTouchInput {
            moveTo(start+Offset(0f,h*.054f),127)
            advanceEventTime(185)
            up()
        }
        assertEquals(start.y,title.fetchSemanticsNode().boundsInRoot.center.y,3f)
        ui.onNodeWithContentDescription(description,substring=true).assertIsDisplayed()
        val square=ui.onNodeWithTag("flight-calendar").fetchSemanticsNode().boundsInRoot
        root.performTouchInput {swipe(Offset(square.center.x,square.top+square.height*.21f),
            Offset(square.center.x,square.top+square.height*.74f),228)}
        title.assertIsDisplayed()
        root.performTouchInput {swipe(start,start+Offset(0f,h*.47f),550)}
        ui.onNodeWithTag("search-title").assertDoesNotExist()
        assertEquals(low,panel,.018f)
        shot("calendar-back")
    }

    @Test fun printedPassportSupportsOneHandZoomWithoutStealingReportScroll() {
        val schedule=trips.worldwide()
        val globe=Build.VERSION.SDK_INT>=33
        runBlocking {
            repo.settings{it.copy(appearance="Light",mapStyle=if(globe)"Night" else "Flat",dragUpToZoomIn=true)}
            repo.modify{schedule}
        }
        val t=System.currentTimeMillis()
        val book=LogBook(historicalFlights(schedule.visible,t),0,t)
        ui.onNodeWithText("Passport").performClick()
        val list=ui.onNodeWithTag("passport-list")
        list.performScrollToNode(hasText("All Flight Stats"))
        val stats=ui.onNodeWithText("All Flight Stats")
        val dy=stats.fetchSemanticsNode().boundsInRoot.center.y-list.fetchSemanticsNode().boundsInRoot.center.y
        list.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy){it(0f,dy)}
        stats.performClick()
        val summary="Passport map, ${book.stats.airports.size} airports, ${book.countries.size} countries"
        val printed=ui.onNodeWithContentDescription(summary)
        val fit=ui.onNodeWithContentDescription("Fit passport map")
        val close=ui.onNodeWithContentDescription("Close map")
        val report=ui.onNodeWithTag("report-scroller")
        ui.waitUntil(5000){printed.isDisplayed()}
        ui.waitForIdle()
        SystemClock.sleep(420)
        val rect=printed.fetchSemanticsNode().boundsInRoot
        val initial=rect.top
        fun photo()=routePatch((initial+.04f*rect.height)/bounds.height,.9f*rect.height/bounds.height)
        fun still(){
            SystemClock.sleep(430)
            ui.waitForIdle()
            close.assertDoesNotExist()
            assertEquals(initial,printed.fetchSemanticsNode().boundsInRoot.top,2f)
        }
        val original=photo()
        navigationBar(false,"printed passport")
        shot("printed-world")
        // Accessibility activation remains immediate and opens world fit.
        printed.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick){it()}
        ui.waitUntil(3500){close.isDisplayed()}
        ui.waitForIdle()
        SystemClock.sleep(350)
        val world=routePatch(.37f)
        navigationBar(!globe,"map over passport")
        close.performClick()
        ui.waitForIdle()
        fun zoom(){
            printed.performTouchInput{
                val point=Offset(.3f*width,.4f*height)
                click(point)
                advanceEventTime(80)
                down(point)
                advanceEventTime(97)
                for(i in 1..25) moveTo(point-Offset(0f,height*.022f*i),16)
                up()
            }
            still()
            fit.assertIsDisplayed()
        }
        zoom()
        val enlarged=photo()
        assertTrue("Report map unchanged after the drag",patchDifference(original,enlarged)>6f)
        zoom()
        shot("printed-near")
        val near=photo()
        assertTrue("Repeated zoom had no effect",patchDifference(enlarged,near)>4f)
        printed.performTouchInput{swipe(percentOffset(.61f,.57f),percentOffset(.4f,.42f),460)}
        still()
        val panned=photo()
        assertTrue("Map did not pan",patchDifference(near,panned)>3f)
        shot("printed-panned")
        printed.performTouchInput{click(center)}
        ui.waitUntil(3700){close.isDisplayed()}
        ui.waitForIdle()
        SystemClock.sleep(510)
        assertTrue("The bigger map ignored the selected area",patchDifference(world,routePatch(.37f))>3.5f)
        shot("printed-open")
        close.performClick()
        still()
        assertTrue("Back refitted the report map",patchDifference(panned,photo())<2f)
        navigationBar(false,"printed passport after Back")
        shot("printed-return")
        fit.performClick()
        still()
        fit.assertDoesNotExist()
        assertTrue("Fit failed to restore the print",patchDifference(original,photo())<2f)
        // A regular single-finger swipe with the full page showing
        // scrolls to the charts. It must not pan or open the map.
        printed.performTouchInput{swipe(percentOffset(.42f,.86f),percentOffset(.42f,.12f),492)}
        ui.waitForIdle()
        val moved=report.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue("A fitted map must pass vertical swipes to the page",moved>0f)
        close.assertDoesNotExist()
        report.performScrollToIndex(1)
        navigationBar(true,"charts below passport")
        shot("printed-charts")
        report.performScrollToIndex(0)
        navigationBar(false,"scroll back to passport")
        printed.performTouchInput{doubleClick(Offset(width*.34f,height*.48f))}
        still()
        fit.assertIsDisplayed()
        val thisYear=book.flights.maxOf{it.travelDate.year}
        ui.onNode(hasText(thisYear.toString()) and hasAnyAncestor(hasTestTag("report-years"))).performClick()
        ui.waitUntil(4500){!fit.isDisplayed()}
        close.assertDoesNotExist()
    }

    @Test fun passportPrintUsesLiveTotalsAcrossBothSidesOfTheDateLine() {
        val t=System.currentTimeMillis()
        val schedule=trips.worldwide()
        runBlocking {repo.modify{schedule}}
        val book=LogBook(historicalFlights(schedule.visible,t),0,t)
        assertEquals(147,book.count)
        for(code in listOf("NZ","US","CR","JP","GB","DE","FR","NL","MX","TR","IR","CH","IT")){
            val flag=checkNotNull(PassportFlags.load(ui.activity,code)){code}
            assertTrue(flag.height==flag.width && flag.width>=96)
        }
        assertNull(PassportFlags.load(ui.activity,"../"))
        ui.onNodeWithText("Passport").performClick()
        val list=ui.onNodeWithTag("passport-list")
        list.performScrollToNode(hasText("All Flight Stats"))
        val target=ui.onNodeWithText("All Flight Stats")
        val offset=target.fetchSemanticsNode().boundsInRoot.center.y-list.fetchSemanticsNode().boundsInRoot.center.y
        list.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy){ it(0f,offset) }
        target.performClick()
        val summary="Passport map, ${book.stats.airports.size} airports, ${book.countries.size} countries"
        ui.onNodeWithContentDescription(summary).assertIsDisplayed()
        val print=hasAnyAncestor(hasTestTag("passport-print"))
        ui.onNode(hasText("147") and print).assertIsDisplayed()
        shot("passport-print")
        val years=ui.onNodeWithTag("report-years")
        val thisYear=book.flights.maxOf{it.travelDate.year}
        val subset=LogBook(historicalFlights(schedule.visible,t),thisYear,t)
        ui.onNode(hasText(thisYear.toString()) and hasAnyAncestor(hasTestTag("report-years"))).performClick()
        ui.onNodeWithContentDescription("Passport map, ${subset.stats.airports.size} airports, ${subset.countries.size} countries").assertIsDisplayed()
        ui.onNode(hasText(subset.count.usNumber()) and print).assertIsDisplayed()
        shot("passport-print-year")
        years.performScrollToIndex(0)
        ui.onNode(hasText("All-Time",ignoreCase=true) and hasAnyAncestor(hasTestTag("report-years"))).performClick()
        ui.onNodeWithContentDescription(summary).assertIsDisplayed().performClick()
        // The physical tap waits for Android's second-press interval.
        val close=ui.onNodeWithContentDescription("Close map")
        ui.waitUntil(3500){close.isDisplayed()}
        close.performClick()
        ui.onNodeWithContentDescription(summary).assertIsDisplayed()
    }

    @Test fun aircraftReportSeparatesThePlanesFromTheirCountsAndUsesTravelAge(){
        val at=System.currentTimeMillis()
        val aircraft=listOf(
            Equipment("Boeing 737-800","N810AA","2006-02-19",registrationCountry="US",manufacturer="Boeing",icao="B738"),
            Equipment("Airbus A321neo","N295AA","2018-06-17",registrationCountry="US",manufacturer="Airbus",icao="A21N"),
            Equipment("Boeing 777-300ER","G-STAA","2010-09-05",registrationCountry="GB",manufacturer="Boeing",icao="B77W"))
        val legs=List(10){i->
            val k=when(i){in 0..4->0;in 5..7->1;else->2}
            val f=leg(512+i,if(k==2)"LHRJFK" else "JFKLAX",at-(10+i*14L)*DAY,200+i)
            val craft=aircraft[k].let{if(i==7)it.copy(firstFlight=f.travelDate.minusMonths(4).toString(),tail="N296AA") else it}
            f.copy(carrier=if(k==2)"BA" else "AA",airline=if(k==2)"British Airways" else "American Airlines",
                equipment=craft,ticket=Ticket(cabin=cabins[i%4],seatPosition=i%3,reason=i%2))
        }
        runBlocking{repo.modify{it.copy(local=legs)}}
        ui.onNodeWithText("Passport").performClick()
        val list=ui.onNodeWithTag("passport-list")
        list.performScrollToNode(hasText("All Aircraft Stats"))
        ui.onNodeWithText("All Aircraft Stats").performClick()
        val report=ui.onNodeWithTag("report-scroller")
        ui.onNodeWithText("4 months").assertIsDisplayed()
        ui.onNodeWithTag("aircraft-year-1").assertTextEquals(legs[7].born!!.year.toString()).assertIsDisplayed()
        ui.onNodeWithTag("aircraft-year-2").assertTextEquals("2006").assertIsDisplayed()
        val first=ui.onNodeWithTag("aircraft-rank-0")
        fun checkPlane(index:Int){
            val name=aircraft[index].model+" aircraft illustration"
            val entry=hasTestTag("aircraft-rank-$index")
            val inRow=hasAnyAncestor(entry)
            report.performScrollToNode(entry)
            val plane=ui.onNode(hasContentDescription(name,substring=true) and inRow)
            plane.assertIsDisplayed()
            val image=plane.fetchSemanticsNode().boundsInRoot
            val text=ui.onNode(hasText(aircraft[index].model) and inRow).fetchSemanticsNode().boundsInRoot
            assertTrue("Image and label should be separated",text.bottom<=image.top+1f || text.right<=image.left+1f)
        }
        first.assertIsDisplayed()
        shot("aircraft-cover")
        for(i in 0..2)checkPlane(i)
        report.performScrollToNode(hasText("Most frequent tail"))
        val reg=ui.onNodeWithText("Most frequent tail").fetchSemanticsNode().boundsInRoot
        val window=report.fetchSemanticsNode().boundsInRoot
        if(reg.top>window.center.y){
            report.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy){
                it(0f,reg.top-window.top-46f)
            }
        }
        ui.onNodeWithTag("frequent-reg").assertTextEquals("N810AA").assertIsDisplayed()
        shot("aircraft-tail")
        report.performScrollToNode(hasText("Class and Seat"))
        val title=ui.onNodeWithText("Class and Seat").fetchSemanticsNode().boundsInRoot.top
        val box=report.fetchSemanticsNode().boundsInRoot
        report.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy){
            it(0f,title-box.top-5)
        }
        ui.onNodeWithText("Top Class").assertIsDisplayed()
        shot("aircraft-seat")
    }

    @Test fun changingPassportYearWhileReadingTheChartUsesThatYearsMonths(){
        val t=System.currentTimeMillis()
        val past=historicalFlights(repo.ui.value.library.visible,t)
        val year=historyYears(past).first{it!=0 && past.count{f->f.travelDate.year==it}>28}
        val rows=past.filter {it.travelDate.year==year}
        ui.onNodeWithText("Passport").performClick()
        ui.onNodeWithTag("passport-list").performScrollToNode(hasText("All Flight Stats"))
        ui.onNodeWithText("All Flight Stats").performClick()
        val report=ui.onNodeWithTag("report-scroller")
        val years=ui.onNodeWithTag("report-years")
        val inside=hasAnyAncestor(hasTestTag("report-scroller"))
        fun chart(){
            report.performScrollToNode(hasText("FLIGHTS PER"))
            val top=ui.onNodeWithText("FLIGHTS PER").fetchSemanticsNode().boundsInRoot.top
            val box=report.fetchSemanticsNode().boundsInRoot
            report.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy){
                it(0f,top-box.top-box.height*.09f)
            }
            ui.waitForIdle()
        }
        fun period(label:String)=ui.onNode(hasText(label) and inside)
        fun pick(value:String){
            years.performScrollToNode(hasText(value,ignoreCase=true))
            ui.onNode(hasText(value,ignoreCase=true) and hasAnyAncestor(hasTestTag("report-years"))).performClick()
            ui.waitUntil(4500){ui.onAllNodes(hasText(value,ignoreCase=true) and isSelected() and
                hasAnyAncestor(hasTestTag("report-years"))).fetchSemanticsNodes().size==1}
            ui.waitForIdle()
        }
        chart()
        period("Year").assertIsSelected()
        shot("stats-years")
        pick(year.toString())
        period("Month").assertIsSelected()
        chart()
        fun month(i:Int):SemanticsNodeInteraction {
            val title=java.time.Month.of(i).getDisplayName(java.time.format.TextStyle.FULL,java.util.Locale.US)
            val count=rows.count{it.travelDate.monthValue==i}
            return ui.onNode(hasContentDescription("$title, $count flight",substring=true) and inside)
        }
        for(i in 1..12)month(i).assertIsDisplayed()
        shot("stats-months")
        val id=rows.groupingBy{it.travelDate.monthValue}.eachCount().maxBy{it.value}.key
        val count=rows.count{it.travelDate.monthValue==id}
        month(id).performClick()
        ui.onNodeWithText("$count flights").assertIsDisplayed()
        ui.onNodeWithContentDescription("Close group").performClick()
        period("Weekday").performClick()
        period("Weekday").assertIsSelected()
        shot("stats-weekdays")
        ui.activityRule.scenario.recreate()
        chart()
        period("Weekday").assertIsSelected()
        pick("All-Time")
        period("Year").assertIsSelected()
        pick(year.toString())
        period("Month").assertIsSelected()
    }

    @Test fun denseGlobeReportsAndSlidingTabBar() {
        shot("trips")
        val y=panel
        ui.onRoot().performTouchInput {
            swipe(Offset(width*.34f,(y+.145f)*height),Offset(width*.29f,height*.873f),555)
        }
        assertTrue("My Flights lowered",panel>y+.13f)
        shot("trips-down")
        val bottom=ui.onNodeWithTag("first-flight-times",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot.bottom
        val top=ui.onNodeWithTag("search-button").fetchSemanticsNode().boundsInRoot.top
        val clearance=(top-bottom)/ui.activity.resources.displayMetrics.density
        assertTrue("Lowered clock-to-tab gap $clearance dp",clearance>=9f)
        val low=panel
        ui.onRoot().performTouchInput {
            swipe(Offset(width*.3f,(low+.04f)*height),Offset(width*.32f,(y+.04f)*height),462)
        }
        assertEquals(y,panel,.042f)
        val from=ui.onNode(hasText("My Flights") and hasClickAction()).fetchSemanticsNode().boundsInRoot.center
        val dest=ui.onNodeWithText("Passport").fetchSemanticsNode().boundsInRoot.center
        ui.onRoot().performTouchInput { swipe(from,dest,474) }
        ui.onNodeWithTag("passport-list").assertIsDisplayed()
        ui.waitForIdle()
        shot("passport")
        val first=repo.ui.value.library.visible.filter{it.isPast(System.currentTimeMillis())}.maxOf{it.travelDate.year}
        ui.onNodeWithText("Your $first Passport").assertIsDisplayed().performClick()
        ui.onNodeWithText("Year in Review").assertIsDisplayed()
        shot("review")
        ui.onNodeWithTag("report-scroller").performScrollToNode(hasText("Your year in the air"))
        ui.onNodeWithContentDescription("Close report").performClick()
        ui.onNodeWithTag("passport-list").performScrollToNode(hasText("139"))
        ui.onNodeWithText("139").assertIsDisplayed()
        shot("summary")
    }

    @Test fun homeAndDetailKeepIndependentPullPositionsAndBackTargetsOnlyTheVisibleMap() {
        fun back(){
            ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
            ui.waitForIdle()
        }
        val title=ui.onNodeWithContentDescription("Close flight")
        fun y()=title.fetchSemanticsNode().boundsInRoot.center.y/bounds.height
        fun lower(from:Float)=ui.onRoot().performTouchInput{
            swipe(Offset(width*.32f,height*from),Offset(width*.322f,height*.873f),425)
        }
        val anchor=panel
        lower(anchor+.102f)
        val low=panel
        assertTrue("The trip list should remain down",low>anchor+.115f)
        ui.onNodeWithText("AA 3").performClick()
        ui.onNodeWithTag("trips-list").assertDoesNotExist()
        ui.onNodeWithTag("search-button").assertDoesNotExist()
        val full=y()
        lower(full)
        assertTrue("Flight should expose its own map",y()>full+.12f)
        val textEnd=ui.onNodeWithTag("detail-status").fetchSemanticsNode().boundsInRoot.bottom
        val actions=ui.onNodeWithTag("detail-actions").fetchSemanticsNode().boundsInRoot.top
        val gap=(actions-textEnd)/ui.activity.resources.displayMetrics.density
        shot("two-sheets-lowered")
        assertTrue("Status should clear the bottom buttons by 9dp. Actual $gap",gap>=9f)
        back()
        assertEquals(full,y(),.032f)
        back()
        title.assertDoesNotExist()
        assertEquals(low,panel,.018f)
        back()
        assertEquals(anchor,panel,.026f)
        ui.onNodeWithText("AA 3").performClick()
        assertEquals(full,y(),.032f)
        title.performClick()
        assertEquals(anchor,panel,.026f)
    }

    @Test fun airportNoticesExpireOnScreenWithoutANetworkRefresh(){
        val t=System.currentTimeMillis()
        val future=FlightNotice("Taxiway work","One arrival lane in use","LAX",t+HOUR,t+2*HOUR)
        val active=FlightNotice("Ground delay","Low visibility","LAX",t-HOUR,t+HOUR)
        val ended=FlightNotice("Prior restriction",airport="JFK",ends=t-1)
        val normal=leg(199,"JFKLAX",t-211*MINUTE,3)
        val f=normal.copy(operations=listOf(ended,future,active))
        runBlocking{repo.modify{it.copy(local=listOf(f))}}
        tripText.performClick()
        val detail=ui.onNodeWithTag("detail-scroll")
        ui.waitUntil(5000){detail.isDisplayed()}
        detail.performScrollToNode(hasText(future.heading()))
        val upcoming=ui.onNodeWithText(future.heading())
        upcoming.assertIsDisplayed()
        ui.onNodeWithText("Starts ",substring=true).assertExists()
        ui.onNodeWithText(ended.heading()).assertDoesNotExist()
        val expires=ui.onNodeWithText(active.heading())
        detail.performScrollToNode(hasText(active.heading()))
        expires.assertIsDisplayed()
        ui.onNodeWithText("Until ",substring=true).assertExists()
        shot("flight-notices")
        // Shorten the server-supplied deadline once. After that, only the normal
        // on-screen clock changes, including when network access is unavailable.
        val end=System.currentTimeMillis()+3200
        val revised=f.copy(operations=listOf(ended,future,active.copy(ends=end)))
        runBlocking{repo.modify{it.copy(local=listOf(revised))}}
        expires.assertIsDisplayed()
        ui.waitUntil(16_000){ui.onAllNodesWithText(active.heading()).fetchSemanticsNodes().isEmpty()}
        assertTrue(System.currentTimeMillis()>=end)
        detail.performScrollToNode(hasText(future.heading()))
        upcoming.assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Close airport").assertIsDisplayed()
    }

    @Test fun delayedAirportOpensFromAnEarlyFlightAndExpiresInPlace() {
        val t=System.currentTimeMillis()
        val normal=leg(199,"JFKLAX",t-211*MINUTE,3)
        val flight=normal.copy(arr=normal.arr.copy(
            gateTime=Times(normal.end,estimate=normal.end-31*MINUTE),airportDelay=77,
            delayUpdated=t-180_000,delayExpires=t+HOUR,delayReason="Reduced runway capacity"))
        runBlocking{repo.modify{it.copy(local=listOf(flight))}}
        tripText.performClick()
        val headline=hasText("Arrives at gate 31m early",substring=true)
        val late=hasText("LAX arrivals are running 1h 17m late",substring=true)
        ui.waitUntil(6000){ui.onAllNodes(late).fetchSemanticsNodes().isNotEmpty()}
        ui.onNode(headline).assertIsDisplayed()
        shot("delay-comparison")
        ui.onNode(late).performClick()
        ui.onNodeWithTag("arrival-context").assertIsDisplayed()
        ui.onNodeWithText("1h 17m late on average").assertIsDisplayed()
        val outlook=ui.onNodeWithText("AA 3 · Arrives at gate 31m early").assertIsDisplayed()
        val tools=ui.onNodeWithContentDescription("Arrivals board").fetchSemanticsNode().boundsInRoot.top
        val clearance=(tools-outlook.fetchSemanticsNode().boundsInRoot.bottom)/ui.activity.resources.displayMetrics.density
        assertTrue("Flight outlook has $clearance dp above the toolbar",clearance>=10f)
        ui.onNodeWithText("Reduced runway capacity").assertIsDisplayed()
        shot("delay-report")
        val updated=flight.copy(arr=flight.arr.copy(
            gateTime=Times(normal.end,estimate=normal.end+15*MINUTE),airportDelay=84))
        runBlocking{repo.modify{it.copy(local=listOf(updated))}}
        ui.waitUntil(4800){ui.onAllNodesWithText("AA 3 · Arrives at gate 15m late").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("1h 24m late on average").assertIsDisplayed()
        runBlocking{repo.modify{it.copy(local=listOf(updated.copy(arr=updated.arr.copy(delayExpires=t-1))))}}
        ui.waitUntil(4800){ui.onAllNodesWithTag("arrival-context").fetchSemanticsNodes().isEmpty()}
        ui.onNodeWithText("Reduced runway capacity").assertDoesNotExist()
        ui.onNodeWithContentDescription("Close airport").performClick()
        ui.onNodeWithContentDescription("Close flight").assertIsDisplayed()
        ui.onNode(hasText("Arrives at gate 15m late",substring=true)).assertIsDisplayed()
        ui.onNode(late).assertDoesNotExist()
    }

    @Test fun estimatedAircraftControlFocusesTheRouteInsteadOfTheDepartureAirport(){
        runBlocking{repo.modify{Sample.library(repo.index,System.currentTimeMillis())}}
        ui.waitUntil(6000){ui.onAllNodesWithText("AA 16").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("AA 16").performClick()
        for(style in listOf("Globe","Flat")) {
            runBlocking{repo.settings{it.selectMapStyle(style)}}
            val locate=ui.onNodeWithContentDescription("Locate estimated position")
            ui.waitUntil(6000){locate.isDisplayed()}
            ui.waitForIdle()
            locate.performClick()
            val route=ui.onNodeWithContentDescription("Show route")
            route.assertIsDisplayed()
            ui.onNodeWithText("Estimated position").assertIsDisplayed()
            ui.onNodeWithContentDescription("Find me at SFO").assertDoesNotExist()
            shot("estimate-$style")
            ui.onNodeWithContentDescription("Open full screen map").performClick()
            ui.waitUntil(7000){ui.onNodeWithContentDescription("Close map").isDisplayed()}
            ui.onNodeWithContentDescription("Close map").performClick()
            ui.waitUntil(6000){route.isDisplayed()}
            ui.waitForIdle()
            route.performClick()
            locate.assertIsDisplayed()
            ui.onNodeWithText("Estimated position").assertIsDisplayed()
        }
    }

    @Test fun airborneCardKeepsTimeAndUpdatesClearOnTheLowerStop() {
        runBlocking{repo.modify{Sample.library(repo.index,System.currentTimeMillis())}}
        ui.waitUntil(6000){ui.onAllNodesWithText("AA 16").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("AA 16").performClick()
        val card=ui.onNodeWithTag("detail-scroll")
        val base=card.fetchSemanticsNode().boundsInRoot.top/bounds.height
        ui.onRoot().performTouchInput{
            swipe(Offset(width*.36f,(base+.04f)*height),Offset(width*.36f,height*.805f),635)
        }
        val room=(card.fetchSemanticsNode().boundsInRoot.top/bounds.height)-base
        val end=ui.onNodeWithTag("detail-status").fetchSemanticsNode().boundsInRoot.bottom
        val bar=ui.onNodeWithTag("detail-actions").fetchSemanticsNode().boundsInRoot.top
        val dp=(bar-end)/ui.activity.resources.displayMetrics.density
        shot("airborne-lowered")
        assertTrue("Vertical travel $room and status clearance $dp dp",room>.15f && dp>=9f)
        ui.onNodeWithTag("status-updates").assertTextEquals("Updates").performClick()
        ui.onNodeWithText("Gate arrival").assertIsDisplayed()
    }

    @Test fun aMeasuredPageCannotOwnAccessibilityOrStealTheNextTap() {
        fun actions():List<String>{
            val descriptions=mutableListOf<String>()
            fun inspect(node:android.view.accessibility.AccessibilityNodeInfo?){
                if(node==null || node.packageName?.toString()!=ui.activity.packageName)return
                if(node.isVisibleToUser)node.contentDescription?.toString()?.let{descriptions.add(it)}
                for(i in 0 until node.childCount)inspect(node.getChild(i))
            }
            inspect(automation.rootInActiveWindow)
            return descriptions
        }
        fun only(visible:String,hidden:String){
            ui.waitUntil(5500){visible in actions()}
            assertFalse("The covered page advertised $hidden",hidden in actions())
            ui.onNodeWithContentDescription(visible).assertIsDisplayed()
            ui.onNodeWithContentDescription(hidden).assertDoesNotExist()
        }
        ui.mainClock.advanceTimeBy(1800)
        ui.waitForIdle()
        ui.onNodeWithText("AA 3").assertIsDisplayed()
        only("Search","Close flight")
        tripText.performClick()
        only("Close flight","Search")
        ui.onNodeWithContentDescription("Close flight").performClick()
        only("Search","Close flight")
        ui.onNodeWithContentDescription("Search").performClick()
        ui.onNodeWithTag("search-input").assertIsDisplayed()
    }

    // Use actual composed pixels. The sheet can move correctly even if the
    // shader is blank or the camera silently refits the underlying map.
    private fun routePatch(top:Float=.125f,span:Float=.213f):IntArray {
        ui.waitForIdle()
        return mapSample(top,span)
    }

    @Test fun homeSharesOnlyHeightBetweenShortTripsFriendsAndScrolledPassport() {
        fun select(name:String){ui.onNode(hasText(name) and hasClickAction() and androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Selected)).performClick();ui.waitForIdle()}
        val pass=ui.onNodeWithTag("passport-list")
        fun top()=pass.fetchSemanticsNode().boundsInRoot.top/bounds.height
        fun offset()=pass.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()
        fun drag(y1:Float,y2:Float)=ui.onRoot().performTouchInput{
            swipe(Offset(.411f*width,y1*height),Offset(.41f*width,y2*height),499)
        }
        val mid=panel
        drag(mid+.065f,.054f)
        val high=panel
        shot("panel-short-high")
        assertTrue("A single flight must lift fully. Middle $mid, raised $high",high<.124f)
        select("Friends")
        assertEquals(high,panel,.03f)
        select("Passport")
        assertEquals(high,top(),.03f)
        pass.performScrollToIndex(4)
        ui.waitForIdle()
        val reading=offset()
        assertTrue(reading>0f)
        shot("panel-reading")
        select("Passport")
        assertEquals(high,top(),.03f)
        assertEquals(reading,offset(),.055f)
        select("My Flights")
        assertEquals(high,panel,.03f)
        drag(high+.042f,mid+.041f)
        assertEquals(mid,panel,.032f)
        select("Passport")
        assertEquals(mid,top(),.032f)
        assertEquals(reading,offset(),.055f)
        shot("panel-reading-middle")
        drag(mid+.05f,.874f)
        val low=top()
        assertTrue("Lowered $low, middle $mid",low>mid+.09f)
        assertEquals(reading,offset(),.055f)
        select("My Flights")
        assertEquals(low,panel,.036f)
        select("Friends")
        assertEquals(low,panel,.036f)
        select("Passport")
        assertEquals(low,top(),.036f)
        assertEquals(reading,offset(),.055f)
        shot("panel-reading-low")
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        assertEquals(low,top(),.036f)
        assertEquals(reading,offset(),.055f)
        select("My Flights")
        drag(low+.04f,mid+.04f)
        assertEquals(mid,panel,.032f)
        ui.onNodeWithText("AA 3").assertIsDisplayed()
    }

    private fun zoomAboveFlight():Float {
        val handle=ui.onNodeWithContentDescription("Close flight")
        val y=handle.fetchSemanticsNode().boundsInRoot.center.y
        val dy=ui.activity.resources.displayMetrics.density*137f
        ui.onRoot().performTouchInput {
            val p=Offset(width*.432f,y*.46f)
            click(p)
            advanceEventTime(84)
            down(p)
            advanceEventTime(105)
            for(i in 1..30)moveTo(p+Offset(0f,dy*i/30f),16)
            up()
        }
        SystemClock.sleep(418)
        ui.waitForIdle()
        assertEquals(y,handle.fetchSemanticsNode().boundsInRoot.center.y,2f)
        ui.onNodeWithContentDescription("Open full screen map").assertIsDisplayed()
        return y
    }

    @Test fun flightZoomSurvivesOpeningAndResettingTheFullMap() {
        val modes=if(Build.VERSION.SDK_INT>=33)listOf("Night","Flat") else listOf("Flat")
        val close=ui.onNodeWithContentDescription("Close map")
        val handle=ui.onNodeWithContentDescription("Close flight")
        ui.onNodeWithText("AA 3").performClick()
        ui.onNodeWithText("Route").performClick()
        for(mode in modes) {
            runBlocking{repo.settings{it.copy(mapStyle=mode,mapLabels=true,mapRoutes=true,dragUpToZoomIn=false)}}
            ui.waitUntil(7500){mode=="Flat" || repo.textures.value!=null}
            ui.waitForIdle()
            SystemClock.sleep(720)
            val start=handle.fetchSemanticsNode().boundsInRoot.center.y
            if(start<bounds.height*.48f)ui.onRoot().performTouchInput{
                swipe(Offset(width*.38f,start),percentOffset(.38f,.856f),546)
            }
            ui.waitForIdle()
            val original=routePatch()
            val y=zoomAboveFlight()
            close.assertDoesNotExist()
            val preview=routePatch()
            assertTrue("Preview did not move in $mode",patchDifference(original,preview)>4f)
            shot("leg-$mode-start")
            ui.onRoot().performTouchInput{click(Offset(width*.445f,y*.45f))}
            ui.waitUntil(4000){close.isDisplayed()}
            ui.waitForIdle()
            SystemClock.sleep(674)
            handle.assertDoesNotExist()
            val full=routePatch(.385f)
            shot("leg-$mode-full")
            ui.onRoot().performTouchInput{doubleClick(Offset(width*.45f,height*.43f))}
            ui.waitForIdle()
            SystemClock.sleep(592)
            close.assertIsDisplayed()
            val fit=routePatch(.385f)
            shot("leg-$mode-fit")
            val delta=patchDifference(full,fit)
            assertTrue("The full $mode map already discarded the chosen zoom ($delta)",delta>4f)
            ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
            ui.waitUntil(4000){handle.isDisplayed()}
            ui.waitForIdle()
            SystemClock.sleep(484)
            close.assertDoesNotExist()
            assertEquals(y,handle.fetchSemanticsNode().boundsInRoot.center.y,2f)
            val drift=patchDifference(preview,routePatch())
            shot("leg-$mode-back")
            assertTrue("Back lost the $mode flight preview ($drift)",drift<3f)
        }
    }

    private fun openDepartureGate(style:String) {
        runBlocking {repo.settings{it.copy(mapStyle=style,mapRoutes=true,mapLabels=true,dragUpToZoomIn=true)}}
        ui.waitUntil(7500){!repo.ui.value.settings.globeEnabled || repo.textures.value!=null}
        ui.onNodeWithText("AA 3").performClick()
        ui.onNodeWithText("JFK").performClick()
        ui.waitUntil(6000){ui.onAllNodesWithContentDescription("JFK airport map",true).fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        ui.onNodeWithContentDescription("gate 1",substring=true).assertIsDisplayed()
        ui.onNodeWithTag("field-route").assertDoesNotExist()
    }

    // A semantic switch alone is insufficient. Check that the destination is
    // actually in the viewport and a pan can move thousands of miles from JFK.
    private fun fieldRoute():GlobePose = ui.onNodeWithTag("field-route").assertIsDisplayed()
        .assert(hasContentDescription("Route from JFK to LAX")).fetchSemanticsNode().config[FieldRoutePose]

    @Test fun departureGateZoomsOutToRouteAndPanSurvivesExpansion() {
        openDepartureGate("Day")
        val close=ui.onNodeWithContentDescription("Close flight")
        fun sheet()=close.fetchSemanticsNode().boundsInRoot.center.y
        val start=sheet()
        ui.onRoot().performTouchInput{swipe(Offset(width*.32f,start),percentOffset(.32f,.88f),510)}
        val low=sheet()
        assertTrue(low>start)
        shot("departure-gate")
        if(ui.recordDepartureGestures())return
        // The same finger can move past the edge of the airport image and
        // across the lowered flight card without opening a different screen.
        repeat(7) {
            ui.onRoot().performTouchInput {
                val p=Offset(width*.5f,low*.48f)
                click(p)
                advanceEventTime(84)
                down(p)
                advanceEventTime(105)
                for(i in 1..30)moveTo(p+Offset(0f,(height*.94f-p.y)*i/30f),16)
                up()
            }
            ui.mainClock.advanceTimeBy(420)
        }
        assertEquals(low,sheet(),2f)
        val wide=fieldRoute()
        assertTrue("Gate zoom still clamped to local imagery: $wide",wide.r<wide.width*.75f)
        val basis=Basis(wide.center)
        for(code in listOf("JFK","LAX")){
            val point=checkNotNull(repo.index[code]?.pos).vector()
            val x=wide.x+wide.r*basis.right.dot(point)
            val y=wide.y-wide.r*basis.up.dot(point)
            assertTrue("$code behind Earth or offscreen: $wide",basis.forward.dot(point)>0f &&
                x in 0f..wide.width && y in 0f..low)
        }
        val original=routePatch(.22f,.25f)
        shot("departure-route")
        ui.onRoot().performTouchInput {
            swipe(Offset(width*.39f,wide.y),Offset(width*.62f,wide.y),490)
        }
        val moved=fieldRoute()
        val destination=repo.index["LAX"]!!.pos
        assertTrue("Westward pan stopped near the airport: $moved",
            distanceMiles(moved.center,destination)+1000<distanceMiles(wide.center,destination))
        assertTrue("The route pixels did not move",patchDifference(original,routePatch(.22f,.25f))>3f)
        shot("departure-route-pan")
        ui.onNodeWithContentDescription("Open full screen map").performClick()
        ui.onNodeWithContentDescription("Close airport map").assertIsDisplayed()
        val expanded=fieldRoute()
        assertTrue("Opening lost pan",distanceMiles(moved.center,expanded.center)<5)
        assertEquals(moved.r/moved.width,expanded.r/expanded.width,.015f)
        shot("departure-route-full")
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        ui.waitUntil(4000){close.isDisplayed()}
        ui.waitForIdle()
        assertEquals(low,sheet(),2f)
        assertTrue("Back changed the preview",fieldRoute().framedLike(moved))
    }

    @Test fun expandedGatePinchesToTheRouteAndRecenters() {
        openDepartureGate("Flat")
        ui.onNodeWithContentDescription("Open full screen map").performClick()
        val close=ui.onNodeWithContentDescription("Close airport map")
        close.assertIsDisplayed()
        ui.onNode(hasStateDescription("Following gate")).assertIsDisplayed()
        repeat(7) {
            ui.onRoot().performTouchInput {
                val pivot=percentOffset(.5f,.39f)
                down(0,pivot-Offset(width*.32f,0f))
                down(1,pivot+Offset(width*.32f,0f))
                for(i in 1..26) {
                    val radius=Offset(width*(.32f-.27f*i/26f),0f)
                    updatePointerTo(0,pivot-radius)
                    updatePointerTo(1,pivot+radius)
                    move(16)
                }
                up(1)
                up(0)
            }
            ui.waitForIdle()
        }
        val wide=fieldRoute()
        assertTrue("Pinch stopped at the airport",wide.r<wide.width*.75f)
        shot("departure-flat-route")
        ui.onNodeWithContentDescription("Zoom in").performClick()
        ui.waitForIdle()
        assertTrue(fieldRoute().r>wide.r*1.3f)
        ui.onNodeWithContentDescription("Zoom out").performClick()
        ui.waitForIdle()
        assertTrue(fieldRoute().r<wide.r*1.2f)
        ui.onNodeWithContentDescription("Recenter airport").performClick()
        ui.waitForIdle()
        ui.onNodeWithTag("field-route").assertDoesNotExist()
        ui.onNode(hasStateDescription("Following gate")).assertIsDisplayed()
        ui.onNodeWithContentDescription("gate 1",substring=true).assertIsDisplayed()
        close.assertIsDisplayed()
        shot("departure-gate-recenter")
    }

    @Test fun airportZoomSurvivesExpansionUntilRecenterOrAChangedGate() {
        val first=repo.ui.value.library.visible.single{it.code=="AA 3"}
        val flight=first.copy(dep=first.dep.copy(gate="1",terminal="8"))
        runBlocking{
            repo.modify{it.add(flight)}
            repo.settings{it.copy(dragUpToZoomIn=false)}
        }
        ui.onNodeWithText("AA 3").performClick()
        ui.onNodeWithText("JFK").performClick()
        ui.waitUntil(6000){ui.onAllNodesWithContentDescription("JFK airport map",true).fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        SystemClock.sleep(975)
        val before=routePatch(.099f,.121f)
        val y=zoomAboveFlight()
        val preview=routePatch(.099f,.121f)
        val close=ui.onNodeWithContentDescription("Close airport map")
        val expand=ui.onNodeWithContentDescription("Open full screen map")
        val exploring=ui.onNode(hasStateDescription("Exploring airport"))
        assertTrue("Preview did not zoom",patchDifference(before,preview)>3f)
        shot("gate-zoom-start")
        expand.performClick()
        ui.waitUntil(4000){close.isDisplayed()}
        ui.waitForIdle()
        SystemClock.sleep(497)
        val full=routePatch(.32f,.159f)
        shot("gate-zoom-full")
        exploring.assertIsDisplayed()
        ui.onNodeWithContentDescription("Recenter airport").performClick()
        ui.waitForIdle()
        ui.onNode(hasStateDescription("Following gate")).assertIsDisplayed()
        val change=patchDifference(full,routePatch(.32f,.159f))
        assertTrue("Full map lost the airport zoom ($change)",change>3f)
        shot("gate-zoom-reset")
        close.performClick()
        ui.waitUntil(4000){expand.isDisplayed()}
        ui.waitForIdle()
        SystemClock.sleep(397)
        assertEquals(y,ui.onNodeWithContentDescription("Close flight").fetchSemanticsNode().boundsInRoot.center.y,2f)
        val drift=patchDifference(preview,routePatch(.099f,.121f))
        shot("gate-zoom-back")
        assertTrue("Closing airport lost the preview ($drift)",drift<3f)
        // Exercise the map tap (including the cold path) as well as the icon.
        ui.onRoot().performTouchInput{click(Offset(width*.432f,y*.46f))}
        ui.waitUntil(4000){close.isDisplayed()}
        exploring.assertIsDisplayed()
        runBlocking {repo.modify{it.add(flight.copy(dep=flight.dep.copy(gate="A12",terminal="4")))}}
        ui.waitUntil(6000){ui.onAllNodesWithText("Gate changed from 1 to A12").fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        exploring.assertDoesNotExist()
        ui.onNode(hasStateDescription("Following gate")).assertIsDisplayed()
        close.performClick()
        ui.onNodeWithContentDescription("gate A12, approximate location",substring=true).assertIsDisplayed()
        expand.performClick()
        ui.onNode(hasStateDescription("Following gate")).assertIsDisplayed()
    }

    @Test fun oneHandZoomKeepsTheSameGroundAcrossOrientationChanges(){
        val modes=if(Build.VERSION.SDK_INT>=33)listOf("Day","Flat") else listOf("Flat")
        val close=ui.onNodeWithContentDescription("Close map")
        val open=ui.onNodeWithContentDescription("Expand map")
        val initial=ui.activity.requestedOrientation
        Assume.assumeTrue(bounds.width<bounds.height)
        fun rotate(wide:Boolean,reverse:Boolean=false){
            val requested=when{
                reverse->android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
                wide->android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else->android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            ui.activityRule.scenario.onActivity{it.requestedOrientation=requested}
            // A Compose idle callback posted to the outgoing activity's view
            // can wait forever for that view's next frame. Inspect the new
            // Android window before asking Compose for semantics or pixels.
            val runner=InstrumentationRegistry.getInstrumentation()
            val monitor=androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
            val deadline=SystemClock.uptimeMillis()+10000
            do {
                SystemClock.sleep(64)
                var ready=false
                runner.runOnMainSync {
                    val host=monitor.getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                        .filterIsInstance<FlightsActivity>().singleOrNull()
                    val decor=host?.window?.decorView
                    ready=decor!=null && decor.hasWindowFocus() && decor.isLaidOut &&
                        (decor.width>decor.height)==wide
                }
                if(ready){
                    SystemClock.sleep(154)
                    return
                }
            }while(SystemClock.uptimeMillis()<deadline)
            error("No resumed activity after rotation")
        }
        fun unobstructed(vararg descriptions:String){
            val insets=ui.runOnIdle {
                val view=ui.activity.window.decorView
                val types=androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout()
                checkNotNull(androidx.core.view.ViewCompat.getRootWindowInsets(view)).getInsets(types)
            }
            val screen=bounds
            for(label in descriptions) {
                val item=ui.onNodeWithContentDescription(label)
                item.assertIsDisplayed()
                val rect=item.fetchSemanticsNode().boundsInRoot
                assertTrue("$label overlaps the system UI ($rect, $insets)",
                    rect.left>=insets.left-1 && rect.right<=screen.width-insets.right+1 &&
                    rect.top>=insets.top-1 && rect.bottom<=screen.height-insets.bottom+1)
            }
        }
        fun area(wide:Boolean):IntArray {
            ui.waitForIdle()
            SystemClock.sleep(872)
            val picture=checkNotNull(automation.takeScreenshot())
            try {
                val w=picture.width
                val h=picture.height
                assertEquals("Expected rotated display",wide,w>h)
                val side=minOf(w,h)*.64f
                // The footer sits higher with gesture navigation. Sample
                // the ground above it in both orientations at equal scale.
                val result=IntArray(104*66*3)
                var i=0
                for(y in -44 until 22)for(x in 0 until 104){
                    val color=picture.getPixel((w*.5f+(x-52)*side/104).toInt(),(h*.464f+y*side/104).toInt())
                    for(shift in 16 downTo 0 step 8)result[i++]=(color ushr shift) and 255
                }
                return result
            }finally{picture.recycle()}
        }
        fun adjust(x:Float) {
            ui.onRoot().performTouchInput {
                val p=percentOffset(x,.547f)
                click(p)
                advanceEventTime(94)
                down(p)
                advanceEventTime(64)
                for(i in 1..27)moveTo(p-Offset(0f,minOf(width,height)*.0107f*i),16)
                up()
            }
        }
        // With labels off, most of this crop is a single land color.
        // Measure the blue route moving up or leaving the crop across a
        // range of longitudes, independently of the background brightness.
        fun routeColumnsMoved(before:IntArray,after:IntArray):Int {
            fun row(rgb:IntArray,x:Int):Int?=(0 until 66).firstOrNull{y->
                val i=(104*y+x)*3
                rgb[i+2]>205 && rgb[i+2]-rgb[i]>105 && rgb[i+1]<190
            }
            return (0 until 104).count{x->
                val from=row(before,x)?:return@count false
                val to=row(after,x)
                to==null || from-to>=6
            }
        }
        try{
            for(mode in modes){
                runBlocking{repo.settings{it.copy(appearance="Light",mapStyle=mode,
                    mapLabels=false,mapRoutes=true,dragUpToZoomIn=true)}}
                ui.waitUntil(7000){open.isDisplayed() && (mode=="Flat" || repo.textures.value!=null)}
                ui.waitForIdle()
                SystemClock.sleep(410)
                open.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick){it()}
                ui.waitUntil(5000){close.isDisplayed()}
                val initialView=area(false)
                adjust(.28f)
                val zoomed=area(false)
                assertTrue("$mode did not zoom",patchDifference(initialView,zoomed)>3f)
                shot("turn-$mode-portrait")
                rotate(true)
                val landscape=area(true)
                shot("turn-$mode-wide")
                unobstructed("Close map","Map layers")
                val toWide=patchDifference(zoomed,landscape)
                assertTrue("$mode moved at the first turn ($toWide)",toWide<3f)
                adjust(.575f)
                val more=area(true)
                shot("turn-$mode-more")
                val wideChange=patchDifference(landscape,more)
                if(mode=="Flat"){
                    val moved=routeColumnsMoved(landscape,more)
                    assertTrue("Flat route stayed in place across the zoom ($moved/104 columns)",moved>=26)
                }else assertTrue("$mode did not zoom while wide ($wideChange)",wideChange>3f)
                rotate(false)
                val upright=area(false)
                shot("turn-$mode-upright")
                val toPortrait=patchDifference(more,upright)
                assertTrue("$mode moved at the second turn ($toPortrait)",toPortrait<3f)
                close.performClick()
                ui.waitUntil(5000){open.isDisplayed() && !close.isDisplayed()}
                ui.waitForIdle()
            }
            rotate(true,reverse=true)
            open.assertIsDisplayed()
            ui.waitForIdle()
            SystemClock.sleep(870)
            shot("turn-trips")
            unobstructed("Airports","Map layers","Settings")
            val controls=ui.onNodeWithContentDescription("Airports").fetchSemanticsNode().boundsInRoot
            assertTrue("Bottom of the airport button is hidden by My Flights",controls.bottom<panel*bounds.height)
        }finally{
            try{rotate(false)}finally{ui.activityRule.scenario.onActivity{it.requestedOrientation=initial}}
        }
    }

    @Test fun fullGlobeHoldsTheZoomWhenAndroidRebuildsTheScreen(){
        Assume.assumeTrue(Build.VERSION.SDK_INT>=33)
        recreateMap("Night")
    }

    @Test fun flatMapHoldsTheZoomWhenAndroidRebuildsTheScreen()=recreateMap("Flat")

    private fun recreateMap(mode:String){
        runBlocking{repo.settings{it.copy(mapStyle=mode,mapLabels=true,mapRoutes=true,dragUpToZoomIn=true)}}
        val close=ui.onNodeWithContentDescription("Close map")
        val route=ui.onNodeWithContentDescription("Expand map")
        fun frame():IntArray{
            ui.waitUntil(7000){close.isDisplayed() && (mode=="Flat" || repo.textures.value!=null)}
            ui.waitForIdle()
            SystemClock.sleep(635)
            return routePatch(.319f,.316f)
        }
        fun open():IntArray {
            route.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick){it()}
            return frame()
        }
        fun drag(y:Float){
            ui.onRoot().performTouchInput{
                val p=percentOffset(.47f,y)
                click(p)
                advanceEventTime(96)
                down(p)
                advanceEventTime(74)
                for(i in 1..24)moveTo(p-Offset(0f,height*.0062f*i),16)
                up()
            }
        }
        ui.waitUntil(8000){route.isDisplayed() && (mode=="Flat" || repo.textures.value!=null)}
        val world=open()
        drag(.51f)
        val local=frame()
        assertTrue("Drag must move $mode",patchDifference(world,local)>4f)
        shot("restoring-$mode-before")
        ui.activityRule.scenario.recreate()
        val restored=frame()
        shot("restoring-$mode-after")
        val drift=patchDifference(local,restored)
        assertTrue("$mode lost its full-screen camera on recreation ($drift)",drift<2.5f)
        close.performClick()
        ui.waitUntil(4000){route.isDisplayed() && !close.isDisplayed()}
        ui.waitForIdle()
        SystemClock.sleep(525)
        assertTrue("A later visit must start from the preview",patchDifference(world,open())<3f)
        close.performClick()
        ui.waitUntil(4000){route.isDisplayed() && !close.isDisplayed()}
        ui.waitForIdle()
        SystemClock.sleep(525)
        val top=panel
        drag(top*.70f)
        ui.waitForIdle()
        SystemClock.sleep(590)
        val before=routePatch(top*.22f,top*.52f)
        ui.activityRule.scenario.recreate()
        ui.waitUntil(7000){route.isDisplayed() && (mode=="Flat" || repo.textures.value!=null)}
        ui.waitForIdle()
        SystemClock.sleep(740)
        close.assertDoesNotExist()
        assertEquals(top,panel,.012f)
        val previewDrift=patchDifference(before,routePatch(top*.22f,top*.52f))
        assertTrue("$mode lost the preview on recreation ($previewDrift)",previewDrift<2.5f)
    }

    @Test fun expandedMapDoesNotDiscardOneHandZoomOrTheSheetPosition(){
        val modes=if(Build.VERSION.SDK_INT>=33)listOf("Night","Flat") else listOf("Flat")
        val close=ui.onNodeWithContentDescription("Close map")
        for(mode in modes) {
            runBlocking{repo.settings{it.copy(mapStyle=mode,mapLabels=true,mapRoutes=true,dragUpToZoomIn=true)}}
            ui.waitUntil(7500){mode=="Flat" || repo.textures.value!=null}
            ui.waitForIdle()
            SystemClock.sleep(635)
            if(panel<.55f)ui.onRoot().performTouchInput{swipe(percentOffset(.45f,.485f),percentOffset(.45f,.88f),483)}
            ui.waitForIdle()
            val top=panel
            val home=routePatch()
            ui.onRoot().performTouchInput {
                val finger=Offset(width*.46f,height*.321f)
                click(finger)
                advanceEventTime(92)
                down(finger)
                advanceEventTime(95)
                for(i in 1..28)moveTo(finger-Offset(0f,height*.0064f*i),16)
                up()
            }
            SystemClock.sleep(428)
            close.assertDoesNotExist()
            val before=routePatch()
            assertTrue("First zoom had no effect",patchDifference(home,before)>4f)
            shot("opening-$mode-start")
            // A single tap opens the actual adjusted view, independently of
            // the full map's reset command.
            ui.onRoot().performTouchInput{click(Offset(width*.47f,height*.284f))}
            ui.waitUntil(2700){close.isDisplayed()}
            ui.waitForIdle()
            SystemClock.sleep(560)
            shot("opening-$mode-full")
            val adjusted=routePatch(.385f)
            ui.onRoot().performTouchInput{doubleClick(Offset(width*.43f,height*.442f))}
            ui.waitForIdle()
            SystemClock.sleep(471)
            close.assertIsDisplayed()
            val normal=routePatch(.385f)
            shot("opening-$mode-reset")
            val change=patchDifference(adjusted,normal)
            assertTrue("Fit route should reframe $mode ($change)",change>4f)
            close.performClick()
            ui.waitUntil(2700){!close.isDisplayed()}
            ui.waitForIdle()
            SystemClock.sleep(397)
            val after=routePatch()
            shot("opening-$mode-back")
            val drift=patchDifference(before,after)
            assertTrue("Back lost the $mode preview ($drift)",drift<3f)
            assertEquals(top,panel,.012f)
        }
    }

    @Test fun emptyTravelDayClearsOldRoutesAndKeepsSearchWithinReach() {
        val calendar=trips.calendar()
        val day=calendar.copy(local=calendar.local.drop(1))
        runBlocking {
            repo.settings{it.copy(mapStyle="Day",appearance="Dark",mapLabels=true,mapRoutes=true,dragUpToZoomIn=true)}
            repo.modify{day}
        }
        assertEquals(139,day.visible.size)
        val empty=ui.onNodeWithText("Let’s Fly Somewhere")
        ui.waitUntil(7300){empty.isDisplayed() && (Build.VERSION.SDK_INT<33 || repo.textures.value!=null)}
        ui.waitForIdle()
        SystemClock.sleep(590)
        ui.onNodeWithContentDescription("World map").assertExists()
        ui.onNodeWithContentDescription("Share My Flights").assertIsDisplayed()
        val top=panel
        // On the compact Android 9 layout only the upper quarter is map.
        // Keep status icons, controls and the unchanged card out of the sample.
        fun patch()=routePatch(top*.32f,top*.64f)
        val start=patch()
        shot("empty-earth")
        ui.onRoot().performTouchInput{
            val p=Offset(width*.46f,top*height*.695f)
            click(p)
            advanceEventTime(91)
            down(p)
            advanceEventTime(85)
            for(i in 1..28)moveTo(p-Offset(0f,top*height*.014f*i),16)
            up()
        }
        SystemClock.sleep(510)
        ui.onNodeWithContentDescription("Close map").assertDoesNotExist()
        empty.assertIsDisplayed()
        assertEquals(top,panel,.01f)
        shot("empty-zoom")
        val shifted=patchDifference(start,patch())
        assertTrue("The empty travel map must zoom in place ($shifted)",shifted>4f)
        ui.onNode(hasText("My Flights") and isSelected()).performTouchInput{longClick()}
        ui.waitForIdle()
        SystemClock.sleep(590)
        ui.onRoot().performTouchInput {
            swipe(Offset(width*.375f,height*(top+.083f)),Offset(width*.375f,height*.88f),423)
        }
        ui.waitForIdle()
        assertTrue(panel>top+.051f)
        empty.assertIsDisplayed()
        shot("empty-lowered")
        val pulled=panel
        ui.onRoot().performTouchInput {
            swipe(Offset(width*.36f,height*(pulled+.055f)),Offset(width*.36f,height*.09f),438)
        }
        ui.waitForIdle()
        val list=ui.onNodeWithTag("trips-list")
        list.performScrollToNode(hasText("Past flights"))
        ui.onNodeWithText("Past flights").assertIsDisplayed()
        list.performScrollToIndex(0)
        empty.performScrollTo().assertIsDisplayed().performClick()
        ui.waitUntil(4500){ui.onNodeWithTag("search-input").isDisplayed()}
        ui.onNodeWithTag("search-input").assertIsFocused()
        assertEquals(139,repo.ui.value.library.visible.size)
    }

    @Test fun aBatchedReleaseStillZoomsAndTheHorizonStaysOnScreen() {
        val globe=Build.VERSION.SDK_INT>=33
        runBlocking {repo.settings{it.copy(mapStyle=if(globe)"Day" else "Flat",mapLabels=true,mapRoutes=true,dragUpToZoomIn=true)}}
        ui.waitUntil(7500){!globe || repo.textures.value!=null}
        ui.waitForIdle()
        SystemClock.sleep(620)
        val top=panel
        val close=ui.onNodeWithContentDescription("Close map")
        val size=bounds
        val density=ui.activity.resources.displayMetrics.density
        fun gesture(fraction:Float,dp:Float) {
            val x=size.width*.467f
            val y=size.height*fraction
            fun press(end:Float) {
                val t=SystemClock.uptimeMillis()
                fun inject(action:Int,py:Float) {
                    val event=MotionEvent.obtain(t,SystemClock.uptimeMillis(),action,x,py,0)
                    event.source=InputDevice.SOURCE_TOUCHSCREEN
                    try {assertTrue(automation.injectInputEvent(event,false))} finally{event.recycle()}
                }
                inject(MotionEvent.ACTION_DOWN,y)
                SystemClock.sleep(76)
                // No intermediate ACTION_MOVE. A final position can arrive
                // with ACTION_UP when the display is busy or events batch.
                inject(MotionEvent.ACTION_UP,end)
            }
            press(y)
            SystemClock.sleep(78)
            press(y+dp*density)
            SystemClock.sleep(420)
            ui.waitForIdle()
            close.assertDoesNotExist()
        }
        val sample=routePatch()
        gesture(.253f,-87f)
        assertTrue("Final release should move the Earth",patchDifference(sample,routePatch())>4f)
        gesture(.253f,87f)
        assertTrue("Both releases must be applied in order",patchDifference(sample,routePatch())<3f)
        assertEquals(top,panel,.01f)
        if(globe) {
            ui.onNodeWithText("Passport").performClick()
            ui.waitForIdle()
            SystemClock.sleep(1270)
            repeat(4){gesture(.143f,-86f)}
            ui.onNodeWithTag("passport-list").assertIsDisplayed()
            // Day imagery has to remain visible below the sky even near
            // the maximum scale, independently of the exact flight data.
            val pixels=routePatch(.157f)
            assertTrue("Lost Earth under Passport",pixels.count{it>49}>pixels.size/8)
            shot("passport-sky-zoom")
        }
    }

    @Test fun cancelAndPinchTakeOverASecondPressWithoutAnExpansion() {
        val mode=if(Build.VERSION.SDK_INT>=33)"Night" else "Flat"
        runBlocking{repo.settings{it.copy(mapStyle=mode,mapLabels=true,mapRoutes=true,dragUpToZoomIn=true)}}
        ui.waitUntil(7500){mode=="Flat" || repo.textures.value!=null}
        ui.waitForIdle()
        SystemClock.sleep(620)
        val top=panel
        val original=routePatch()
        val close=ui.onNodeWithContentDescription("Close map")
        ui.onRoot().performTouchInput {
            val pivot=Offset(width*.393f,height*top*.60f)
            down(pivot)
            advanceEventTime(55)
            up()
            advanceEventTime(113)
            down(pivot)
            advanceEventTime(120)
            cancel()
        }
        SystemClock.sleep(395)
        close.assertDoesNotExist()
        assertTrue("Cancellation must not count as a second tap",patchDifference(original,routePatch())<3f)
        ui.onRoot().performTouchInput {
            val pivot=Offset(width*.393f,height*top*.60f)
            click(pivot)
            advanceEventTime(88)
            down(0,pivot)
            advanceEventTime(113)
            down(1,pivot+Offset(width*.16f,0f))
            for(i in 1..22) {
                updatePointerTo(0,pivot-Offset(width*.004f*i,0f))
                updatePointerTo(1,pivot+Offset(width*(.16f+.004f*i),0f))
                move(16)
            }
            up(1)
            up(0)
        }
        SystemClock.sleep(395)
        close.assertDoesNotExist()
        assertEquals(top,panel,.01f)
        assertTrue("Pinch should take over",patchDifference(original,routePatch())>5f)
        ui.onNode(hasText("My Flights") and isSelected()).performTouchInput{longClick()}
        ui.waitForIdle()
        SystemClock.sleep(630)
        val again=routePatch()
        assertTrue("Return to route",patchDifference(original,again)<3f)
        ui.onRoot().performTouchInput{doubleClick(Offset(width*.47f,height*top*.544f))}
        SystemClock.sleep(440)
        close.assertDoesNotExist()
        assertEquals(top,panel,.01f)
        assertTrue("Double tap without a drag should zoom too",patchDifference(again,routePatch())>4f)
    }

    private fun navigationBar(light:Boolean,step:String){
        ui.waitForIdle()
        val actual=ui.runOnIdle {
            val w=ui.activity.window
            androidx.core.view.WindowCompat.getInsetsController(w,w.decorView).isAppearanceLightNavigationBars
        }
        assertEquals("Navigation contrast $step",light,actual)
        if(Build.VERSION.SDK_INT<29){
            @Suppress("DEPRECATION")
            val tint=ui.runOnIdle{ui.activity.window.navigationBarColor}
            assertEquals("System bar background $step",light,android.graphics.Color.green(tint)>180)
        }
    }

    @Test fun systemButtonsFollowTheSurfaceBehindTheMapAndSheet() {
        val globe=Build.VERSION.SDK_INT>=33
        val close=ui.onNodeWithContentDescription("Close map")
        fun expand(tag:String) {
            ui.waitUntil(5000){close.isDisplayed()}
            ui.waitForIdle()
            SystemClock.sleep(480)
            shot(tag)
            navigationBar(!globe,tag)
            close.performClick()
            ui.waitUntil(5000){!close.isDisplayed()}
            ui.waitForIdle()
            navigationBar(true,"$tag after Back")
        }
        runBlocking{repo.settings{it.copy(appearance="Light",mapStyle=if(globe)"Night" else "Flat")}}
        ui.waitUntil(7500){!globe || repo.textures.value!=null}
        navigationBar(true,"home")
        // With large fonts the panel can start at 27% of a short screen.
        val y=panel*.66f
        shot("bars-sheet")
        ui.onRoot().performTouchInput{click(percentOffset(.38f,y))}
        expand("bars-home")
        ui.onNodeWithText("AA 3").performClick()
        ui.onNodeWithText("Route").performClick()
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Open full screen map").performClick()
        expand("bars-flight")
        ui.onNodeWithContentDescription("Close flight").performClick()
        ui.waitForIdle()
        runBlocking{repo.settings{it.copy(appearance="Dark",mapStyle="Flat")}}
        ui.waitForIdle()
        navigationBar(false,"dark sheet")
        shot("bars-dark")
    }

    private fun readyForTapSwitch() {
        val globe=Build.VERSION.SDK_INT>=33
        runBlocking{repo.settings{it.copy(mapStyle=if(globe)"Day" else "Flat",
            mapRoutes=true,mapLabels=true,dragUpToZoomIn=true)}}
        ui.waitUntil(7500){!globe || repo.textures.value!=null}
        ui.waitForIdle()
        SystemClock.sleep(490)
    }

    private fun waitPastTapWindow() {
        SystemClock.sleep(android.view.ViewConfiguration.getDoubleTapTimeout().toLong()+110L)
        ui.waitForIdle()
    }

    @Test fun touchingMapLayersCancelsAnEarlierTapOnTheEarth() {
        readyForTapSwitch()
        val top=panel
        val layer=ui.onNodeWithContentDescription("Map layers").fetchSemanticsNode().boundsInRoot.center
        ui.onRoot().performTouchInput {
            click(Offset(.46f*width,.57f*top*height))
            advanceEventTime(81)
            click(layer)
        }
        waitPastTapWindow()
        ui.onNodeWithText("Map layers").assertIsDisplayed()
        ui.onNodeWithContentDescription("Close map").assertDoesNotExist()
        shot("layers-before-open")
        ui.onNodeWithText("Flat").performScrollTo().performClick()
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Close map").assertDoesNotExist()
        ui.onNodeWithTag("trips-list").assertIsDisplayed()
        assertEquals(top,panel,.02f)
    }

    @Test fun pullingTheTripListCancelsAnEarlierTapOnTheEarth() {
        readyForTapSwitch()
        val top=panel
        ui.onRoot().performTouchInput {
            click(Offset(width*.45f,top*height*.59f))
            advanceEventTime(93)
            swipe(Offset(width*.37f,(top+.05f)*height),Offset(width*.37f,.87f*height),480)
        }
        waitPastTapWindow()
        ui.onNodeWithContentDescription("Close map").assertDoesNotExist()
        val low=panel
        assertTrue("The pull still lowers My Flights",low>top+.075f)
        shot("pull-before-open")
        // A subsequent independent tap must have its normal effect.
        ui.onRoot().performTouchInput { click(Offset(width*.434f,height*(top+.032f))) }
        ui.waitUntil(4200){ui.onAllNodesWithContentDescription("Close map").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithContentDescription("Close map").performClick()
        ui.waitForIdle()
        assertEquals(low,panel,.02f)
    }

    @Test fun pressingBackWhileATapIsPendingRestoresTheListWithoutOpeningTheMap() {
        readyForTapSwitch()
        val top=panel
        ui.onRoot().performTouchInput{
            swipe(Offset(width*.37f,(top+.05f)*height),Offset(width*.37f,.87f*height),480)
        }
        ui.waitForIdle()
        assertTrue(panel>top+.075f)
        ui.onRoot().performTouchInput{click(Offset(width*.46f,height*top*.61f))}
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        waitPastTapWindow()
        ui.onNodeWithContentDescription("Close map").assertDoesNotExist()
        assertEquals(top,panel,.02f)
    }

    @Test fun panningElsewhereDoesNotOpenTheOldTap() {
        readyForTapSwitch()
        val top=panel
        val before=routePatch()
        ui.onRoot().performTouchInput {
            val row=top*height*.64f
            click(Offset(width*.26f,row))
            advanceEventTime(76)
            swipe(Offset(width*.69f,row),Offset(width*.36f,row),411)
        }
        waitPastTapWindow()
        ui.onNodeWithContentDescription("Close map").assertDoesNotExist()
        assertEquals(top,panel,.02f)
        assertTrue("The second press should pan the map",patchDifference(before,routePatch())>3f)
    }

    @Test fun delayedSecondTapStillOwnsTheDragAndCancelNeverOpensTheMap() {
        readyForTapSwitch()
        val top=panel
        val before=routePatch()
        val tapTime=android.view.ViewConfiguration.getDoubleTapTimeout().toLong()
        ui.onRoot().performTouchInput {
            val anchor=Offset(width*.48f,height*top*.656f)
            click(anchor)
            advanceEventTime(tapTime-55)
            down(anchor+Offset(10f,6f))
            advanceEventTime(645)
            for(k in 1..18)moveTo(anchor-Offset(0f,k*height*.0077f),15)
            up()
        }
        waitPastTapWindow()
        ui.onNodeWithContentDescription("Close map").assertDoesNotExist()
        assertTrue("Second press should zoom even after a long hold",patchDifference(before,routePatch())>3f)
        val zoomed=routePatch()
        ui.onRoot().performTouchInput {
            val anchor=Offset(width*.48f,height*top*.68f)
            click(anchor)
            advanceEventTime(71)
            down(anchor)
            advanceEventTime(39)
            cancel()
        }
        waitPastTapWindow()
        ui.onNodeWithContentDescription("Close map").assertDoesNotExist()
        assertEquals(top,panel,.02f)
        assertTrue("Cancel should leave the previous zoom",patchDifference(zoomed,routePatch())<3f)
    }

    @Test fun doubleTapAndDragZoomKeepsMapsInPlaceAndASingleTapStillOpens() {
        val modes=if(Build.VERSION.SDK_INT>=33)listOf("Night","Flat") else listOf("Flat")
        val close=hasContentDescription("Close map")
        fun quick(y:Float,dy:Float,hold:Long=74) {
            ui.onRoot().performTouchInput{
                val here=Offset(width*.468f,height*y)
                down(here)
                advanceEventTime(48)
                up()
                advanceEventTime(88)
                down(here)
                advanceEventTime(hold)
                for(i in 1..24)moveTo(here+Offset(3f*i/24f,dy*i/24f),16)
                up()
            }
            // Also catch an expansion timer left running after the gesture.
            SystemClock.sleep(364)
            ui.waitForIdle()
        }
        val dy=105f*ui.activity.resources.displayMetrics.density
        for(mode in modes) {
            runBlocking{repo.settings{it.copy(mapStyle=mode,mapLabels=true,mapRoutes=true,dragUpToZoomIn=false)}}
            ui.waitUntil(7500){mode=="Flat" || repo.textures.value!=null}
            ui.waitForIdle()
            SystemClock.sleep(610)
            val top=panel
            val y=top*.631f
            val before=routePatch()
            shot("thumb-$mode-start")
            quick(y,dy,625)
            ui.onNode(close).assertDoesNotExist()
            assertEquals("Drag across the edge should not move the list",top,panel,.009f)
            val diff=patchDifference(before,routePatch())
            assertTrue("$mode didn't zoom: $diff",diff>4f)
            shot("thumb-$mode-in")
            runBlocking{repo.settings{it.copy(dragUpToZoomIn=true)}}
            ui.waitForIdle()
            quick(y,dy)
            ui.onNode(close).assertDoesNotExist()
            val error=patchDifference(before,routePatch())
            assertTrue("$mode didn't reverse the zoom: $error ($diff)",error<maxOf(3f,diff*.24f))
            shot("thumb-$mode-return")
            ui.onRoot().performTouchInput{click(Offset(width*.44f,height*y))}
            ui.waitUntil(4000){ui.onAllNodes(close).fetchSemanticsNodes().isNotEmpty()}
            ui.onNode(close).assertIsDisplayed()
            SystemClock.sleep(405)
            // Full-screen geography is centered vertically. Sampling the
            // preview rectangle here would count stars above the globe.
            val full=routePatch(.37f)
            shot("thumb-$mode-expanded")
            quick(.37f,-dy)
            val zoomed=routePatch(.37f)
            shot("thumb-$mode-full-zoom")
            val distance=patchDifference(full,zoomed)
            assertTrue("Zoom on expanded $mode map moved pixels by $distance",distance>4f)
            ui.onNode(close).performClick()
            assertEquals(top,panel,.02f)
        }
        ui.onNodeWithText("Passport").performClick()
        ui.onNodeWithTag("passport-list").assertIsDisplayed()
        SystemClock.sleep(470)
        val atlas=routePatch()
        quick(.226f,dy)
        ui.onNode(close).assertDoesNotExist()
        ui.onNodeWithTag("passport-list").assertIsDisplayed()
        assertTrue("Passport moves too",patchDifference(atlas,routePatch())>3f)
    }

    @Test fun holdingTheActiveTabRecentersWhileATapPreservesMapAndList() {
        val modes=if(Build.VERSION.SDK_INT>=33)listOf("Night","Flat") else listOf("Flat")
        for(mode in modes) {
            runBlocking {repo.settings{it.copy(mapStyle=mode,appearance="Dark",mapLabels=true,mapRoutes=true)}}
            ui.waitUntil(6500){mode=="Flat" || repo.textures.value!=null}
            ui.waitForIdle()
            SystemClock.sleep(445)
            val top=panel
            val route=routePatch()
            ui.onRoot().performTouchInput{
                swipe(Offset(width*.45f,top*height*.59f),Offset(width*.71f,top*height*.48f),438)
            }
            val moved=patchDifference(route,routePatch())
            assertTrue("$mode did not pan: $moved",moved>4f)
            ui.onRoot().performTouchInput{
                swipe(Offset(width*.36f,(top+.091f)*height),Offset(width*.36f,.865f*height),444)
            }
            assertTrue(panel>top+.085f)
            val lowered=panel
            val tab=ui.onNode(hasText("My Flights") and isSelected())
            tab.performClick()
            ui.waitForIdle()
            assertEquals(lowered,panel,.023f)
            tab.performTouchInput{longClick()}
            ui.waitForIdle()
            assertEquals(top,panel,.028f)
            val error=patchDifference(route,routePatch())
            assertTrue("$mode did not return to route: $error (pan $moved)",error<maxOf(4f,moved*.34f))
            ui.onNodeWithText("AA 3").assertIsDisplayed()
        }
        ui.onNodeWithText("Passport").performClick()
        val panelHeightForTest=ui.onNodeWithTag("passport-list").fetchSemanticsNode().boundsInRoot.top/bounds.height
        ui.onNodeWithTag("passport-list").performScrollToNode(hasText("Past Flights"))
        ui.onNode(hasText("Passport") and isSelected()).performTouchInput{longClick()}
        ui.onNodeWithText("All-Time").assertIsDisplayed()
        val after=ui.onNodeWithTag("passport-list").fetchSemanticsNode().boundsInRoot.top/bounds.height
        assertEquals(panelHeightForTest,after,.05f)
    }

    @Test fun homeGlobeKeepsEndpointsAnchoredThroughPullAndLightChanges(){
        val globe=Build.VERSION.SDK_INT>=33
        fun style(value:String)=runBlocking {
            repo.settings{it.copy(mapStyle=if(globe)value else "Flat",
                mapLabels=true,mapRoutes=true,appearance="Dark")}
        }
        style("Night")
        val route=hasContentDescription("Route from JFK to LAX",substring=true)
        ui.waitUntil(7000){
            (!globe || repo.textures.value!=null) && ui.onAllNodes(route).fetchSemanticsNodes().isNotEmpty()
        }
        if(globe)SystemClock.sleep(340)
        val top=panel
        shot("planet-night")
        val night=if(globe)routePatch() else null
        ui.onRoot().performTouchInput{
            swipe(Offset(width*.37f,height*(top+.12f)),Offset(width*.38f,height*.86f),513)
        }
        val low=panel
        assertTrue(low>top+.10f)
        shot("planet-low")
        if(night!=null){
            val delta=patchDifference(night,routePatch())
            assertTrue("Camera shifted while lowering, mean channel delta $delta",delta<1.7f)
        }
        style("Day")
        val same=ui.onAllNodes(route).fetchSemanticsNodes().isNotEmpty()
        assertTrue(same)
        assertEquals(low,panel,.012f)
        shot("planet-day")
        if(night!=null) {
            val day=routePatch()
            val light=patchDifference(night,day)
            assertTrue("No visible earth lighting change $light",light>9f)
        }
        style("Night")
        ui.activityRule.scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
        assertEquals(top,panel,.012f)
        ui.onNodeWithText("Passport").performClick()
        ui.onNodeWithTag("passport-list").assertIsDisplayed()
        shot("planet-pass")
        ui.onRoot().performTouchInput{swipe(percentOffset(.5f,.514f),percentOffset(.5f,.884f),523)}
        shot("planet-pass-low")
        ui.onNodeWithContentDescription("Expand map").performClick()
        ui.waitUntil(2700){ ui.onNodeWithContentDescription("Close map").isDisplayed() }
        ui.onNodeWithContentDescription("Close map").assertIsDisplayed()
        shot("planet-expanded")
        ui.onNodeWithContentDescription("Close map").performClick()
        ui.onNodeWithTag("passport-list").assertIsDisplayed()
        if(globe){
            ui.onNode(hasText("My Flights") and hasClickAction()).performClick()
            assertEquals("Retain the low stop on return",low,panel,.023f)
            val before=routePatch()
            val hand=top+(low-top)*.38f
            ui.onRoot().performTouchInput{
                swipe(Offset(width*.34f,height*hand),Offset(width*.65f,height*hand),397)
            }
            assertEquals("Panning on the revealed map",low,panel,.012f)
            val after=routePatch()
            assertTrue("Pan below the old card edge",patchDifference(before,after)>6f)
            shot("planet-panned")
            ui.onNodeWithText("Passport").performClick()
            ui.onNodeWithTag("passport-list").assertIsDisplayed()
            shot("planet-adjusted")
            ui.onNode(hasText("My Flights") and hasClickAction()).performClick()
            assertEquals(low,panel,.023f)
            val drift=patchDifference(after,routePatch())
            assertTrue("Manual camera drift after round trip $drift",drift<2f)
        }
    }

    @Test fun loweredFlatMapRespondsInTheNewlyRevealedAreaAndHonorsLayerSettings(){
        runBlocking{repo.settings{it.copy(mapStyle="Flat",mapLabels=true,mapRoutes=true)}}
        val path=hasContentDescription("Route from JFK to LAX",substring=true)
        ui.waitUntil(6000){ui.onAllNodes(path).fetchSemanticsNodes().isNotEmpty()}
        val initial=panel
        ui.onRoot().performTouchInput{
            swipe(Offset(width*.43f,height*(initial+.11f)),Offset(width*.43f,height*.86f),470)
        }
        val low=panel
        assertTrue("Lower the trip list",low>initial+.105f)
        val y=initial+(low-initial)*.24f
        ui.onRoot().performTouchInput {
            swipe(Offset(width*.512f,height*y),Offset(width*.538f,height*(low-.065f)),390)
        }
        assertEquals("A drag on geography should only pan",low,panel,.02f)
        shot("flat-panned")
        ui.onRoot().performTouchInput { click(Offset(width*.41f,height*y)) }
        ui.waitUntil(4000){ui.onAllNodesWithContentDescription("Close map").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithContentDescription("Close map").assertIsDisplayed()
        ui.onNodeWithContentDescription("Map layers").performClick()
        ui.onNodeWithText("Flight paths").performScrollTo().performClick()
        ui.waitUntil(4500){!repo.ui.value.settings.mapRoutes}
        ui.onNodeWithText("Place names").performScrollTo().performClick()
        ui.waitUntil(4500){!repo.ui.value.settings.mapLabels}
        ui.onNodeWithText("Flat").performScrollTo().performClick()
        ui.waitForIdle()
        ui.onAllNodes(path).assertCountEquals(0)
        ui.onNodeWithContentDescription("Close map").performClick()
        assertEquals("Return to the lowered list",low,panel,.025f)
        runBlocking{repo.settings{it.copy(mapLabels=true,mapRoutes=true)}}
        ui.waitUntil(5000){ui.onAllNodes(path).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("AA 3").assertIsDisplayed()
    }

    @Test fun cardTracksTheFingerInBothDirectionsAndCannotDeleteOnPull() {
        val root=ui.onRoot()
        val base=panel
        val w=bounds.width
        val h=bounds.height
        val x=.72f*w
        val y=tripText.fetchSemanticsNode().boundsInRoot.center.y
        val left=flightLeft
        root.performTouchInput {
            down(Offset(x,y))
            moveTo(Offset(x-w*.04f,y+h*.052f),70)
            moveTo(Offset(x-w*.08f,y+h*.119f),93)
        }
        val middle=panel
        shot("partial")
        assertTrue("diagonal motion $middle from $base horizontal delta ${left-flightLeft}",(middle-base) in .073f.. .123f)
        ui.onNodeWithContentDescription("Remove flight").assertDoesNotExist()
        assertEquals(left,flightLeft,2f)
        root.performTouchInput {
            moveTo(Offset(x-w*.05f,y+h*.045f),150)
            advanceEventTime(180)
            up()
        }
        assertEquals(base,panel,.017f)
        root.performTouchInput {
            down(Offset(x,y))
            moveTo(Offset(x-.065f*w,y),55)
            moveTo(Offset(x-.143f*w,y+2f),53)
        }
        val dragged=flightLeft
        assertTrue("horizontal displacement $left to $dragged",left-dragged in .066f*w.. .151f*w)
        root.performTouchInput {moveTo(Offset(x-.27f*w,y),67);up()}
        ui.onNodeWithContentDescription("Remove flight").assertIsDisplayed()
        shot("remove")
        ui.onNodeWithContentDescription("Remove flight").performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.waitForIdle()
        assertEquals(left,flightLeft,2f)
        assertEquals(base,panel,.017f)
        assertEquals(140,repo.ui.value.library.visible.size)
        ui.onNodeWithContentDescription("Remove flight").assertDoesNotExist()
    }
}

internal fun mapSample(top:Float,span:Float):IntArray {
    SystemClock.sleep(96)
    val frame=checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
    try {
        val w=frame.width
        val h=frame.height
        val channels=IntArray(96*60*3)
        var index=0
        for(y in 0 until 60)for(x in 0 until 96) {
            val color=frame.getPixel((w*(.072f+x*.00785f)).toInt(),(h*(top+y*(span/60))).toInt())
            for(shift in 16 downTo 0 step 8)channels[index++]=(color ushr shift) and 255
        }
        return channels
    }finally{frame.recycle()}
}

internal fun patchDifference(a:IntArray,b:IntArray)=a.indices.sumOf{kotlin.math.abs(a[it]-b[it])}.toFloat()/a.size
