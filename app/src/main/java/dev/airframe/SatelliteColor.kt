package dev.airframe

import kotlin.math.exp
import kotlin.math.pow

/** Grade the daylight mosaic before roads, route marks or the globe lighting
 * are applied. A fixed curve keeps adjacent tiles and zoom levels consistent. */
internal object SatelliteColor {
    // Keep all eight fractional steps of the weighted brightness. Lift the
    // very dark field texture and progressively taper the lift toward snow.
    private val tone=FloatArray(255*8+1) { i->
        val y=i/8.0
        (y+(26+62*(1-exp(-y/13)))*(1-(y/255).pow(1.26))).toFloat()
    }

    private fun smooth(value:Float):Float {
        val t=value.coerceIn(0f,1f)
        return t*t*(3f-2f*t)
    }

    private fun channel(value:Float)=(value+.5f).toInt().coerceIn(0,255)

    fun grade(pixels:IntArray) {
        for(i in pixels.indices) {
            val pixel=pixels[i]
            val r=pixel ushr 16 and 255
            val g=pixel ushr 8 and 255
            val b=pixel and 255
            val index=2*r+5*g+b
            val y=index*.125f
            val light=tone[index]
            val foliage=minOf(g-r,g-b).coerceIn(0,35)
            var red=light+.88f*(r-y)+.51f*foliage
            var green=light+.86f*(g-y)
            var blue=light+.95f*(b-y)-.76f*foliage

            // Both deep blue and green coastal water have more blue than
            // the fields. Ease toward slate, preserving surf and bright ice.
            val water=smooth((b-r+.25f*(b-g)+7f)/21f)*
                smooth((maxOf(b,g)-r)/14f)*smooth((146f-y)/76f)
            red+=water*(43f+.21f*y-red)
            green+=water*(69f+.245f*y-green)
            blue+=water*(88f+.26f*y+.14f*(b-g)-blue)
            pixels[i]=(pixel and 0xff000000.toInt()) or (channel(red) shl 16) or
                (channel(green) shl 8) or channel(blue)
        }
    }
}
