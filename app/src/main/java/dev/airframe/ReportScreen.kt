package dev.airframe

import androidx.activity.compose.BackHandler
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

@Composable fun ReportScreen(page:Page.Report) {
    val n=nav
    PullToDismiss("report-sheet",rounded=false,close=n::back){ReportContents(page)}
}

@Composable private fun ReportContents(page:Page.Report) {
    val n=nav
    val all=state.library.visible
    val t=now
    val person=if(page.member==null)null else state.library.travelFriends().firstOrNull{it.id==page.member && it.accessible}
    if(page.member!=null && person==null) {
        PageColumn("Shared Passport"){Label("This Passport is no longer shared.")}
        return
    }
    val past=remember(all,t/MINUTE,page.member){historicalFlights(all,t,page.member)}
    val years=remember(past,page.type) {
        val options=historyYears(past)
        if(page.type==ReportType.YEAR && options.size>1) options.drop(1) else options
    }
    var year by rememberSaveable {mutableIntStateOf(page.year)}
    val requested=remember(past,year,page.member){LogBook(past,year,t,page.member)}
    val type=page.type
    val review=if(type==ReportType.YEAR && person==null)rememberYear(requested,past) else null
    val print=if(type==ReportType.PASSPORT || (type==ReportType.YEAR && review==null))
        rememberPrintedPassport(requested,years,past) else null
    val book=print?.book ?: requested
    var ultraviolet by rememberSaveable{mutableStateOf(false)}
    var leaf by rememberSaveable(year){mutableIntStateOf(0)}
    val plates=remember(review){VisiblePages()}
    var composeShare by rememberSaveable(year){mutableStateOf<Int?>(null)}
    val head=when(type) {
        ReportType.YEAR -> if(ultraviolet)Color(0xff22104c) else Color(0xff1c1951)
        ReportType.DELAYS -> Color(0xff37120a)
        ReportType.AIRCRAFT -> Color(0xffbfd4ff)
        else -> Color(0xff1d0259)
    }
    val inkOnHead=if(type==ReportType.AIRCRAFT)ice else Color.White
    val scroll=rememberLazyListState()
    val reportCamera=rememberPassportCamera(book)
    val bigMap=remember(book){Page.MapView(book.flights,passport=true)}
    var expanded by rememberSaveable(page){mutableStateOf(false)}
    val mapShown=remember{MutableTransitionState(false)}
    mapShown.targetState=expanded
    val covered=expanded || !mapShown.isIdle
    val navigation=WindowInsets.navigationBars.getBottom(androidx.compose.ui.platform.LocalDensity.current)
    val coverAtBottom by remember(scroll,navigation) {
        derivedStateOf {
            val layout=scroll.layoutInfo
            val sheet=layout.visibleItemsInfo.firstOrNull{it.key=="map" || it.key=="book"}
            sheet!=null && sheet.offset+sheet.size>=layout.viewportEndOffset-navigation/2
        }
    }
    if(n.page==page && (if(covered)prefs.globeEnabled else coverAtBottom))
        DarkNavigationEdge()
    BackHandler(expanded){expanded=false}
    if(review!=null)composeShare?.let { pageIndex->
        ReviewShare(review,pageIndex,ultraviolet,plates){composeShare=null}
    }
    Box(Modifier.fillMaxSize()){
    Column(Modifier.fillMaxSize().safeMapSides().then(if(covered)Modifier.clearAndSetSemantics{} else Modifier)) {
        Column(Modifier.fillMaxWidth().testTag("report-title").pullTitle().background(head).statusBarsPadding().padding(bottom=2.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal=13.dp,vertical=if(type==ReportType.PASSPORT)11.dp else 8.dp),
                verticalAlignment=Alignment.CenterVertically) {
                if(review!=null)ReviewButton(Icons.Rounded.Close,"Close report"){n.back()}
                else RoundIcon(Icons.Rounded.Close,"Close report",{n.back()},size=39,fill=inkOnHead.copy(.13f),fg=inkOnHead)
                Text(if(person!=null)person.first+"’s Flight Passport" else type.title,Modifier.weight(1f),color=inkOnHead,fontSize=18.sp,letterSpacing=(-.4).sp,
                    fontWeight=FontWeight.SemiBold,textAlign=TextAlign.Center)
                if(review!=null){
                    ReviewButton(if(ultraviolet)Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff,
                        if(ultraviolet)"Turn lights on" else "Turn lights off",ultraviolet){ultraviolet=!ultraviolet}
                    ReviewButton(Icons.Rounded.IosShare,"Share "+type.title){composeShare=leaf}
                }else if(person==null)ReportShareIcon(book,type,inkOnHead,background=inkOnHead.copy(.13f))
                else Spacer(Modifier.width(39.dp))
            }
            ReportYears(years,book.year,inkOnHead,
                if(type==ReportType.AIRCRAFT)Color.White.copy(.57f) else Color.White.copy(.14f)) {y->
                year=y
                // LazyColumn keeps the first visible section key and pixel offset.
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()){
        val room=maxHeight-WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        LazyColumn(Modifier.fillMaxSize().testTag("report-scroller"),state=scroll,
            contentPadding=PaddingValues(bottom=45.dp)) {
            when(type) {
                ReportType.PASSPORT,ReportType.YEAR -> {
                    if(review!=null){
                        item("book"){
                            AnnualBook(review,ultraviolet,leaf,room,plates,{leaf=it},{composeShare=it}){ultraviolet=!ultraviolet}
                        }
                        item("open-map"){Line(Icons.Rounded.Public,"Explore $year on the map"){expanded=true}}
                    }else item("map") {
                        ReportPassport(book,type,person?.first.orEmpty(),minOf(room,maxWidth*1.91f).coerceAtLeast(0.dp),print,reportCamera){
                            expanded=true
                        }
                    }
                    flightSections(book,type)
                }
                ReportType.DELAYS -> delaySections(book)
                ReportType.AIRCRAFT -> aircraftSections(book)
            }
            item("end"){Spacer(Modifier.navigationBarsPadding().height(24.dp))}
        }
        }
    }
    // Keep this report in place and out of accessibility until the globe
    // leaves. A trip list behind it must never become the intermediate page.
    AnimatedVisibility(visibleState=mapShown,
        enter=fadeIn(tween(158))+scaleIn(tween(270,easing=LinearOutSlowInEasing),initialScale=.95f),
        exit=fadeOut(tween(174))+scaleOut(tween(209),targetScale=.96f)){
        Box(Modifier.fillMaxSize().background(Color.Black)){
            val focus=remember(reportCamera) {
                val origin=reportCamera.view
                if(origin.zoom<=1.001f)null
                else origin.focus(print?.plot?.page ?: PassportProjection(
                    book.flights.any{(it.from.pos?.lat?:0.0)< -57 || (it.destination.pos?.lat?:0.0)< -57}))
            }
            CompositionLocalProvider(LocalPassportFocus provides focus){
                BigMap(bigMap,close={expanded=false})
            }
        }
    }
    }
}

@Composable internal fun ReportPassport(book:LogBook,type:ReportType,name:String="",height:Dp=0.dp,
    print:PrintedPassport?,camera:PassportCamera,open:()->Unit) {
    Column(Modifier.fillMaxWidth().testTag("passport-print").background(
        Brush.verticalGradient(listOf(Color(0xff1d0259),Color(0xff130038))))
        .navigationBarsPadding().heightIn(min=height),
        verticalArrangement=Arrangement.SpaceBetween) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart=24.dp,topEnd=24.dp))
            .background(Brush.verticalGradient(listOf(Color(0xff33068b),Color(0xff200258))))) {
            PassportRibbon(book)
            PrintedMap(book,print,camera,open)
            Spacer(Modifier.height(14.dp))
            FlagMedallions(book,print=print)
            Spacer(Modifier.height(30.dp))
            Canvas(Modifier.fillMaxWidth().height(1.dp)){
                drawLine(lavender.copy(.18f),Offset.Zero,Offset(size.width,0f),.62.dp.toPx(),
                    pathEffect=PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(),4.dp.toPx())))
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal=22.dp,vertical=26.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end=9.dp)) {
                    FitLine(if(type==ReportType.YEAR)"${book.year} IN REVIEW" else if(name.isBlank())"MY FLIGHT PASSPORT" else name.uppercase(Locale.US)+"’S FLIGHT PASSPORT",
                        22,Color.White,Modifier.fillMaxWidth(),FontWeight.Medium)
                    FitLine("▣  PASSPORT  •  PASS  •  PASAPORTE",12,lavender,Modifier.fillMaxWidth(),FontWeight.Medium,9)
                }
                FoilSeal()
            }
            Spacer(Modifier.height(32.dp))
            PassportNumbers(book,big=true)
        }
        Column(Modifier.fillMaxWidth().padding(bottom=14.dp)) { TravelMark(book) }
    }
}
