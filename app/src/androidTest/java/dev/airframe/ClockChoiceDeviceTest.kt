package dev.airframe

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.*

class ClockChoiceDeviceTest {
    @get:Rule val ui=createComposeRule()
    @Test fun secondOccurrenceIsSelectableAndCanBeRestored() {
        val port=Airport("JFK","New York","Kennedy","US",null,"America/New_York")
        val options=port.clockChoices("2026-11-01","01:30")
        Assert.assertEquals(2,options.size)
        var selected:Long?=null
        val restoration=StateRestorationTester(ui)
        restoration.setContent {
            var time by rememberSaveable {mutableStateOf<Long?>(null)}
            val entry=options.moment(time)
            SideEffect {selected=entry?.at}
            TimeChoice("departure",port,options,entry){time=it}
        }
        val first=ui.onNodeWithText("UTC−4",substring=true)
        val second=ui.onNodeWithText("UTC−5",substring=true)
        first.assertIsDisplayed().assertIsNotSelected()
        second.assertIsDisplayed().assertIsNotSelected().performClick()
        second.assertIsSelected()
        restoration.emulateSavedInstanceStateRestore()
        second.assertIsSelected()
        ui.runOnIdle{Assert.assertEquals(options.last().at,selected)}
        first.performClick()
        ui.runOnIdle{Assert.assertEquals(options.first().at,selected)}
        first.assertIsSelected()
        second.assertIsNotSelected()
    }
}
