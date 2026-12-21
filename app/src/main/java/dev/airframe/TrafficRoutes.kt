package dev.airframe

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/**
 * Off-line VRS standing data. The mapped asset holds one sorted 64-bit word
 * per unambiguous callsign. No route lookups leave the phone. These are
 * hints for other airborne aircraft, never an input to a traveler's records.
 * See tools/prepare_routes.py for the format.
 */
internal class TrafficRoutes(bytes: ByteBuffer) {
    private val rows = bytes.slice().order(ByteOrder.BIG_ENDIAN).asLongBuffer()

    init {
        require(rows.limit() > 1 && bytes.remaining() % 8 == 0)
        val header = rows.get(0)
        require(header ushr 32 == 0x41465231L && header.toInt() == rows.limit() - 1)
    }

    private fun key(call: String): Long {
        var prefix = 0
        for (i in 0..2) prefix = prefix * 26 + (call[i] - 'A')
        var index = call[3] - '0'
        for (i in 4 until call.length) index = index * 36 + 10 + call[i].digitToInt(36)
        return prefix * 479890L + index
    }

    private fun airport(value: Int) = buildString(3) {
        append('A' + value / 676)
        append('A' + value / 26 % 26)
        append('A' + value % 26)
    }

    internal fun lookup(call: String): Pair<String, String>? {
        if (!callPattern.matches(call)) return null
        val id = key(call)
        var low = 1
        var high = rows.limit() - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val entry = rows.get(middle)
            val number = entry ushr 30
            when {
                id < number -> high = middle - 1
                id > number -> low = middle + 1
                else -> return airport((entry ushr 15).toInt() and 32767) to airport(entry.toInt() and 32767)
            }
        }
        return null
    }

    // Reject a reused callsign when the observation is outside the corridor
    // or its reported course points away. This cannot verify a day's schedule.
    private fun plausible(fix: PlaneFix, from: Point, to: Point): Boolean {
        val track = fix.track?.takeIf { it in 0.0..360.0 } ?: return false
        val span = distanceMiles(from, to)
        val passed = distanceMiles(from, fix.point)
        val remaining = distanceMiles(fix.point, to)
        if (span < 25 || passed > span + 8 || remaining > span + 8) return false
        if (passed + remaining - span > (0.033 * span).coerceIn(24.0, 105.0)) return false
        // A modest cross-track limit also rejects parallel routes with
        // distant endpoints that could otherwise pass the distance test.
        val a = Math.toRadians(fix.point.lat)
        val b = Math.toRadians(to.lat)
        val dl = Math.toRadians(to.lon - fix.point.lon)
        val course = Math.toDegrees(atan2(sin(dl)*cos(b), cos(a)*sin(b) - sin(a)*cos(b)*cos(dl)))
        val error = abs((track - course + 540.0) % 360.0 - 180.0)
        if (error > (if (min(passed, remaining) < 35) 82.0 else 53.0)) return false
        val along = (passed.toDouble() / (passed + remaining).coerceAtLeast(1)).coerceIn(0.0, 1.0)
        val onRoute = greatCircle(from, to, along)
        return distanceMiles(fix.point, onRoute) <= (span * .11).coerceIn(42.0, 200.0)
    }

    fun candidates(
        observations: List<TrafficPoint>, carriers: List<Carrier>, ports: AirportIndex,
    ): Map<String, TrafficJourney> {
        val codes = carriers.filter { it.icao.length == 3 && it.code.length == 2 }
            .groupBy { it.icao }.mapValues { (_, rows) -> rows.map { it.code }.distinct().singleOrNull() }
        return buildMap {
            for (row in observations) {
                if (row.ground || row.fix.track == null || row.journey != null) continue
                val code = codes[row.call.take(3)] ?: continue
                val (from, to) = lookup(row.call) ?: continue
                val origin = ports[from]?.pos ?: continue
                val destination = ports[to]?.pos ?: continue
                if (plausible(row.fix, origin, destination)) {
                    put(row.call, TrafficJourney(from, to, code, likely = true))
                }
            }
        }
    }
}
