package dev.airframe

import android.content.Context
import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.*

/** Same drawing for the widget host, the in-app size previews and screenshot tests.
 * Respect RemoteViews bitmap limits even on very high density foldables. */
internal fun drawTripTile(context:Context,earth:Earth?,kind:WidgetKind,model:TripTile,width:Float,height:Float,
    maxPixels:Int=270_000,night:Boolean=true):Bitmap {
    val w=width.coerceIn(96f,580f)
    val h=height.coerceIn(55f,420f)
    val factor=min(context.resources.displayMetrics.density.coerceIn(1f,3f),sqrt(maxPixels/(w*h)))
    val output=Bitmap.createBitmap((w*factor).roundToInt(),(h*factor).roundToInt(),Bitmap.Config.ARGB_8888)
    val canvas=Canvas(output)
    canvas.scale(factor,factor)
    val p=TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.FILTER_BITMAP_FLAG)
    val memory=kind==WidgetKind.MEMORY
    val light=!night && !memory && kind!=WidgetKind.PASS
    val bg=when{
        memory->intArrayOf(0xff180645.toInt(),0xff382383.toInt(),0xff294c9a.toInt())
        light->intArrayOf(0xfff7faff.toInt(),0xffe9f5ff.toInt(),0xffedf4ff.toInt())
        kind==WidgetKind.PASS->intArrayOf(0xff102e32.toInt(),0xff12424b.toInt(),0xff15314d.toInt())
        else->intArrayOf(0xff10121e.toInt(),0xff14243d.toInt(),0xff19355a.toInt())
    }
    val bold=Typeface.create("sans-serif",Typeface.BOLD)
    val medium=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    val ink=if(light)0xff101b2e.toInt() else Color.WHITE
    val soft=if(light)0xff475a76.toInt() else 0xffc0d1e6.toInt()
    val blue=if(light)0xff086bce.toInt() else 0xff83c7ff.toInt()
    val status=when{
        memory->0xffe7d2ff.toInt()
        model.alert->if(light)0xffb21c32.toInt() else 0xffff919a.toInt()
        model.warning->if(light)0xff925800.toInt() else 0xffffcb67.toInt()
        else->if(light)0xff007757.toInt() else 0xff67f3bf.toInt()
    }
    val round=min(26f,h*.27f)
    val tile=Path().apply{addRoundRect(RectF(0f,0f,w,h),round,round,Path.Direction.CW)}
    canvas.clipPath(tile)
    p.shader=LinearGradient(0f,0f,w*.87f,h,bg,null,Shader.TileMode.CLAMP)
    canvas.drawRect(0f,0f,w,h,p)
    p.shader=null
    if(earth!=null && memory){
        canvas.save()
        val scale=max(w/308f,h/131f)
        val centre=model.route?.let{greatCircle(it.first,it.second,.5)}?:Point(28.0,0.0)
        canvas.translate(w*.5f,h*.47f)
        canvas.scale(scale,-scale)
        canvas.translate(-centre.lon.toFloat(),-centre.lat.toFloat().coerceIn(-37f,45f))
        val path=Land(earth).layers[0].apply {fillType=Path.FillType.EVEN_ODD}
        p.color=0x1d9adaff
        for(dx in -360..360 step 360) {
            canvas.save();canvas.translate(dx.toFloat(),0f);canvas.drawPath(path,p);canvas.restore()
        }
        canvas.restore()
    }
    val margin=minOf(17f,w*.083f,h*.143f)
    val inside=w-2*margin
    val cramped=w<204f
    val short=h<106f
    val small=h<84f
    val compact=cramped || short
    val fontFactor=context.resources.configuration.fontScale.coerceIn(.92f,1.24f)
    fun text(value:String,x:Float,y:Float,size:Float,color:Int,limit:Float=inside,right:Boolean=false,strong:Boolean=false):Float {
        if(value.isBlank() || limit<=0f)return 0f
        p.typeface=if(strong)bold else medium
        p.color=color;p.style=Paint.Style.FILL
        p.letterSpacing=if(size>=20f)-.038f else -.012f
        p.textSize=size*min(fontFactor,if(h<125f)1.085f else 1.23f)
        val natural=p.measureText(value)
        if(natural>limit)p.textSize=max(size*.79f,p.textSize*limit/natural)
        val compactText=if(p.measureText(value)>limit && value.contains(" · "))value.substringBefore(" · ").trim() else value
        val shown=TextUtils.ellipsize(compactText,p,limit,TextUtils.TruncateAt.END).toString()
        val length=p.measureText(shown)
        canvas.drawText(shown,if(right)x-length else x,y-(p.ascent()+p.descent())*.5f,p)
        return length
    }
    fun line(a:Float,b:Float,y:Float,size:Float,color:Int){
        p.color=color;p.strokeCap=Paint.Cap.ROUND;p.strokeWidth=size
        canvas.drawLine(a,y,b,y,p)
    }
    val titleY=if(short)h*.203f else margin+6f
    val logo=tailResource(model.plane)?.takeIf{!memory && w>=147f}?.let{BitmapFactory.decodeResource(context.resources,it)}
    if(logo!=null)canvas.drawBitmap(logo,null,RectF(margin,titleY-7,margin+15,titleY+8),p)
    val x=margin+if(logo!=null)19f else 0f
    val titleLimit=if(model.badge.isBlank())inside else inside*(if(memory).51f else .47f)
    val start=text(model.header,x,titleY,if(compact)12f else 14f,if(memory)ink else soft,titleLimit-(x-margin),strong=true)
    text(model.badge,w-margin,titleY,if(compact)11.5f else 13f,status,w-margin-x-start-5,right=true,strong=!memory)
    if(model.from.isEmpty()){
        text(model.primary,margin,h*.52f,minOf(23f,h*.2f),ink,inside,strong=true)
        text(model.secondary,margin,h*.77f,minOf(14f,h*.17f),soft)
        return output
    }
    val routeY=when{small->h*.508f;short->h*.491f;else->titleY+(h-titleY-margin)*.25f}
    val code=minOf(if(compact)25f else 36f,h*.24f,w*.145f)
    val left=text(model.from,margin,routeY,code,ink,inside*.357f,strong=true)+margin
    val right=w-margin-text(model.to,w-margin,routeY,code,ink,inside*.357f,true,true)
    val lineStart=left+min(12f,(right-left)*.19f)
    val lineEnd=right-min(12f,(right-left)*.19f)
    val centre=(lineStart+lineEnd)*.5f
    if(lineEnd-lineStart>=16f){
        val arc=if(memory || h>=160f)min(14f,(lineEnd-lineStart)*.13f) else 0f
        val path=Path().apply{
            moveTo(lineStart,routeY)
            quadTo(centre,routeY-arc*2,lineEnd,routeY)
        }
        p.color=if(light)0x4e23578e else 0x52ade0ff
        p.style=Paint.Style.STROKE;p.strokeWidth=1.4f;p.strokeCap=Paint.Cap.ROUND
        canvas.drawPath(path,p)
        val part=(model.progress?:.5f).coerceIn(0f,1f)
        val at=PathMeasure(path,false)
        val segment=Path()
        at.getSegment(0f,at.length*(if(memory)1f else part),segment,true)
        p.color=blue;canvas.drawPath(segment,p)
        val spot=FloatArray(2);val tangent=FloatArray(2)
        at.getPosTan(at.length*part,spot,tangent)
        p.style=Paint.Style.FILL
        canvas.drawCircle(lineStart,routeY,2.2f,p);canvas.drawCircle(lineEnd,routeY,2.2f,p)
        val scale=minOf(if(compact).77f else 1f,(lineEnd-lineStart)/26f)
        canvas.save();canvas.translate(spot[0],spot[1]);canvas.scale(scale,scale)
        canvas.rotate(Math.toDegrees(atan2(tangent[1].toDouble(),tangent[0].toDouble())).toFloat())
        val shape=Path().apply{
            moveTo(9f,0f);quadTo(8f,-1.5f,6f,-1.5f);lineTo(2f,-1.5f);lineTo(-3f,-8f)
            lineTo(-4.6f,-8f);lineTo(-2.9f,-1.4f);lineTo(-6.8f,-1.1f);lineTo(-9f,-3.2f)
            lineTo(-9f,3.2f);lineTo(-6.8f,1.1f);lineTo(-2.9f,1.4f);lineTo(-4.6f,8f)
            lineTo(-3f,8f);lineTo(2f,1.5f);lineTo(6f,1.5f);quadTo(8f,1.5f,9f,0f);close()
        }
        canvas.drawPath(shape,p);canvas.restore()
    }
    if(short && lineEnd-lineStart>68f && model.primary.startsWith("Gate ")) {
        val gate=model.primary.substringBefore("  ·")
        val mid=centre-min(38f,(lineEnd-lineStart)*.35f)
        text(gate,mid,h*.79f,min(13f,h*.16f),soft,centre-mid+40f)
    }
    val baseline=if(short)h*.793f else routeY+min(h*.18f,code*.92f)
    val detail=minOf(if(cramped)14f else 17f,h*.158f)
    text(model.departure,margin,baseline,detail,if(memory)soft else ink,inside*.48f)
    text(model.arrival,w-margin,baseline,detail,if(memory)soft else ink,inside*.52f,true)
    if(!short){
        val bottomY=h-margin-4
        val bottomShort=cramped && h>=137f || !cramped && h>=151f
        val firstY=if(bottomShort)bottomY-min(23f,h*.14f) else bottomY
        if(firstY-baseline>=25f)line(margin,w-margin,(firstY+baseline)*.5f,.85f,if(light)0x25235172 else 0x32ffffff)
        val leftLimit=if(cramped)inside else inside*.61f
        val amount=text(model.primary,margin,firstY,if(cramped)13f else 15f,if(model.alert)status else ink,
            leftLimit,strong=true)
        if(cramped) {
            if(bottomShort)text(model.secondary,margin,bottomY,12f,soft,inside)
        }else {
            text(model.secondary,w-margin,firstY,14f,if(memory)ink else soft,inside-amount-5,true)
            if(bottomShort){
                text(model.bottom,margin,bottomY,12f,soft,inside*.58f)
                val end=when{memory->"Passport";model.progress!=null->"${(model.progress*100).roundToInt()}%";else->"Airframe"}
                text(end,w-margin,bottomY,12f,blue,inside*.39f,true)
            }
        }
    }
    return output
}
