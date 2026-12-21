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


import android.app.ActivityManager
import androidx.compose.ui.zIndex
import android.graphics.Bitmap
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.platform.testTag

@Composable internal fun rememberYear(book:LogBook,history:List<Flight>):TravelYear {
    val repo=nav.repo
    val ui=state
    val city=ui.library.cloud
    val year=book.year
    val time=now
    val permitted=ui.connected && !ui.settings.sample && book.member==null
    var ranks by remember(year,permitted){mutableStateOf<AnnualRanks?>(null)}
    LaunchedEffect(year,ui.online,permitted){
        if(permitted){
            ranks=repo.distributions.fetch(year,repo,false)
            if(ui.online)ranks=repo.distributions.fetch(year,repo,true)?:ranks
        }
    }
    return remember(book,history,city.airportIds,ui.settings.kilometers,ranks,ui.settings.sample){
        TravelYear(book,history,city,ui.settings.kilometers,ranks,ui.settings.sample,time)
    }
}

/** References only the pages the pager currently owns. They are suitable
 * for immediate preview, never export. A new report gets a fresh index. */
internal class VisiblePages {
    private val images=mutableMapOf<Int,Pair<Bitmap?,Bitmap?>>()
    fun record(page:Int,day:Bitmap?,night:Bitmap?){images[page]=day to night}
    fun clear(page:Int){images.remove(page)}
    fun lookup(page:Int,night:Boolean):Bitmap?=images[page]?.let{if(night)it.second else it.first}
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun PrintedLeaf(year:TravelYear,index:Int,uv:Boolean,width:Dp,spine:Boolean,plates:VisiblePages,
    swipe:()->Float,light:()->Float,interact:()->Unit,share:()->Unit) {
    val app=LocalContext.current.applicationContext
    val earth=nav.repo.map
    val dp=LocalDensity.current
    val cap=remember(app){
        val device=app.getSystemService(ActivityManager::class.java)
        when {
            device.isLowRamDevice || device.memoryClass<=170->512
            device.memoryClass<=240->704
            else->936
        }
    }
    val px=with(dp){width.roundToPx()}.coerceIn(380,cap)
    val leaf=year.pages[index]
    val prepared=LocalPassportPages.current
    var day by remember(year.year,index,year.metric){mutableStateOf<Bitmap?>(if(index==0)prepared.opening(year) else null)}
    var dark by remember(year.year,index,year.metric){mutableStateOf<Bitmap?>(null)}
    DisposableEffect(plates,index,day,dark){
        plates.record(index,day,dark)
        onDispose{plates.clear(index)}
    }
    val mesh=remember{ReviewFold()}
    LaunchedEffect(year,index,px){
        suspend fun plate(night:Boolean)=withContext(Dispatchers.Default){
            val drawing=YearArt(app,earth,year,night,index)
            val bitmap=try{drawing.render(px)}catch(_:OutOfMemoryError){drawing.render(360)}
            bitmap.apply{prepareToDraw()}
        }
        if(uv)dark=plate(true)else day=plate(false)
        if(uv)day=plate(false)else dark=plate(true)
    }
    val hint=if(uv)"Turn lights on" else "Turn lights off"
    val target=remember{androidx.compose.foundation.interaction.MutableInteractionSource()}
    Box(Modifier.width(width).aspectRatio(LEAF_RATIO).graphicsLayer{
        val v=swipe().coerceIn(-1f,1f)
        val depth=abs(v)
        transformOrigin=TransformOrigin(if(v>0f)1f else 0f,.5f)
        rotationY=v*2.7f
        cameraDistance=46*density
        scaleY=1f-depth*.033f
        compositingStrategy=CompositingStrategy.ModulateAlpha
    }.testTag("review-page-$index").semantics{
        contentDescription="Page ${index+1} of ${year.pages.size}. "+leaf.description
    }.combinedClickable(target,null,onClickLabel=hint,role=Role.Button,onClick=interact,
        onLongClickLabel="Share this page",onLongClick=share)){
        if(day==null && dark==null) {
            Box(Modifier.matchParentSize().background(if(uv)Color(0xff171735)else Color(0xffeeeae3),RoundedCornerShape(16.dp)))
        }
        Canvas(Modifier.matchParentSize()){
            mesh.paint(drawContext.canvas.nativeCanvas,size.width,size.height,day,dark,light(),swipe(),spine)
        }
    }
}

@Composable internal fun AnnualBook(
    year:TravelYear,uv:Boolean,page:Int,room:Dp,plates:VisiblePages,onPage:(Int)->Unit,share:(Int)->Unit,toggle:()->Unit,
) {
    val density=LocalDensity.current
    val view=LocalWindowInfo.current.containerSize
    val height=with(density){view.height.toDp()}
    val light=animateFloatAsState(if(uv)1f else 0f,tween(403,easing=FastOutSlowInEasing),label="Inspection lighting")
    val scope=rememberCoroutineScope()
    val longLabel=density.fontScale>1.25f
    BoxWithConstraints(Modifier.fillMaxWidth().drawBehind{
        val shade=light.value
        val colors=listOf(
            lerp(Color(0xff1c1951),Color(0xff22104c),shade),
            lerp(Color(0xff736fad),Color(0xff3c2b83),shade),
            lerp(Color(0xffb2acc6),Color(0xff7950ab),shade),
            lerp(Color(0xff645d97),Color(0xff20184f),shade),
            lerp(Color(0xff22194c),Color(0xff110833),shade))
        drawRect(Brush.linearGradient(colors,end=Offset(size.width*.55f,size.height)))
    }) {
        val spread=maxWidth>=546.dp && maxWidth>height*.94f
        val count=year.pages.size
        val pairs=if(spread)2 else 1
        val groups=(count+pairs-1)/pairs
        val sideMargin=if(spread)30.dp else if(maxWidth<385.dp)19.dp else 23.dp
        val available=(maxWidth-sideMargin*2)/pairs
        val hintRoom=if(longLabel)147.dp else 119.dp
        val pageHeight=minOf(height-(if(longLabel)235.dp else 209.dp),room-hintRoom)
            .coerceIn(if(spread)281.dp else 290.dp,715.dp)
        val pageWidth=minOf(available,pageHeight*LEAF_RATIO)
        val width=pageWidth*pairs
        val margin=((maxWidth-width)*.5f).coerceAtLeast(4.dp)
        val pager=key(year.year,pairs,groups){rememberPagerState(initialPage=(page/pairs).coerceIn(0,groups-1)){groups}}
        val gap=margin+4.dp
        // The selected page rolls over the flat sheet behind it. Do not
        // pull two edges apart and expose the blank stack in the middle.
        // Pager's settledPage can briefly follow currentPage between a
        // drag and its fling. Switch sheets only at a real resting point.
        var anchor by remember(pager){mutableIntStateOf(pager.currentPage)}
        LaunchedEffect(pager) {
            snapshotFlow{if(!pager.isScrollInProgress && abs(pager.currentPageOffsetFraction)<.001f)
                pager.currentPage else null}.collect{if(it!=null)anchor=it}
        }
        val turning by remember(pager) { derivedStateOf {
            val at=pager.currentPage+pager.currentPageOffsetFraction
            anchor.coerceIn(floor(at).toInt(),ceil(at).toInt())
        }}
        LaunchedEffect(pager,groups) {
            snapshotFlow{pager.currentPage}.collect{onPage((it*pairs).coerceIn(0,count-1))}
        }
        fun turn(step:Int) {
            val destination=(pager.currentPage+step).coerceIn(0,groups-1)
            if(destination!=pager.currentPage)scope.launch {
                pager.animateScrollToPage(destination,animationSpec=tween(378,easing=FastOutSlowInEasing))
            }
        }
        Column(Modifier.fillMaxWidth().padding(top=11.dp,bottom=8.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().height(pageWidth/LEAF_RATIO+16.dp),contentAlignment=Alignment.Center) {
                for(i in 4 downTo 1){
                    val offset=i*1.25f
                    val edge=RoundedCornerShape(13.dp)
                    Box(Modifier.offset(x=offset.dp,y=(offset*.9f).dp).width((width-offset.dp).coerceAtLeast(8.dp))
                        .height(pageWidth/LEAF_RATIO).shadow(if(i==4)16.dp else .5.dp,edge)
                        .background(if(uv)Color(0xff313479) else if(i%2>0)Color(0xffe7e6df) else Color(0xffbab9b1),edge))
                }
                HorizontalPager(pager,Modifier.fillMaxSize().testTag("annual-pages"),beyondViewportPageCount=1,
                    contentPadding=PaddingValues(horizontal=margin),pageSpacing=gap,
                    verticalAlignment=Alignment.CenterVertically,key={year.year*1000+it}) {slot->
                    val front=slot==turning
                    Row(Modifier.fillMaxWidth().zIndex(if(front)2f else 0f).graphicsLayer {
                        val delta=pager.currentPage-slot+pager.currentPageOffsetFraction
                        val d=abs(delta)
                        val show=front || d<.9999f
                        val flick=d.coerceAtMost(1f)
                        translationX=when{
                            !show->0f
                            front->0f
                            else->delta*(size.width+gap.toPx())
                        }
                        val reveal=if(front)1f else 1f-flick*.012f
                        scaleX=reveal;scaleY=reveal
                        alpha=if(!show)0f else if(front)1f else 1f-flick*.11f
                        compositingStrategy=CompositingStrategy.ModulateAlpha
                    },verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.Center) {
                        repeat(pairs){column->
                            val index=slot*pairs+column
                            if(index<count)PrintedLeaf(year,index,uv,pageWidth,spread,plates,
                                {if(front)pager.currentPage-slot+pager.currentPageOffsetFraction else 0f},{light.value},toggle,{share(index)})
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal=9.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.Center){
                IconButton({turn(-1)},enabled=pager.currentPage>0){
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft,"Previous page",Modifier.size(26.dp),
                        tint=Color.White.copy(if(pager.currentPage==0).38f else 1f))
                }
                Canvas(Modifier.weight(1f).height(40.dp)) {
                    val pageIndex=pager.currentPage+pager.currentPageOffsetFraction
                    val step=min(9.dp.toPx(),size.width/(groups+2))
                    val r=step*.278f
                    val more=step*1.11f
                    var left=(size.width-((groups-1)*step+2*r+more))/2
                    for(i in 0 until groups){
                        val portion=(1f-abs(pageIndex-i)).coerceIn(0f,1f)
                        val added=more*portion
                        drawRoundRect(Color.White.copy(.29f+.71f*portion),Offset(left,center.y-r),
                            Size(2*r+added,2*r),CornerRadius(r,r))
                        left+=step+added
                    }
                }
                IconButton({turn(1)},enabled=pager.currentPage<groups-1) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,"Next page",Modifier.size(26.dp),
                        tint=Color.White.copy(if(pager.currentPage==groups-1).38f else 1f))
                }
            }
            val first=pager.currentPage*pairs+1
            val numbers=if(spread && first<count)"$first–${first+1}" else "$first"
            Text("$numbers / $count     ·     "+if(uv)"Tap to turn on the lights" else "Tap to reveal hidden art",
                color=Color.White.copy(.87f),fontWeight=FontWeight.Medium,fontSize=13.sp,lineHeight=17.sp,
                textAlign=TextAlign.Center,modifier=Modifier.fillMaxWidth().testTag("review-hint").padding(horizontal=15.dp).padding(bottom=10.dp))
        }
    }
}

@Composable internal fun ReviewButton(icon:ImageVector,title:String,lit:Boolean=false,action:()->Unit) {
    IconButton(action,Modifier.size(48.dp)) {
        Box(Modifier.size(39.dp).background(if(lit)Color.White else Color.White.copy(.13f),CircleShape),
            contentAlignment=Alignment.Center) {
            Icon(icon,title,tint=if(lit)iris else Color.White,modifier=Modifier.size(21.dp))
        }
    }
}
