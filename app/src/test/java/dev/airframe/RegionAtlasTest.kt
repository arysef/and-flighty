package dev.airframe

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class RegionAtlasTest {
    private val asset=File("src/main/assets/regions.afm")
    private val side=458752

    @Test fun localReadIsBoundedAndCachedAcrossMinorPositionUpdates() {
        var opens=0
        val atlas=RegionAtlas { opens++;asset.inputStream() }
        val location=Point(43.32,-100.5).mercator()
        val tiles=atlas.around(location,side)
        assertTrue(tiles.size in 1..4)
        assertTrue(tiles.any{it.cities.isNotEmpty()})
        assertTrue(tiles.any{it.lines.any{line->line.kind==REGION_HIGHWAY}})
        assertTrue(tiles.any{it.lines.any{line->line.kind==REGION_RIVER}})
        assertEquals(2,opens)
        assertSame(tiles.first(),atlas.around(location.copy(y=location.y+100.0),side).first())
        assertEquals(2,opens)
        assertTrue(asset.length()<12_000_000L)
        assertTrue(tiles.flatMap{it.cities}.any{it.name=="Valentine" && it.population>1000})
    }

    @Test fun highwayNumbersBelongToTheLocalRoads() {
        val p=Point(40.23,-74.65).mercator()
        val roads=roadNumbers(RegionAtlas{asset.inputStream()}.around(p,229376),p,229376)
        assertTrue(roads.any{it.name=="195"})
        assertTrue(roads.all{it.name.isNotBlank() && it.name.length<=6})
        assertTrue(roads.all{kotlin.math.abs(it.x)<117000 && kotlin.math.abs(it.y)<117000})
    }

    @Test fun selectedTilesWrapAcrossTheDateLineInBothDirections() {
        val west=regionKeys(Point(30.0,-179.99).mercator(),side)
        val east=regionKeys(Point(30.0,179.99).mercator(),side)
        assertEquals(west,east)
        assertEquals(setOf(0,71),west.map{it%72}.toSet())
        assertEquals(4,west.size)
        for (latitude in listOf(-89.0,0.0,89.0)) {
            val keys=regionKeys(Point(latitude,180.0).mercator(),side)
            assertTrue(keys.size in 1..4)
            assertTrue(keys.all{it in 0 until 72*36})
        }
    }

    @Test fun validateNonpolarCellsAndTheirCoordinates() {
        val atlas=RegionAtlas{asset.inputStream()}
        val seen=HashSet<Pair<Double,Double>>()
        var names=0
        var lines=0
        for (row in 1..34) for (col in 0..71) {
            val center=Point(87.5-row*5,-177.5+col*5).mercator()
            val data=atlas.around(center,side)
            for(tile in data) if(seen.add(tile.west to tile.north)) {
                assertEquals(11250,tile.relief.size)
                names+=tile.cities.size
                lines+=tile.lines.size
                for(town in tile.cities) {
                    assertTrue(town.name.isNotBlank())
                    val point=town.point.geographic()
                    assertTrue(point.lon in (tile.west-.01)..(tile.west+5.01))
                    assertTrue(point.lat in (tile.north-5.01)..(tile.north+.01))
                }
                for(line in tile.lines){
                    assertTrue(line.points.size>=4)
                    assertTrue(line.points.all(Double::isFinite))
                }
            }
        }
        assertTrue(seen.size>1200)
        assertTrue("Cities $names",names in 149700..149792)
        assertTrue("Paths $lines",lines>=67500)
    }
}
