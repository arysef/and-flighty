package dev.airframe

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlin.math.*

/** Geography is built once per report, off the UI thread. The printed
 * page and its interactive close-up share the projection and route paths.
 * Only mark widths and the label layout depend on magnification. */
internal class PassportPlot(earth:Earth,flights:List<Flight>) {
    private data class Stop(val x:Float,val y:Float,val code:String,val radius:Float)
    private val stops:List<Stop>
    private val dense:Boolean
    private val land=Path().apply{fillType=Path.FillType.EVEN_ODD}
    private val curves=Array(TravelTier.entries.size){Path()}
    private val w=PassportProjection.WIDTH
    private val h=PassportProjection.HEIGHT
    val page:PassportProjection
    private val violet=LinearGradient(0f,44f,130f,h,0xff7209fa.toInt(),0xff5800e6.toInt(),Shader.TileMode.CLAMP)
    private val iridescent=LinearGradient(30f,24f,996f,360f,intArrayOf(0xff6e56ac.toInt(),
        0xffa26cbe.toInt(),0xff537ea8.toInt(),0xff947bd2.toInt()),null,Shader.TileMode.CLAMP)
    private val font=Typeface.create("sans-serif-medium",Typeface.NORMAL)

    init {
        val heat=PassportHeat(flights)
        val antarctic=heat.airports.any{it.position.lat< -57.0}
        page=PassportProjection(antarctic)
        dense=heat.routes.size>200
        for(shape in earth.paths) {
            if(shape.layer>1)continue
            val ring=shape.xy
            if(!antarctic && (1 until ring.size step 2).all{ring[it]< -59f})continue
            for(i in ring.indices step 2) {
                val x=page.x(ring[i].toDouble())
                val y=page.y(ring[i+1].toDouble())
                if(i==0)land.moveTo(x,y) else land.lineTo(x,y)
            }
            land.close()
        }
        for(route in heat.routes) {
            val path=curves[route.tier.ordinal]
            val row=route.row
            val from=row.from.pos?:continue
            val to=row.destination.pos?:continue
            page.stroke(from,to){start,x,y-> if(start)path.moveTo(x,y) else path.lineTo(x,y)}
        }
        val crowd=if(heat.airports.size>160).74f else 1f
        stops=heat.airports.map{airport->
            Stop(page.x(airport.position.lon),page.y(airport.position.lat),airport.airport.code,
                (4.95f+airport.tier.dot)*crowd)
        }
    }

    fun picture(daylight:Boolean=false,foil:Boolean=false):Picture {
        val world=Picture()
        val c=world.beginRecording(w.toInt(),h.toInt())
        try { draw(c,Paint(Paint.ANTI_ALIAS_FLAG),PassportViewport(),daylight,foil) }
        finally { world.endRecording() }
        return world
    }

    fun draw(c:android.graphics.Canvas,p:Paint,view:PassportViewport,daylight:Boolean=false,foil:Boolean=false) {
        val zoom=view.zoom
        val save=c.save()
        c.clipRect(0f,0f,w,h)
        c.translate(w*view.left,h*view.top)
        c.scale(zoom,zoom)
        p.strokeCap=Paint.Cap.ROUND
        p.strokeJoin=Paint.Join.ROUND
        p.style=Paint.Style.FILL
        p.color=if(daylight)0xff527db9.toInt() else Color.WHITE
        p.shader=when{foil->iridescent;daylight->null;else->violet}
        c.drawPath(land,p)
        p.shader=null
        // At higher magnification keep the arcs fine enough that two
        // airports in a metropolitan area can separate.
        val pen=zoom.pow(-.79f)
        p.style=Paint.Style.STROKE
        for(tier in TravelTier.entries) {
            val path=curves[tier.ordinal]
            if(path.isEmpty)continue
            val width=(1.14f+tier.width*1.24f)*(if(dense).75f else 1f)*pen
            p.color=0x197e81fe
            p.strokeWidth=width+6.8f*pen
            c.drawPath(path,p)
            p.color=0x35c6aaff
            p.strokeWidth=width+2.7f*pen
            c.drawPath(path,p)
            p.strokeWidth=width
            p.color=Color.argb((tier.alpha-23).coerceAtLeast(0),249,237,255)
            c.drawPath(path,p)
        }
        p.style=Paint.Style.FILL
        for(port in stops) {
            val r=port.radius*pen
            p.color=0x4a260863
            c.drawCircle(port.x,port.y,r+2.2f*pen,p)
            p.color=0xfffff7fc.toInt()
            c.drawCircle(port.x,port.y,r,p)
            p.color=if(foil)0xffc7d7ff.toInt() else 0xffffa51c.toInt()
            c.drawCircle(port.x,port.y,r*.66f,p)
        }
        if(zoom>1.65f)labels(c,p,view,pen)
        c.restoreToCount(save)
    }

    private fun labels(c:android.graphics.Canvas,p:Paint,view:PassportViewport,pen:Float) {
        val inv=1f/view.zoom
        val left=-view.left*w*inv
        val top=-view.top*h*inv
        val right=left+w*inv
        val bottom=top+h*inv
        val nearby=stops.filter{it.x in left..right && it.y in top..bottom}
        val used=ArrayList<RectF>(nearby.size+16)
        for(stop in nearby){
            val fringe=stop.radius*pen+3f*inv
            used.add(RectF(stop.x-fringe,stop.y-fringe,stop.x+fringe,stop.y+fringe))
        }
        val margin=14f*inv
        val area=RectF(left+margin,top+margin,right-margin,bottom-margin)
        used.add(RectF(right-145f*inv,top,right,top+125f*inv))
        p.typeface=font
        p.textSize=31f*inv
        p.textAlign=Paint.Align.CENTER
        val candidate=RectF()
        val alpha=mapFade((view.zoom-1.65f)/.52f)
        var printed=0
        for(i in nearby.indices.reversed()) {
            val port=nearby[i]
            if(port.code.isBlank())continue
            val dx=p.measureText(port.code)*.5f+7*inv
            val dy=17*inv
            val offset=port.radius*pen+7*inv
            for(side in 0..3) {
                val x=when(side){0->port.x+offset+dx;1->port.x-offset-dx;else->port.x}
                val y=when(side){2->port.y+offset+dy;3->port.y-offset-dy;else->port.y}
                candidate.set(x-dx,y-dy,x+dx,y+dy)
                if(!area.contains(candidate) || used.any{RectF.intersects(it,candidate)})continue
                used.add(RectF(candidate))
                val baseline=y+.36f*p.textSize
                p.style=Paint.Style.STROKE
                p.strokeWidth=6f*inv
                p.color=Color.argb((215*alpha).toInt(),35,7,95)
                c.drawText(port.code,x,baseline,p)
                p.style=Paint.Style.FILL
                p.color=Color.argb((250*alpha).toInt(),255,250,255)
                c.drawText(port.code,x,baseline,p)
                printed++
                break
            }
            if(printed>=15)break
        }
    }
}

internal fun passportPicture(earth:Earth,flights:List<Flight>,daylight:Boolean=false,foil:Boolean=false)=
    PassportPlot(earth,flights).picture(daylight,foil)

@Composable internal fun PassportMap(book:LogBook,modifier:Modifier=Modifier,foil:Boolean=false,
    print:PrintedPassport?=null,camera:PassportCamera?=null) {
    val earth=nav.repo.map
    val paint=remember{Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)}
    val map=if(print!=null)null else key(book,foil) {
        produceState<Picture?>(null,book,foil) {
            value=withContext(Dispatchers.Default){passportPicture(earth,book.flights,foil=foil)}
        }.value
    }
    Canvas(modifier.aspectRatio(PassportProjection.WIDTH/PassportProjection.HEIGHT).semantics {
        contentDescription="Passport map, ${book.stats.airports.size} airports, ${book.countries.size} countries"
    }) {
        val c=drawContext.canvas.nativeCanvas
        val rect=RectF(0f,0f,size.width,size.height)
        val view=camera?.view?:PassportViewport()
        if(print!=null && view.zoom<=1f)c.drawBitmap(print.map,null,rect,paint)
        else{
            val save=c.save()
            c.scale(size.width/PassportProjection.WIDTH,size.height/PassportProjection.HEIGHT)
            if(print!=null)print.plot.draw(c,paint,view)
            else map?.let{
                c.translate(view.left*PassportProjection.WIDTH,view.top*PassportProjection.HEIGHT)
                c.scale(view.zoom,view.zoom)
                c.drawPicture(it)
            }
            c.restoreToCount(save)
            paint.color=Color.WHITE
        }
    }
}

internal fun cleanReports(context:Context) {
    val deadline=System.currentTimeMillis()-DAY
    File(context.cacheDir,"share-reports").listFiles()?.filter { it.isFile && it.lastModified()<deadline }
        ?.forEach{ it.delete() }
}

/** The chooser only receives the rendered aggregate image. Never include booking or account data. */
internal fun shareBitmap(context:Context,earth:Earth,book:LogBook,type:ReportType,metric:Boolean,sample:Boolean):Bitmap {
    val result=Bitmap.createBitmap(1080,1350,Bitmap.Config.ARGB_8888)
    val c=Canvas(result)
    val p=Paint(Paint.ANTI_ALIAS_FLAG)
    val aircraft=type==ReportType.AIRCRAFT
    val delays=type==ReportType.DELAYS
    val colors=when {
        aircraft -> intArrayOf(0xffdcdbff.toInt(),0xffb7e1ff.toInt(),0xff86b7ef.toInt())
        delays -> intArrayOf(0xffab171b.toInt(),0xff690e17.toInt(),0xff350813.toInt())
        else -> intArrayOf(0xff210253.toInt(),0xff190445.toInt(),0xff0d2c6e.toInt())
    }
    p.shader=LinearGradient(0f,0f,690f,1350f,colors,null,Shader.TileMode.CLAMP)
    c.drawRect(0f,0f,1080f,1350f,p)
    p.shader=null
    val dark=if(aircraft) 0xff082e59.toInt() else Color.WHITE
    fun title(s:String,x:Float,y:Float,size:Float,bold:Boolean=false,opacity:Int=255,maxWidth:Float=971f) {
        p.color=dark;p.alpha=opacity
        p.textSize=size
        p.typeface=Typeface.create("sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL)
        if(p.measureText(s)>maxWidth)p.textSize*=maxWidth/p.measureText(s)
        c.drawText(s,x,y,p)
    }
    title("AIRFRAME    /    "+book.range.uppercase(),56f,86f,34f,true,206)
    title(type.title,55f,185f,79f,true)
    val items=when(type) {
        ReportType.AIRCRAFT -> {
            val f=book.favorite
            if(f!=null){
                val tail=tailResource(f.carrier)?.let {BitmapFactory.decodeResource(context.resources,it)}
                c.fitAircraft(aircraftPicture(f,tail),RectF(41f,233f,1043f,544f))
                title(f.typeName,55f,632f,78f,true)
            }
            listOf("AIRCRAFT TYPES" to book.aircraft.size.toString(),"TOP TYPE" to (f?.typeCode ?: "—"),
                "DISTINCT TAILS" to book.tails.size.toString(),"MEDIAN AGE" to ageString(book.medianAge))
        }
        ReportType.DELAYS -> {
            title(if(book.arrivals.isEmpty()) "—" else book.delayed.size.percentOf(book.arrivals.size),55f,515f,296f,true)
            title("of recorded arrivals were late",65f,606f,51f)
            listOf("LATE FLIGHTS" to book.delayed.size.toString(),"TIME LOST" to duration(book.stats.delayMinutes*MINUTE),
                "WORST DELAY" to (book.worst?.arrivalDelta?.let{duration(it*MINUTE)} ?: "—"),
                "AVERAGE WHEN LATE" to duration(book.averageDelay*MINUTE))
        }
        else -> {
            c.drawPicture(passportPicture(earth,book.flights),RectF(75f,194f,1005f,697f))
            listOf("FLIGHTS" to book.count.usNumber(),"DISTANCE" to distanceText(book.totalKm,metric),
                "FLIGHT TIME" to gateTimeText(book.stats.minutes),"COUNTRIES" to book.countries.size.toString(),
                "AIRPORTS" to book.airports.size.toString(),"AIRLINES" to book.stats.airlines.size.toString())
        }
    }
    for((i,pair) in items.withIndex()) {
        val x=if(i%2==0)56f else 533f
        val y=748f+164f*(i/2)
        title(pair.first,x,y,28f,true,180)
        title(pair.second,x,y+85,74f,true,maxWidth=482f)
    }
    p.color=dark;p.alpha=80
    c.drawLine(56f,1200f,1024f,1200f,p)
    title(if(sample)"SAMPLE TRIPS" else "MY FLIGHTS",56f,1286f,31f,true,202)
    return result
}

@Composable internal fun rememberReportShare(book:LogBook,type:ReportType):()->Unit {
    val n=nav
    val context=LocalContext.current
    val metric=prefs.kilometers
    val sample=prefs.sample
    val scope=rememberCoroutineScope()
    var rendering by remember {mutableStateOf(false)}
    return {
        if(!rendering) scope.launch {
            rendering=true
            try {
                val uri=withContext(Dispatchers.IO) {
                    val bitmap=shareBitmap(context,n.repo.map,book,type,metric,sample)
                    val dir=File(context.cacheDir,"share-reports").apply { mkdirs() }
                    cleanReports(context)
                    val file=File(dir,"Airframe-${UUID.randomUUID()}.png")
                    try{ file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) } }
                    finally { bitmap.recycle() }
                    FileProvider.getUriForFile(context,context.packageName+".exports",file)
                }
                val send=Intent(Intent.ACTION_SEND).apply {
                    setType("image/png")
                    putExtra(Intent.EXTRA_STREAM,uri)
                    clipData=ClipData.newUri(context.contentResolver,type.title,uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send,type.title))
            } catch(e:CancellationException){throw e}
            catch(_:Exception){n.message("Couldn’t prepare the report. Try again.")}
            finally{rendering=false}
        }
    }
}
