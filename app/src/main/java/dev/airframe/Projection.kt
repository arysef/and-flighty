package dev.airframe

import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.*

internal data class Vector3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(b: Vector3) = Vector3(x+b.x,y+b.y,z+b.z)
    operator fun times(k: Float) = Vector3(x*k,y*k,z*k)
    fun dot(b: Vector3) = x*b.x + y*b.y + z*b.z
    val length get() = sqrt(dot(this))
    fun unit() = this * (1f / length.coerceAtLeast(.000001f))
    fun position() = Point(Math.toDegrees(asin(unit().y.coerceIn(-1f,1f).toDouble())),
        Math.toDegrees(atan2(x.toDouble(),z.toDouble())))
    fun floats() = floatArrayOf(x,y,z)
}

internal fun Point.vector(): Vector3 {
    val p = Math.toRadians(lat)
    val l = Math.toRadians(lon)
    return Vector3((cos(p)*sin(l)).toFloat(),sin(p).toFloat(),(cos(p)*cos(l)).toFloat())
}

internal class Basis(val center: Point) {
    val forward = center.vector()
    val right = Point(0.0,center.lon+90.0).vector()
    val up = Point(center.lat+90.0,center.lon).vector()
    fun fromScreen(x: Float, y: Float): Vector3? {
        val z2 = 1 - x*x - y*y
        if (z2 < 0f) return null
        return right*x + up*y + forward*sqrt(z2)
    }
}

// NOAA fractional-year approximation. x points east at Greenwich, y north, z through Greenwich.
internal fun sunlight(epoch: Long): Vector3 {
    val utc = Instant.ofEpochMilli(epoch).atZone(ZoneOffset.UTC)
    val minutes = utc.hour*60 + utc.minute
    val g = 2*PI/utc.toLocalDate().lengthOfYear() * (utc.dayOfYear-1 + minutes/1440.0 - .5)
    val eq = 229.18*(.000075 + .001868*cos(g) - .032077*sin(g) - .014615*cos(2*g) - .040849*sin(2*g))
    val dec = .006918 - .399912*cos(g) + .070257*sin(g) - .006758*cos(2*g) +
        .000907*sin(2*g) - .002697*cos(3*g) + .00148*sin(3*g)
    return Point(Math.toDegrees(dec), (720-minutes-eq)/4).vector()
}

internal fun routeFocus(flights: List<Flight>, passport: Boolean): Point {
    val sample = if (passport) flights else flights.take(1)
    var total = Vector3(0f,0f,0f)
    for (f in sample) {
        val a = f.from.pos ?: continue
        val b = (f.divertedTo ?: f.to).pos ?: continue
        total += a.vector() + b.vector()
    }
    if (total.length < .0001f) return sample.firstOrNull()?.from?.pos ?: Point(27.0,-28.0)
    val centroid = total.position()
    if (!passport) return centroid
    // Long routes pull a spherical centroid toward the pole. Keep the busiest latitude band in view.
    val latitudes = sample.flatMap { listOfNotNull(it.from.pos?.lat, (it.divertedTo ?: it.to).pos?.lat) }
    return centroid.copy(lat = latitudes.average().coerceIn(-60.0,60.0))
}
