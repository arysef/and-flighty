package dev.airframe

import android.content.Context
import android.graphics.*
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream
import java.util.UUID
import kotlin.math.*

internal enum class ShareShape(val title:String,val height:Int) {
    STORY("Story",1920),PORTRAIT("Portrait",1350),SQUARE("Square",1080),CUTOUT("Cutout",0)
}
internal enum class ShareSubject(val title:String) { PAGE("Page"),STAMP("Stamp"),AWARD("Sticker") }
internal enum class ShareBackdrop(val title:String) { NIGHT("Night"),DAY("Day"),PHOTO("Photo") }

internal data class Placement(val size:Float=1f,val x:Float=0f,val y:Float=0f,val tilt:Float=0f) {
    /** Pivot at the midpoint between the fingers. Input coordinates are
     * relative to the preview center, in fractions of each canvas axis. */
    fun transform(frame:Float,subject:Float,focusX:Float,focusY:Float,
                  dx:Float,dy:Float,zoom:Float,rotation:Float):Placement {
        if(frame<=0 || subject<=0 || !zoom.isFinite() || !rotation.isFinite() ||
            !focusX.isFinite() || !focusY.isFinite() || !dx.isFinite() || !dy.isFinite())return this
        val old=constrain(frame,subject)
        val target=old.copy(size=old.size*zoom,tilt=old.tilt+rotation).constrain(frame,subject)
        // When the content is already at a limit, use the actual change to
        // avoid translating sideways while the fingers continue turning.
        val ratio=target.size/old.size
        val angle=(target.tilt-old.tilt)*PI/180
        val c=cos(angle).toFloat()*ratio
        val s=sin(angle).toFloat()*ratio
        val vx=old.x-focusX
        val vy=(old.y-focusY)/frame
        return target.copy(x=focusX+dx+vx*c-vy*s,y=focusY+dy+(vx*s+vy*c)*frame)
            .constrain(frame,subject)
    }

    // Keep a narrow safe margin on all four sides, including after rotation.
    fun constrain(frame:Float,subject:Float):Placement {
        val a=tilt.coerceIn(-45f,45f)
        val c=cos(a*PI/180).toFloat()
        val s=abs(sin(a*PI/180)).toFloat()
        val aspectWidth=c+s/subject
        val aspectHeight=(c/subject+s)*frame
        val fit=.982f/max(aspectWidth,aspectHeight)
        val scale=size.coerceIn(min(.15f,fit),fit)
        val maxX=(1f-scale*aspectWidth)*.5f
        val maxY=(1f-scale*aspectHeight)*.5f
        return Placement(scale,x.coerceIn(-maxX,maxX),y.coerceIn(-maxY,maxY),a)
    }
}

internal fun passportPhoto(context:Context,uri:Uri):Bitmap {
    require(uri.scheme=="content")
    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,uri)){decoder,info,_->
        val w=info.size.width;val h=info.size.height
        require(w>0 && h>0 && max(w,h)<=48_000 && info.mimeType.startsWith("image/"))
        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        val cap=2160L
        if(max(w,h)>cap)decoder.setTargetSize(max(1,(w*cap/max(w,h)).toInt()),max(1,(h*cap/max(w,h)).toInt()))
    }
}

/** The preview and file use the same coordinate system. User photos stay
 * in memory. Only an explicit Copy, Save or Share creates a file. */
internal class SharePrint(
    private val subject:Bitmap,val kind:ShareSubject,val format:ShareShape,
    val background:ShareBackdrop,private val photo:Bitmap?,
) {
    val width=1080
    val subjectAspect=subject.width.toFloat()/subject.height
    val height=if(format==ShareShape.CUTOUT)(width/subjectAspect).roundToInt() else format.height
    val aspect=width.toFloat()/height
    val initial=getDefault()
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val backdrop=when(background){
        ShareBackdrop.DAY->LinearGradient(20f,60f,1080f,height.toFloat(),
            intArrayOf(0xff9cc3ed.toInt(),0xffe8f1ff.toInt(),0xffebc6bf.toInt()),null,Shader.TileMode.CLAMP)
        ShareBackdrop.NIGHT->LinearGradient(250f,0f,830f,height.toFloat(),
            intArrayOf(0xff140d3e.toInt(),0xff514397.toInt(),0xff27216b.toInt(),0xff100a35.toInt()),null,Shader.TileMode.CLAMP)
        ShareBackdrop.PHOTO->null
    }
    private fun getDefault():Placement {
        if(format==ShareShape.CUTOUT)return Placement()
        val sticker=kind!=ShareSubject.PAGE
        val shape=when{
            background==ShareBackdrop.PHOTO && sticker->Placement(.50f,-.154f,.21f,-8f)
            sticker->Placement(.762f,0f,0f,-9f)
            else->Placement(min(.896f,.884f*subjectAspect/aspect))
        }
        return shape.constrain(aspect,subjectAspect)
    }
    private fun layer(c:Canvas,control:Placement){
        if(format==ShareShape.CUTOUT) {
            c.drawBitmap(subject,null,Rect(0,0,width,height),paint)
            return
        }
        if(background==ShareBackdrop.PHOTO) {
            val pic=requireNotNull(photo)
            c.drawColor(0xff191627.toInt())
            val scale=max(width.toFloat()/pic.width,height.toFloat()/pic.height)
            val l=(width-pic.width*scale)*.5f
            val t=(height-pic.height*scale)*.5f
            c.drawBitmap(pic,null,RectF(l,t,width-l,height-t),paint)
        }else{
            paint.shader=backdrop
            c.drawRect(0f,0f,width.toFloat(),height.toFloat(),paint)
            paint.shader=null
        }
        val layout=control.constrain(aspect,subjectAspect)
        val w=width*layout.size*.5f
        val h=w/subjectAspect
        c.save()
        c.translate(width*(.5f+layout.x),height*(.5f+layout.y))
        c.rotate(layout.tilt)
        val rect=RectF(-w,-h,w,h)
        if(kind==ShareSubject.PAGE) {
            for(i in 12 downTo 1){
                paint.color=0x060b0730
                val r=9f*i
                c.drawRoundRect(-w-r*.47f,-h-r*.27f+25,w+r*.47f,h+r*.52f+23,40f+r*.3f,40f+r*.3f,paint)
            }
            paint.color=Color.BLACK
        }
        c.drawBitmap(subject,null,rect,paint)
        c.restore()
    }
    @Synchronized fun draw(c:Canvas,w:Float,h:Float,at:Placement) {
        c.save()
        try {
            c.scale(w/width,h/height)
            c.clipRect(0,0,width,height)
            layer(c,at)
        }finally{c.restore()}
    }
    fun write(out:OutputStream,at:Placement) {
        val png=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(png),width.toFloat(),height.toFloat(),at)
            check(png.compress(Bitmap.CompressFormat.PNG,100,out))
        }finally{png.recycle()}
    }
    fun publish(context:Context,at:Placement):Uri {
        val folder=File(context.cacheDir,"share-reports").apply{mkdirs()}
        cleanReports(context)
        val target=File(folder,"Passport-${UUID.randomUUID()}.png")
        return try{
            target.outputStream().buffered().use{write(it,at)}
            FileProvider.getUriForFile(context,context.packageName+".exports",target)
        }catch(e:Throwable){target.delete();throw e}
    }
}
