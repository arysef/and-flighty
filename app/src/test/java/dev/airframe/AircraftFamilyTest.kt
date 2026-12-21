package dev.airframe

import org.junit.Assert.*
import org.junit.Test

class AircraftFamilyTest {
    @Test fun designatorsSelectDistinctAirframes(){
        val rows = mapOf(
            "A223" to AircraftFamily.A220, "A319" to AircraftFamily.A319,
            "A320" to AircraftFamily.A320, "A20N" to AircraftFamily.A320_NEO,
            "A321" to AircraftFamily.A321, "A21N" to AircraftFamily.A321_NEO,
            "A333" to AircraftFamily.A330, "A346" to AircraftFamily.A340,
            "A359" to AircraftFamily.A350, "A388" to AircraftFamily.A380,
            "B737" to AircraftFamily.B737_SHORT, "B738" to AircraftFamily.B737,
            "B739" to AircraftFamily.B737_LONG,"B38M" to AircraftFamily.B737_MAX,
            "B39M" to AircraftFamily.B737_MAX_LONG,"B744" to AircraftFamily.B747,
            "B748" to AircraftFamily.B748, "B752" to AircraftFamily.B757,
            "B763" to AircraftFamily.B767, "B772" to AircraftFamily.B777,
            "B77W" to AircraftFamily.B777_LONG, "B788" to AircraftFamily.B787,
            "E75L" to AircraftFamily.E_JET, "CRJ9" to AircraftFamily.REGIONAL_JET,
            "AT76" to AircraftFamily.TURBOPROP, "ZZZZ" to AircraftFamily.JET)
        assertEquals(AircraftFamily.entries.toSet(), rows.values.toSet())
        for((code,family) in rows) assertEquals(code,family,Equipment(icao=code.lowercase()).family())
    }

    @Test fun importsPreserveLengthEngineTypeAndDeck(){
        for((name,type) in listOf(
            "Airbus A321 XLR" to AircraftFamily.A321_NEO,"A321-231" to AircraftFamily.A321,
            "Airbus A320-251N" to AircraftFamily.A320_NEO, "B737-900ER" to AircraftFamily.B737_LONG,
            "B737 MAX 9" to AircraftFamily.B737_MAX_LONG, "Boeing 737 MAX 8" to AircraftFamily.B737_MAX,
            "Boeing 737-800" to AircraftFamily.B737,"B777-300ER" to AircraftFamily.B777_LONG,
            "Airbus A380-800" to AircraftFamily.A380,"Boeing 747-8" to AircraftFamily.B748,
            "Dash 8-400" to AircraftFamily.TURBOPROP,"ATR 72-600" to AircraftFamily.TURBOPROP,
            "Bombardier CRJ-700" to AircraftFamily.REGIONAL_JET,"Embraer ERJ 145" to AircraftFamily.REGIONAL_JET,
            "Embraer 175" to AircraftFamily.E_JET, "Embraer ERJ 190" to AircraftFamily.E_JET,
            "Boeing 787-9" to AircraftFamily.B787
        )) assertEquals(name,type,Equipment(model=name).family())
    }

    @Test fun designatorWinsAndNoGuessingFromPassengerDataOrRegistration(){
        assertEquals(AircraftFamily.A321_NEO,Equipment(model="A320",icao="A21N",iata="77W").family())
        assertEquals(AircraftFamily.B777_LONG,Equipment(icao="?",iata="77W").family())
        assertEquals(AircraftFamily.A320_NEO,Equipment(statsName="A320neo").family())
        assertEquals(AircraftFamily.B737_MAX,Equipment(iata="7M8").family())
        assertEquals(AircraftFamily.JET,Equipment(tail="B738",name="747",manufacturer="Boeing").family())
    }
}
