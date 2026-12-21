package dev.airframe

import org.junit.Test
import org.junit.Assert.*
import java.io.File

class GateSurveyTest {
    private val origin=Point(42.362940,-71.006390).mercator()
    private val b33=Point(42.363406,-71.016076).mercator().relativeTo(origin)
    private val window=requireNotNull(SurveyWindow.at("BOS",origin,b33))

    @Test fun fixedMercatorTileContainsTheSameGateAcrossAirportReferencePoints() {
        assertEquals(158719,window.x+3)
        assertEquals(193910,window.y+4)
        val shifted=WorldPoint(origin.x+418.34,origin.y-93.01)
        assertEquals(window,SurveyWindow.at("BOS",shifted,WorldPoint(b33.x-418.34,b33.y+93.01)))
        assertNull(SurveyWindow.at("DAL",origin,b33))
        assertNull(SurveyWindow.at("LHR",origin,b33))
    }

    @Test fun fullViewportFitsOrTheFederalLayerStaysVisible() {
        val close=FieldCamera(b33.x,b33.y,180.0)
        assertTrue(window.covers(origin,close,2.4))
        assertTrue(window.covers(origin,close,.44))
        assertFalse(window.covers(origin,close.copy(span=649.0),1.85))
        assertFalse(window.covers(origin,close.copy(y=b33.y+400),1.85))
        assertFalse(window.covers(origin,close.copy(x=b33.x-300),1.85))
        assertFalse(window.covers(origin,close.copy(span=400.0),2.3))
    }

    @Test fun zoomTransitionFollowsTheViewportInBothDirections() {
        val fade=(-30..160).map{window.opacity(it.toDouble())}
        assertEquals(0f,window.opacity(1.0))
        assertEquals(1f,window.opacity(41.0))
        assertEquals(.5f,window.opacity(21.0))
        assertTrue(fade.zipWithNext().all{(a,b)->a<=b && b-a<.04f})
        for(i in -30..160) {
            val m=i.toDouble()
            if(window.visibleAtRest(m))assertEquals(1f,window.opacity(m))
        }
    }

    @Test fun everyBundledGateHasAllTilesAndNoUnrelatedExtraCoverage() {
        val assets=File("src/main/assets")
        val all=HashSet<String>()
        var tested=0
        File(assets,"terminals.tsv").forEachLine{line->
            val parts=line.split('\t')
            val code=parts.first()
            if(code in setOf("BOS","JFK","LGA")){
                val lat=parts[2].toInt()
                val lon=parts[1].toInt()
                val center=Point(lat/1e6,lon/1e6).mercator()
                for(group in parts.drop(3))for(token in group.substringAfterLast('|').split(' ')){
                    if(':' !in token)continue
                    val pair=token.substringAfter(':').split(',')
                    val gate=Point((lat+pair[1].toInt())/1e6,(lon+pair[0].toInt())/1e6)
                        .mercator().relativeTo(center)
                    val w=requireNotNull(SurveyWindow.at(code,center,gate))
                    val camera=FieldCamera(gate.x,gate.y,180.0)
                    assertTrue(w.covers(center,camera,2.4))
                    assertEquals(1f,w.opacity(w.margin(center,camera,2.4)))
                    for(dx in 0..6)for(dy in 0..8)all.add("$code/${w.x+dx}_${w.y+dy}.jpg")
                    tested++
                }
            }
        }
        assertEquals(313,tested)
        val dir=File(assets,"gate-surveys")
        val included=dir.walkTopDown().filter{it.isFile}.map{it.relativeTo(dir).invariantSeparatorsPath}.toSet()
        assertEquals(emptySet<String>(),all-included)
        assertEquals(emptySet<String>(),included-all)
        for(file in included){
            val bytes=File(dir,file).readBytes()
            assertTrue(file,bytes[0].toInt()==-1 && bytes[1].toInt()==-40 &&
                bytes[bytes.size-2].toInt()==-1 && bytes.last().toInt()==-39)
        }
    }

    @Test fun truncatedJpegsAreRejectedWhileArcGisTrailersAreAllowed() {
        val body=ByteArray(6000)
        body[0]=-1;body[1]=-40
        body[801]=-1;body[802]=-39
        assertFalse(completeAerialJpeg(body))
        val complete=body+byteArrayOf(-1,-39)
        assertTrue(completeAerialJpeg(complete))
        assertTrue(completeAerialJpeg(complete+ByteArray(153)))
        assertFalse(completeAerialJpeg(complete.copyOf(2999)))
    }
}
