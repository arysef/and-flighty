package dev.airframe

import java.io.File
import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test

class PassengerMapTest {
    private val file=File("src/main/assets/terminals.tsv")
    private val layer=PassengerMap{File(file.parentFile,it).inputStream()}
    private fun base(code:String)=FieldLayout(requireNotNull(CoreTest.shared[code]))

    @Test fun allBundledRowsDecodeAndRetainDuplicateLabels(){
        val codes=mutableSetOf<String>()
        var positions=0
        var outlines=0
        var withGates=0
        file.useLines{lines->lines.drop(1).forEach{row->
            val code=row.substringBefore('\t')
            assertTrue(code,codes.add(code))
            val map=layer.supplement(base(code))
            assertEquals(code,layer.edition,map.communityEdition)
            assertTrue(code,map.allPoints.isNotEmpty())
            assertTrue(code,map.allPoints.all{it.x.isFinite() && it.y.isFinite()})
            val points=map.terminals.sumOf{it.gates.size}
            assertEquals(code,row.count{it==':'},points)
            if(points>0)withGates++
            if(map.terminals.any{it.walls.isNotEmpty()})outlines++
            positions+=points
        }}
        assertTrue(codes.size>=5000 && outlines>=5000 && withGates>800 && positions>=18000)
    }

    @Test fun terminalDisplayPreservesTheReportedValue(){
        val lax=base("LAX").airport
        val raw=Stop(lax,Times(),terminal="TB")
        assertEquals("Terminal B",raw.terminalLabel)
        assertEquals("TB",raw.terminal)
        assertEquals("Terminal B",lax.terminalLabel("TBIT"))
        assertEquals("Terminal B",lax.terminalLabel("Terminal B"))
        val jfk=base("JFK").airport
        assertEquals("Terminal TB",jfk.terminalLabel("TB"))
        assertEquals("Terminal 8",jfk.terminalLabel("T8"))
        assertEquals("Terminal 1A",jfk.terminalLabel("1A"))
        assertEquals("Concourse C",jfk.terminalLabel("Concourse C"))
        assertEquals("",jfk.terminalLabel(" "))
    }

    @Test fun mappedLocationsRequireAnUnambiguousTerminalAndGate(){
        val jfk=layer.supplement(base("JFK"))
        val match=checkNotNull(jfk.findGate("Terminal 8","1"))
        assertEquals("Terminal 8",match.terminal.name)
        assertNull(jfk.findGate("4","1"))
        assertNull(jfk.findGate("60","1"))
        assertTrue(jfk.camera("T8","1").span<jfk.camera("","").span)
        val lax=layer.supplement(base("LAX"))
        assertNotNull(lax.findGate("TBIT","154"))
        assertNull(lax.findGate("4","41"))
        assertFalse(lax.selectable.any{it.terminal.name=="Terminal 4" && it.gate.label=="41"})
        assertTrue(lax.selectable.any{it.gate.label=="154"})
        assertNull(lax.findGate("8","154"))
        assertNull(lax.findGate("5","52"))
        assertNull(lax.findGate("B",""))
        assertNull(layer.supplement(base("SEA")).findGate("8","A1"))
    }

    @Test fun loveFieldResolvesTerminalOneOnBothMapsWithoutGuessingAGate(){
        val bundled=layer.supplement(base("DAL"))
        val terminal=bundled.terminals.single()
        val gate=terminal.gates.single{it.label=="18"}
        for(name in listOf("","Terminal Gates 1-20","Gates 1–20","Terminal 1")) {
            val zone=terminal.copy(name=name)
            val field=bundled.copy(terminals=listOf(zone),communityEdition=if(name.isBlank())bundled.communityEdition else null)
            for(alias in listOf("1","Terminal 1","T1")){
                assertSame(zone,field.terminal(alias))
                assertSame(gate,field.findGate(alias,"18")?.gate)
                assertEquals(gate.position,field.camera(alias,"18").center)
            }
            assertNull(field.findGate("1","21"))
            assertNull(field.findGate("1","18A"))
        }
        val range=terminal.copy(name="Terminal Gates 1-20")
        val live=bundled.copy(terminals=listOf(range),communityEdition=null)
        assertEquals("Gates 1-20",range.shortName())
        assertNull(live.findGate("2","18"))
        assertNull(live.copy(airport=base("DFW").airport).findGate("1","18"))
        assertNull(live.copy(terminals=listOf(range,terminal)).findGate("1","18"))
        assertNull(live.copy(terminals=listOf(range.copy(name="Terminal 2"))).findGate("1","18"))
        val duplicate=range.copy(gates=range.gates+gate.copy(position=WorldPoint(20.0,10.0)))
        assertNull(live.copy(terminals=listOf(duplicate)).findGate("1","18"))
    }

    @Test fun mustNotMixSourcesOrMovePinsWhenTheAirportReferencePointMoves(){
        val airport=base("JFK").airport
        val local=layer.supplement(FieldLayout(airport))
        val gate=local.findGate("8","1")!!.gate.position
        val p=airport.pos!!
        val shifted=layer.supplement(FieldLayout(airport.copy(pos=Point(p.lat+.001,p.lon-.002))))
        val moved=shifted.findGate("8","1")!!.gate.position
        assertEquals(local.center.x+gate.x,shifted.center.x+moved.x,.01)
        assertEquals(local.center.y+gate.y,shifted.center.y+moved.y,.01)
        assertTrue(hypot(gate.x-moved.x,gate.y-moved.y)>120)
        val other=FieldLayout(airport.copy(pos=Point(p.lat+1,p.lon)))
        assertSame(other,layer.supplement(other))
        val atlas=FieldLayout(airport,listOf(Terminal("Terminal 4",emptyList(),listOf(PierGate("C9",gate)))))
        assertSame(atlas,layer.supplement(atlas))
        assertNull(atlas.findGate("8","1"))
    }
}
