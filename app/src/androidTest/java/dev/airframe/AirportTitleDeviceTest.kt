package dev.airframe

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AirportTitleDeviceTest {
    @get:Rule val ui=createComposeRule()

    private fun render(name:String,visible:String,scale:Float):Int {
        val port=Airport("JFK","New York",name,"US",null,"America/New_York")
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,scale)) {
                Box(Modifier.width(222.dp)){AirportTitle(port)}
            }
        }
        val layouts=mutableListOf<TextLayoutResult>()
        ui.onNodeWithContentDescription(name).assertIsDisplayed().assert(hasText(visible))
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult){assertTrue(it(layouts))}
        val layout=layouts.single()
        assertFalse(layout.didOverflowHeight)
        assertEquals(visible.length,layout.getLineEnd(layout.lineCount-1))
        for(i in 0 until layout.lineCount){
            assertFalse(layout.isLineEllipsized(i))
            assertTrue(layout.getLineRight(i)-layout.getLineLeft(i)<=layout.size.width+1)
        }
        return layout.lineCount
    }

    @Test fun compactHeaderUsesShortNameAndAnnouncesFullName(){
        assertEquals(1,render("John F Kennedy International Airport","John F Kennedy Intl.",1.25f))
    }

    @Test fun fittingNameKeepsAirportSuffix(){
        assertEquals(1,render("Kennedy Airport","Kennedy Airport",1f))
    }

    @Test fun longNamesWrapWhenThereIsNoShorterForm(){
        val name="Aeropuerto Internacional Benito Juárez de la Ciudad de México"
        assertTrue(render(name,name,1.5f)>1)
    }
}
