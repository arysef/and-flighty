package dev.airframe

import java.util.Locale

/** Ignore numeric slash dates where month and day are interchangeable. An
 * invalid date stays invalid so the caller never broadens it into a year. */
private val fullDate by lazy {
    val month=monthNames.keys.sortedByDescending{it.length}.joinToString("|")
    val num="""([0-9]{1,2})(?:st|nd|rd|th)?"""
    Regex("""(?i)\b(?:($month)\.?\s+$num|$num\s+($month)\.?)[, ]{1,4}((?:19|20)\d{2})\b""")
}
internal fun normalizeWrittenDates(text:String)=fullDate.replace(text){m->
    val groups=m.groupValues
    val month=monthNames.getValue((groups[1]+groups[4]).lowercase(Locale.US))
    val day=(groups[2]+groups[3]).padStart(2,'0')
    groups[5]+"-"+month.toString().padStart(2,'0')+"-"+day
}
