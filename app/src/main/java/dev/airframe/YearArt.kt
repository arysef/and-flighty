package dev.airframe

import android.content.Context
import android.graphics.*
import java.util.Locale
import kotlin.math.*
import kotlin.random.Random

internal const val LEAF_W=720
internal const val LEAF_H=1056
internal const val LEAF_RATIO=LEAF_W.toFloat()/LEAF_H

/** One high resolution plate per page, recorded off the UI thread. The same
 * geometry is used for the moving book and the exported image. */
internal class YearArt(
    private val app:Context,private val earth:Earth,private val year:TravelYear,
    val uv:Boolean,private val page:Int,
) {
    private val leaf=year.pages[page]
    private val book=year.book
    private val heat=year.heat
    private val mono=Typeface.create("monospace",Typeface.NORMAL)
    private val face=Typeface.create("sans-serif",Typeface.NORMAL)
    private val tight=Typeface.create("sans-serif-condensed",Typeface.NORMAL)
    private val demi=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    private val bold=Typeface.create("sans-serif-condensed",Typeface.BOLD)
    private val heavy=Typeface.create("sans-serif",Typeface.BOLD)
    private val note=Typeface.create("monospace",Typeface.BOLD)
    private val ink=if(uv)0xfff8fcff else 0xff14202a
    private val blue=if(uv)0xff87f3ff else 0xff213e68
    private val rust=if(uv)0xffffaa63 else 0xffd44d28
    private val grey=if(uv)0xffcdcafa else 0xff696864
    private val land=if(uv)0xff34306f else 0xffd5d4ce
    private val sea=if(uv)0xff191b44 else 0xfff5f4ec
    private val grid=if(uv)0x7c817cc8L else 0x47656e70L
    private val route=if(uv)0xffffcd9d else 0xffce4b2b
    private val gold=if(uv)0xfff6dc7e else 0xffb9742c
    private val p=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply{
        strokeCap=Paint.Cap.ROUND
        strokeJoin=Paint.Join.ROUND
    }
    private lateinit var c:Canvas
    private val seed=year.year*13+page
    private val symbol=planePath

    fun render(width:Int):Bitmap {
        require(width in 180..1728)
        val h=(width/LEAF_RATIO).roundToInt()
        val image=Bitmap.createBitmap(width,h,Bitmap.Config.ARGB_8888)
        c=Canvas(image)
        c.scale(width/720f,h/1056f)
        c.clipPath(Path().apply{addRoundRect(0f,0f,720f,1056f,29f,29f,Path.Direction.CW)})
        paper()
        if(leaf.kind==LeafKind.PASSPORT)passport()
        else {
            heading()
            when(leaf.kind) {
                LeafKind.DEPARTURES->calendar()
                LeafKind.DISTANCE->world()
                LeafKind.AIRPORTS,LeafKind.COUNTRIES,LeafKind.NEW_AIRPORTS,LeafKind.NEW_COUNTRIES->places()
                LeafKind.CARRIER->aircraft()
                LeafKind.HOME->compass()
                LeafKind.AIRLINES->carriers()
                LeafKind.CLOCK->clock()
                LeafKind.LONGEST,LeafKind.SHORTEST->journey()
                LeafKind.MODEL,LeafKind.REPEAT,LeafKind.REUNION->aircraft()
                LeafKind.DELAYS->punctual()
                else->Unit
            }
            if(leaf.percentile!=null)seal(leaf.percentile,566f,176f)
            footer()
        }
        if(year.sample)type("SAMPLE",658f,48f,16f,grey,mono,Paint.Align.RIGHT,101f,.12f)
        edge()
        return image
    }

    private fun fill(color:Long) {
        p.shader=null;p.style=Paint.Style.FILL;p.color=color.toInt()
        p.pathEffect=null;p.letterSpacing=0f
    }
    private fun stroke(color:Long,width:Float){fill(color);p.style=Paint.Style.STROKE;p.strokeWidth=width}
    private fun tint(color:Long,a:Int)=(color and 0xffffffL) or (a.coerceIn(0,255).toLong() shl 24)
    private fun wash(x:Float,y:Float,r:Float,color:Long){
        fill(ink)
        p.shader=RadialGradient(x,y,r,color.toInt(),(color and 0xffffff).toInt(),Shader.TileMode.CLAMP)
        c.drawCircle(x,y,r,p)
    }
    private fun fade(x0:Float,y0:Float,x1:Float,y1:Float,vararg colors:Long){
        fill(ink)
        p.shader=LinearGradient(x0,y0,x1,y1,colors.map{it.toInt()}.toIntArray(),null,Shader.TileMode.CLAMP)
    }
    private fun type(s:String,x:Float,y:Float,size:Float,color:Long,font:Typeface=face,
        align:Paint.Align=Paint.Align.LEFT,maxW:Float=592f,spacing:Float=0f):Float{
        fill(color)
        p.textAlign=align;p.typeface=font;p.textSize=size;p.letterSpacing=spacing
        val measure=p.measureText(s)
        if(measure>maxW)p.textSize*=maxW/measure
        c.drawText(s,x,y,p)
        return p.measureText(s)
    }
    private fun mid(s:String,x:Float,y:Float,size:Float,color:Long,font:Typeface=face,maxW:Float=580f)=
        type(s,x,y,size,color,font,Paint.Align.CENTER,maxW)
    private fun airplane(x:Float,y:Float,degrees:Float,scale:Float,color:Long){
        c.save();c.translate(x,y);c.rotate(degrees);c.scale(scale,scale)
        fill(color);c.drawPath(symbol,p)
        c.restore()
    }
    private fun perforate(at:Float) {
        stroke(tint(grey,120),1.6f)
        p.pathEffect=DashPathEffect(floatArrayOf(3f,9f),0f)
        c.drawLine(36f,at,684f,at,p)
        p.pathEffect=null
    }

    private fun paper(){
        val rng=Random(seed)
        if(uv) {
            fade(20f,30f,490f,1096f,0xff281862,0xff20134d,0xff0b1131,0xff0d0625)
            c.drawPaint(p)
            wash(478f,381f,670f,0x573936e1)
            wash(55f,33f,612f,0x662b6ede)
            wash(565f,122f,494f,0x52aa36d3)
            val specks=FloatArray(1560){i->rng.nextFloat()*if(i%2==0)720f else 1056f}
            stroke(0x54bbbefe,1.65f)
            c.drawPoints(specks,p)
            for(i in 0..28) {
                val x=45+rng.nextFloat()*610f;val y=190+rng.nextFloat()*672f
                val r=rng.nextFloat()*4f+1.5f
                val col=if(i%3==0)gold else blue
                wash(x,y,r*4,tint(col,130))
                stroke(tint(ink,166),.9f);c.drawLine(x-r,y,x+r,y,p);c.drawLine(x,y-r,x,y+r,p)
            }
        } else {
            fade(94f,0f,562f,1024f,0xfff7f5ef,0xfffffef7,0xfff8f6ef,0xfff2f1ec)
            c.drawPaint(p)
            val fibers=FloatArray(15000){i->rng.nextFloat()*if(i%2==0)720f else 1056f}
            stroke(0x142b2731,1.2f);c.drawPoints(fibers,p)
        }
        val path=Path()
        stroke(if(uv)0x1eb39efe else 0x11745c8a,.91f)
        val skew=page*.32
        for(i in -13..50){
            path.rewind()
            for(j in -3..62){
                val x=12f*j
                val y=270f+i*15+sin(x/95.0+skew+i*.09).toFloat()*80+sin(x/34.0-i*.28).toFloat()*30
                if(j== -3)path.moveTo(x,y)else path.lineTo(x,y)
            }
            c.drawPath(path,p)
        }
        type("A  I  R  F  R  A  M  E     /     ${year.year}",55f,48f,17f,grey,mono)
        if(!year.sample)type((page+1).toString().padStart(2,'0'),666f,49f,22f,blue,mono,Paint.Align.RIGHT)
    }
    private fun edge(){
        fade(0f,0f,47f,0f,if(uv)0x83010020 else 0x29272623,0x060c0718,0x00000000)
        c.drawRect(0f,0f,47f,1056f,p)
        fade(659f,0f,720f,0f,0x00ffffff,0x15ffffff,0x19161127)
        c.drawRect(659f,0f,720f,1056f,p)
        stroke(if(uv)0x6996bdff else 0x37bcb4a6,2f)
        c.drawRoundRect(1f,1f,719f,1055f,29f,29f,p)
    }

    private fun heading(){
        type(leaf.label.uppercase(Locale.US),55f,112f,26f,blue,bold,Paint.Align.LEFT,565f,.06f)
        val award=leaf.percentile!=null
        val max=if(award)410f else 606f
        val unit=leaf.unit
        val unitSpace=if(unit.isBlank())0f else if(unit.length<4)71f else min(202f,unit.length*26f)
        val size=if(leaf.value.length<=7)97f else 77f
        val w=type(leaf.value,51f,208f,size,ink,heavy,Paint.Align.LEFT,max-unitSpace,-.05f)
        if(unit.isNotEmpty())type(unit,w+69f,208f,48f,ink,tight,Paint.Align.LEFT,max-w-12f,-.03f)
        if(leaf.detail.isNotEmpty())type(leaf.detail.uppercase(Locale.US),56f,251f,24f,grey,demi,Paint.Align.LEFT,max,.015f)
    }

    private fun footer() {
        val words=leaf.foot.split(" ")
        val lines=mutableListOf<String>()
        var buffer=""
        p.typeface=mono;p.textSize=25f;p.letterSpacing=0f
        for(word in words){
            val line=(buffer+" "+word).trim()
            if(p.measureText(line)>603f && buffer.isNotEmpty()){lines.add(buffer);buffer=word}
            else buffer=line
        }
        if(buffer.isNotEmpty())lines.add(buffer)
        for((i,s)in lines.take(3).withIndex())type(s,55f,882f+i*31f,25f,ink,mono)
        perforate(968f)
        val yearmark=year.year.toString()+"  /  AIRFRAME"
        type(yearmark,56f,1019f,22f,tint(grey,179),mono,Paint.Align.LEFT,410f,.24f)
        val mark=page+1
        for(i in 1..15){
            fill(if(i%3==0)tint(blue,125) else tint(grey,79))
            c.drawRect(505f+i*10f,995f,505f+i*10f+(i*mark%6+2),1023f,p)
        }
    }

    private fun seal(n:Int,x:Float,y:Float) {
        c.save();c.translate(x,y);c.rotate(12f)
        wash(4f,7f,99f,0x55100835)
        fill(0xfbffffff);c.drawCircle(0f,0f,82f,p)
        fade(-53f,-49f,40f,62f,0xfff05a96,0xff9d52d0,0xff706bef,0xff30b7d4)
        c.drawCircle(0f,0f,76f,p)
        val text=Path().apply{addCircle(0f,0f,60f,Path.Direction.CW)}
        fill(0xafffffff)
        p.typeface=mono;p.textSize=11.5f;p.letterSpacing=.094f;p.textAlign=Paint.Align.LEFT
        c.drawTextOnPath("  ${year.year}    FLIGHTY    FLYERS    ✦    ${year.year}    FLIGHTY   ✦   ",text,0f,0f,p)
        mid("TOP",0f,-17f,19f,0xffffffff,note)
        mid("$n%",0f,28f,50f,0xffffffff,heavy,108f)
        fade(58f,38f,41f,60f,0x2affffff,0xfff9f9fb,0xffe3e4ee)
        c.drawPath(Path().apply{moveTo(74f,22f);quadTo(29f,27f,19f,75f);lineTo(74f,22f)},p)
        c.restore()
    }

    private fun medallion(code:String,x:Float,y:Float,r:Float){
        c.save()
        c.clipPath(Path().apply{addCircle(x,y,r,Path.Direction.CW)})
        fill(0xffeeeddf);c.drawCircle(x,y,r,p)
        val flag=PassportFlags.load(app,code)
        if(flag!=null){
            p.isFilterBitmap=true
            c.drawBitmap(flag,null,RectF(x-r,y-r,x+r,y+r),p)
        }else {
            p.textSize=r*3.21f;p.typeface=face;p.textAlign=Paint.Align.CENTER;p.color=Color.WHITE
            c.drawText(countryFlag(code),x,y-(p.ascent()+p.descent())/2,p)
        }
        c.restore()
        stroke(tint(ink,44),1f);c.drawCircle(x,y,r,p)
    }
    private fun rosette(x:Float,y:Float,r:Float,col:Long,turn:Int=7){
        val path=Path()
        for(i in 0 until 19) {
            path.rewind()
            for(j in 0..360) {
                val angle=j*PI/180
                val size=r*(.84+.009*i+.063*cos(angle*turn-i*.24))
                val tx=x+(cos(angle)*size).toFloat()
                val ty=y+(sin(angle)*size).toFloat()
                if(j==0)path.moveTo(tx,ty)else path.lineTo(tx,ty)
            }
            stroke(col,1f);c.drawPath(path,p)
        }
    }

    private fun atlas(y:Float,s:Float,lines:Boolean,ports:Boolean,include:(String)->Boolean={true}) {
        val landForm=Land(earth)
        c.save()
        c.translate(360f,y+19f);c.scale(s,-s*1.06f)
        c.save()
        // Keep the southern landmass if the passenger actually visited it.
        if(heat.airports.none{it.position.lat< -60})c.clipRect(-181f,-60f,181f,90f)
        fill(land)
        val surface=Path(landForm.layers[0]).apply{addPath(landForm.layers[1]);fillType=Path.FillType.EVEN_ODD}
        c.drawPath(surface,p)
        stroke(grid,.61f);c.drawPath(surface,p)
        stroke(tint(grey,66),.45f);c.drawPath(landForm.layers[2],p)
        c.restore()
        if(lines) {
            val grids=HeatArcs(heat,true)
            for(tier in TravelTier.entries) {
                stroke(tint(route,tier.alpha),.63f*tier.width)
                c.drawPath(grids[tier],p)
            }
        }
        if(ports)for(place in heat.airports) {
            if(!include(place.airport.code))continue
            val x=place.position.lon.toFloat();val z=place.position.lat.toFloat()
            val r=place.tier.dot*(if(lines).71f else .99f)
            if(uv && place.count>=5)wash(x,z,10f,tint(gold,155))
            fill(if(uv)0xff57298d else 0xfffcf3e4);c.drawCircle(x,z,r+.85f,p)
            fill(if(uv)gold else rust);c.drawCircle(x,z,r,p)
        }
        c.restore()
    }
    private fun passport(){
        val f=year.first
        if(uv) {
            rosette(347f,264f,191f,0x3147c4ff,9)
            wash(271f,211f,201f,0x4775ffff)
            wash(451f,306f,233f,0x7ee03ebe)
        }
        atlas(257f,1.79f,true,true)
        val codes=year.titles.take(18)
        val step=min(43f,580f/codes.size.coerceAtLeast(1))
        for((i,name) in codes.withIndex())medallion(name,360f+(i-(codes.size-1)*.5f)*step,465f,18f)
        perforate(510f)
        type("${year.year}   FLIGHT PASSPORT",51f,586f,39f,blue,bold,spacing=.014f)
        type("PASSPORT     •     PASS     •     PASAPORTE",55f,622f,20f,grey,tight,spacing=.09f)
        fun stamp(label:String,value:String,x:Float,y:Float,w:Float) {
            type(label,x,y,21f,blue,demi,Paint.Align.LEFT,w,.04f)
            type(value,x-1,y+57,52f,ink,heavy,Paint.Align.LEFT,w,-.035f)
        }
        stamp("FLIGHTS",book.count.toString(),56f,703f,215f)
        stamp("FLIGHT DISTANCE",year.totalDistance+" "+year.unit,303f,703f,354f)
        stamp("FLIGHT TIME",year.flightTime,56f,825f,225f)
        stamp("AIRPORTS",book.airports.size.toString(),303f,825f,174f)
        stamp("AIRLINES",year.airlines.size.toString(),510f,825f,146f)
        perforate(929f)
        val prefix="${year.year}<<"+(year.home?.code?:"AFM")+"<<"+book.count
        val last=(f?.from?.code?:"LOG")+"<<"+(book.recent?.destination?.code?:"END")
        type(prefix.padEnd(33,'<')+"AIRFRAME",54f,981f,22f,ink,note)
        type(last.padEnd(30,'<')+"${book.airports.size}<AIRPORTS",54f,1010f,22f,ink,note)
        if(uv)airplane(607f,580f,42f,2.26f,gold)
    }

    private fun calendar(){
        val monthNames=listOf("JAN","FEB","MAR","APR","MAY","JUN","JUL","AUG","SEP","OCT","NOV","DEC")
        val dates=year.rows.groupingBy{it.travelDate}.eachCount()
        val diamond=Path()
        for(m in 0..11) {
            val start=java.time.LocalDate.of(year.year,m+1,1)
            val x=68f+m%4*154f
            val y=320f+m/4*152f
            val peak=m==year.peakMonth
            type(monthNames[m],x,y,19f,if(peak)rust else blue,note)
            if(year.months[m]!=0)type(year.months[m].toString(),x+117,y,19f,if(peak)rust else grey,mono,Paint.Align.RIGHT)
            for(d in 1..start.lengthOfMonth()){
                val n=d-1+start.dayOfWeek.value%7
                val dx=x+n%7*18f+4;val dy=y+20f+n/7*16.2f
                val visits=dates[start.withDayOfMonth(d)]?:0
                if(visits>0 && uv)wash(dx,dy,17f,tint(gold,193))
                fill(if(visits>0)rust else tint(grey,70))
                if(visits>1){
                    diamond.rewind();diamond.moveTo(dx,dy-8);diamond.lineTo(dx+8,dy)
                    diamond.lineTo(dx,dy+8);diamond.lineTo(dx-8,dy);diamond.close();c.drawPath(diamond,p)
                }else c.drawCircle(dx,dy,if(visits==0)3.55f else 6.12f,p)
            }
        }
        perforate(768f)
        type("DAYS WITH A DEPARTURE",66f,819f,21f,blue,note)
        type(year.distinctDays.toString(),650f,821f,32f,ink,heavy,Paint.Align.RIGHT)
    }

    private fun world(){
        val center=year.home?.pos?:Point(29.0,-64.0)
        val basis=Basis(center.copy(lat=center.lat*.67))
        val radius=203f
        val cx=356f;val cy=539f
        fun projX(v:Vector3)=cx+radius*v.dot(basis.right)
        fun projY(v:Vector3)=cy-radius*v.dot(basis.up)
        if(uv) {
            rosette(cx,cy,222f,0x41be96ff,11)
            wash(394f,346f,139f,0xbbff945a)
            wash(262f,712f,118f,0xa68360ed)
        }
        val circle=Path().apply{addCircle(cx,cy,radius,Path.Direction.CW)}
        fill(sea);c.drawPath(circle,p)
        c.save();c.clipPath(circle)
        val path=Path()
        fun reset(){path.rewind()}
        for(i in -6..6) {
            reset()
            var use=false
            for(j in -35..35) {
                val v=Point(j*2.5,center.lon+i*15.0).vector()
                if(v.dot(basis.forward)<0){use=false;continue}
                if(use)path.lineTo(projX(v),projY(v))else path.moveTo(projX(v),projY(v))
                use=true
            }
            stroke(tint(grey,57),.85f);c.drawPath(path,p)
        }
        for(i in -5..5){
            reset()
            var use=false
            for(j in -75..75){
                val v=Point(i*15.0,center.lon+j*2.4).vector()
                if(v.dot(basis.forward)<0){use=false;continue}
                if(use)path.lineTo(projX(v),projY(v))else path.moveTo(projX(v),projY(v))
                use=true
            }
            stroke(tint(grey,57),.85f);c.drawPath(path,p)
        }
        reset()
        for(shape in earth.paths) {
            if(shape.layer>1)continue
            var visible=false
            for(i in shape.xy.indices step 2) {
                val v=Point(shape.xy[i+1].toDouble(),shape.xy[i].toDouble()).vector()
                if(v.dot(basis.forward)<0f){visible=false;continue}
                if(visible)path.lineTo(projX(v),projY(v))else path.moveTo(projX(v),projY(v))
                visible=true
            }
        }
        stroke(tint(blue,153),1.75f);c.drawPath(path,p)
        for(a in year.heat.airports){
            if(a.normal.dot(basis.forward)<.02f)continue
            fill(tint(blue,180));c.drawCircle(projX(a.normal),projY(a.normal),a.tier.dot,p)
        }
        if(uv) {
            wash(332f,300f,153f,0xeff48736);wash(410f,314f,147f,0xf3fff056)
            wash(488f,347f,122f,0xe84de3ff);wash(276f,722f,124f,0xc3975afc)
            wash(359f,771f,160f,0xeaf58827)
        }
        c.restore()
        stroke(tint(blue,149),2f);c.drawPath(circle,p)
        c.save();c.translate(cx,cy);c.rotate(23f)
        stroke(tint(rust,163),2.5f);c.drawArc(-274f,-73f,274f,73f,158f,226f,false,p)
        stroke(rust,4.7f);c.drawArc(-274f,-73f,274f,73f,7f,166f,false,p)
        fill(rust)
        c.drawCircle(-268f,-14f,9.5f,p);c.drawCircle(267f,16f,9.5f,p)
        airplane(57f,71f,-88f,1.21f,route)
        c.restore()
        mid((book.totalKm/40075.0).decimal(2)+" × EARTH",360f,816f,24f,blue,note)
    }

    private fun places() {
        val airports=leaf.kind==LeafKind.AIRPORTS || leaf.kind==LeafKind.NEW_AIRPORTS
        val fresh=leaf.kind==LeafKind.NEW_AIRPORTS || leaf.kind==LeafKind.NEW_COUNTRIES
        if(uv) {
            rosette(364f,479f,214f,0x5041bfee,9)
            wash(387f,445f,224f,0x779b42e3)
        }
        val locs=when(leaf.kind) {
            LeafKind.NEW_AIRPORTS->year.newPorts
            LeafKind.NEW_COUNTRIES->year.newPlaces
            LeafKind.AIRPORTS->book.airports.map{it.label}
            else->year.titles
        }
        val included=locs.toSet()
        atlas(454f,1.79f,false,true){code->
            !fresh || if(airports)code in included else year.ports[code]?.country in included
        }
        val n=min(locs.size,8)
        val step=min(82f,608f/n.coerceAtLeast(1))
        for(i in 0 until n){
            val code=locs[i]
            val cc=if(airports)year.ports[code]?.country.orEmpty() else code
            val x=360f+step*(i-(n-1)*.5f)
            if(cc.length==2)medallion(cc,x,725f,26f)
            mid(code,x,784f,24f,blue,mono,73f)
            if(!fresh && code in (if(airports)year.newPorts else year.newPlaces)) {
                fill(rust);c.drawCircle(x,807f,3.8f,p)
            }
        }
    }

    private fun compass() {
        val h=year.home?:return
        val base=h.pos?.let{Basis(it)}?:return
        val cx=355f;val cy=549f
        if(uv){
            rosette(cx,cy,224f,0x5868a8ff,12)
            wash(cx,cy,240f,0x813429a9)
        }
        c.save();c.translate(cx,cy)
        stroke(grid,1.3f)
        for(r in 1..4)c.drawCircle(0f,0f,r*49f,p)
        for(i in 0..119){
            val major=i%10==0
            stroke(if(major)blue else grid,if(major)1.8f else 1.3f)
            c.drawLine(0f,-211f,0f,if(major)-198f else -207f,p)
            c.rotate(3f)
        }
        for((i,label) in listOf("N","E","S","W").withIndex()){
            val angle=i*PI/2
            mid(label,231f*sin(angle).toFloat(),8f-231f*cos(angle).toFloat(),22f,blue,note)
        }
        val busy=mutableListOf<RectF>(RectF(-20f,-249f,20f,-218f),RectF(-24f,211f,24f,249f),
            RectF(-246f,-14f,-205f,14f),RectF(207f,-14f,249f,14f))
        val points=year.homeRoutes.mapNotNull {grp->
            val v=year.ports[grp.label]?.pos?.vector()?:return@mapNotNull null
            val heading=atan2(v.dot(base.right),v.dot(base.up))
            Pair(grp,heading)
        }
        val high=points.firstOrNull()?.first?.value?.toFloat()?.coerceAtLeast(1f)?:1f
        for((g,angle)in points.asReversed()){
            c.save();c.rotate(Math.toDegrees(angle.toDouble()).toFloat())
            val strength=(g.value.toFloat()/high).pow(.6f)
            val len=79+strength*110f
            val width=3.7f+strength*18
            val shape=Path().apply{
                moveTo(-2.4f,-29f);lineTo(-width*.5f,-len);lineTo(width*.5f,-len);lineTo(2.4f,-29f);close()
            }
            fade(0f,-24f,0f,-len,tint(rust,127),if(uv)gold else rust)
            c.drawPath(shape,p);c.restore()
        }
        for((g,angle) in points.take(16)) {
            val x=251*sin(angle);val y= -250*cos(angle)
            val rect=RectF(x-26,y-18,x+26,y+18)
            if(busy.none{RectF.intersects(it,rect)}){
                mid(g.label,x,y+7f,22f,ink,note,63f);busy.add(rect)
            }
        }
        fill(blue);c.drawCircle(0f,0f,34f,p)
        mid(h.code,0f,7f,21f,sea,note,55f)
        c.restore()
    }

    private fun carrierIcon(code:String):Bitmap?=tailResource(code)?.let{BitmapFactory.decodeResource(app.resources,it)}
    private fun carriers(){
        val leaders=year.airlines.take(6)
        val top=leaders.first().value.coerceAtLeast(1.0)
        val pitch=min(124f,495f/leaders.size)
        val first=554f-pitch*(leaders.size-1)*.5f
        if(uv)rosette(486f,546f,219f,0x2d90a4fa,7)
        for((i,entry)in leaders.withIndex()){
            val y=first+i*pitch
            val count=entry.flights.size
            val logo=carrierIcon(entry.head.carrier)
            if(logo!=null) {
                fill(ink);c.drawBitmap(logo,null,RectF(54f,y-32f,115f,y+29f),p)
            }else airplane(83f,y-1f,40f,1.39f,blue)
            type(entry.label,134f,y,27f,ink,demi,Paint.Align.LEFT,413f)
            type(count.toString(),646f,y+4f,32f,blue,bold,Paint.Align.RIGHT)
            fill(tint(grey,57))
            c.drawRoundRect(133f,y+14f,649f,y+25f,8f,8f,p)
            fade(133f,0f,650f,0f,rust,gold)
            c.drawRoundRect(133f,y+14f,133f+(516*count/top).toFloat(),y+25f,8f,8f,p)
        }
    }
    private fun clock(){
        val cx=360f;val cy=489f
        if(uv)rosette(cx,cy,183f,0x62fc99fb,12)
        c.save();c.translate(cx,cy)
        stroke(grid,1.2f);c.drawCircle(0f,0f,187f,p)
        for(i in 0 until 60) {
            stroke(if(i%5==0)blue else grid,if(i%5==0)2.6f else 1.7f)
            c.drawLine(0f,-183f,0f,if(i%5==0)-170f else -177f,p)
            c.rotate(6f)
        }
        val air=book.airborne.sum()
        val ground=book.taxi.sum()
        val cycle=air+ground
        val total=if(cycle>0L)air*360f/cycle else 0f
        if(cycle>0L){
            stroke(tint(blue,200),15f)
            c.drawArc(-149f,-149f,149f,149f,-90f,max(0f,total-3f),false,p)
            if(ground>0){
                stroke(rust,15f);c.drawArc(-149f,-149f,149f,149f,total-90f,max(0f,357f-total),false,p)
            }
        }
        mid((book.stats.minutes/1440.0).decimal(1),0f,12f,82f,ink,bold,237f)
        mid("DAYS",0f,55f,24f,blue,mono)
        c.restore()
        for((i,item) in listOf("AIRBORNE" to air,"TAXIING" to ground).withIndex()){
            val x=206f+i*305
            mid(item.first,x,755f,22f,if(i==0)blue else rust,note)
            mid(if(item.second==0L)"—" else duration(item.second),x,804f,38f,ink,bold,275f)
        }
    }

    private fun journey(){
        val f=leaf.trip?:return
        if(uv)rosette(360f,507f,201f,0x448259f9,9)
        val path=Path().apply{moveTo(95f,590f);cubicTo(212f,308f,508f,308f,625f,590f)}
        val length=PathMeasure(path,false)
        stroke(rust,3.2f);c.drawPath(path,p)
        val origin=FloatArray(2)
        for(i in 1..11) {
            length.getPosTan(length.length*i/12,origin,null)
            fill(rust);c.drawCircle(origin[0],origin[1],3.8f,p)
        }
        if(uv)wash(360f,378f,136f,0xaaa850fb)
        airplane(360f,378f,83f,2.4f,blue)
        for((i,port) in listOf(f.from,f.destination).withIndex()){
            val x=95f+530f*i
            fill(rust);c.drawCircle(x,590f,14f,p)
            fill(sea);c.drawCircle(x,590f,5f,p)
            val textX=145f+429f*i
            mid(port.code,textX,690f,62f,ink,bold)
            if(port.country.length==2)medallion(port.country,textX,750f,26f)
        }
        type("ROUTE",360f,658f,20f,grey,mono,Paint.Align.CENTER,137f,.06f)
    }

    private fun aircraft(){
        val f=leaf.trip?:return
        if(uv) {
            rosette(348f,531f,198f,0x3856bfff,9)
            wash(173f,483f,198f,0x7b2c9ceb);wash(495f,550f,207f,0x85a035e9)
        }
        mid("${f.from.code}    →    ${f.destination.code}",360f,365f,35f,blue,note)
        val art=aircraftPicture(f,carrierIcon(f.carrier))
        c.fitAircraft(art,RectF(39f,405f,681f,615f))
        perforate(675f)
        val details=listOf(f.typeName,f.equipment.tail,f.ageMonths?.let{ageString(it)}.orEmpty())
            .filter{it.isNotBlank()}.take(3)
        mid(details.joinToString("  ·  "),360f,748f,28f,ink,demi)
        mid(f.from.format(f.originalStart,"MMMM d, yyyy"),360f,793f,22f,grey,mono)
    }

    private fun punctual(){
        val good=book.arrivals.count{(it.arrivalDelta?:0)<15}
        val goodDots=(100.0*good/book.arrivals.size).roundToInt()
        if(uv)rosette(360f,510f,185f,0x6046baff,10)
        for(i in 0..99){
            val x=160f+i%10*44f;val y=326f+i/10*43f
            if(uv && i>=goodDots)wash(x,y,25f,tint(rust,161))
            airplane(x,y,36f,.9f,if(i<goodDots)blue else rust)
        }
        mid("${book.arrivals.size-good} ARRIVED 15 MIN OR MORE LATE",360f,804f,22f,rust,note)
    }

    /** Monochrome postmark. It has no backing so the same glyphs work on
     * a photograph, an empty PNG and the built-in paper backgrounds. */
    fun cutout(width:Int,white:Boolean,award:Boolean):Bitmap {
        require(width in 180..1728)
        val image=Bitmap.createBitmap(width,width,Bitmap.Config.ARGB_8888)
        c=Canvas(image)
        c.scale(width/720f,width/720f)
        if(award) {
            val percentile=requireNotNull(leaf.percentile)
            c.translate(360f,360f);c.scale(4f,4f)
            seal(percentile,0f,0f)
            return image
        }
        val color=if(white)0xffffffff else 0xff111d39
        stroke(color,10f);c.drawCircle(360f,360f,341f,p)
        stroke(color,2.5f);c.drawCircle(360f,360f,327f,p)
        stroke(color,5f);c.drawCircle(360f,360f,255f,p)
        for(i in 0 until 72) {
            c.save();c.rotate(5f*i,360f,360f)
            stroke(color,if(i%3==0)4f else 2.3f)
            c.drawLine(360f,38f,360f,if(i%3==0)47f else 41f,p)
            c.restore()
        }
        fun curved(s:String,up:Boolean) {
            val ring=Path()
            val r=if(up)271f else 301f
            val rect=RectF(360f-r,360f-r,360f+r,360f+r)
            ring.addArc(rect,180f,if(up)180f else -180f)
            fill(color);p.typeface=note;p.textSize=40f;p.textAlign=Paint.Align.LEFT;p.letterSpacing=.14f
            var w=p.measureText(s)
            if(w>689f){p.textSize*=689f/w;w=p.measureText(s)}
            c.drawTextOnPath(s,ring,(PI.toFloat()*r-w)*.5f,0f,p)
        }
        val cover=leaf.kind==LeafKind.PASSPORT
        val metric=if(cover)year.totalDistance else leaf.value
        val units=if(cover)year.unit else leaf.unit
        val top=when(leaf.kind){
            LeafKind.DISTANCE->"FLIGHT DISTANCE"
            LeafKind.DEPARTURES->"DEPARTURES"
            LeafKind.AIRPORTS->"AIRPORTS"
            LeafKind.AIRLINES->"AIRLINES"
            else->leaf.label.uppercase(Locale.US)
        }
        curved(top,true)
        curved((if(year.sample)"SAMPLE" else "AIRFRAME")+"   ✦   "+year.year,false)
        for(x in listOf(70f,650f)){
            fill(color);c.drawCircle(x,360f,9f,p)
        }
        airplane(360f,205f,90f,3.25f,color)
        val size=if(metric.length<=4)139f else if(metric.length<=7)111f else 83f
        val baseline=if(units.isBlank())387f else 361f
        mid(metric,360f,baseline,size,color,heavy,453f)
        if(units.isNotBlank())mid(units.uppercase(Locale.US),360f,433f,55f,color,bold,389f)
        val bottom=when {
            cover->leaf.detail+"  ·  "+year.flightTime
            leaf.trip!=null->leaf.trip.from.code+"  →  "+leaf.trip.destination.code
            leaf.kind==LeafKind.CLOCK->"GATE TO GATE"
            leaf.kind in listOf(LeafKind.HOME,LeafKind.DELAYS)->leaf.detail
            else->year.book.count.toString()+(if(year.book.count==1)" FLIGHT" else " FLIGHTS")
        }
        stroke(color,3f);c.drawLine(210f,465f,510f,465f,p)
        mid(bottom.uppercase(Locale.US),360f,513f,29f,color,note,336f)
        return image
    }
}
