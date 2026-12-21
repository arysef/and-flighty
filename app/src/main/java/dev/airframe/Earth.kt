package dev.airframe

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.*

internal class MapLabel(val name:String,val v:Vector3,val population:Int,val endpoint:Boolean=false)
class Earth private constructor(val paths: List<Shape>,internal val places:List<MapLabel>) {
    class Shape(val layer: Int, val xy: FloatArray)

    companion object {
        fun read(source: InputStream, labels:InputStream?=null) =
            DataInputStream(BufferedInputStream(source)).use { input ->
                Earth(
                    List(input.readInt()) {
                        val layer = input.readUnsignedByte()
                        Shape(
                            layer,
                            FloatArray(input.readInt() * 2) { i ->
                                input.readShort().toFloat() / (if (i % 2 == 0) 160f else 320f)
                            },
                        )
                    },
                    labels?.bufferedReader()?.useLines {rows -> rows.map {line ->
                        val p=line.split('\t')
                        MapLabel(p[0],Point(p[1].toDouble(),p[2].toDouble()).vector(),p[3].toInt())
                    }.toList()} ?: emptyList()
                )
            }
    }
}

fun wrapped(lon: Double): Double = ((lon + 180.0) % 360 + 360) % 360 - 180

fun greatCircle(a: Point, b: Point, t: Double): Point {
    if (t <= 0.0) return a
    if (t >= 1.0) return b
    val la = Math.toRadians(a.lat)
    val lb = Math.toRadians(b.lat)
    val oa = Math.toRadians(a.lon)
    val ob = Math.toRadians(b.lon)
    val delta = acos((sin(la) * sin(lb) + cos(la) * cos(lb) * cos(ob - oa)).coerceIn(-1.0, 1.0))
    if (abs(sin(delta)) < 1e-8)
        return Point(a.lat + (b.lat - a.lat) * t, wrapped(a.lon + wrapped(b.lon - a.lon) * t))
    val l = sin((1 - t) * delta) / sin(delta)
    val r = sin(t * delta) / sin(delta)
    val x = l * cos(la) * cos(oa) + r * cos(lb) * cos(ob)
    val y = l * cos(la) * sin(oa) + r * cos(lb) * sin(ob)
    val z = l * sin(la) + r * sin(lb)
    return Point(Math.toDegrees(atan2(z, hypot(x, y))), Math.toDegrees(atan2(y, x)))
}
