package dev.airframe

import android.graphics.*
import androidx.core.graphics.createBitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.*

internal val SatelliteZoom=SemanticsPropertyKey<Int>("SatelliteZoom")

/** Visible Web Mercator tiles. Columns stay continuous when a window straddles
 * the date line. Only the integer tile indices are sent to the imagery service. */
internal data class SatelliteWindow(val z:Int,val left:Int,val top:Int,val cols:Int,val rows:Int) {
    val side=WORLD_M/(1 shl z)
    val center=WorldPoint((left+cols*.5)*side-WORLD_M*.5,WORLD_M*.5-(top+rows*.5)*side)
    val width=side*cols
    val height=side*rows
    // The same road is drawn into two rasters. One source pixel in a
    // preview is four times as wide on screen as in the finished map.
    fun strokeScale(displayZoom:Int):Float {
        val weight=when {
            displayZoom<=8->1.2f
            displayZoom<=10->2.35f
            else->2.75f
        }
        return weight/(1 shl (displayZoom-z).coerceAtLeast(0))
    }
    val tiles get()=List(cols*rows){i->SatelliteTile(z,Math.floorMod(left+i%cols,1 shl z),top+i/cols)}
    fun coarser():SatelliteWindow {
        val l=Math.floorDiv(left,4)
        val t=top/4
        return SatelliteWindow(z-2,l,t,Math.floorDiv(left+cols-1,4)+1-l,(top+rows-1)/4+1-t)
    }
    fun covers(area:SatelliteWindow):Boolean {
        val d=area.center.relativeTo(center)
        return abs(d.x)+area.width*.5<=width*.5+1 && abs(d.y)+area.height*.5<=height*.5+1
    }
    // A fast zoom-out can shrink the last completed download to a small
    // rectangle. Fade the whole image as its nearest edge enters the view.
    fun coverage(pose:GlobePose,h:Float):Float {
        val short=min(pose.width,h)
        if(short<=0f || pose.r<short*9f)return 0f
        val unit=pose.r*2*PI*cos(Math.toRadians(pose.center.lat))/WORLD_M
        val d=center.relativeTo(pose.center.mercator())
        val x=pose.x+d.x*unit
        val y=pose.y-d.y*unit
        val margin=min(width*unit*.5-max(x,pose.width-x),height*unit*.5-max(y,h-y))
        return mapFade(1f+margin.toFloat()/(short*.16f))
    }
    companion object {
        fun at(pose:GlobePose,height:Float):SatelliteWindow? {
            val w=pose.width
            if(w<=0f || height<=0f || pose.r<min(w,height)*9f || abs(pose.center.lat)>84.8)return null
            // Project into the exposed viewport, excluding the flight card.
            val middle=Basis(pose.center).fromScreen((w*.5f-pose.x)/pose.r,(pose.y-height*.5f)/pose.r)
                ?.position()?:return null
            val worldPixels=pose.r*2*PI*cos(Math.toRadians(middle.lat))
            if(worldPixels<39000)return null
            val pixel=middle.mercator()
            var level=floor(log2(worldPixels/228)).toInt().coerceIn(7,14)
            while(level>=7) {
                val count=1 shl level
                val cx=(pixel.x/WORLD_M+.5)*count
                val cy=(.5-pixel.y/WORLD_M)*count
                val halfW=w*.5*count/worldPixels+.16
                val halfH=height*.5*count/worldPixels+.16
                val left=floor(cx-halfW).toInt()
                val top=floor(cy-halfH).toInt().coerceAtLeast(0)
                val cols=ceil(cx+halfW).toInt()-left
                val rows=ceil(cy+halfH).toInt().coerceAtMost(count)-top
                if(cols<1 || rows<1)return null
                // Limit memory even on tablets and very wide displays.
                if(cols*rows<=48 && max(cols,rows)<=12)return SatelliteWindow(level,left,top,cols,rows)
                level--
            }
            return null
        }
    }
}

internal class SatellitePatch(val area:SatelliteWindow,val pixels:Bitmap,val displayZoom:Int) {
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    private val bounds=RectF()
    private val mesh=FloatArray(4*25)
    fun chart(c:Canvas,pose:GlobePose,fx:Float,fy:Float,weight:Float) {
        val center=area.center.geographic()
        val x=pose.x+wrapped(center.lon-pose.center.lon).toFloat()*fx
        val radius=(area.width*180/WORLD_M*fx).toFloat()
        for(i in 0..24) {
            val y=area.center.y+area.height*(.5-i/24.0)
            val lat=WorldPoint(0.0,y).geographic().lat
            mesh[i*4]=x-radius
            mesh[i*4+2]=x+radius
            mesh[i*4+1]=pose.y-(lat-pose.center.lat).toFloat()*fy
            mesh[i*4+3]=mesh[i*4+1]
        }
        paint.alpha=(weight*255).roundToInt()
        c.drawBitmapMesh(pixels,1,24,mesh,0,null,0,paint)
    }
    fun regional(c:Canvas,origin:WorldPoint,x:Float,y:Float,unit:Float,weight:Float) {
        val d=area.center.relativeTo(origin)
        val cx=x+d.x.toFloat()*unit
        val cy=y-d.y.toFloat()*unit
        val rx=area.width.toFloat()*unit*.5f
        val ry=area.height.toFloat()*unit*.5f
        bounds.set(cx-rx,cy-ry,cx+rx,cy+ry)
        paint.alpha=(weight*255).roundToInt()
        c.drawBitmap(pixels,null,bounds,paint)
    }
}

/** Compose imagery and roads once per detail level, away from the frame
 * loop. Fade the outer gutter so a pan never exposes a hard tile boundary. */
private fun mosaic(area:SatelliteWindow,tiles:List<Bitmap>,repo:Repository,displayZoom:Int):SatellitePatch {
    val w=area.cols*256
    val h=area.rows*256
    val result=createBitmap(w,h)
    val c=Canvas(result)
    tiles.forEachIndexed { i,image ->c.drawBitmap(image,(i%area.cols)*256f,(i/area.cols)*256f,null) }
    val extent=max(area.width,area.height).roundToInt()
    if(extent<=1_800_000) {
        val cells=repo.regions.around(area.center,extent)
        val chart=RegionalLayers(repo.map,area.center,extent,cells,emptyList())
        val scale=(256/area.side).toFloat()
        chart.hybrid(c,w*.5f,h*.5f,scale,area.strokeScale(displayZoom))
    }
    val edge=Paint().apply { xfermode=PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    fun feather(x:Float,y:Float) {
        val margin=34f/max(x,y)
        edge.shader=LinearGradient(0f,0f,x,y,intArrayOf(0,-1,-1,0),
            floatArrayOf(0f,margin,1-margin,1f),Shader.TileMode.CLAMP)
        c.drawRect(0f,0f,w.toFloat(),h.toFloat(),edge)
    }
    feather(w.toFloat(),0f)
    feather(0f,h.toFloat())
    result.prepareToDraw()
    return SatellitePatch(area,result,displayZoom)
}

internal class SatelliteMap(private val store:SatelliteTiles,private val repo:Repository) {
    private val label=Paint(Paint.ANTI_ALIAS_FLAG).apply{
        color=0xfff6f7ff.toInt()
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    fun credit(c:Canvas,dp:Float,h:Float,full:Boolean){
        label.textSize=9f*dp
        label.setShadowLayer(2.2f*dp,0f,0f,0xff071421.toInt())
        c.drawText("© EOxCloudless 2025",14*dp,h-(if(full)169f else 78f)*dp,label)
    }
    private val target=MutableStateFlow<SatelliteWindow?>(null)
    private val strength=Animatable(0f)
    var image by mutableStateOf<SatellitePatch?>(null)
        private set
    private var previous by mutableStateOf<SatellitePatch?>(null)
    var ready by mutableStateOf<Int?>(null)
        private set
    fun aim(pose:GlobePose?,height:Float){
        target.value=pose?.let{SatelliteWindow.at(it,height)}
    }
    private suspend fun read(area:SatelliteWindow,online:Boolean,displayZoom:Int=area.z):SatellitePatch? {
        val keys=area.tiles
        if(!online && keys.any{store.peek(it)==null})return null
        val images=coroutineScope {
            keys.map{key->async { if(online)store.get(key) else store.peek(key) }}.awaitAll()
        }
        if(images.any{it==null})return null
        return withContext(Dispatchers.Default) { mosaic(area,images.filterNotNull(),repo,displayZoom) }
    }
    private suspend fun show(patch:SatellitePatch) {
        if(patch===image)return
        previous=image
        strength.snapTo(0f)
        image=patch
        strength.animateTo(1f,tween(270))
        previous=null
    }
    suspend fun follow(online:Boolean) {
        target.collectLatest { next->
            ready=null
            // Never pin a partial fade when the aircraft crosses a grid line.
            if(image!=null && strength.value<1f)strength.snapTo(1f)
            previous=null
            if(next==null) {
                delay(700)
                image=null
                return@collectLatest
            }
            if(image?.area==next && image?.displayZoom==next.z){ready=next.z;return@collectLatest}
            delay(210)
            try {
                // First acquire the same area at one sixteenth the pixel count.
                // An overlapping patch or fully cached view needs no preview.
                if(next.tiles.any{store.peek(it)==null} && image?.area?.covers(next)!=true) {
                    val coarse=next.coarser()
                    if(image?.area!=coarse)read(coarse,online,next.z)?.let {show(it)}
                }
                var fine=read(next,online)
                if(fine==null && online) {
                    // A transient failure must not force a camera move to try
                    // again. The store reuses each successful tile.
                    delay(22_000)
                    fine=read(next,true)
                }
                if(fine!=null) {
                    show(fine)
                    ready=next.z
                }
            } catch(_:java.io.IOException) {
                // Keep the most recent usable surface.
            } catch(_:OutOfMemoryError) {
                store.clear()
            }
        }
    }
    fun drawRegional(c:Canvas,origin:WorldPoint,v:AircraftProjection) {
        fun draw(patch:SatellitePatch,fade:Float) {
            val alpha=fade*patch.area.coverage(v.pose,v.height)
            if(alpha>0f)patch.regional(c,origin,v.x,v.y,v.unit,alpha)
        }
        previous?.let{draw(it,1f)}
        image?.let{draw(it,strength.value)}
    }
    fun opacity(pose:GlobePose,h:Float):Float {
        val area=image?.area?:return 0f
        val cover=area.coverage(pose,h)
        if(cover==0f)return 0f
        val factor=mapFade((pose.r/min(pose.width,h).coerceAtLeast(1f)-9f)/10f)
        return factor*cover*max(previous?.area?.coverage(pose,h)?:0f,strength.value)
    }
}

@Composable internal fun rememberSatelliteMap(enabled:Boolean):SatelliteMap? {
    val repo=nav.repo
    val store=repo.satelliteTiles?:return null
    if(!enabled || prefs.sample || !prefs.onlineImagery || repo.imagery.lowMemory ||
        prefs.radarProduct!=-1 || !LocalPanelVisible.current)return null
    val owner=LocalLifecycleOwner.current
    val online=state.online
    val map=remember(store){SatelliteMap(store,repo)}
    LaunchedEffect(map,online,owner){
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){map.follow(online)}
    }
    return map
}
