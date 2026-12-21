package dev.airframe

import android.graphics.Canvas as PrintCanvas
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Bitmap
import android.graphics.RectF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.*
import kotlin.random.Random

internal data class CoverKey(val year:Int,val from:String,val to:String)
internal data class PrintedCover(val key:CoverKey,val tickets:Bitmap,val book:Bitmap)

/** One in-memory print. Never retain it across accounts or write it to disk. */
internal class AnnualCovers {
    private val mutex=Mutex()
    @Volatile private var cached:PrintedCover?=null
    private var libraryOwner:String?=null

    fun lookup(key:CoverKey)=cached?.takeIf{it.key==key}

    suspend fun prepare(owner:String,edition:PassportEdition) {
        mutex.withLock {
            if(owner!=libraryOwner || edition.current==null) cached=null
            libraryOwner=owner
        }
        val current=edition.current?:return
        val row=current.rows.firstOrNull{!it.cancelled}
        print(CoverKey(current.year,row?.from?.code.orEmpty(),row?.destination?.code.orEmpty()))
    }

    suspend fun print(key:CoverKey):PrintedCover=withContext(Dispatchers.Default){
        mutex.withLock {
            lookup(key) ?: annualPrint(key).also {cached=it}
        }
    }
}

/** Rasterize the complete vector cover and grain once on a worker. Only the
 * year and two airport codes appear on the miniature ticket. */
@Composable internal fun AnnualCover(year:Int,from:String,to:String,modifier:Modifier=Modifier,opening:()->Float){
    val key=CoverKey(year,from,to)
    val library=nav.covers
    val art by produceState(library.lookup(key),library,key) { value=library.print(key) }
    val p=remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val region=remember { RectF() }
    Canvas(modifier) {
        val picture=art?.takeIf{it.key==key} ?: return@Canvas
        val c=drawContext.canvas.nativeCanvas
        val phase=opening()
        fun raise(image:Bitmap,fraction:Float) {
            if(fraction<=0f)return
            val offset=(1f-fraction).pow(3)*size.height
            region.set(0f,offset,size.width,size.height+offset)
            c.drawBitmap(image,null,region,p)
        }
        raise(picture.tickets,(phase*1.75f).coerceIn(0f,1f))
        raise(picture.book,((phase-.31f)/.69f).coerceIn(0f,1f))
    }
}

private fun annualPrint(key:CoverKey):PrintedCover{
    val (year,from,to)=key
    val tickets=Bitmap.createBitmap(630,675,Bitmap.Config.ARGB_8888)
    val book=Bitmap.createBitmap(630,675,Bitmap.Config.ARGB_8888)
    var c=PrintCanvas(tickets).apply {scale(1.5f,1.5f)}
    val p=Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    val random=Random(4159)
    fun ink(color:Long){
        p.shader=null
        p.style=Paint.Style.FILL
        p.color=color.toInt()
    }
    fun fade(a:Float,b:Float,d:Float,e:Float,vararg colors:Long) {
        p.style=Paint.Style.FILL
        p.alpha=255
        p.shader=LinearGradient(a,b,d,e,colors.map{it.toInt()}.toIntArray(),null,Shader.TileMode.CLAMP)
    }
    fun edge(w:Float){
        p.style=Paint.Style.STROKE
        p.strokeWidth=w
    }
    val classic=Typeface.create("serif",Typeface.BOLD)
    val mono=Typeface.create("monospace",Typeface.BOLD)
    fun type(label:String,x:Float,y:Float,size:Float,f:Typeface=mono,spacing:Float=0f){
        p.typeface=f;p.textAlign=Paint.Align.CENTER
        p.letterSpacing=spacing;p.textSize=size
        c.drawText(label,x,y,p)
    }
    fun shadow(w:Float,h:Float,r:Float) {
        ink(0x1102030d)
        for(i in 0..8){
            val outset=i*1.45f
            c.drawRoundRect(-outset,6f-outset,w+outset,h+outset+4f,r+i,r+i,p)
        }
    }
    fun ticket(x:Float,y:Float,angle:Float){
        c.save()
        c.translate(x,y)
        c.rotate(angle)
        shadow(176f,403f,10f)
        fade(0f,0f,175f,360f,0xffffffff,0xffeeeef2,0xfffdfdff)
        c.drawRoundRect(0f,0f,176f,403f,11f,11f,p)
        ink(0xff13181f)
        type("BOARDING PASS",89f,26f,12.6f,mono,.34f)
        c.drawRect(14f,36f,162f,37.75f,p)
        type(from,45f,74f,31f);type(to,132f,74f,31f)
        c.save()
        c.translate(88f,64f);c.rotate(90f);c.scale(.63f,.63f)
        c.drawPath(planePath,p)
        c.restore()
        for(i in 0..24){
            val xx=14f+i*6.08f
            val h=if(i in 10..18)18f else 23f
            for(j in 0..1)if(random.nextFloat()>.27f)c.drawRect(xx+3*j,93f,xx+3*j+random.nextInt(1,4),93f+h,p)
        }
        type("01   ·   $year   ·   12",87f,133f,10f)
        ink(0xff747780)
        for(i in 0..13)c.drawRect(6f+i*12,155f,10f+i*12,157f,p)
        c.drawRect(19f,180f,157f,183f,p)
        c.drawRect(19f,191f,75f,194f,p)
        ink(0xff17171a)
        c.save()
        c.translate(27f,280f);c.rotate(-90f)
        type("FLIGHT LOG",0f,0f,16f,mono,.2f)
        c.restore()
        for(i in 0..8)c.drawRect(40f,235f+i*12f,40f+random.nextInt(64,113),241f+i*12f,p)
        c.restore()
    }
    ticket(5f,102f,-15f);ticket(58f,66f,-8f)
    tickets.prepareToDraw()
    c=PrintCanvas(book).apply {scale(1.5f,1.5f)}
    c.save()
    c.translate(135f,28f);c.rotate(5.7f)
    shadow(272f,389f,18f)
    fade(0f,0f,128f,375f,0xffc6c2bb,0xfff8f1e3,0xffc3bdaf)
    c.drawRoundRect(3f,6f,271f,391f,18f,18f,p)
    fade(0f,0f,247f,396f,0xff151d39,0xff061331,0xff030e29,0xff15264c)
    c.drawRoundRect(0f,0f,273f,387f,17f,17f,p)
    fade(0f,0f,29f,0f,0xff020716,0x28a7aee3,0xaa030716,0x00272c39)
    c.drawRoundRect(1f,2f,31f,384f,7f,7f,p)
    for(i in 0..3600) {
        ink(if(i%2==0)0x10d0e5ff else 0x18000012)
        c.drawCircle(random.nextFloat()*250+12,random.nextFloat()*358+9,random.nextFloat()+.65f,p)
    }
    fun gold(){
        fade(8f,112f,273f,218f,0xffb38740,0xffffe7b7,0xffffdf94,0xffb68b45,0xfff1dfa9)
    }
    gold()
    type("AIRFRAME",143f,36f,12f,classic,.24f)
    type("PASSPORT",144f,80f,40f,classic,.021f)
    type(year.toString(),144f,110f,13f,classic,.4f)
    c.save()
    c.translate(145f,218f)
    ink(0xffc19c58)
    edge(1.3f)
    c.drawCircle(0f,0f,81f,p)
    c.drawCircle(0f,0f,85.5f,p)
    for(i in 0 until 72){
        c.drawLine(0f,-85f,0f,if(i%9==0)-94f else if(i%3==0)-90f else -87f,p)
        c.rotate(5f)
    }
    ink(0xffb78d50)
    edge(1.4f)
    c.drawOval(-37f,-81f,37f,81f,p)
    c.drawOval(-81f,-37f,81f,37f,p)
    c.drawLine(0f,-82f,0f,82f,p)
    c.drawLine(-82f,0f,82f,0f,p)
    c.rotate(-35f)
    ink(0xffedbc75)
    edge(2f)
    c.drawArc(-120f,-38f,120f,38f,156f,200f,false,p)
    c.drawArc(-120f,-38f,120f,38f,0f,155f,false,p)
    gold()
    c.drawCircle(99f,21f,5.4f,p)
    c.drawCircle(-85f,-27f,5f,p)
    c.rotate(68f)
    c.scale(2.36f,2.36f)
    ink(0xff091838)
    edge(3f)
    c.drawPath(planePath,p)
    ink(0xffffdfa0)
    c.drawPath(planePath,p)
    c.restore()
    gold()
    type("TRAVEL  RECORD",144f,337f,12f,classic,.25f)
    edge(2.4f)
    c.drawRoundRect(128f,349f,160f,370f,2.8f,2.8f,p)
    c.drawCircle(144f,359.5f,5.2f,p)
    c.drawLine(128f,359.5f,139f,359.5f,p);c.drawLine(149f,359.5f,160f,359.5f,p)
    c.restore()
    book.prepareToDraw()
    return PrintedCover(key,tickets,book)
}
