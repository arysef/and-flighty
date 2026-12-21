package dev.airframe

import android.graphics.*
import kotlin.math.*

/** Approximate the page as a series of joined strips on a cylinder, then
 * project each vertex with the same focal length. Both layers follow the
 * same moving edge when the inspection light is changed halfway through. */
internal class ReviewFold {
    private val columns=24
    private val rows=4
    private val mesh=FloatArray((columns+1)*(rows+1)*2)
    private val highlights=IntArray(mesh.size/2)
    private val frame=RectF()
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val outline=Path()
    fun paint(c:Canvas,w:Float,h:Float,day:Bitmap?,ultraviolet:Bitmap?,light:Float,slide:Float,spine:Boolean){
        val amount=abs(slide).coerceIn(0f,1f)
        val turn=sin(amount*PI.toFloat())
        frame.set(0f,0f,w,h)
        if(day==null && ultraviolet==null)return
        if(turn<.003f) {
            c.save()
            outline.rewind();outline.addRoundRect(frame,w*.039f,w*.039f,Path.Direction.CW)
            c.clipPath(outline)
            fun put(image:Bitmap,a:Float) {
                pen.alpha=(255*a.coerceIn(0f,1f)).roundToInt()
                c.drawBitmap(image,null,frame,pen)
            }
            if(day!=null && (light<.999f || ultraviolet==null))put(day,1f)
            if(ultraviolet!=null && (light>0 || day==null))put(ultraviolet,if(day==null)1f else light)
            pen.alpha=255
            c.restore()
            return
        }
        val sign=if(slide<0f)-1f else 1f
        val focal=7.8f*w
        var x=0f
        var z=0f
        val angle=turn*1.24f
        for(col in 0..columns){
            val u=col.toFloat()/columns
            val tangent=angle*(.42f-.77f*cos(u*PI.toFloat()))
            if(col>0) {
                x+=w/columns*cos(tangent)
                z+=w/columns*sin(tangent)
            }
            val factor=focal/(focal-z)
            val atX=if(slide>=0f)x*factor else w-x*factor
            val shine=(1f-abs(u-.54f)/.26f).coerceAtLeast(0f)*turn
            val shade=(255f-(1f-cos(tangent))*102f-16f*turn+shine*27f).toInt().coerceIn(128,255)
            val color=Color.rgb(shade,shade,(shade+2).coerceAtMost(255))
            for(row in 0..rows){
                val index=row*(columns+1)+if(slide>=0f)col else columns-col
                val v=row.toFloat()/rows
                val atY=h*.5f+h*(v-.5f)*factor+sign*z*.038f+if(spine)u*turn*2f else 0f
                mesh[2*index]=atX;mesh[2*index+1]=atY;highlights[index]=color
            }
        }
        fun meshImage(image:Bitmap,a:Float){
            pen.alpha=(255*a.coerceIn(0f,1f)).roundToInt()
            c.drawBitmapMesh(image,columns,rows,mesh,0,highlights,0,pen)
        }
        if(day!=null && (light<.999f || ultraviolet==null))meshImage(day,1f)
        if(ultraviolet!=null && (light>0 || day==null))meshImage(ultraviolet,if(day==null)1f else light)
        pen.alpha=255
    }
}
