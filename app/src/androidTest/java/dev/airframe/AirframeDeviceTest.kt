package dev.airframe

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AirframeDeviceTest {
    @get:Rule val ui = createAndroidComposeRule<FlightsActivity>()
    private val repo
        get() = ui.activity.repository()

    @Before
    fun samplesOnly() {
        // Never exercise library-changing tests on the personal release or on a connected profile.
        Assume.assumeTrue(ui.activity.packageName.endsWith(".debug"))
        runBlocking { repo.waitReady() }
        Assume.assumeTrue(repo.ui.value.settings.sample && !repo.ui.value.connected)
        // A prior scenario may have removed the airborne leg altogether.
        // Only restore our debug sample, never a connected library.
        if (android.os.Build.HARDWARE=="ranchu" &&
            repo.ui.value.library.visible.none { it.id=="coast" && it.end >= System.currentTimeMillis()+30*MINUTE }) {
            runBlocking { repo.resetDemo() }
            ui.waitForIdle()
        }
        awaitText("Sample trips")
    }

    private fun awaitText(value: String) {
        ui.waitUntil(10000) { ui.onAllNodesWithText(value).fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty() }
    }

    private fun back() {
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
    }

    private fun input(tag: String, text: String) {
        ui.onNodeWithTag(tag).performScrollTo().performTextReplacement(text)
    }

    @Test fun launchShortcutsAreGenericAndResolveAtOpenTime() {
        Assume.assumeTrue(android.os.Build.HARDWARE=="ranchu")
        val app=ui.activity.applicationContext
        val s=app.getSystemService(android.content.pm.ShortcutManager::class.java)
        Assert.assertTrue(FlightShortcut.publish(app))
        val items=s.dynamicShortcuts
        Assert.assertEquals(FlightShortcut.entries.size.coerceAtMost(s.maxShortcutCountPerActivity),items.size)
        fun launch(target:FlightShortcut){
            val result=items.singleOrNull{it.id==target.id} ?:return
            Assert.assertEquals(LauncherStyle.current(app).id(app),result.activity)
            Assert.assertEquals(target.title,result.shortLabel)
            val action=requireNotNull(result.intent)
            Assert.assertEquals(target.action,action.action)
            Assert.assertTrue(action.extras?.isEmpty!=false)
            Assert.assertNull(action.data)
            ui.activity.startActivity(action)
        }
        val next=nextPersonalTrip(repo.ui.value.library.visible,System.currentTimeMillis())!!
        val gate=next.brief(System.currentTimeMillis())
        launch(FlightShortcut.Gate)
        awaitText("Gate and status")
        ui.onNodeWithText(gate.value).assertIsDisplayed()
        ui.onNodeWithText("Open gate map").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Close airport map").assertIsDisplayed().performClick()
        back()
        launch(FlightShortcut.Next)
        ui.waitUntil(10000) { ui.onAllNodesWithTag("detail-status").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty() }
        ui.onNodeWithContentDescription("Close flight").assertIsDisplayed().performClick()
        if(items.size>=3) {
            launch(FlightShortcut.Search)
            awaitText("Add Flight")
            back()
        }
        if(items.size>=4) {
            launch(FlightShortcut.Passport)
            awaitText("All-Time")
        }
    }

    @Test fun changingIconsKeepsOneLauncherAndDirectFlightNavigation() {
        Assume.assumeTrue(android.os.Build.HARDWARE=="ranchu")
        val context=ui.activity.applicationContext
        val start=LauncherStyle.current(context)
        val original=repo.ui.value.settings
        val query=android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        try {
            ui.onNodeWithContentDescription("Settings").performClick()
            ui.onNodeWithText("Units").performScrollTo().performClick()
            ui.onNodeWithText("kt").performClick()
            ui.onNodeWithText("FL").performClick()
            ui.waitUntil(5000){repo.ui.value.settings.speedUnit=="kt" && repo.ui.value.settings.flightAltitudeUnit=="FL"}
            ui.onNodeWithText("475 KT   ·   FL350").performScrollTo().assertIsDisplayed()
            back()
            ui.onNodeWithText("App Icon").performScrollTo().performClick()
            for(style in LauncherStyle.entries){
                ui.onNodeWithText(style.label).performScrollTo().performClick()
                ui.waitUntil(3000){LauncherStyle.current(context)==style}
                @Suppress("DEPRECATION")
                val targets=context.packageManager.queryIntentActivities(query,0)
                Assert.assertEquals(1,targets.size)
                Assert.assertEquals(1,LauncherStyle.entries.count{it.enabled(context)})
                val manager=context.getSystemService(android.content.pm.ShortcutManager::class.java)
                ui.waitUntil(4200){
                    val items=manager.dynamicShortcuts
                    items.isNotEmpty() && items.all{it.activity==style.id(context)}
                }
                ui.onNodeWithText("App Icon").assertExists()
            }
            val key=repo.ui.value.library.visible.first{it.code=="AA 16"}.key
            ui.activityRule.scenario.onActivity { activity->
                activity.startActivity(android.content.Intent(activity,FlightsActivity::class.java)
                    .setFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(OPEN_FLIGHT,key))
            }
            ui.waitUntil(10000) { ui.onAllNodesWithTag("detail-status").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty() }
            ui.onNodeWithContentDescription("Close flight").assertIsDisplayed()
            start.applyTo(context)
            ui.onNodeWithContentDescription("Close flight").assertIsDisplayed()
            back()
            ui.onNodeWithText("AA 16").assertExists()
        } finally {
            if(!start.enabled(context))start.applyTo(context)
            runBlocking{repo.settings{original}}
        }
    }

    @Test
    fun flightTimelineSurvivesRecreation() {
        ui.onNodeWithText("AA 16").performClick()
        ui.onNodeWithTag("status-updates").assertTextEquals("Updates").performClick()
        ui.onNodeWithText("Gate arrival").assertIsDisplayed()
        ui.onNodeWithText("Landing").assertIsDisplayed()
        ui.activityRule.scenario.recreate()
        awaitText("Gate arrival")
        ui.onNodeWithTag("detail-scroll").performScrollToNode(hasText("Check-in opened"))
        ui.onNodeWithText("Check-in opened").assertIsDisplayed()
        back()
        ui.onNodeWithTag("detail-status").assertIsDisplayed()
        ui.onNodeWithText("Check-in opened").assertDoesNotExist()
        back()
        ui.onNodeWithText("AA 16").assertIsDisplayed()
    }

    @Test
    fun friendsStayOutOfPassport() {
        ui.onNodeWithText("Friends").performClick()
        // Alex is also shown on the airborne flight, including before a gate is assigned.
        ui.onNode(hasText("Alex") and hasAnyAncestor(hasTestTag("friend-filter"))).performClick()
        ui.onNodeWithText("AS 34").assertIsDisplayed()
        ui.onNodeWithText("Passport").performClick()
        ui.onNodeWithText("All-Time").assertIsDisplayed()
        ui.onNodeWithTag("passport-list").performScrollToNode(hasText("12"))
        ui.onNodeWithText("12").assertIsDisplayed()
        ui.onNodeWithTag("passport-list").performScrollToNode(hasText("Longest flight"))
        ui.onNodeWithText("Longest flight").assertIsDisplayed()
    }

    @Test
    fun reportDrillDownReturnsToTheSelectedYearAndShowsAllCards() {
        ui.onNodeWithText("Passport").performClick()
        val list = ui.onNodeWithTag("passport-list")
        fun openCard(label: String) {
            list.performScrollToNode(hasText(label))
            val viewport = list.fetchSemanticsNode().boundsInRoot
            val node = ui.onNodeWithText(label)
            val bounds = node.fetchSemanticsNode().boundsInRoot
            // Reveal the entire card between the pinned year picker and floating tab strip.
            val delta = bounds.center.y - viewport.center.y
            if (kotlin.math.abs(delta) > viewport.height * .24f)
                list.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f,delta) }
            node.assertIsDisplayed().performClick()
        }
        openCard("All Flight Stats")
        ui.onNodeWithText("Flight Passport").assertIsDisplayed()
        val report = ui.onNodeWithTag("report-scroller")
        report.performScrollToNode(hasText("Weekday"))
        ui.onNodeWithText("Weekday").performClick()
        ui.onNodeWithText("Sun").assertExists()
        report.performScrollToNode(hasText("Top Airports"))
        ui.onNodeWithText("SFO").performScrollTo().performClick()
        awaitText("5 flights")
        ui.onNodeWithContentDescription("Close group").performClick()
        ui.onNodeWithContentDescription("Close report").performClick()
        openCard("All Delay Stats")
        ui.onNodeWithText("Delay Report").assertExists()
        ui.onNodeWithTag("report-scroller").performScrollToNode(hasText("Airport Performance"))
        back()
        openCard("All Aircraft Stats")
        ui.onNodeWithText("Aircraft Stats").assertIsDisplayed()
        ui.onNodeWithTag("report-scroller").performScrollToNode(hasText("Aircraft Age"))
        ui.onNodeWithText("Aircraft Age").assertIsDisplayed()
        back()
        val y = repo.ui.value.library.visible.filter { it.mine && it.isPast(System.currentTimeMillis()) }
            .maxOf { it.travelDate.year }.toString()
        ui.onNode(hasText(y) and hasAnyAncestor(hasTestTag("report-years"))).performClick()
        openCard("All Flight Stats")
        ui.onNode(hasText(y) and hasAnyAncestor(hasTestTag("report-years"))).assertIsSelected()
        back()
        ui.onNode(hasText(y) and hasAnyAncestor(hasTestTag("report-years"))).assertIsSelected()
    }

    @Test
    fun realImageExportsWithNoServiceOrNetwork() {
        val library=repo.ui.value.library
        val t=System.currentTimeMillis()
        val book=LogBook(library.visible,0,t)
        for(type in ReportType.entries) {
            val bitmap=shareBitmap(ui.activity.applicationContext,repo.map,book,type,false,true)
            try {
                Assert.assertEquals(1080,bitmap.width)
                Assert.assertEquals(1350,bitmap.height)
                Assert.assertNotEquals(bitmap.getPixel(20,70),bitmap.getPixel(900,1310))
                Assert.assertTrue((0 until bitmap.width step 4).any {x->
                    (140 until 177 step 2).any {y->bitmap.getPixel(x,y)!=bitmap.getPixel(x+1,y)}
                })
            } finally {bitmap.recycle()}
        }
    }

    private fun openUpcomingSample() {
        ui.onNodeWithTag("trips-list").performScrollToNode(hasText("AA 100"))
        // If the second row is only peeking out behind the navigation bar,
        // expose it before issuing a real screen tap.
        val cell=ui.onNodeWithText("AA 100")
        if(cell.fetchSemanticsNode().boundsInRoot.center.y>ui.onRoot().fetchSemanticsNode().size.height*.74f)
            drag(.67f,.32f)
        cell.performClick()
    }

    @Test fun weatherShortcutOpensConditionsFirstAndReturnsToTheSameFlight() {
        openUpcomingSample()
        val list=ui.onNodeWithTag("detail-scroll")
        list.performScrollToNode(hasText("Departure Weather"))
        val weather=ui.onNodeWithText("Departure Weather")
        val top=weather.fetchSemanticsNode().boundsInRoot.top
        weather.performClick()
        awaitText("Current Weather")
        ui.onNodeWithText("Current Weather").assertIsDisplayed()
        ui.onNodeWithText("Sample report · JFK").assertIsDisplayed()
        back()
        weather.assertIsDisplayed()
        Assert.assertEquals(top,weather.fetchSemanticsNode().boundsInRoot.top,5f)
    }

    @Test
    fun airportTitleDragPreservesScrollAndBoardReturns() {
        ui.onNodeWithContentDescription("Airports").performClick()
        val base=panelY("airports-list")
        Assert.assertTrue("Airports resting position",base in .31f.. .48f)
        drag(base+.036f,.81f)
        Assert.assertTrue("Airports lowered",panelY("airports-list")>base+.16f)
        back()
        ui.onNodeWithContentDescription("Search airports").performClick()
        ui.onNodeWithTag("search-input").performTextInput("JFK")
        ui.onNode(hasText("JFK") and !hasSetTextAction()).performClick()
        awaitText("JFK")
        val list=ui.onNodeWithTag("airport-detail")
        list.performScrollToNode(hasText("Current Weather"))
        val before=ui.onNodeWithText("Current Weather").fetchSemanticsNode().boundsInRoot.top
        val position=panelY("airport-handle")
        Assert.assertTrue("Should be pinned: $position",position<.15f)
        drag(position+.045f,.77f)
        Assert.assertTrue("Lowered title",panelY("airport-handle")>.57f)
        drag(panelY("airport-handle")+.048f,.08f)
        Assert.assertEquals(position,panelY("airport-handle"),.025f)
        Assert.assertEquals(before,ui.onNodeWithText("Current Weather").fetchSemanticsNode().boundsInRoot.top,5f)
        ui.onNodeWithContentDescription("Departures board").performClick()
        awaitText("Departures")
        ui.onNodeWithContentDescription("Close flight board").performClick()
        ui.onNodeWithContentDescription("Arrivals board").performClick()
        awaitText("Arrivals")
        ui.onNodeWithContentDescription("Close flight board").performClick()
        ui.onNodeWithContentDescription("JFK · New York").assertIsDisplayed()
    }

    @Test
    fun findAndFavoriteAnAirport() {
        ui.onNodeWithContentDescription("Airports").performClick()
        ui.onNodeWithContentDescription("Search airports").performClick()
        ui.onNodeWithTag("search-input").performTextInput("JFK")
        val old = repo.ui.value.library
        val wasFavorite = "JFK" in old.favorites
        try {
            val before = if (wasFavorite) "Remove JFK from favorites" else "Favorite JFK"
            val after = if (!wasFavorite) "Remove JFK from favorites" else "Favorite JFK"
            ui.onNodeWithContentDescription(before).performClick()
            ui.waitUntil(5000) { ("JFK" in repo.ui.value.library.favorites) != wasFavorite }
            ui.onNodeWithContentDescription(after).assertIsDisplayed()
            ui.onNode(hasText("JFK") and !hasSetTextAction()).performClick()
            ui.onNodeWithContentDescription("JFK · New York").assertIsDisplayed()
            ui.onNodeWithText("JFK").assertIsDisplayed()
            ui.onNodeWithContentDescription("Airport status").assertExists()
        } finally {
            runBlocking { repo.modify { old } }
        }
    }

    @Test
    fun calendarAndResultsSurviveRapidBackAndRecreation() {
        ui.onNodeWithContentDescription("Search").performClick()
        ui.onNodeWithTag("search-input").performTextInput("AA100")
        ui.onNodeWithText("Detected flight number").performClick()
        ui.onNodeWithText("Pick from Calendar").performClick()
        val today = java.time.LocalDate.now()
        val name = java.time.format.DateTimeFormatter.ofPattern("EEEE, MMMM d, uuuu",java.util.Locale.US).format(today)
        ui.onNodeWithContentDescription(name,substring=true).assertIsDisplayed().performClick()
        // The OS finishes its IME resize independently of the Compose test clock.
        // Do not tap again. A single selection must produce the results.
        awaitText("Connect Flighty to see live schedules.")
        ui.onNodeWithText("Connect Flighty to see live schedules.").assertIsDisplayed()
        back()
        ui.onNodeWithText("Pick from Calendar").performClick()
        ui.activityRule.scenario.recreate()
        awaitText("Enter departure date")
        ui.onNodeWithContentDescription(name,substring=true).assertIsDisplayed()
        val month=today.month.getDisplayName(java.time.format.TextStyle.FULL,java.util.Locale.US)
        ui.onNode(hasContentDescription("Jump to year") and hasText(month)).assertIsDisplayed().performClick()
        awaitText("Choose year")
        ui.onNodeWithText("Choose year").assertIsDisplayed()
        ui.onNodeWithTag("flight-calendar").assertDoesNotExist()
        ui.onNodeWithContentDescription("Previous step").assertDoesNotExist()
        // Saving with the chooser open must restore the month and consume Back
        // at the chooser before backing out of the date picker.
        ui.activityRule.scenario.recreate()
        awaitText("Choose year")
        ui.onNode(hasText(month) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        back()
        ui.onNodeWithText("Choose year").assertDoesNotExist()
        val jump=ui.onNode(hasContentDescription("Jump to year") and hasText(month))
        jump.assertIsDisplayed().performClick()
        awaitText("Choose year")
        // A tap outside the card, over the old search header, dismisses only the overlay.
        ui.onNodeWithTag("year-overlay").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(width-7f,height*.14f))
        }
        ui.onNodeWithText("Choose year").assertDoesNotExist()
        ui.onNodeWithContentDescription(name,substring=true).assertIsSelected()
        jump.performClick()
        awaitText("Choose year")
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithContentDescription("Previous step").performClick()
        ui.onNodeWithContentDescription("Previous step").performClick()
        ui.onNodeWithTag("search-input").performTextReplacement("DL31")
        ui.onNodeWithText("Add manually").performClick()
        ui.onNodeWithTag("manual-number").assert(hasText("DL31"))
    }

    @Test fun quickAirlineNumberDateAndBack() {
        ui.onNodeWithContentDescription("Search").performClick()
        ui.onNodeWithTag("search-results").performScrollToNode(hasText("American Airlines"))
        ui.onNodeWithText("American Airlines").performScrollTo().performClick()
        ui.onNodeWithText("Enter flight number").assertIsDisplayed()
        ui.onNodeWithTag("search-input").performTextInput("2142")
        ui.onNodeWithText("Detected flight number").performClick()
        ui.onNodeWithText("2142").performClick()
        ui.onNodeWithText("Just the numbers").assertIsDisplayed()
        ui.onNodeWithTag("search-input").performTextInput("16")
        ui.onNodeWithTag("search-input").performImeAction()
        ui.onNodeWithText("Today").assertIsDisplayed()
        ui.onNodeWithContentDescription("Previous step").performClick()
        ui.onNodeWithText("AA").performClick()
        ui.onNodeWithTag("search-input").performTextReplacement("SFO")
        ui.onNodeWithText("San Francisco Intl.").performClick()
        ui.onNodeWithText("Enter arrival city or airport").assertIsDisplayed()
        ui.onNodeWithTag("search-input").performTextReplacement("JFK")
        ui.onNodeWithTag("search-input").performImeAction()
        ui.onNodeWithText("JFK").assertIsDisplayed()
        ui.onNodeWithText("Pick from Calendar").performClick()
        ui.onNodeWithContentDescription("New search").assertIsDisplayed().performClick()
        ui.onNodeWithText("Enter airline, airport, or flight").assertIsDisplayed()
    }

    @Test fun manualChoicesRemainVisibleWithTheKeyboardOpen(){
        val origin=repo.ui.value.library
        val model=Equipment("Airbus A350-900",modelId="sample-350",icao="A359")
        try{
            runBlocking{repo.modify{it.copy(cloud=it.cloud.copy(aircraft=mapOf(model.modelId to model)))}}
            ui.onNodeWithContentDescription("Search").performClick()
            ui.onNodeWithText("Add manually").performClick()
            input("From · IATA","Portland")
            ui.waitUntil(4200){ui.onNodeWithText("PDX · Portland").isDisplayed()}
            ui.onNodeWithText("PDX · Portland").performClick()
            ui.onNodeWithTag("From · IATA").assert(hasText("PDX"))
            ui.onNodeWithText("More details").performScrollTo().performClick()
            input("manual-type","A350")
            ui.waitUntil(4200){ui.onNodeWithText(model.model).isDisplayed()}
            ui.onNodeWithText(model.model).performClick()
            ui.onNodeWithTag("manual-type").assert(hasText(model.model))
            ui.activityRule.scenario.recreate()
            ui.onNodeWithTag("manual-type").performScrollTo().assert(hasText(model.model))
        }finally{runBlocking{repo.modify{origin}}}
    }

    @Test fun dateOnlyEntryKeepsTicketAndNeverShowsAMidnightDeparture() {
        val old=repo.ui.value.library
        try {
            ui.onNodeWithContentDescription("Search").performClick()
            ui.onNodeWithText("Add manually").performClick()
            input("From · IATA","PDX")
            input("To · IATA","SJC")
            input("manual-seat","22a")
            input("manual-note","Window over Mount Hood")
            ui.onNodeWithText("More details").performScrollTo().performClick()
            input("manual-booking","demo42")
            input("manual-from-gate","c8")
            input("manual-to-terminal","A")
            input("manual-tail","n123demo")
            ui.activityRule.scenario.recreate()
            ui.onNodeWithContentDescription("Save to sample trips").assertIsDisplayed().assertIsEnabled().performClick()
            awaitText("Manual flight")
            val row=repo.ui.value.library.visible.single{it.from.code=="PDX" && it.to.code=="SJC"}
            Assert.assertTrue(row.dateOnly)
            Assert.assertEquals("22A",row.ticket.seat)
            Assert.assertEquals("DEMO42",row.ticket.booking)
            Assert.assertEquals("Window over Mount Hood",row.ticket.note)
            Assert.assertEquals("C8",row.dep.gate)
            Assert.assertEquals("A",row.arr.terminal)
            Assert.assertEquals("N123DEMO",row.equipment.tail)
            ui.onNodeWithText("Times not recorded").assertExists()
            ui.onNodeWithText("12:00 AM",substring=true).assertDoesNotExist()
            ui.onNodeWithContentDescription("Close flight").performClick()
            ui.onNodeWithTag("passport-list").assertExists()
        } finally { runBlocking { repo.modify { old } } }
    }

    @Test
    fun manualTripAndFreshForm() {
        val old = repo.ui.value.library
        try {
            ui.onNodeWithContentDescription("Search").performClick()
            ui.onNodeWithText("Add manually").performClick()
            input("manual-number", "AA999")
            input("From · IATA", "SFO")
            input("To · IATA", "JFK")
            input("manual-seat", "9C")
            ui.onNodeWithContentDescription("Save to sample trips")
                .assertIsDisplayed()
                .assertIsEnabled()
                .performClick()
            awaitText("AA 999")
            ui.onNodeWithContentDescription("Close flight").performClick()
            ui.onNodeWithContentDescription("Search").performClick()
            ui.onNodeWithText("Add manually").performClick()
            ui.onNodeWithTag("manual-number").assert(!hasText("AA999"))
            ui.onNodeWithContentDescription("Save to sample trips").assertIsDisplayed().assertIsNotEnabled()
        } finally {
            runBlocking { repo.modify { old } }
        }
    }

    private fun drag(from: Float, to: Float, duration: Long = 635) {
        ui.onRoot().performTouchInput {
            fun p(d: Float) = androidx.compose.ui.geometry.Offset(width*.36f,height*d)
            swipe(p(from),p(to),duration)
        }
        ui.waitForIdle()
    }

    private fun panelY(tag: String): Float {
        val top = ui.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top
        return top / ui.onRoot().fetchSemanticsNode().size.height
    }

    @Test
    fun preparingAnotherTabDoesNotTakeOverBackOrResetScroll() {
        val top = panelY("trips-list")
        fun idleHome() {
            ui.mainClock.advanceTimeBy(1700)
            ui.waitForIdle()
            ui.onNodeWithTag("passport-list").assertDoesNotExist()
            ui.onNodeWithContentDescription("Settings").assertIsDisplayed()
            ui.onNodeWithText("Passport").assertIsDisplayed()
        }
        idleHome()
        drag(top + .04f, .83f)
        val low = panelY("trips-list")
        Assert.assertTrue(low > top + .16f)
        idleHome()
        back()
        Assert.assertEquals(top, panelY("trips-list"), .04f)
        drag(top + .04f, .83f)
        ui.onNodeWithText("Passport").performClick()
        Assert.assertEquals(low, panelY("passport-list"), .023f)
        back()
        val list = ui.onNodeWithTag("passport-list")
        list.performScrollToNode(hasText("Longest flight"))
        val row = ui.onNodeWithText("Longest flight")
        val saved = row.fetchSemanticsNode().boundsInRoot.top
        val savedHeight=panelY("passport-list")
        ui.onNodeWithText("My Flights").performClick()
        idleHome()
        Assert.assertEquals(savedHeight,panelY("trips-list"),.03f)
        ui.onNodeWithText("Passport").performClick()
        Assert.assertEquals(savedHeight,panelY("passport-list"),.03f)
        Assert.assertEquals(saved, row.fetchSemanticsNode().boundsInRoot.top, 5f)
    }

    @Test
    fun pullSheetShowsAnInteractiveMapAndKeepsTheSelectedTab() {
        val base = panelY("trips-list")
        // Large text leaves a smaller resting map on compact devices.
        val floor=if(ui.activity.resources.configuration.fontScale>1.15f).245f else .32f
        Assert.assertTrue("start $base",base in floor.. .49f)
        drag(base+.04f,.82f)
        val low = panelY("trips-list")
        Assert.assertTrue("lowered $low",low > base+.17f)
        ui.onRoot().performTouchInput {
            val mid = height*.36f
            swipe(androidx.compose.ui.geometry.Offset(width*.75f,mid),
                androidx.compose.ui.geometry.Offset(width*.24f,mid),440)
        }
        ui.waitForIdle()
        Assert.assertEquals(low,panelY("trips-list"),.018f)
        ui.onNodeWithText("Friends").performClick()
        Assert.assertEquals(low,panelY("trips-list"),.017f)
        ui.onNodeWithText("Passport").performClick()
        Assert.assertEquals(low,panelY("passport-list"),.017f)
        drag(low+.048f,base+.05f)
        Assert.assertEquals(base,panelY("passport-list"),.04f)
        drag(.70f,.24f,510)
        Assert.assertTrue("pinned",panelY("passport-list") < .16f)
        ui.onNodeWithTag("passport-list").performScrollToIndex(0)
        val high=panelY("passport-list")
        Assert.assertTrue("Jumping to the first row must not move its panel",high < .16f)
        drag(high+.041f,base+.04f)
        Assert.assertEquals(base,panelY("passport-list"),.03f)
        drag(base+.045f,.81f)
        Assert.assertEquals(low,panelY("passport-list"),.02f)
        back()
        Assert.assertEquals(base,panelY("passport-list"),.04f)
        ui.onNodeWithText("All-Time").assertIsDisplayed()
    }

    @Test
    fun oneContinuousDownwardSwipeCanCrossTheListBoundaryAndRevealTheGlobe() {
        val top=panelY("trips-list")
        drag(top+.31f,.37f,900)
        Assert.assertTrue("list expanded",panelY("trips-list")<top-.13f)
        drag(.17f,.89f,1010)
        val down=panelY("trips-list")
        Assert.assertTrue("downward motion should continue past the top of the list. Got $down",down>top+.14f)
        ui.onNodeWithText("AA 16").assertIsDisplayed()
        ui.activityRule.scenario.recreate()
        awaitText("Sample trips")
        Assert.assertEquals(down,panelY("trips-list"),.025f)
        back()
        Assert.assertEquals(top,panelY("trips-list"),.025f)
        ui.onNodeWithText("Friends").performClick()
        drag(.54f,.83f,490)
        Assert.assertEquals(down,panelY("trips-list"),.035f)
        back()
        ui.onNodeWithText("Passport").performClick()
        val initial=panelY("passport-list")
        drag(initial+.19f,.14f,870)
        Assert.assertTrue(panelY("passport-list")<initial-.13f)
        drag(.14f,.89f,755)
        Assert.assertTrue("passport can be pulled from a pinned position",panelY("passport-list")>initial+.13f)
    }

    @Test
    fun dragOverFlightBodyAndMapRetainsFlightOnBack() {
        val base = panelY("trips-list")
        drag(.54f,.83f)
        Assert.assertTrue(panelY("trips-list") > base+.14f)
        back()
        Assert.assertEquals(base,panelY("trips-list"),.02f)
        ui.onNodeWithText("AA 16").performClick()
        val initial=panelY("detail-scroll")
        drag(initial+.04f,.805f)
        val lowered=panelY("detail-scroll")
        Assert.assertTrue("flight lowered $lowered",lowered > initial+.15f)
        ui.activityRule.scenario.recreate()
        ui.waitUntil(10000) { ui.onAllNodesWithTag("detail-status").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty() }
        Assert.assertEquals(lowered,panelY("detail-scroll"),.022f)
        back()
        Assert.assertEquals(initial,panelY("detail-scroll"),.022f)
        ui.onNodeWithTag("status-updates").assertTextEquals("Updates").performClick()
        ui.onNodeWithText("Gate arrival").assertIsDisplayed()
        back()
        ui.onNodeWithTag("detail-status").assertIsDisplayed()
        back()
        ui.onNodeWithText("AA 16").assertIsDisplayed()
    }

    @Test
    fun departurePlanRecalculatesWithTravelAndActivities() {
        openUpcomingSample()
        ui.onNodeWithTag("detail-scroll").performScrollToNode(hasText("Leave at ",substring=true))
        ui.onNodeWithText("Leave at ",substring=true).performClick()
        ui.onNodeWithText("Plan When to Leave").assertIsDisplayed()
        ui.onNodeWithText("1h 00m").performClick()
        ui.onNodeWithContentDescription("Add five minutes").performClick()
        ui.onNodeWithText("Done").performClick()
        ui.onNodeWithText("1h 05m").assertIsDisplayed()
        ui.onNodeWithContentDescription("Itemize airport time").performClick()
        ui.onNodeWithText("Security").assertIsDisplayed()
        ui.onNodeWithText("Boarding").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Add airport activity").performScrollTo().performClick()
        ui.onNodeWithText("Parking").performClick()
        ui.onNodeWithText("Parking").assertIsDisplayed()
        ui.onNodeWithTag("leave-timeline").performScrollToNode(hasText("Airport Time  1h 30m"))
        ui.onNodeWithText("Airport Time  1h 30m").assertIsDisplayed()
        ui.onNodeWithContentDescription("Close plan").performClick()
        ui.onNodeWithText("Leave at ",substring=true).assertExists()
    }

    @Test
    fun offlineMapOpensAndReturns() {
        // Android performClick sends a real tap. A preview must first allow
        // time for one-handed zoom. Never tap a second time to pass the test.
        ui.onNodeWithContentDescription("Expand map").performClick()
        val label=ui.onNodeWithText("SFO → JFK",substring=true)
        ui.waitUntil(2700){ label.isDisplayed() }
        label.assertIsDisplayed()
        ui.onNodeWithContentDescription("Close map").assertIsDisplayed()
        back()
        ui.onNodeWithText("Sample trips").assertIsDisplayed()
    }

    @Test
    fun encryptedSnapshotSurvivesReopenAndDisconnect() {
        val context = ui.activity.applicationContext
        val db = "test-" + UUID.randomUUID() + ".db"
        val value = "synthetic-only-" + UUID.randomUUID()
        val lib = repo.ui.value.library
        val setting = Settings(sample = false, clock24 = true)
        try {
            Cache(context, db).use { it.saveConnection(value, lib, setting) }
            Assert.assertFalse(
                context
                    .getDatabasePath(db)
                    .readBytes()
                    .toString(Charsets.ISO_8859_1)
                    .contains(value)
            )
            Cache(context, db).use {
                Assert.assertEquals(value, it.credential())
                Assert.assertEquals(lib, it.library(false))
                Assert.assertNull(it.library(true))
                Assert.assertEquals(setting, it.readSettings())
                it.saveConnection(null, Library(), setting)
            }
            Cache(context, db).use {
                Assert.assertNull(it.credential())
                Assert.assertEquals(Library(), it.library(false))
            }
        } finally {
            context.deleteDatabase(db)
            KeyStore.getInstance("AndroidKeyStore")
                .apply { load(null) }
                .deleteEntry("airframe-private-v1-" + db)
        }
    }
}
