package dev.airframe

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.*

/** The no-imagery layer uses the same projection as the aircraft. Prepare only
 * nearby geometry. Handle each side of the antimeridian independently. */
internal class RegionalLayers(earth:Earth,val center:WorldPoint,side:Int,cells:List<RegionCell>,
    private val surface:List<SurfaceCell>) {
    private val terrain=RegionInk(cells,center,side)
    private val paths=Array(4){Path()}
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG).apply{
        strokeJoin=Paint.Join.ROUND
        strokeCap=Paint.Cap.ROUND
    }
    init {
        val high=WorldPoint(center.x,center.y+side*.55).geographic().lat
        val low=WorldPoint(center.x,center.y-side*.55).geographic().lat
        val longitude=side*.55/WORLD_M*360
        val middle=center.geographic().lon
        for(shape in earth.paths) {
            val coords=shape.xy
            var top=-90f;var bottom=90f;var left=180f;var right=-180f
            for(i in coords.indices step 2){
                val lat=coords[i+1];val lon=coords[i]
                if(lat>top)top=lat
                if(lat<bottom)bottom=lat
                if(lon<left)left=lon
                if(lon>right)right=lon
            }
            if(top<low || bottom>high)continue
            val path=paths[shape.layer]
            for(turn in -1..1) {
                val offset=turn*360-middle
                if(right+offset < -longitude || left+offset>longitude)continue
                for(i in coords.indices step 2) {
                    val x=((coords[i]+offset)/360.0*WORLD_M).toFloat()
                    val y=(center.y-Point(coords[i+1].toDouble(),0.0).mercator().y).toFloat()
                    if(i==0)path.moveTo(x,y) else path.lineTo(x,y)
                }
                if(shape.layer<=1)path.close()
            }
        }
    }
    fun hybrid(c:Canvas,x:Float,y:Float,scale:Float,dp:Float) {
        c.save()
        c.translate(x,y)
        c.scale(scale,scale)
        terrain.roads(c,scale,dp,true,.89f)
        brush.style=Paint.Style.STROKE
        brush.strokeWidth=.95f*dp/scale
        brush.color=0xc2e2d8f4.toInt()
        c.drawPath(paths[2],brush)
        brush.strokeWidth=.64f*dp/scale
        brush.color=0x9abebed5.toInt()
        c.drawPath(paths[3],brush)
        c.restore()
    }
    fun photoRoads(c:Canvas,x:Float,y:Float,scale:Float,dp:Float,opacity:Float) {
        c.save()
        c.translate(x,y)
        c.scale(scale,scale)
        terrain.roads(c,scale,dp,true,opacity)
        c.restore()
    }
    fun paint(c:Canvas,x:Float,y:Float,scale:Float,dp:Float){
        val ocean=0xff102843.toInt()
        val p=brush
        c.drawColor(ocean)
        c.save()
        c.translate(x,y);c.scale(scale,scale)
        // Lift the deep shadows in the summer mosaic without brightening
        // the road outlines, the route, or a later USGS image.
        val atlasPaint=Paint(Paint.FILTER_BITMAP_FLAG).apply{
            colorFilter=android.graphics.ColorMatrixColorFilter(floatArrayOf(
                1.04f,0f,0f,0f,13f,
                0f,1.07f,0f,0f,16f,
                0f,0f,1.03f,0f,13f,
                0f,0f,0f,1f,0f))
        }
        val ground=surface.isNotEmpty() && surface.all{it.draw(c,center,atlasPaint)}
        if(ground) {
            c.drawColor(0x13031726)
            terrain.water(c,scale,dp,true)
            terrain.roads(c,scale,dp,true)
            p.style=Paint.Style.STROKE
            p.strokeWidth=.74f*dp/scale
            p.color=0x98d1e1ed.toInt()
            c.drawPath(paths[2],p)
            p.color=0x56c6d9e6
            c.drawPath(paths[3],p)
            c.restore()
            return
        }
        // Retain a vector fallback for damaged or unavailable source cells.
        c.drawColor(ocean)
        p.style=Paint.Style.FILL;p.color=0xff243f44.toInt()
        c.drawPath(paths[0],p)
        p.color=ocean;c.drawPath(paths[1],p)
        terrain.paint(c,scale,dp)
        p.style=Paint.Style.STROKE;p.strokeWidth=.78f*dp/scale
        p.color=0x496dabc6;c.drawPath(paths[0],p)
        p.color=0x8bbcd4ea.toInt();c.drawPath(paths[2],p)
        p.color=0x48c5daef;c.drawPath(paths[3],p)
        c.restore()
    }
}

internal class RangeCircles {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{
        textAlign=Paint.Align.CENTER;typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    private val intervals=intArrayOf(1,2,5,10,15,20,25,30,40,50,75,100,150,200)
    fun paint(c:Canvas,dp:Float,x:Float,y:Float,scale:Float,latitude:Double,km:Boolean,photo:Boolean,
        w:Float,h:Float,occupied:MutableList<RectF>) {
        val stepMeters=if(km)1000.0 else 1609.344
        val unit=(scale*stepMeters/cos(Math.toRadians(latitude)).coerceAtLeast(.08)).toFloat()
        val step=intervals.firstOrNull{it*unit>=dp*64}?:200
        val max=111_000/stepMeters
        for(i in 1..4) {
            val amount=i*step
            if(amount>max)break
            val r=amount*unit
            p.style=Paint.Style.STROKE
            p.strokeWidth=.75f*dp
            p.color=if(photo)0x72f6fcff else 0x5f7cced8
            c.drawCircle(x,y,r,p)
            val text=amount.toString()+if(km)" km" else " mi"
            p.textSize=10.5f*dp
            val atX=x-r*.574f
            val atY=y-r*.819f
            val half=p.measureText(text)*.5f+6*dp
            val box=RectF(atX-half,atY-8*dp,atX+half,atY+8*dp)
            if(box.left<4*dp || box.top<90*dp || box.bottom>h-106*dp || box.right>w-6*dp)continue
            if(occupied.any{RectF.intersects(it,box)})continue
            p.style=Paint.Style.FILL
            p.color=0xb4172738.toInt();c.drawRoundRect(box,5*dp,5*dp,p)
            p.color=0xffb3f0fa.toInt();c.drawText(text,atX,atY-(p.ascent()+p.descent())*.5f,p)
            occupied.add(box)
        }
    }
}
