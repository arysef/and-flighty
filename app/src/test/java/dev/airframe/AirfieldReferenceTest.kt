package dev.airframe

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class AirfieldReferenceTest {
    private val root=File("src/main/assets")
    private val passenger=PassengerMap { File(root,it).inputStream() }
    private val stands=StandAtlas { File(root,it).inputStream() }
    private val airport=CoreTest.shared["LAX"]!!
    private val local=passenger.supplement(FieldLayout(airport))
    private val four=local.terminal("4")!!

    @Test fun parkingCanOrientTheCameraWithoutGrantingAGatePin() {
        val field=stands.applyTo(local)
        for (code in listOf("43","45")) {
            val stand=requireNotNull(field.stand("T4",code))
            assertSame(four,stand.building)
            assertEquals(stand.nose,field.camera("4",code).center)
            assertNull(field.findGate("4",code))
            assertFalse(field.selectable.any{ it.gate.label==code })
            assertNull(field.stand("B",code))
            assertNull(field.stand("",code))
        }
        assertNull(field.stand("4","43A"))
        assertNull(field.stand("4","42B"))
        assertNull(field.stand("4","44"))
        assertNull(field.stand("4","41"))
        assertNull(field.stand("4",""))
        assertNotNull(field.findGate("4","48B"))
        assertNull(stands.applyTo(local.copy(airport=airport.copy(pos=Point(44.0,3.0)))).stand("4","43"))
    }

    @Test fun realGateAndConflictingGatesBothSuppressStandHint() {
        val spot=PierGate("43",WorldPoint(48.0,12.0))
        fun airport(vararg gates:PierGate) =
            stands.applyTo(FieldLayout(airport,listOf(four.copy(gates=gates.toList()))))
        val found=airport(spot)
        assertNotNull(found.findGate("4","43"))
        assertNull(found.stand("Terminal 4","43"))
        assertEquals(spot.position,found.camera("4","43").center)
        val ambiguous=airport(spot,spot.copy(position=WorldPoint(54.0,8.0)))
        assertNull(ambiguous.findGate("4","43"))
        assertNull(ambiguous.stand("4","43"))
        val moved=four.copy(outline=four.outline.map{it.copy(x=it.x+5000)},annexes=emptyList())
        assertNull(stands.applyTo(FieldLayout(airport,listOf(moved))).stand("4","43"))
    }

    @Test fun alternateLayerRequiresMatchingBuildingAndNoConflictingGate() {
        fun primary(building:Terminal)=FieldLayout(airport,listOf(building),alternate=local)
        val missing=primary(four.copy(gates=emptyList()))
        assertSame(local,missing.forAssignment("T4","48B"))
        assertSame(missing,missing.forAssignment("T4","41"))
        assertSame(missing,missing.forAssignment("4",""))
        assertSame(missing,missing.forAssignment("","48B"))
        assertSame(missing,missing.forAssignment("B","154"))
        val source=primary(four)
        assertSame(source,source.forAssignment("4","48B"))
        val only=four.gates.single{it.label=="48B"}
        val ambiguous=primary(four.copy(gates=listOf(only,only.copy(position=WorldPoint(300.0,0.0)))))
        assertSame(ambiguous,ambiguous.forAssignment("T4","48B"))
        val changed=primary(four.copy(outline=four.outline.map{it.copy(x=it.x-3000)},annexes=emptyList(),gates=emptyList()))
        assertSame(changed,changed.forAssignment("4","48B"))
    }
}
