package dev.airframe

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

@Stable
internal class CalendarPanel(
    val firstYear:Int, val lastYear:Int, val today:LocalDate, val scroll:LazyListState,
    private val scope:kotlinx.coroutines.CoroutineScope, selection:MutableState<Int?>,
) {
    var chooser by selection
    val entrance=Animatable(1f)
    val direction=mutableFloatStateOf(1f)
    fun monthIndex(date:LocalDate)=(date.year-firstYear)*12+date.monthValue-1
    fun choose(year:Int) {
        val index=chooser ?: return
        chooser=null
        jump((year-firstYear)*12+index%12)
    }
    fun jump(index:Int) {
        scope.launch {
            val delta=index-scroll.firstVisibleItemIndex
            if(kotlin.math.abs(delta)<=1)scroll.animateScrollToItem(index)
            else {
                // Do not fling through the intervening years. The first
                // frame already shows the selected month at its new stop.
                direction.floatValue=if(delta>0)1f else -1f
                entrance.snapTo(0f)
                scroll.scrollToItem(index)
                entrance.animateTo(1f,tween(216,easing=LinearOutSlowInEasing))
            }
        }
    }
}

@Composable internal fun rememberCalendarPanel(selected:LocalDate,today:LocalDate):CalendarPanel {
    val first=minOf(1900,selected.year)
    val last=maxOf(today.year+8,selected.year+1)
    // A written date can replace the prepared month before it is displayed.
    // Keep the year picker and scroll position in that same keyed subtree.
    return key(first,selected.toEpochDay()){
        val chooser=rememberSaveable{mutableStateOf<Int?>(null)}
        val scroll=rememberLazyListState((selected.year-first)*12+selected.monthValue-1)
        val scope=rememberCoroutineScope()
        remember(first,last,today.toEpochDay(),scroll,chooser){
            CalendarPanel(first,last,today,scroll,scope,chooser)
        }
    }
}

@Composable
internal fun FlightCalendar(
    selected:LocalDate, today:LocalDate, modifier:Modifier=Modifier,
    marks:Set<LocalDate> = emptySet(), host:CalendarPanel?=null, select:(LocalDate)->Unit,
) {
    val panel=host ?: rememberCalendarPanel(selected,today)
    val scroll=panel.scroll
    val firstYear=panel.firstYear
    val lastYear=panel.lastYear
    val entrance=panel.entrance
    val direction=panel.direction
    val jumpIndex by remember(scroll,today,firstYear) { derivedStateOf {
        val visible=scroll.layoutInfo.visibleItemsInfo
        if(visible.any{it.index==panel.monthIndex(today)}) -1
        else visible.firstOrNull{it.offset>=-10}?.index ?: -1
    } }
    val firstWeekday = java.time.temporal.WeekFields.of(Locale.getDefault()).firstDayOfWeek
    val week = remember(firstWeekday) { List(7){ firstWeekday.plus(it.toLong()).getDisplayName(TextStyle.SHORT,Locale.US).uppercase() } }
    val label = remember { DateTimeFormatter.ofPattern("EEEE, MMMM d, uuuu",Locale.US) }
    // The grid is painted in chronological order from the left. Keep its hit targets
    // in that same order when the device has a right-to-left layout.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Box(modifier.clipToBounds()) {
        LazyColumn(Modifier.fillMaxSize().testTag("flight-calendar").graphicsLayer{
            alpha=.44f+.56f*entrance.value
            translationY=(1f-entrance.value)*direction.floatValue*18.dp.toPx()
        },state=scroll,
            verticalArrangement=Arrangement.spacedBy(28.dp),
            contentPadding=PaddingValues(bottom=112.dp,top=0.dp)) {
            items((lastYear+1-firstYear)*12, key={it}) { index ->
                val shown=remember(firstYear,index){ YearMonth.of(firstYear,1).plusMonths(index.toLong()) }
                val start=shown.atDay(1)
                val pad=Math.floorMod(start.dayOfWeek.value-firstWeekday.value,7)
                val count=shown.lengthOfMonth()
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).testTag("calendar-$shown").clip(RoundedCornerShape(10.dp))
                            .clickable(role=Role.Button){panel.chooser=index}.heightIn(min=44.dp).padding(vertical=4.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Text(shown.month.getDisplayName(TextStyle.FULL,Locale.US),
                                fontSize=26.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.64).sp,modifier=Modifier.weight(1f,fill=false),
                                maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text(" ${shown.year}",fontSize=25.sp,color=secondary,fontWeight=FontWeight.Normal,letterSpacing=(-.52).sp)
                            Icon(Icons.Rounded.ExpandMore,"Jump to year",Modifier.padding(start=4.dp).size(15.dp),tint=secondary.copy(.76f))
                        }
                        if(index==jumpIndex)
                            Text("Today",Modifier.clip(CircleShape).background(tint.copy(.10f))
                                .clickable(role=Role.Button) { panel.jump(panel.monthIndex(today)) }
                                .padding(horizontal=12.dp,vertical=7.dp),fontSize=16.sp,color=tint,
                                fontWeight=FontWeight.SemiBold,maxLines=1)
                    }
                    Row(Modifier.padding(top=5.dp,bottom=4.dp)) {
                        val headingSize=with(LocalDensity.current){ minOf(15.sp.toPx(),16.8.dp.toPx()).toSp() }
                        week.forEach { name ->
                            Box(Modifier.weight(1f),contentAlignment=Alignment.Center) {
                                Text(name,fontSize=headingSize,color=secondary.copy(if(night).79f else .97f),
                                    fontWeight=FontWeight.Medium,letterSpacing=.1.sp,maxLines=1)
                            }
                        }
                    }
                    DayGrid(start,pad,count,selected,today,marks,label,select)
                }
            }
        }
        if(host==null)panel.chooser?.let { index ->
            Dialog(onDismissRequest={panel.chooser=null}) {
                ChooseYear(panel,index)
            }
        }
    }
    }
}

/** Search owns a full-screen layer already. Keep the year picker in that window
 * so opening it does not start a second renderer and resize the keyboard. */
@Composable internal fun CalendarHost(
    panel:CalendarPanel?, active:Boolean, modifier:Modifier,
    content:@Composable BoxScope.()->Unit,
) {
    val index=panel?.chooser
    val open=index!=null
    val presentation=remember(panel){MutableTransitionState(false)}
    presentation.targetState=open
    // The old grid is still on the screen during its closing animation. Retire
    // its actions immediately, but keep the date grid out of the focus and
    // accessibility trees until the last covering frame has gone.
    val covered=open || presentation.currentState || !presentation.isIdle
    val hidden=Modifier.clearAndSetSemantics{hideFromAccessibility()}.focusProperties{canFocus=false}
    Box(modifier) {
        Box(Modifier.matchParentSize().then(if(covered)hidden else Modifier),content=content)
        if(panel!=null) {
            val dismiss={ panel.chooser=null }
            BackHandler(active && open,dismiss)
            AnimatedVisibility(presentation,
                enter=EnterTransition.None,exit=ExitTransition.None,
            ) {
                // Retain the last month for the outgoing frames. The scrim and
                // surface continue to intercept touches during the close.
                val shown=remember { index } ?: return@AnimatedVisibility
                Box(Modifier.fillMaxSize().then(if(open)Modifier.testTag("year-overlay") else hidden)) {
                    // Fade the scrim separately. Dates must never show through
                    // the numbers on the moving card.
                    Box(Modifier.matchParentSize().animateEnterExit(
                        enter=fadeIn(tween(155,easing=LinearOutSlowInEasing)),
                        exit=fadeOut(tween(115)))
                        .background(Color.Black.copy(.53f))
                        .pointerInput(panel){detectTapGestures{dismiss()}})
                    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(18.dp),
                        contentAlignment=Alignment.Center) {
                        Box(Modifier.animateEnterExit(
                            enter=scaleIn(tween(190,easing=LinearOutSlowInEasing),initialScale=.91f),
                            exit=scaleOut(tween(114),targetScale=.94f))
                            .widthIn(max=370.dp).fillMaxWidth()
                            .semantics{dialog();paneTitle="Choose year"}) {
                            ChooseYear(panel,shown)
                        }
                    }
                }
            }
        }
    }
}

/** A century of history is much easier to browse several years at a time.
 * Keep the target month visible and anchor the selected year near the center. */
@Composable private fun ChooseYear(panel:CalendarPanel,index:Int) {
    val first=panel.firstYear
    val last=panel.lastYear
    val current=panel.today.year
    val month=YearMonth.of(first,1).plusMonths(index.toLong())
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Surface(shape=RoundedCornerShape(28.dp),color=canvas,contentColor=ink) {
            Column(Modifier.fillMaxWidth().padding(top=22.dp,bottom=10.dp)) {
                Column(Modifier.padding(horizontal=22.dp)) {
                    Text("Choose year",fontSize=25.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.62).sp)
                    Text(month.month.getDisplayName(TextStyle.FULL,Locale.US),color=secondary,
                        fontSize=17.sp,modifier=Modifier.padding(top=1.dp))
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f,fill=false)
                    .padding(horizontal=15.dp,vertical=12.dp)) {
                    val factor=LocalDensity.current.fontScale
                    val columns=(maxWidth.value/(73f*factor)).toInt().coerceIn(1,4)
                    val row=(last-month.year)/columns
                    val rows=(last-first+columns)/columns
                    val state=key(columns){rememberLazyListState((row-2).coerceAtLeast(0))}
                    val type=remember {Typeface.create(Typeface.SANS_SERIF,520,false)}
                    val emphasis=remember {Typeface.create(Typeface.SANS_SERIF,685,false)}
                    val paint=remember {Paint(Paint.ANTI_ALIAS_FLAG).apply{textAlign=Paint.Align.CENTER}}
                    val height=with(LocalDensity.current){maxOf(49.dp,22.sp.toDp()+19.dp)}
                    val feedback=ripple(bounded=false,radius=24.dp)
                    // Compose a row at a time. This keeps the grid's scroll
                    // state and independent cell actions without subcomposing
                    // two dozen separate items in the opening frame.
                    LazyColumn(Modifier.heightIn(max=332.dp).testTag("calendar-years")
                        .semantics{collectionInfo=CollectionInfo(rows,columns)},
                        state=state,verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        items(rows,key={last-it*columns}) { line ->
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                for(col in 0 until columns){
                                    val year=last-line*columns-col
                                    if(year<first){
                                        Spacer(Modifier.weight(1f))
                                        continue
                                    }
                                    val chosen=year==month.year
                                    val fill=when {
                                        chosen -> Color(0xff007be6)
                                        current==year -> tint.copy(.115f)
                                        else -> divider.copy(.45f)
                                    }
                                    val color=when {chosen->Color.White;current==year->tint;else->ink}
                                    val label=remember(year){AnnotatedString(year.toString())}
                                    // Keep real selectable cells, but avoid a text layout and
                                    // clipping layer per number on the first visible frame.
                                    Spacer(Modifier.weight(1f).height(height)
                                        .drawBehind {
                                            drawRoundRect(fill,cornerRadius=androidx.compose.ui.geometry.CornerRadius(15.dp.toPx()))
                                            paint.typeface=if(chosen)emphasis else type
                                            paint.textSize=minOf(18.sp.toPx(),size.width*.36f)
                                            paint.color=color.toArgb()
                                            val center=(size.height-paint.ascent()-paint.descent())/2
                                            drawContext.canvas.nativeCanvas.drawText(label.text,size.width/2,center,paint)
                                        }.clickable(interactionSource=null,indication=feedback,role=Role.Button){panel.choose(year)}
                                        .semantics{
                                            text=label
                                            selected=chosen
                                            collectionItemInfo=CollectionItemInfo(line,1,col,1)
                                        })
                                }
                            }
                        }
                    }
                }
                TextButton({panel.chooser=null},Modifier.align(Alignment.End).padding(end=12.dp)){
                    Text("Cancel",fontWeight=FontWeight.Medium,fontSize=17.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TravelCalendarSheet(title:String,date:LocalDate,close:()->Unit,select:(LocalDate)->Unit) {
    AppBottomSheet(onDismissRequest=close,containerColor=canvas,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.84f).padding(horizontal=18.dp)) {
            Text(title,fontSize=28.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.7).sp)
            Spacer(Modifier.height(15.dp))
            FlightCalendar(date,LocalDate.now(),Modifier.weight(1f)) { day -> select(day);close() }
        }
    }
}

/**
 * One paint pass per month. Keep a keyboard and TalkBack target for every date while avoiding
 * dozens of font measurements and clipped graphics layers on the first frame of the IME animation.
 */
@Composable private fun DayGrid(
    start:LocalDate,pad:Int,count:Int,selectedDay:LocalDate,today:LocalDate,
    marks:Set<LocalDate>,label:DateTimeFormatter,select:(LocalDate)->Unit,
) {
    val days=remember(start){List(count){start.plusDays(it.toLong())}}
    val descriptions=remember(start,today,marks) { days.map {
        label.format(it)+(if(it==today) ", today" else "")+(if(it in marks) ", saved flight" else "")
    } }
    val tags=remember(start){days.map{"departure-$it"}}
    val strings=remember {List(31){(it+1).toString()}}
    val rows=(count+pad+6)/7
    val textColor=ink.toArgb()
    val accent=tint.toArgb()
    val paint=remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER } }
    val normal=remember {Typeface.create(Typeface.SANS_SERIF,485,false)}
    val bold=remember {Typeface.create(Typeface.SANS_SERIF,620,false)}
    val rowHeight=with(LocalDensity.current){ maxOf(45.dp,22.sp.toDp()+20.dp) }
    val feedback=ripple(bounded=false,radius=21.dp)
    androidx.compose.ui.layout.Layout(modifier=Modifier.fillMaxWidth().drawBehind {
        val c=drawContext.canvas.nativeCanvas
        val cell=size.width/7
        val h=size.height/rows
        val radius=minOf(h,cell)*.48f
        paint.textSize=minOf(21.5.sp.toPx(),cell*.535f)
        paint.typeface=normal
        val baseline=-(paint.ascent()+paint.descent())/2
        days.forEachIndexed { i,date ->
            val x=((i+pad)%7+.5f)*cell
            val y=((i+pad)/7+.5f)*h
            val active=date==selectedDay
            val marker=date==today || date in marks
            if(active || marker) {
                paint.color=if(active) 0xff008bf8.toInt() else accent
                paint.style=if(active) Paint.Style.FILL else Paint.Style.STROKE
                paint.strokeWidth=1.65.dp.toPx()
                c.drawCircle(x,y,radius,paint)
            }
            paint.style=Paint.Style.FILL
            paint.color=if(active) android.graphics.Color.WHITE else textColor
            paint.typeface=if(active || date==today) bold else normal
            c.drawText(strings[i],x,y+baseline,paint)
        }
    }.semantics { collectionInfo=CollectionInfo(rows,7) },content={
        for(i in days.indices) {
            val date=days[i]
            Spacer(Modifier.testTag(tags[i])
                .clickable(interactionSource=null,indication=feedback,role=Role.Button,
                onClickLabel="Select date"){select(date)}
                .semantics{
                    selected=date==selectedDay
                    contentDescription=descriptions[i]
                    collectionItemInfo=CollectionItemInfo((i+pad)/7,1,(i+pad)%7,1)
                })
        }
    }) { targets,limits->
        val w=limits.maxWidth
        val h=rowHeight.roundToPx()
        // Use the same cell grid as the paint pass, including remainder pixels.
        // Each date stays independently focusable. No layout or layer for empty days.
        val slots=targets.mapIndexed{i,node->
            val col=(i+pad)%7
            node.measure(Constraints.fixed((col+1)*w/7-col*w/7,h))
        }
        layout(w,h*rows){
            slots.forEachIndexed{i,slot->slot.place((i+pad)%7*w/7,(i+pad)/7*h)}
        }
    }
}
