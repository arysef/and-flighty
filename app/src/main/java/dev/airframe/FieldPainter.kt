package dev.airframe

import android.graphics.*
import kotlin.math.*

internal fun Terminal.center():WorldPoint? {
    val points=if(walls.isNotEmpty())walls else gates.map{it.position}
    if(points.isEmpty())return null
    return WorldPoint((points.minOf{it.x}+points.maxOf{it.x})*.5,(points.minOf{it.y}+points.maxOf{it.y})*.5)
}
internal fun Terminal.shortName()=when {
    name.startsWith("Terminal Gates ",ignoreCase=true)->name.substringAfter(' ')
    else->name.replace("Terminal ","T",ignoreCase=true)
}

internal data class FieldCamera(val x:Double,val y:Double,val span:Double) {
    val center get()=WorldPoint(x,y)
}
internal fun FieldLayout.camera(terminal:String,gate:String):FieldCamera {
    val match=findGate(terminal,gate)
    if(match!=null)return FieldCamera(match.gate.position.x,match.gate.position.y,649.0)
    stand(terminal,gate)?.let { s ->
        return FieldCamera(s.nose.x,s.nose.y,675.0)
    }
    val t=terminal(terminal)
    val pos=t?.center()
    if(pos!=null){
        val extent=t.walls.maxOfOrNull{max(abs(it.x-pos.x),abs(it.y-pos.y))} ?: 500.0
        return FieldCamera(pos.x,pos.y,(extent*2.7).coerceIn(630.0,4300.0))
    }
    val xx=allPoints.maxOfOrNull{it.x} ?: 0.0
    val yy=allPoints.maxOfOrNull{it.y} ?: 0.0
    val minx=allPoints.minOfOrNull{it.x} ?: 0.0
    val miny=allPoints.minOfOrNull{it.y} ?: 0.0
    return FieldCamera((xx+minx)/2,(yy+miny)/2,
        (if(allPoints.isEmpty())radius*2 else max(xx-minx,yy-miny)*1.18).coerceIn(1300.0,40000.0))
}

private fun List<WorldPoint>.path():Path=Path().also {p->
    forEachIndexed{i,q->if(i==0)p.moveTo(q.x.toFloat(),-q.y.toFloat()) else p.lineTo(q.x.toFloat(),-q.y.toFloat())}
    p.close()
}

/** Speech and taps refer to visible objects. Exclude controls, attribution
 * and the status bar from the same label placement pass as traffic and gates. */
internal class FieldOverlays(
    private val top:Float, val full:Boolean, private val detail:Boolean, private val notice:Boolean,
    private val legend:RectF?,private val topBadge:Boolean=false,private val webLink:Boolean=false,
){
    fun reserve(occupied:MutableList<RectF>,w:Float,h:Float,dp:Float) {
        occupied.add(RectF(0f,0f,w,top+2*dp))
        if(full){
            occupied.add(RectF(0f,0f,w,top+(if(notice)119 else 62)*dp))
            if(webLink)occupied.add(RectF(0f,h-124*dp,minOf(w-63*dp,245*dp),h-42*dp))
            val middle=if(h>w*1.15f)h-93*dp else h*.5f
            occupied.add(RectF(w-61*dp,middle-84*dp,w,middle+84*dp))
        }else{
            if(detail && w>=500*dp && w>h*1.75f)
                occupied.add(RectF(w-153*dp,top,w,top+69*dp))
            else occupied.add(RectF(w-66*dp,top,w,top+165*dp))
            if(detail){
                occupied.add(RectF(w-220*dp,h-89*dp,w,h))
                occupied.add(RectF(0f,h-87*dp,66*dp,h))
            }
        }
        if(legend!=null)occupied.add(legend)
        if(detail && topBadge)occupied.add(RectF(0f,top,w-50*dp,top+48*dp))
    }
}

internal class FieldPainter(private val field:FieldLayout, private val dp:Float, towards:Point?=null) {
    // Tangent of the great circle at the field, in a north-up viewport.
    private val heading=towards?.let {
        val bearing=Basis(field.center.geographic())
        val v=it.vector()
        val x=bearing.right.dot(v)
        val y=-bearing.up.dot(v)
        val norm=hypot(x,y)
        if(norm<.001f)null else PointF(x/norm,y/norm)
    }
    // Only the labels and stand dots which were actually painted may
    // receive touches. An airport can have several gates within 20 dp.
    private data class Target(val box:RectF,val terminal:Terminal,val gate:PierGate?)
    private val targets=ArrayList<Target>()
    fun hitStation(x:Float,y:Float,near:Boolean=false):Page.Field? {
        val target=targets.firstOrNull{it.box.contains(x,y)} ?: if(near){
            fun gap(r:RectF)=hypot(max(0f,abs(r.centerX()-x)-.5f*r.width()),
                max(0f,abs(r.centerY()-y)-.5f*r.height()))
            targets.minByOrNull{gap(it.box)}?.takeIf{gap(it.box)<8*dp}
        }else null
        return target?.let{Page.Field(field.airport,it.terminal.name,it.gate?.label.orEmpty())}
    }
    private val trafficPainter=TrafficPainter()
    private val taxiPath=Path()
    private val standDashes=DashPathEffect(floatArrayOf(3.5f*dp,2f*dp),0f)
    fun hitAircraft(x:Float,y:Float,layer:TrafficLayer?)=trafficPainter.hit(x,y,dp,layer)
    private val closeView by lazy(LazyThreadSafetyMode.NONE){DiagramWindow(requireNotNull(field.diagram))}
    private val boundary=field.boundary.path()
    private val terminals=field.terminals.map{terminal->
        terminal.outline.path().apply{terminal.annexes.forEach{addPath(it.path())}}
    }
    private val centers=field.named.map{it.center()}
    private val strips=field.strips.map{it.outline.path()}
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val type=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    private val bold=Typeface.create("sans-serif",Typeface.BOLD)
    private val occupied=ArrayList<RectF>()
    private val destination=RectF()
    private val backdrop=RadialGradient(0f,0f,field.radius.toFloat()*1.55f,
        0xff2a404a.toInt(),0xff0c1a28.toInt(),Shader.TileMode.CLAMP)
    private val grid=Path().apply{
        for(i in -40..40){
            val offset=i*400f
            moveTo(offset,-16000f);lineTo(offset,16000f)
            moveTo(-16000f,offset);lineTo(16000f,offset)
        }
    }
    private fun fill(color:Long){
        paint.style=Paint.Style.FILL
        paint.color=color.toInt()
        paint.shader=null
        paint.pathEffect=null
    }
    private fun stroke(color:Long,width:Float) {
        fill(color)
        paint.style=Paint.Style.STROKE
        paint.strokeJoin=Paint.Join.ROUND
        paint.strokeWidth=width
    }
    fun paint(c:Canvas,w:Float,h:Float,camera:FieldCamera,terminal:String,gate:String,dep:Boolean?,
        photo:FieldPhoto?,alpha:Float,prior:FieldPhoto?,levels:List<FieldPhoto> = emptyList(),underlay:FieldPhoto?=null,traffic:TrafficLayer?=null,spot:FieldSpot?=null,ink:DiagramInk?=null,overlays:FieldOverlays?=null,taxiPosition:WorldPoint?=null,showTrack:Boolean=true,landing:Boolean=false,
        apron:FieldPhoto?=null,apronAlpha:Float=0f,survey:GateSurvey?=null,surveyAlpha:Float=0f){
        targets.clear()
        val match=field.findGate(terminal,gate)
        val highlight=match?.terminal ?: field.terminal(terminal)
        val scale=w/camera.span.toFloat()
        val cx=w*.5f-camera.x.toFloat()*scale
        val cy=h*.5f+camera.y.toFloat()*scale
        val unit=dp/scale
        fun x(p:WorldPoint)=cx+p.x.toFloat()*scale
        fun y(p:WorldPoint)=cy-p.y.toFloat()*scale
        val drawSurvey=survey!=null && surveyAlpha>0f && survey.window.covers(field.center,camera,h.toDouble()/w)
        val fullSurvey=drawSurvey && surveyAlpha>=1f
        // A JPEG can replace the background only if *all* corners are
        // inside it. Keep coastal cutouts, landing blends and fades intact.
        fun covers(p:FieldPhoto):Boolean {
            val s=p.square
            return !p.image.hasAlpha() &&
                2*abs(s.x-field.center.x-camera.x)+camera.span+2<s.side &&
                2*abs(s.y-field.center.y-camera.y)+camera.span*h/w+2<s.side
        }
        val fullPhoto=photo!=null && alpha>=1f && !landing && levels.isEmpty() && covers(photo)
        val fullPrior=!fullPhoto && !landing && levels.isEmpty() && prior!=null &&
            (alpha<1f || photo==null || prior.square.side>photo.square.side) && covers(prior)
        c.save()
        c.translate(cx,cy)
        c.scale(scale,scale)
        if(!fullSurvey && !fullPhoto && !fullPrior){
            c.drawColor(0xff0a1b2e.toInt())
            fill(0xffffffff);paint.shader=backdrop
            c.drawPaint(paint)
            stroke(0x223fa6c9,.45f*unit)
            c.drawPath(grid,paint)
            fill(0xff37484f)
            c.drawPath(boundary,paint)
            stroke(0x736390a7,unit)
            c.drawPath(boundary,paint)
        }
        var real=false
        fun photoFrame(p:FieldPhoto,opacity:Float){
            val s=p.square
            val dx=abs(s.x-field.center.x-camera.x)
            val dy=abs(s.y-field.center.y-camera.y)
            if(dx*2>=s.side+camera.span || dy*2>=s.side+camera.span*h/w)return
            // During the handoff to taxi view the image may have been
            // requested for a different stand. A tile must cover this actual
            // viewport before it can fade in. Width alone misses off-center
            // crops and makes a rectangular edge sweep across the map.
            val weight=if(!landing)opacity else {
                val margin=min(s.side*.5-dx-camera.span*.5,s.side*.5-dy-camera.span*.5*h/w)
                opacity*(margin/(camera.span*.12)).coerceIn(0.0,1.0).toFloat()
            }
            if(weight<=0f)return
            val left=(s.x-field.center.x-s.side/2).toFloat()
            val top=(-s.y+field.center.y-s.side/2).toFloat()
            destination.set(left,top,left+s.side,top+s.side)
            fill(0xffffffff)
            paint.alpha=(weight*255).roundToInt().coerceIn(0,255)
            paint.colorFilter=airfieldContrast
            c.drawBitmap(p.image,null,destination,paint)
            paint.colorFilter=null
            real=true
        }
        // A fully opaque survey covers every pixel. Avoid additional large
        // texture draws while panning or zooming within that image.
        if(!fullSurvey) {
            if(levels.isNotEmpty()){
                // Keep coarser imagery underneath, including the shoreline at coastal
                // airports where the detail images have holes.
                for ((index,frame) in levels.withIndex()) {
                    val coverage=(frame.square.side / camera.span).toFloat()
                    val opacity=if(index==0)1f else ((coverage-.94f)/.66f).coerceIn(0f,1f)
                    if(opacity>0 && coverage < 160f)photoFrame(frame,opacity)
                }
            }
            if(!fullPhoto && !fullPrior && underlay!=null && (levels.isEmpty() || landing))photoFrame(underlay,1f)
            if(!fullPhoto && prior!=null && (alpha<1f || photo==null || prior.square.side>photo.square.side))photoFrame(prior,1f)
            if(photo!=null) {
                val amount=if(levels.isEmpty())1f else ((photo.square.side/camera.span-.96)/.42).coerceIn(0.0,1.0).toFloat()
                if(amount>0f)photoFrame(photo,alpha*amount)
            }
            // Keep the sharp center until its opaque original has faded in.
            if(real && apron!=null && apronAlpha>0f && photo!=null &&
                (photo.square.side>apron.square.side || alpha<1f && photo.square==apron.square))
                photoFrame(apron,apronAlpha)
        }
        if(survey!=null && drawSurvey) {
            val frame=survey.window
            val x0=(frame.left-field.center.x).toFloat()
            val y0=(field.center.y-frame.top).toFloat()
            destination.set(x0,y0,x0+frame.width.toFloat(),y0+frame.height.toFloat())
            fill(0xffffffff)
            paint.alpha=(surveyAlpha*255).roundToInt().coerceIn(0,255)
            paint.colorFilter=airfieldContrast
            c.drawBitmap(survey.bitmap,null,destination,paint)
            paint.colorFilter=null
            real=true
        }
        if(real)c.drawColor(0x1d071024)
        val distant=camera.span>field.radius*5.0 && levels.isNotEmpty()
        if (!distant) {
        if(!real)field.diagram?.let{diagram->
            if(ink!=null && ink.covers(scale)) {
                fill(0xffffffff)
                c.drawBitmap(ink.image,null,ink.frame,paint)
            }else diagram.drawShapes(c,paint,unit,closeView.shapes(-cx/scale,-cy/scale,w/scale,h/scale,unit))
        }
        strips.forEachIndexed{i,path->
            fill(if(real)0x2e112132 else 0xff71828d)
            c.drawPath(path,paint)
            stroke(if(real)0x80ffffff else 0xffacbbc7,unit*.68f)
            c.drawPath(path,paint)
            val ends=field.strips[i].ends
            if(ends.size==2) {
                val (a,b)=ends.map{it.position}
                stroke(0xcbffffff,unit*.62f)
                paint.pathEffect=DashPathEffect(floatArrayOf(5*unit,3*unit),0f)
                c.drawLine(a.x.toFloat(),-a.y.toFloat(),b.x.toFloat(),-b.y.toFloat(),paint)
            }
        }
        terminals.forEachIndexed{i,path->
            val chosen=field.terminals[i]===highlight
            fill(if(real){if(chosen)0x172c90ff else 0x0bf4f8fc} else if(chosen)0xff4482b9 else 0xff728798)
            c.drawPath(path,paint)
            stroke(when{
                real && chosen->0x9782bfff
                chosen->0xff78bcff
                real->0x61d0e3f6
                else->0xffacc6d8
            },unit*if(chosen) {if(real)1.05f else 1.45f} else .75f)
            c.drawPath(path,paint)
        }
        }
        c.restore()
        val taxi=traffic?.taxi?.takeIf{it.last.call==traffic.focus}
        if(taxi!=null && taxiPosition!=null && showTrack && taxi.samples.size>=2) {
            taxiPath.rewind()
            for((i,sample) in taxi.samples.withIndex()){
                val pos=if(i==taxi.samples.lastIndex)taxiPosition else sample.point.mercator().relativeTo(field.center)
                if(i==0)taxiPath.moveTo(x(pos),y(pos)) else taxiPath.lineTo(x(pos),y(pos))
            }
            stroke(0xcb064a98,6.2f*dp)
            c.drawPath(taxiPath,paint)
            stroke(0xff3d9aff,3.9f*dp)
            c.drawPath(taxiPath,paint)
        }
        if(showTrack && taxi==null && (match!=null || gate.isBlank()))heading?.let {dir->
            val anchor=match?.gate?.position ?: highlight?.center() ?: WorldPoint(0.0,0.0)
            val tx=x(anchor);val ty=y(anchor)
            val length=max(w,h)*2.5f
            val ex=tx+dir.x*length
            val ey=ty+dir.y*length
            stroke(0x59285abd,7f*dp)
            c.drawLine(tx,ty,ex,ey,paint)
            stroke(0xe960adff,3.15f*dp)
            c.drawLine(tx,ty,ex,ey,paint)
        }
        if (distant) {
            trafficPainter.clearTargets()
            val midx=x(camera.center);val midy=y(camera.center)
            fill(0xff1b86fa);c.drawCircle(midx,midy,5.5f*dp,paint)
            stroke(0xffffffff,1.7f*dp);c.drawCircle(midx,midy,5.5f*dp,paint)
            return
        }
        val stand=if(match==null && camera.span<3900.0)field.stand(terminal,gate) else null
        if(stand!=null){
            val a=stand.apron
            val b=stand.nose
            // A light lead-in and an explicit aircraft stand label. Keep the
            // yellow airport pin exclusively for matched passenger gates.
            stroke(0xbd0e263d,4.1f*dp)
            c.drawLine(x(a),y(a),x(b),y(b),paint)
            stroke(0xffc1ecff,1.9f*dp)
            paint.pathEffect=standDashes
            c.drawLine(x(a),y(a),x(b),y(b),paint)
            paint.pathEffect=null
        }
        occupied.clear()
        overlays?.reserve(occupied,w,h,dp)
        fun label(pos:WorldPoint,text:String,size:Float,fg:Long,bg:Long,active:Boolean=false,dy:Float=0f):RectF? {
            if(text.isBlank())return null
            val tx=x(pos); val ty=y(pos)+dy*dp
            if(tx < -20*dp || tx>w+20*dp || ty<0 || ty>h)return null
            paint.textAlign=Paint.Align.CENTER
            paint.typeface=if(active)bold else type
            paint.textSize=size*dp
            val half=paint.measureText(text)*.5f+(if(active)7f else 5f)*dp
            val ht=(size*.5f+4)*dp
            val box=RectF(tx-half,ty-ht,tx+half,ty+ht)
            if(box.left<dp || box.right>w-dp || box.top<dp || box.bottom>h-dp ||
                occupied.any{RectF.intersects(it,box)})return null
            val r=(if(active)6 else 5)*dp
            fill(0x55020b18)
            c.drawRoundRect(box.left,box.top+2*dp,box.right,box.bottom+2*dp,r,r,paint)
            fill(bg); c.drawRoundRect(box,r,r,paint)
            stroke(if(active)0xddfff398 else 0x40ffffff,.68f*dp)
            c.drawRoundRect(box,r,r,paint)
            fill(fg)
            c.drawText(text,tx,ty-(paint.ascent()+paint.descent())*.5f,paint)
            box.inset(-3f*dp,-3f*dp)
            occupied.add(box)
            return box
        }
        if(spot!=null) {
            val sx=x(spot.point);val sy=y(spot.point)
            val radius=(spot.radius*scale).toFloat()
            fill(0x44128bff);c.drawCircle(sx,sy,radius,paint)
            stroke(0xa851b5ff,1.1f*dp);c.drawCircle(sx,sy,radius,paint)
            fill(0x47030c2d);c.drawCircle(sx,sy+1.7f*dp,10f*dp,paint)
            fill(0xffffffff);c.drawCircle(sx,sy,9f*dp,paint)
            fill(0xff147cff);c.drawCircle(sx,sy,6.6f*dp,paint)
            occupied.add(RectF(sx-12*dp,sy-12*dp,sx+12*dp,sy+12*dp))
        }
        if(stand!=null) {
            val name="Stand "+stand.ref
            label(stand.center,name,12.7f,0xffd5f4ff,0xf01a3349,dy=-23f)
                ?:label(stand.center,name,12.7f,0xffd5f4ff,0xf01a3349,dy=23f)
        }
        if(match!=null) {
            val p=match.gate.position
            val tx=x(p);val ty=y(p)
            fill(0x5bffca0e);c.drawCircle(tx,ty,13f*dp,paint)
            fill(0xffffffff);c.drawCircle(tx,ty,6f*dp,paint)
            fill(0xffffbd18);c.drawCircle(tx,ty,4.6f*dp,paint)
            val prefix=when(dep){true->"↗ ";false->"↘ ";null->""}
            if(tx in 0f..w && ty in 0f..h) {
                val name=prefix+match.gate.label
                val box=label(p,name,14f,0xff15120b,0xffffcb20,true,-26f)
                    ?:label(p,name,14f,0xff15120b,0xffffcb20,true,26f)
                if(box!=null) {
                    val side=if(box.centerY()<ty)-1 else 1
                    stroke(0xffffc320,2.3f*dp)
                    c.drawLine(tx,ty+side*5*dp,tx,ty+side*14*dp,paint)
                }
                occupied.add(RectF(tx-14*dp,ty-14*dp,tx+14*dp,ty+14*dp))
            }
        }
        trafficPainter.draw(c,dp,w,h,traffic,field.center,cx,cy,scale,occupied,
            compact=overlays?.full==false,taxiPosition=taxiPosition)
        fun terminalLabel(i:Int,t:Terminal) {
            val center=centers[i]?:return
            val box=label(center,t.shortName().take(16),12f,0xffffffff,if(t===highlight)0xff126ad9 else 0xe42c4256)
            if(box!=null)targets.add(Target(box,t,null))
        }
        // If a precise stand is unavailable the terminal is the only
        // identifiable anchor. Give it precedence over neighboring gates.
        if(match==null && highlight!=null) {
            val i=field.named.indexOfFirst{it===highlight}
            if(i>=0)terminalLabel(i,highlight)
        }
        if(camera.span<3000){
            for(t in field.terminals){
                for(g in t.gates) {
                    if(g===match?.gate)continue
                    val xx=x(g.position);val yy=y(g.position)
                    if(xx !in 0f..w || yy !in 0f..h)continue
                    if(camera.span<1300 && g in field.labeled) {
                        val box=label(g.position,g.label,11f,0xfff5f8fd,0xe2233649)
                        if(box!=null)targets.add(Target(box,t,g))
                    }else {
                        val dot=RectF(xx-2*dp,yy-2*dp,xx+2*dp,yy+2*dp)
                        if(occupied.any{RectF.intersects(it,dot)})continue
                        fill(0xffddecf9);c.drawCircle(xx,yy,1.6f*dp,paint)
                        if(g in field.labeled)targets.add(Target(dot,t,g))
                    }
                }
            }
        }
        for((i,t) in field.named.withIndex())if(match!=null || t!==highlight)terminalLabel(i,t)
        if(camera.span>1300)for(strip in field.strips)for(g in strip.ends){
            label(g.position,g.label,9.8f,0xffd9edfc,0xee202833)
        }
    }
}

// Photos arrive in different light and contrast. Preserve markings, deepen
// shadows slightly and retain the source alpha at coverage boundaries.
private val airfieldContrast by lazy {
    android.graphics.ColorMatrixColorFilter(floatArrayOf(
        1.22f,-.058f,-.022f,0f,-22f,
        -.022f,1.183f,-.021f,0f,-22f,
        -.021f,-.057f,1.218f,0f,-22f,
        0f,0f,0f,1f,0f
    ))
}
