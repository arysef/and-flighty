package dev.airframe

import java.time.*
import java.time.format.*
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** Parse an origin-local departure day. A bare weekday means the next occurrence, including today. */
fun departureDay(input: String, today: LocalDate): LocalDate? {
    val q=input.lowercase(Locale.US).trim().replace(Regex("\\s+")," ")
    when(q) {
        "today" -> return today
        "tomorrow","tmr","tmrw" -> return today.plusDays(1)
        "yesterday" -> return today.minusDays(1)
    }
    val dow=DayOfWeek.entries.firstOrNull{ q==it.name.lowercase() || q==it.name.take(3).lowercase() }
    if(dow!=null) return today.with(TemporalAdjusters.nextOrSame(dow))
    runCatching { LocalDate.parse(q) }.getOrNull()?.let {return it.takeIf { d -> d.year in 1900..today.year+8 }}
    val parts = q.replace(",","").split(Regex("[- /]+"))
    if (parts.size !in 2..3) return null
    val alphaMonth: (String) -> Int? = { t ->
        Month.entries.firstOrNull { t==it.name.lowercase() || t==it.name.take(3).lowercase() }?.value
    }
    val swapped=alphaMonth(parts[1])!=null
    val month=if(swapped) alphaMonth(parts[1]) else alphaMonth(parts[0]) ?: parts[0].toIntOrNull()
    val day=parts[if(swapped)0 else 1].toIntOrNull() ?: return null
    if (month == null) return null
    fun date(year:Int)=if(year in 1900..today.year+8) runCatching {LocalDate.of(year,month,day)}.getOrNull() else null
    if (parts.size==3) {
        val y=parts[2].toIntOrNull() ?: return null
        return when(parts[2].length) {2 -> date(2000+y); 4 -> date(y);else -> null}
    }
    // Keep recent past dates convenient for the logbook. Never let invalid dates roll forward.
    return (today.year..today.year+4).asSequence().mapNotNull { date(it) }
        .firstOrNull { !it.isBefore(today.minusDays(30)) }
}
