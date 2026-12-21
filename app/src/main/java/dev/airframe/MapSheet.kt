package dev.airframe

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.*

internal enum class HomeStop { RAISED, MIDDLE, LOWERED }

/** Home shares one panel height across three independently scrolling lists.
 * The height must work with a single row or an empty list. Detail screens keep
 * their map space in the first scrolling item and extend below that on a pull. */
@Stable
internal class MapSheet(
    private val scroll: LazyListState,
    private val scope: CoroutineScope,
    private val resting: MutableState<Boolean>,
    private val density: Float,
    val header: Int,
    private val travel: Float,
    private val stretch: Float,
    private val home:MutableState<HomeStop>?=null,
) : NestedScrollConnection {
    private var animation: Job? = null
    private val gap get() = (if(home==null && scroll.firstVisibleItemIndex == 0)
        min(header,scroll.firstVisibleItemScrollOffset) else header).toFloat()
    private var raw = when(home?.value) {
        HomeStop.RAISED -> 0f
        HomeStop.MIDDLE -> gap
        HomeStop.LOWERED -> gap+travel
        null -> if(resting.value) gap+travel else 0f
    }
    private var dragged = false
    private var y by mutableFloatStateOf(raw)
    val distance get() = y.roundToInt()
    val homeList get()=home!=null
    val lowered by derivedStateOf { y > gap + travel * .5f }
    val stopExtension get()=if(lowered)travel.roundToInt() else 0
    val detached by derivedStateOf { home==null && gap > 0 && y > 1f }
    val raised by derivedStateOf { home!=null && y < 1f }
    val extra get() = (distance - gap.roundToInt()).coerceAtLeast(0)
    val visible by derivedStateOf {
        if (home==null && scroll.firstVisibleItemIndex == 0)
            (header - scroll.firstVisibleItemScrollOffset).coerceAtLeast(0)
        else 0
    }

    private fun drag(by: Float): Offset {
        animation?.cancel()
        val before = raw
        raw = (raw + by).coerceAtLeast(0f)
        // Diminishing resistance past the lower stop. Preserve finger displacement
        // for a reversal before release rather than compounding the resistance.
        val limit=gap+travel
        val excess = (raw - limit).coerceAtLeast(0f)
        y = min(raw, limit) + excess / (2.38f + excess / stretch)
        // A scroll-to action can send a drag without a fling. Once the
        // list takes over at the top, that position must survive a tab change.
        if(home!=null && raw==0f)home.value=HomeStop.RAISED
        return Offset(0f, raw - before)
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y == 0f) return Offset.Zero
        dragged = true
        animation?.cancel()
        if (raw > 0f || (available.y > 0f && !scroll.canScrollBackward)) return drag(available.y)
        return Offset.Zero
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available.y > 0f && !scroll.canScrollBackward)
            return drag(available.y)
        return Offset.Zero
    }

    // A drag starting on a pinned title moves the whole sheet. The first
    // visible row and its pixel offset stay untouched until the title returns.
    fun moveTitle(by:Float) {
        val overshoot=-(raw+by)
        drag(by)
        if(overshoot>0 && visible>0)scroll.dispatchRawDelta(min(overshoot,visible.toFloat()))
    }
    // Raising a lowered card can cross its ordinary stop by a few dp before
    // lift-off. Giving that residual movement to a full list fling sends the
    // flight past the finger and consumes the next tap while it springs back.
    // Keep long lifts and swipes that start at the ordinary stop scrollable.
    private fun raisedPastStop():Boolean {
        if(!resting.value || y!=0f || gap>min(88f*density,header*.32f))return false
        resting.value=false
        animation?.cancel()
        if(gap>0f)animation=scope.launch {
            withFrameNanos { }
            scroll.animateScrollBy(-gap,tween(172))
        }
        return true
    }

    // A short flick moves to the adjacent height. Long drags can cross both.
    // Flinging inside a raised list still belongs to LazyColumn.
    private fun finishHome(velocity:Float) {
        val from=home?.value ?:return
        val middle=gap
        val speed=415f*density
        val target=when {
            velocity>speed -> when {
                from==HomeStop.RAISED && y<middle+travel*.43f -> middle
                y<middle*.61f -> middle
                else -> middle+travel
            }
            velocity < -speed -> when {
                from==HomeStop.LOWERED && y>middle*.63f -> middle
                y>middle+travel*.42f -> middle
                else -> 0f
            }
            y>middle+travel*(if(from==HomeStop.LOWERED).59f else .41f) -> middle+travel
            y<middle*(if(from==HomeStop.RAISED).56f else .46f) -> 0f
            else -> middle
        }
        moveTo(target,velocity)
    }

    fun releaseTitle(velocity:Float) {
        if(home!=null){finishHome(velocity);return}
        if(raisedPastStop())return
        val g=gap
        if(y==0f && visible in 1 until header) {
            val remaining=if(velocity < -415f*density || g>=header*.5f)visible else visible-header
            animation=scope.launch {
                scroll.animateScrollBy(remaining.toFloat(),spring(dampingRatio=.93f,stiffness=375f))
            }
            resting.value=false
            return
        }
        val stop=when {
            velocity > 415f*density -> if(g>0 && y<g*.65f)g else g+travel
            velocity < -415f*density -> if(y>g+travel*.38f) g else 0f
            y>g+travel*.46f -> g+travel
            y>g*.48f -> g
            else -> 0f
        }
        moveTo(stop,velocity)
    }

    fun settle(low:Boolean,velocity:Float=0f) =
        moveTo(if(low)gap+travel else if(home!=null)gap else 0f,velocity)

    private fun moveTo(target:Float,velocity:Float) {
        animation?.cancel()
        dragged = false
        resting.value = target > gap
        if(home!=null){
            home.value=when {
                target<=0f -> HomeStop.RAISED
                target>gap -> HomeStop.LOWERED
                else -> HomeStop.MIDDLE
            }
            if(abs(target-y)<.5f){y=target;raw=target;return}
        }
        animation = scope.launch {
            animate(y, target, velocity.coerceIn(-1800f*density,1800f*density),
                animationSpec = spring(dampingRatio = .84f, stiffness = 370f, visibilityThreshold = .48f)) { p, _ ->
                raw = p.coerceIn(0f,gap + travel + stretch)
                y = raw
            }
            y = target
            raw = target
        }
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (!dragged) return Velocity.Zero
        dragged = false
        val velocity = available.y
        if(home!=null){
            if(y<=0f && (velocity<=0f || scroll.canScrollBackward)) {
                home.value=HomeStop.RAISED
                return Velocity.Zero
            }
            finishHome(velocity)
            return Velocity(0f,velocity)
        }
        if (raisedPastStop())return Velocity(0f,velocity)
        if (y > 0f || (velocity > 460f*density && !scroll.canScrollBackward)) {
            if (gap > 0) {
                releaseTitle(velocity)
                return Velocity(0f,velocity)
            }
            val down = when {
                abs(velocity) > 415f*density -> velocity > 0f
                else -> y > travel * (if (resting.value) .59f else .41f)
            }
            settle(down, velocity)
            return Velocity(0f,velocity)
        }
        resting.value = false
        return Velocity.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        if(home!=null)return Velocity.Zero
        if (y == 0f && visible in 1 until header && scroll.canScrollForward && animation?.isActive != true) {
            val remaining = if (visible > .5f*header) visible-header else visible
            animation = scope.launch {
                withFrameNanos { }
                scroll.animateScrollBy(remaining.toFloat(), spring(dampingRatio=.93f,stiffness=375f))
            }
        }
        return Velocity.Zero
    }
}

// The home tabs share a map detent. Keep the map still when the user changes tabs,
// including on compact screens and in a resized activity.
@Composable
internal fun homeMapHeight(width: Dp, height: Dp, inset: Dp): Dp {
    val density = LocalDensity.current
    val bar = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    // Leave the first transfer link clear of the floating tabs at larger type sizes.
    val firstTrip = 362.dp + 184.dp * (density.fontScale - 1f).coerceIn(0f,.55f)
    val target = if (width > height) height * .31f else
        minOf(height * if (height < 700.dp) .35f else .416f, height - firstTrip - bar)
            .coerceIn(maxOf(164.dp,inset+143.dp).coerceAtMost(478.dp), 478.dp)
    return target.coerceAtLeast(inset).coerceAtMost((height - 104.dp).coerceAtLeast(inset))
}

@Composable
internal fun rememberMapSheet(
    scroll: LazyListState, top: Dp, inset: Dp, height: Dp, home: Boolean = false,
    minimum: Dp = 188.dp, active:Boolean=true, lowerLimit:Float=.665f, stretch:Dp=56.dp,
): MapSheet {
    val density=LocalDensity.current
    val saved=rememberSaveable { mutableStateOf(false) }
    val stop=if(home)nav.homeStop else null
    val bottom=WindowInsets.navigationBars.getBottom(density)
    val h=with(density) { (top-inset).roundToPx() }
    val range=with(density) {
        // Reserve the first flight's clock row and a touch gap above the tabs.
        val safe=if(home)maxOf(minimum,179.dp+76.dp*fontScale.coerceIn(.9f,1.55f)) else minimum
        val lower=min(height.toPx()*lowerLimit,height.toPx()-safe.toPx()-bottom)
        // Always leave the draggable title reachable above the bottom tabs,
        // even on small screens in landscape and split-screen windows.
        val room=(height-top-104.dp).toPx()-bottom
        (lower-top.toPx()).coerceIn(min(52.dp.toPx(),room).coerceAtLeast(0f),room.coerceAtLeast(0f))
    }
    val scope=rememberCoroutineScope()
    val sheet=remember(scroll,density,h,range,active,stretch) {
        MapSheet(scroll,scope,saved,density.density,h,range,with(density){stretch.toPx().coerceAtLeast(1f)},stop)
    }
    // Search keeps the presenting list alive. An add should reveal the trip even
    // when this same panel was lowered before opening the search.
    val reveal=if(home && active)nav.justAdded else null
    LaunchedEffect(reveal,sheet) {
        if(reveal!=null)sheet.settle(false)
    }
    if(home && active && LocalPanelVisible.current) {
        val reset=nav.backToMap
        LaunchedEffect(reset,sheet,scroll) {
            reset.collectLatest {
                sheet.settle(false)
                if(scroll.canScrollBackward)scroll.animateScrollToItem(0)
            }
        }
    }
    val contacts=nav.mapContacts
    BackHandler(active && LocalPanelVisible.current && (sheet.lowered || sheet.detached || sheet.raised)) {
        contacts.cancelPending()
        sheet.settle(false)
    }
    return sheet
}

@Composable
internal fun Modifier.mapHandle(sheet: MapSheet):Modifier {
    val delta=rememberDraggableState { sheet.moveTitle(it) }
    return draggable(delta,Orientation.Vertical,
        onDragStopped={v->sheet.releaseTitle(v)})
}

/** Keep the artwork edge to edge. The side buttons and list items must
 * avoid the landscape navigation strip and the phone's camera cutout. */
@Composable internal fun horizontalMapTools():Boolean {
    val bounds=LocalWindowInfo.current.containerSize
    return bounds.width>bounds.height && bounds.height<with(LocalDensity.current){530.dp.toPx()}
}

@Composable internal fun mapSides():MapSides {
    val d=LocalDensity.current
    val direction=LocalLayoutDirection.current
    val safe=WindowInsets.safeDrawing
    val left=safe.getLeft(d,direction)/d.density
    val right=safe.getRight(d,direction)/d.density
    val horizontal=horizontalMapTools()
    return remember(left,right,horizontal,direction){MapSides(left,right,horizontal,direction==LayoutDirection.Rtl)}
}

@Composable internal fun Modifier.safeMapSides()=
    windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))

// Move the clipping boundary as well as the drawing. This gives the actual map
// all touches in the exposed area, including simultaneous pan and pinch.
@Composable internal fun Modifier.flightSheet(sheet: MapSheet, surface: Color): Modifier = this
    .offset { IntOffset(0, sheet.visible + sheet.distance) }
    // The list must also know its visible height. A full-screen list shifted
    // down can otherwise put keyboard focus or a screen reader's next row
    // behind the tab bar and treat it as fully visible.
    .then(if(!sheet.homeList)Modifier else Modifier.layout{child,bounds->
        val inset=sheet.distance.coerceIn(0,bounds.maxHeight-1)
        val height=bounds.maxHeight-inset
        val list=child.measure(bounds.copy(minHeight=height,maxHeight=height))
        layout(list.width,bounds.maxHeight){list.placeRelative(0,0)}
    })
    .clip(RoundedCornerShape(topStart = 29.dp, topEnd = 29.dp))
    .background(surface)
    .safeMapSides()
    .offset { IntOffset(0, -sheet.visible) }
    .nestedScroll(sheet)
    .semantics {
        customActions = listOf(CustomAccessibilityAction(if (sheet.lowered) "Show more content" else "Show more map") {
            sheet.settle(!sheet.lowered)
            true
        })
    }

internal fun Modifier.mapPreview(top: Dp, sheet: MapSheet) = layout { measurable, constraints ->
    val h=(top.roundToPx()+sheet.extra).coerceIn(constraints.minHeight,constraints.maxHeight)
    val child=measurable.measure(constraints.copy(minHeight=h,maxHeight=h))
    layout(child.width,child.height){child.placeRelative(0,0)}
}

internal fun Modifier.mapSemantics(description: String, open: (() -> Unit)?): Modifier = semantics {
    if (open == null) contentDescription = description
    else {
        contentDescription = "Expand map"
        stateDescription = description
        onClick("Expand map") { open(); true }
    }
}
