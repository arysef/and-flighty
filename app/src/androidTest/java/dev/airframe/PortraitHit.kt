package dev.airframe

import android.graphics.Bitmap
import android.graphics.PointF

/** Check the flat chart by its land and ocean fills in a grid above the sheet. */
internal fun showsFlatChart(bitmap:Bitmap,limit:Float):Boolean {
    val fills=intArrayOf(0xff101e36.toInt(),0xff243a51.toInt(),0xffb1d7f8.toInt(),0xffebece4.toInt())
    var solid=0
    for(y in 1..8)for(x in 1..12) {
        val color=bitmap.getPixel(x*bitmap.width/13,(limit*bitmap.height*y/9).toInt())
        if(fills.any{sample->(0..16 step 8).all{shift->
                kotlin.math.abs(((color ushr shift) and 255)-((sample ushr shift) and 255))<=2
            }})solid++
    }
    return solid>=21
}

/** Locate a visible sample initial by its ring in an actual device frame. */
internal fun shownPortrait(bitmap:Bitmap,scale:Float,limit:Float):PointF {
    val radius=(14.8f*scale).toInt()
    val gap=(scale*.65f).toInt().coerceAtLeast(1)
    val points=(0..11).map{
        val a=it*Math.PI/6
        PointF(kotlin.math.cos(a).toFloat(),kotlin.math.sin(a).toFloat())
    }
    fun white(v:Int)=(v shr 16 and 255)>230 && (v shr 8 and 255)>230 && (v and 255)>230
    fun lavender(v:Int):Boolean {
        val red=v shr 16 and 255
        val green=v shr 8 and 255
        val blue=v and 255
        return blue>210 && blue-red in 50..146 && red-green in 10..55
    }
    var found:PointF?=null
    var best=14
    val top=maxOf(radius+3,(bitmap.height*.045f).toInt())
    val bottom=(minOf(limit,1f)*bitmap.height).toInt()-radius-2
    for(y in top..bottom step gap)for(x in radius+1 until bitmap.width-radius-1 step gap) {
        if(!lavender(bitmap.getPixel(x-radius*2/3,y)) && !lavender(bitmap.getPixel(x+radius*2/3,y)))continue
        var rim=0
        var face=0
        for(v in points) {
            if(white(bitmap.getPixel(x+(v.x*radius).toInt(),y+(v.y*radius).toInt())))rim++
            if(lavender(bitmap.getPixel(x+(v.x*radius*.70f).toInt(),y+(v.y*radius*.70f).toInt())))face++
        }
        if(face>=8 && rim>=7 && rim+face>best){best=rim+face;found=PointF(x.toFloat(),y.toFloat())}
    }
    bitmap.recycle()
    return checkNotNull(found){"Missing portrait in map up to $limit, radius $radius"}
}
