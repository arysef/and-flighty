package dev.airframe

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*
import kotlinx.coroutines.*


import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import android.graphics.Paint as NativePaint
import android.graphics.Path as NativePath

private val dye = listOf(Color(0xffffa1be), Color(0xffecc0f5), Color(0xff9bd6fd),
    Color(0xff72f3ed), Color(0xffb694fb), Color(0xffffa3cd))
private val clearInk=Color(0xffc6bcf6)

/** Keep the country list as a single spoken label, even when the stamps overlap. */
@Composable internal fun FlagMedallions(book:LogBook,small:Boolean=false,print:PrintedPassport?=null) {
    val places=remember(book){book.countries.map{it.label}}
    if(places.isEmpty())return
    val app=LocalContext.current.applicationContext
    val flags=print?.flags ?: produceState<Map<String,android.graphics.Bitmap>?>(null,places,app){
        value=withContext(Dispatchers.IO) {
            places.mapNotNull{code->PassportFlags.load(app,code)?.let{code to it}}.toMap()
        }
    }.value
    val names=remember(places){places.joinToString(", "){it.countryName()}}
    val d=if(small)17.dp else 23.dp
    val paint=remember{NativePaint(NativePaint.ANTI_ALIAS_FLAG or NativePaint.FILTER_BITMAP_FLAG).apply{textAlign=NativePaint.Align.CENTER}}
    val bounds=remember{android.graphics.RectF()}
    val circle=remember{NativePath()}
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=15.dp),
        contentAlignment=Alignment.Center){
        val pitch=if(places.size<=1)d else minOf(d*.88f,maxOf(d*.62f,(maxWidth-d)/(places.size-1)))
        val length=d+pitch*(places.size-1)
        Box(Modifier.widthIn(max=maxWidth).horizontalScroll(rememberScrollState())){
            Canvas(Modifier.size(length,d).semantics {contentDescription=names}){
                val c=drawContext.canvas.nativeCanvas
                val size=d.toPx()
                val r=size/2
                val edge=.68.dp.toPx()
                val step=pitch.toPx()
                for((i,code) in places.withIndex()){
                    val x=r+i*step
                    circle.rewind()
                    circle.addCircle(x,r,r-edge,NativePath.Direction.CW)
                    c.save()
                    c.clipPath(circle)
                    val stamp=flags?.get(code)
                    paint.color=android.graphics.Color.WHITE
                    if(stamp!=null){
                        bounds.set(x-r,0f,x+r,size)
                        c.drawBitmap(stamp,null,bounds,paint)
                    }else if(flags!=null){
                        paint.textSize=size*1.57f
                        c.drawText(countryFlag(code),x,r-(paint.ascent()+paint.descent())*.5f,paint)
                    }else {
                        paint.alpha=50
                        c.drawCircle(x,r,r,paint)
                    }
                    c.restore()
                    drawCircle(Color(0xff230650),r-edge*.75f,Offset(x,r),style=Stroke(1.45f*edge))
                }
            }
        }
    }
}

@Composable internal fun PassportRibbon(book:LogBook,small:Boolean=false){
    val home=book.homeCode.orEmpty()
    val title=remember(home){listOf("✈","✈","✈","⊙",home,"✈","✈","✈","✈","✈","✈","✈","✈","✈","⊙",home,"✈","✈","✈","✈","✈","✈","✈").joinToString(" ")}
    BasicText(title,Modifier.fillMaxWidth().clearAndSetSemantics{}.padding(top=if(small)0.dp else 11.dp,
        bottom=if(small)4.dp else 8.dp,start=5.dp,end=5.dp),
        maxLines=1,softWrap=false,style=TextStyle(brush=Brush.linearGradient(dye),fontWeight=FontWeight.Bold,
            fontFamily=FontFamily.Monospace,textAlign=TextAlign.Center),
        autoSize=TextAutoSize.StepBased(7.sp,if(small)10.sp else 13.sp,.5.sp))
}

@Composable internal fun TravelMark(book:LogBook,small:Boolean=false) {
    val cloud=state.library.cloud
    val zone=ZoneId.systemDefault()
    val day=Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val mark=remember(book,cloud,day,zone){book.identity(cloud,day,zone)}
    val size=if(small) 9 else 11
    Box(Modifier.fillMaxWidth().padding(horizontal=if(small)1.dp else 10.dp).clearAndSetSemantics{contentDescription=mark.spoken}){
        Canvas(Modifier.matchParentSize()){
            val step=6.dp.toPx()
            val w=this.size.width
            val h=this.size.height*.45f
            val track=Brush.linearGradient(dye.map{it.copy(.39f)})
            for(i in 0..7){
                val s=step*(i+1)*.72f
                for(side in listOf(1,-1)){
                    val base=if(side==1)0f else w
                    drawLine(track,Offset(base+s*side,0f),Offset(base+(s+step)*side,h),.8.dp.toPx())
                    drawLine(track,Offset(base+s*side,2*h),Offset(base+(s+step)*side,h),.8.dp.toPx())
                }
            }
            drawLine(track,Offset(0f,h*.82f),Offset(w,h*.82f),.8.dp.toPx())
        }
        val ink=if(small)clearInk.copy(.86f) else Color(0xffc8beec)
        Column(Modifier.fillMaxWidth().padding(vertical=4.dp)){
            val lines=listOf(mark.stamp,mark.issue)
            for(line in lines)BasicText(line,Modifier.fillMaxWidth(),maxLines=1,softWrap=false,
                style=TextStyle(fontFamily=FontFamily.Monospace,color=ink,textAlign=TextAlign.Center),
                autoSize=TextAutoSize.StepBased(6.sp,size.sp,.5.sp))
        }
    }
}

@Composable internal fun FoilSeal(side:Int=36) {
    val colors=remember {listOf(Color(0xffb29cdd),Color(0xfff1bdc2),Color(0xffecffe9),Color(0xffdaf9ff),
        Color(0xffbab5e0),Color(0xfffbccd6),Color(0xffdcfeff),Color(0xffb29cdd))}
    Box(Modifier.size(side.dp).clip(RoundedCornerShape((side*.213f).dp))
        .background(Brush.sweepGradient(colors)).border(.8.dp,Color.White.copy(.38f),RoundedCornerShape((side*.213f).dp)),
        contentAlignment=Alignment.Center){
        Canvas(Modifier.fillMaxSize()){
            val w=size.width
            for(i in -14..22)drawLine(Color.White.copy(.21f),Offset(i*w/12f,0f),Offset(i*w/12f-w,w),.4.dp.toPx())
        }
        Icon(Icons.Rounded.Flight,null,Modifier.size((side*.61f).dp).rotate(41f),tint=Color.White)
    }
}
