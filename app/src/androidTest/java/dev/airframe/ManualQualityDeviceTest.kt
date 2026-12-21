package dev.airframe

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ManualQualityDeviceTest {
    @get:Rule val ui=createAndroidComposeRule<FlightsActivity>()

    @Test fun newSearchClearsFutureDateAndInvalidTimesExplainDisabledSave(){
        Assume.assumeTrue(ui.activity.packageName.endsWith(".debug") && android.os.Build.HARDWARE=="ranchu")
        val repo=ui.activity.repository()
        runBlocking {repo.waitReady()}
        Assume.assumeTrue(repo.ui.value.settings.sample && !repo.ui.value.connected)
        ui.waitUntil(10000){ui.onNodeWithText("Sample trips").isDisplayed()}
        ui.onNodeWithContentDescription("Search").performClick()
        ui.onNodeWithTag("search-input").performTextInput("AA100")
        ui.onNodeWithText("Detected flight number").performClick()
        ui.onNodeWithText("Tomorrow").performClick()
        ui.waitUntil(6000){ui.onNodeWithContentDescription("New search").isDisplayed()}
        ui.onNodeWithContentDescription("New search").performClick()
        ui.onNodeWithText("Add manually").performClick()
        ui.onNodeWithText("Include flight times").assertIsOff()
        val from=ui.onNodeWithTag("From · IATA")
        from.performScrollTo().performClick().performTextInput("Port")
        from.performTextInput("land")
        from.assert(hasText("Portland"))
        from.performTextReplacement("PDX")
        ui.onNodeWithTag("To · IATA").performScrollTo().performTextReplacement("HND")
        val save=ui.onNodeWithContentDescription("Save to sample trips")
        save.assertIsEnabled()
        // 16:30 in Tokyo precedes 09:00 in Portland on the same local day.
        ui.onNodeWithText("Include flight times").performScrollTo().performClick()
        save.assertIsNotEnabled()
        ui.onNodeWithText("Arrival must be after departure",substring=true).assertIsDisplayed()
        ui.onNodeWithTag("manual-note").performScrollTo()
        ui.onNodeWithText("Arrival must be after departure",substring=true).assertIsDisplayed()
    }
}
