package dev.airframe

import dev.airframe.wire.Wire.*
import java.io.File
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class FieldLayoutTest {
    private val jfk=CoreTest.shared["JFK"]!!
    private val lax=CoreTest.shared["LAX"]!!
    private val dt=LocalDate.of(2026,3,8)
    private fun flight(id:String,day:LocalDate,minute:Int=0,rev:Boolean=false):Flight {
        val time=jfk.local(day,LocalTime.MIDNIGHT.plusMinutes(minute.toLong()))
        val here=Stop(jfk,Times(time,time+20*MINUTE),gate="B23",terminal="4")
        val other=Stop(lax,Times(if(rev) time-6*HOUR else time+6*HOUR))
        return Flight(id,"ZZ","144","Sample Air", if(rev) other else here, if(rev) here else other)
    }
    @Test fun faaLayersDecodeForEveryPublishedFieldWithoutInventingGates(){
        val fields=AirportDiagrams{File("src/main/assets/fields.afd").inputStream()}
        assertTrue(fields.ports.size>=200)
        assertTrue(fields.edition.contains("2026"))
        var rings=0
        for(code in fields.ports){
            val a=CoreTest.shared[code]!!
            val entry=checkNotNull(fields.forAirport(a)){code}
            assertEquals(3,entry.layers.size)
            assertEquals(2,entry.corners.size)
            assertFalse(entry.layers.all{it.isEmpty()})
            for(ring in entry.layers.flatten()){
                assertTrue(ring.size>=6 && ring.size%2==0)
                assertTrue(ring.all{it.isFinite() && kotlin.math.abs(it)<35000f})
                rings++
            }
        }
        assertTrue(rings>30000)
        val jfkDrawing=fields.forAirport(jfk)!!
        assertTrue(jfkDrawing.layers.all{it.isNotEmpty()})
        assertNull(FieldLayout(jfk,diagram=jfkDrawing).findGate("8","1"))
        assertNull(fields.forAirport(jfk.copy(pos=lax.pos)))
        assertNull(fields.forAirport(CoreTest.shared["LHR"]!!))
    }

    @Test fun airportLocatorRejectsInaccurateOrOffFieldCoordinates(){
        val layout=FieldLayout(jfk)
        assertNull(layout.spot(lax.pos!!,12.0))
        assertNull(layout.spot(jfk.pos!!,Double.NaN))
        assertNull(layout.spot(jfk.pos!!,2000.0))
        val spot=layout.spot(Point(40.649,-73.782),7.8)!!
        assertEquals(8,spot.meters)
        assertTrue(spot.radius>9.0)
        val gate=WorldPoint(520.0,-430.0)
        for(aspect in listOf(.48,1.0,2.1)){
            val view=spot.view(gate,aspect)
            for(pos in listOf(spot.point,gate)){
                assertTrue(kotlin.math.abs(pos.x-view.x)<view.span*.35)
                assertTrue(kotlin.math.abs(pos.y-view.y)<view.span*.32/aspect)
            }
        }
        val strips=RunwayIndex{File("src/main/assets/"+it).inputStream()}.forAirport(jfk)
        val simple=FieldLayout(jfk,strips=strips)
        for(aspect in listOf(.48,1.0,2.1)){
            val view=simple.locationCamera(spot,Page.Field(jfk,"8","1"),aspect)
            assertTrue(strips.isNotEmpty())
            for(p in simple.allPoints+spot.point) {
                assertTrue(kotlin.math.abs(p.x-view.x)<view.span*.5)
                assertTrue(kotlin.math.abs(p.y-view.y)<view.span*.5/aspect)
            }
        }
        val fiji=FieldLayout(jfk.copy(pos=Point(1.0,179.999)))
        val dateLine=fiji.spot(Point(1.0,-179.999),23.0)!!
        assertEquals(222.6,dateLine.point.x,.2)
    }

    @Test fun boardsUseScheduledLocalMidnightAcrossDstAndOnlyMatchingDirection(){
        for(day in listOf(dt,LocalDate.of(2026,11,1))){
            val a=flight("head",day)
            val b=flight("tail",day,1439)
            val c=flight("next",day.plusDays(1))
            val d=flight("arrival",day,80,true)
            val e=flight("prior",day.minusDays(1),1439)
            val data=listOf(c,b,e,d,a)
            assertEquals(listOf(a,b),boardRows(jfk,true,day,data,listOf(b.copy(belt="abc"))))
            assertEquals(listOf(d),boardRows(jfk,false,day,data,emptyList()))
            assertTrue(BoardSnapshot("JFK",false,a.start,data).covers(jfk,day.minusDays(1)))
            assertFalse(BoardSnapshot("JFK",true,a.start,data).covers(jfk,day.plusDays(2)))
            assertEquals(listOf(d),boardRows(jfk,false,day,data,emptyList()).filterBoard("B23",false,BoardFilter.LATE,a.start))
            assertTrue(data.filterBoard("Terminal 8",true,BoardFilter.ALL,a.start).isEmpty())
            assertTrue(data.filterBoard("ZZ144",true,BoardFilter.CANCELLED,a.start).isEmpty())
        }
    }
    @Test fun publicRunwaysAndLocalProjection() {
        val r=RunwayIndex{File("src/main/assets/"+it).inputStream()}
        assertTrue(r.forAirport(jfk).size>=4)
        val point=Point(40.651,-73.794)
        val inverse=point.mercator().geographic()
        assertEquals(point.lat,inverse.lat,.000001)
        assertEquals(point.lon,inverse.lon,.000001)
        val west=Point(10.0,-179.98).mercator()
        val east=Point(10.0,179.99).mercator()
        assertEquals(3339.6,west.relativeTo(east).x,1.0)
        val layout=fieldLayout(jfk,byteArrayOf(-1,-3,-6),r.forAirport(jfk))!!
        val aerial=AirfieldSquare.forField(layout,null,1024.0)!!
        assertEquals("basemap.nationalmap.gov",aerial.url().host)
        assertEquals("imagery.nationalmap.gov",aerial.url(true).host)
        assertFalse(aerial.url().toString().contains(jfk.code))
        assertNull(AirfieldSquare.forField(layout,WorldPoint(50000.0,0.0),1024.0))
        assertNull(AirfieldSquare.forField(fieldLayout(CoreTest.shared["YVR"]!!,null,emptyList())!!,null,1024.0))
    }
    @Test fun approachingAGateFollowsTheActualCoordinatesThroughTheProjectionChange() {
        val layout=fieldLayout(jfk,null,emptyList())!!
        val target=FieldCamera(685.0,315.0,649.0)
        val path=layout.pathTo(target)
        val p=path.focus.mercator().relativeTo(layout.center)
        assertEquals(target.x,p.x,.001)
        assertEquals(target.y,p.y,.001)
        assertEquals(TRANSFER_SPAN,path.camera(TRANSFER_PROGRESS).span,.01)
        assertEquals(target,path.camera(1f))
        val spans=(0..100).map{path.camera(it*.01f).span}
        assertTrue(spans.zipWithNext().all{(a,b)->a>b})
        val levels=layout.approachFrames(target)
        assertEquals(listOf(1835008,114688,14336,7168,1792),levels.map{it.side})
        for(square in levels) {
            val focus=path.focus.mercator()
            assertTrue(kotlin.math.abs(focus.x-square.x)<=square.side/8.0+.01)
            assertTrue(kotlin.math.abs(focus.y-square.y)<=square.side/8.0+.01)
        }
    }

    @Test fun terminalAliasesDoNotMakeADifferentGateLookValid(){
        val gate=PierGate("154",WorldPoint(0.0,0.0))
        val numbered=PierGate("A01",WorldPoint(25.0,0.0))
        val tom=Terminal("Tom Bradley International Terminal",emptyList(),listOf(gate,numbered))
        val port=FieldLayout(CoreTest.shared["LAX"]!!,listOf(tom))
        for(alias in listOf("TBIT","B","Terminal B","TB","Tom Bradley")) {
            assertEquals(gate,port.findGate(alias,"Gate 154")?.gate)
        }
        assertNull(port.findGate("T4","154"))
        assertNull(FieldLayout(jfk,listOf(tom)).findGate("B","154"))
        assertEquals(numbered,port.findGate("B","A1")?.gate)
        assertNull(port.findGate("B","A1A"))
        val collision=numbered.copy(label="A1")
        val more=port.copy(terminals=listOf(tom.copy(gates=listOf(numbered,collision))))
        assertEquals(collision,more.findGate("B","A1")?.gate)
        assertNull(more.findGate("B","A001"))
    }

    @Test fun splitTerminalResolvesOneStandAcrossPiersAndKeepsEveryOutline() {
        fun point(lat:Double)=RemoteLocation.newBuilder().setLatitude(lat).setLongitude(-73.78)
        fun gate(label:String,lat:Double)=AtlasGate.newBuilder().setName(label).setCenter(point(lat))
        fun section(title:String,lat:Double)=AtlasTerminal.newBuilder().setName(title)
            .setShape(AtlasShape.newBuilder().addPoints(point(lat)).addPoints(point(lat+.0001))
                .addPoints(point(lat+.0002).setLongitude(-73.781)))
        val catalog=AtlasAirport.newBuilder()
            .addTerminals(section("Terminal 8",40.64).addGates(gate("1",40.641)).addGates(gate("3",40.642)))
            .addTerminals(section("Terminal 8",40.65).addGates(gate("31",40.651))
                .addGates(gate("3",40.652)).addGates(gate("1",40.641)))
            .addTerminals(section("Terminal 1",40.66).addGates(gate("1",40.663)))
            .addTerminals(section("",40.67)).addTerminals(section("",40.68)).build()
        val field=fieldLayout(jfk,catalog.toByteArray(),emptyList())!!
        assertEquals(listOf("Terminal 8","Terminal 1"),field.named.map{it.name})
        assertEquals(4,field.terminals.size)
        val t=field.terminal("8")!!
        assertEquals(1,t.annexes.size)
        assertEquals(6,t.walls.size)
        assertSame(t,field.findGate("8","1")?.terminal)
        assertSame(t,field.findGate("T8","31")?.terminal)
        assertNull(field.findGate("8","3"))
        assertNull(field.findGate("","1"))
        assertNull(field.findGate("1","31"))
        assertEquals(3,field.selectable.size)
        assertEquals(649.0,field.camera("8","1").span,0.01)
    }

    @Test fun exactGatesOnlyWithoutGuessing() {
        fun gate(label:String,lat:Double)=AtlasGate.newBuilder().setName(label)
            .setCenter(RemoteLocation.newBuilder().setLatitude(lat).setLongitude(-73.78))
        val data=AtlasAirport.newBuilder()
            .addTerminals(AtlasTerminal.newBuilder().setName("Terminal 4").addGates(gate("1",40.64)).addGates(gate("Z99",0.0)))
            .addTerminals(AtlasTerminal.newBuilder().setName("Terminal 8").addGates(gate("1",40.65)).addGates(gate("2A",40.6509)))
            .build()
        val l=fieldLayout(jfk,data.toByteArray(),emptyList())!!
        assertEquals("Terminal 8",l.findGate("8","01")?.terminal?.name)
        assertEquals("Terminal 8",l.findGate("","2a")?.terminal?.name)
        assertNull(l.findGate("","1"))
        assertNull(l.findGate("4","2a"))
        assertNull(l.findGate("9","2a"))
        assertEquals("2A",l.findGate("T8","2a")?.gate?.label)
        assertNull(l.findGate("4","Z99"))
        assertTrue(l.camera("8","1").span<l.camera("","").span)
    }
}
