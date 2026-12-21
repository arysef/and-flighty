package dev.airframe

import kotlin.math.*

internal data class RadarGrid(val west:Double,val south:Double,val east:Double,val north:Double) {
    val width get()=east-west
    val height get()=north-south
    val valid get()=west>=-180 && east<=180 && south>=-85.06 && north<=85.06 &&
        width in .05..360.0 && height in .05..171.0
    private fun mercator(latitude:Double)=Math.toDegrees(asinh(tan(Math.toRadians(latitude))))
    /** Infer the projection by comparing the declared geographic bounds with the encoded aspect.
     * NOAA composites are Mercator, some global forecast grids are already in degrees. */
    fun rows(inputWidth:Int,inputHeight:Int,targetHeight:Int):IntArray {
        require(valid && inputWidth>0 && inputHeight>0 && targetHeight in 1..4096)
        val top=mercator(north)
        val projected=top-mercator(south)
        val ratio=inputWidth.toDouble()/inputHeight
        val warped=abs(ln(ratio/(width/projected)))<abs(ln(ratio/(width/height)))
        return IntArray(targetHeight) {y->
            val t=(y+.5)/targetHeight
            val s=if(warped)(top-mercator(north-height*t))/projected else t
            (s*inputHeight).toInt().coerceIn(0,inputHeight-1)
        }
    }
    companion object {
        fun from(points:List<Point>):RadarGrid? {
            if(points.size !in 4..5)return null
            val grid=RadarGrid(points.minOf{it.lon},points.minOf{it.lat},points.maxOf{it.lon},points.maxOf{it.lat})
            if(!grid.valid)return null
            if(points.any{!it.lat.isFinite() || !it.lon.isFinite() ||
                    min(abs(it.lon-grid.west),abs(it.lon-grid.east))>.005 ||
                    min(abs(it.lat-grid.north),abs(it.lat-grid.south))>.005})return null
            return grid.takeIf{points.map{(it.lat>=(grid.south+grid.north)/2) to (it.lon>=(grid.east+grid.west)/2)}.toSet().size==4}
        }
    }
}
