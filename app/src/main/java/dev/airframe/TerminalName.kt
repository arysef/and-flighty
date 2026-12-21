package dev.airframe

import java.util.Locale

private val loveFieldRange=Regex("""(?:Terminal\s+)?Gates\s+1\s*[-–—]\s*20""",RegexOption.IGNORE_CASE)
internal fun String.isLoveFieldGateRange()=loveFieldRange.matches(trim())

/** Preserve the provider value for edits and lookups. Normalize display text
 * consistently on notices, gate cards, maps and exported schedules. */
internal fun Airport.terminalLabel(raw:String):String {
    val name=raw.trim()
    val key=name.uppercase(Locale.ROOT)
    if(name.isEmpty())return ""
    if(code=="DAL" && name.isLoveFieldGateRange())return "Gates 1–20"
    if(code=="LAX" && key in listOf("B","TB","T B","TBIT","TERMINAL B","TERMINAL TB"))
        return "Terminal B"
    if(key.length in 2..4 && key.startsWith('T') && key.drop(1).all{it.isDigit()})
        return "Terminal "+key.drop(1)
    return if(name.length<=4)"Terminal "+name else name
}

internal val Stop.terminalLabel get()=airport.terminalLabel(terminal)
