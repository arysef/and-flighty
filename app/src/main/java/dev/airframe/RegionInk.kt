package dev.airframe

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.*

/** The source relief is a latitude/longitude grid. A small mesh projects its
 * rows into Web Mercator so mountain ridges line up with rivers at high latitudes. */
private class RegionRelief(cell:RegionCell,center:WorldPoint) {
    private val image:Bitmap
    private val mesh=FloatArray(64)
    init {
        val tones=intArrayOf(
            0xa300111d.toInt(),0x8800111d.toInt(),0x7300111d,0x5a00111d,
            0x4400111d,0x3200111d,0x2300111d,0x1900111d,0x0f00111d,0,
            0x0eb2d9ae,0x18bcdcb1,0x26ccdeb6,0x36dfe5c8,0x51f1eed7,0x78fff7e9
        )
        val heights=IntArray(REGION_SIZE*REGION_SIZE)
        for(i in cell.relief.indices) {
            val pair=cell.relief[i].toInt() and 255
            heights[2*i]=tones[pair ushr 4]
            heights[2*i+1]=tones[pair and 15]
        }
        image=Bitmap.createBitmap(heights,REGION_SIZE,REGION_SIZE,Bitmap.Config.ARGB_8888)
        image.prepareToDraw()
        for(i in 0..15) {
            val loc=Point(cell.north-i/3.0,cell.west).mercator().relativeTo(center)
            mesh[i*4]=loc.x.toFloat()
            mesh[i*4+1]=-loc.y.toFloat()
            mesh[i*4+2]=(loc.x+WORLD_M/72.0).toFloat()
            mesh[i*4+3]=mesh[i*4+1]
        }
    }
    fun paint(canvas:Canvas,p:Paint)=canvas.drawBitmapMesh(image,1,15,mesh,0,null,0,p)
}

internal class RegionInk(cells:List<RegionCell>,center:WorldPoint,side:Int) {
    private val layers=Array(REGION_HIGHWAY+1){Path()}
    private val relief by lazy(LazyThreadSafetyMode.NONE){cells.map{RegionRelief(it,center)}}
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        strokeCap=Paint.Cap.ROUND
        strokeJoin=Paint.Join.ROUND
    }
    init {
        layers[REGION_LAKE].fillType=Path.FillType.EVEN_ODD
        val maxSide=side*.57f
        for(cell in cells)for(line in cell.lines){
            val path=layers[line.kind]
            val points=line.points
            var pen=false
            var lastX=0f
            var lastY=0f
            for(i in points.indices step 2) {
                val world=WorldPoint(points[i],points[i+1]).relativeTo(center)
                val x=world.x.toFloat()
                val y=-world.y.toFloat()
                if(i>0 && (line.kind==REGION_LAKE || (max(x,lastX)>=-maxSide && min(x,lastX)<=maxSide &&
                    max(y,lastY)>=-maxSide && min(y,lastY)<=maxSide))) {
                    if(!pen)path.moveTo(lastX,lastY)
                    path.lineTo(x,y)
                    pen=true
                } else pen=false
                lastX=x
                lastY=y
            }
            if(line.kind==REGION_LAKE && pen)path.close()
        }
    }

    fun paint(c:Canvas,unit:Float,dp:Float) {
        val p=brush
        p.style=Paint.Style.FILL
        p.color=0xffffffff.toInt()
        for(tile in relief)tile.paint(c,p)
        water(c,unit,dp,false)
        roads(c,unit,dp,false)
    }
    fun water(c:Canvas,unit:Float,dp:Float,mosaic:Boolean) {
        val p=brush
        p.style=Paint.Style.FILL
        p.color=if(mosaic)0x93204676.toInt() else 0xff133353.toInt()
        c.drawPath(layers[REGION_LAKE],p)
        p.style=Paint.Style.STROKE
        val thickness=dp/unit
        p.strokeWidth=(if(mosaic)1.12f else .70f)*thickness
        p.color=if(mosaic)0xac4489c1.toInt() else 0x7577b9dd
        c.drawPath(layers[REGION_RIVER],p)
        p.color=0x565b97bd
        c.drawPath(layers[REGION_LAKE],p)
    }
    fun roads(c:Canvas,unit:Float,dp:Float,onPhoto:Boolean,opacity:Float=1f) {
        val p=brush
        val thickness=dp/unit
        p.style=Paint.Style.STROKE
        fun ink(color:Int) {
            p.color=color
            if(opacity<1f)p.alpha=(p.alpha*opacity).toInt()
        }
        if(onPhoto) {
            p.strokeWidth=1.72f*thickness
            ink(0x6614232a)
            c.drawPath(layers[REGION_ROAD],p)
        }
        p.strokeWidth=(if(onPhoto).91f else .70f)*thickness
        ink(if(onPhoto)0x9ed5dce0.toInt() else 0x4ca1b7af)
        c.drawPath(layers[REGION_ROAD],p)
        p.strokeWidth=2.34f*thickness
        ink(if(onPhoto)0x93192331.toInt() else 0x6c132332)
        c.drawPath(layers[REGION_HIGHWAY],p)
        p.strokeWidth=1.15f*thickness
        ink(if(onPhoto)0xbde7d9bc.toInt() else 0x98f7d598.toInt())
        c.drawPath(layers[REGION_HIGHWAY],p)
    }
}
