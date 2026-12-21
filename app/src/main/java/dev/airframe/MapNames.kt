package dev.airframe

import android.graphics.*
import java.io.InputStream
import java.util.Locale
import kotlin.math.*

/** Regional titles live in the offline basemap. Their scale follows the
 * geographic feature rather than the fixed pixel size of a source tile. */
internal class MapName(val water:Boolean,val name:String,val anchor:WorldPoint,val span:Double,val rank:Int)
internal class MapNames(open:()->InputStream) {
    private val entries by lazy {
        open().bufferedReader().useLines { rows->
            rows.mapNotNull { row->
                val f=row.split('\t')
                if(f.size!=6 || f[0] !in setOf("water","region"))return@mapNotNull null
                val point=Point(f[2].toDouble(),f[3].toDouble())
                val width=1000*f[4].toDouble()/cos(Math.toRadians(point.lat)).coerceAtLeast(.1)
                val water=f[0]=="water"
                val name=if(water)f[1] else f[1].uppercase(Locale.ROOT)
                MapName(water,name,point.mercator(),width,f[5].toInt())
            }.sortedWith(compareBy<MapName>{it.rank}.thenByDescending{it.span}).toList()
        }
    }
    fun near(center:WorldPoint,side:Int)=entries.filter {
        val at=it.anchor.relativeTo(center)
        max(abs(at.x),abs(at.y))<=side*.55
    }
}

internal class AerialCaptions {
    private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign=Paint.Align.CENTER
        strokeJoin=Paint.Join.ROUND
    }
    private val water=Typeface.create("sans-serif-medium",Typeface.ITALIC)
    private val land=Typeface.create("sans-serif",Typeface.BOLD)
    fun draw(c:Canvas,names:List<MapName>,center:WorldPoint,x:Float,y:Float,unit:Float,w:Float,h:Float,
             dp:Float,busy:MutableList<RectF>) {
        var titles=0
        var regions=0
        for(row in names) {
            val ratio=row.span*unit/w
            if(ratio !in .38..5.2 || !row.water && regions>=1)continue
            val relative=row.anchor.relativeTo(center)
            val sx=x+relative.x.toFloat()*unit
            val sy=y-relative.y.toFloat()*unit
            if(sx !in 0f..w || sy !in 0f..h)continue
            val p=ink
            p.typeface=if(row.water)water else land
            p.textSize=dp*(if(row.water)14f else 17.5f)
            p.letterSpacing=if(row.water).035f else .12f
            val lines=if(row.water && row.name.length>=11 && row.name.contains(' '))
                listOf(row.name.substringBeforeLast(' '),row.name.substringAfterLast(' ')) else listOf(row.name)
            val radius=lines.maxOf{p.measureText(it)}*.5f+6*dp
            if(radius>w*.42f)continue
            val cx=sx.coerceIn(radius,w-radius)
            if(abs(cx-sx)>dp*18f)continue
            val line=p.textSize*1.13f
            val box=RectF(cx-radius,sy-line*lines.size*.5f-5*dp,cx+radius,sy+line*lines.size*.5f+5*dp)
            if(box.top<0 || box.bottom>h-24*dp || busy.any{RectF.intersects(it,box)})continue
            busy.add(box)
            for((i,text) in lines.withIndex()) {
                val baseline=sy+(i-.5f*(lines.size-1))*line-(p.ascent()+p.descent())*.5f
                p.color=if(row.water)0x9b041c2c.toInt() else 0xb6281e21.toInt()
                p.style=Paint.Style.STROKE
                p.strokeWidth=(if(row.water)2.2f else 3.6f)*dp
                c.drawText(text,cx,baseline,p)
                p.style=Paint.Style.FILL
                p.color=if(row.water)0xffbce7f9.toInt() else 0xfff9f0e8.toInt()
                c.drawText(text,cx,baseline,p)
            }
            if(!row.water)regions++
            if(++titles>=3)break
        }
    }
}
