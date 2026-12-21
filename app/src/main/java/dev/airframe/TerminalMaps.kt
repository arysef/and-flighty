package dev.airframe

/** Public passenger maps. Never send a flight number, gate, travel date or
 * coordinates. The browser opens only after an explicit tap. */
internal fun Airport.terminalMap(terminal:String):String? = when(code) {
    "LAX" -> if (terminalLabel(terminal).equals("Terminal 4",ignoreCase=true))
        "https://www.flylax.com/terminals/terminal4" else "https://www.flylax.com/map"
    "JFK" -> "https://www.jfkairport.com/explore-jfk/airport-map"
    "SFO" -> "https://www.flysfo.com/maps"
    "ORD" -> "https://maps.ord.flychicago.com/"
    "ATL" -> "https://www.atl.com/maps/"
    else -> null
}
