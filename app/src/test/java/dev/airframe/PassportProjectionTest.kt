package dev.airframe

import org.junit.Test
import org.junit.Assert.*
import kotlin.math.*

class PassportProjectionTest {
    private val page=PassportProjection()
    private fun lines(p:PassportProjection,a:Point,b:Point)=
        mutableListOf<MutableList<Pair<Float,Float>>>().also {sections->
            p.stroke(a,b){start,x,y->
                if(start)sections.add(mutableListOf())
                sections.last().add(x to y)
                assertTrue(x in 0f..PassportProjection.WIDTH)
                assertTrue(y in 0f..PassportProjection.HEIGHT)
            }
            assertEquals(p.x(a.lon),sections.first().first().first,.02f)
            assertEquals(p.y(a.lat),sections.first().first().second,.02f)
            assertEquals(p.x(b.lon),sections.last().last().first,.02f)
            assertEquals(p.y(b.lat),sections.last().last().second,.02f)
        }
    @Test fun polarExtremesAndPacificMarkersFitInsideThePaper() {
        assertTrue(page.x(-180.0)>12f)
        assertTrue(page.x(174.79)<PassportProjection.WIDTH*.935f)
        assertTrue(page.y(90.0)>10f)
        assertTrue(page.y(-56.0)<PassportProjection.HEIGHT-10f)
        val both=PassportProjection(true)
        assertTrue(both.y(-90.0)<PassportProjection.HEIGHT-10f)
        assertTrue(both.y(90.0)>10f)
        lines(both,Point(-88.0,3.3),Point(-82.0,-50.0))
        for(i in -90..89)assertTrue(both.y(i.toDouble())>both.y(i+1.0))
    }
    @Test fun crossingsContinueAtTheOppositeEdgeWithoutACrossWorldChord() {
        val nz=Point(-37.008,174.79)
        val tx=Point(32.9,-97.04)
        for((a,b) in listOf(nz to tx,tx to nz,Point(0.0,-179.99) to Point(0.0,179.98),
            Point(7.0,180.0) to Point(20.0,-180.0))){
            val sections=lines(page,a,b)
            assertEquals(2,sections.size)
            val left=sections.first().last().first
            val right=sections.last().first().first
            assertEquals(PassportProjection.WIDTH,abs(left-right),.1f)
            for(line in sections)for((u,v) in line.zipWithNext())assertTrue(abs(v.first-u.first)<110f)
        }
    }
    @Test fun transatlanticCrossingsAreOneCurveInEitherDirection() {
        val a=Point(47.45,-122.3)
        val b=Point(51.47,-.45)
        val forward=lines(page,a,b).single()
        val reverse=lines(page,b,a).single().reversed()
        assertTrue(forward.minOf{it.second}<page.y(b.lat)-20f)
        for((u,v) in forward.zip(reverse)) {
            assertEquals(u.first,v.first,.01f)
            assertEquals(u.second,v.second,.01f)
        }
    }
}
