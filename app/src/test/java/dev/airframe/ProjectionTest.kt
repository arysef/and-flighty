package dev.airframe

import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Test

class ProjectionTest {
    @Test fun switchingToFlatAndBackRestoresLightingEvenAfterARestart(){
        for(style in listOf("Day","Night","Globe")){
            val old=Json.decodeFromString<Settings>("""{"mapStyle":"$style","mapLabels":false}""")
            val flat=old.toggleProjection()
            assertEquals("Flat",flat.mapStyle)
            val saved=Json.decodeFromString<Settings>(Json.encodeToString(flat))
            val globe=saved.selectMapStyle("Flat").toggleProjection()
            assertEquals(style,globe.mapStyle)
            assertEquals(false,globe.mapLabels)
        }
    }

    @Test fun anExplicitChoiceOverridesRememberedLighting(){
        val flat=Settings(mapStyle="Flat")
        assertEquals("Globe",flat.toggleProjection().mapStyle)
        val night=flat.selectMapStyle("Day").toggleProjection().selectMapStyle("Night")
        assertEquals("Night",night.toggleProjection().toggleProjection().mapStyle)
    }
}
