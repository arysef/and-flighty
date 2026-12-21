package dev.airframe

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.*

internal val LocalPreferencePane=staticCompositionLocalOf{false}
internal data class SheetRoute(val entry:Entry,val level:Int=0,val preferences:Boolean=false)
internal val Page.preferencesPane get()=when(this) {
    Page.Alerts,Page.FriendAlerts,Page.LiveProgress,Page.WhatsNew,Page.MapPreferences,
    Page.Appearance,Page.Units,Page.IconsPage,Page.About,Page.Archive,Page.Calendars,Page.Forwarding,
    Page.TripIt,Page.AccountData,Page.ImportGuides,is Page.Widgets -> true
    else -> false
}

/** Keep the presenting screen alive while a sheet moves. Its scroll, camera and
 * lowered sheet remain intact. A settings push moves only the top sheet. */
@Composable internal fun PresentedSheet(route:SheetRoute?,holder:SaveableStateHolder,presenting:MutableTransitionState<Boolean>) {
    val n=nav
    BackHandler(enabled=route!=null){n.back()}
    var previous by remember{mutableStateOf<SheetRoute?>(null)}
    if(route!=null && previous!=route)SideEffect{previous=route}
    val target=route?:previous
    // These sheets contain text from the top edge down. Slide an opaque
    // surface over the map so the old itinerary never bleeds through it.
    val fullSlide=target?.entry?.page.let{it is Page.Report || it==Page.Search}
    AnimatedVisibility(visibleState=presenting,
        enter=if(fullSlide)slideInVertically(tween(319,easing=CubicBezierEasing(.22f,.82f,.23f,1f))){it}
            else slideInVertically(tween(279,easing=LinearOutSlowInEasing)){it*3/4}+fadeIn(tween(128)),
        exit=if(fullSlide)slideOutVertically(tween(264,easing=FastOutSlowInEasing)){it}
            else slideOutVertically(tween(224,easing=FastOutSlowInEasing)){it}+fadeOut(tween(192,delayMillis=26))) {
        if(target!=null) {
            AnimatedContent(target,contentKey={it.entry.id},label="Sheet navigation",transitionSpec={
                val close=targetState.level<initialState.level
                val spec=tween<IntOffset>(302,easing=CubicBezierEasing(.28f,.15f,.2f,1f))
                val change=if(close) {
                    (slideInHorizontally(spec){-it/4}+fadeIn(tween(166))) togetherWith
                        slideOutHorizontally(spec){it}
                }else {
                    slideInHorizontally(spec){it} togetherWith
                        (slideOutHorizontally(spec){-it/4}+fadeOut(tween(210)))
                }
                change.apply{targetContentZIndex=if(close)-1f else 1f}.using(null)
            }){shown->
                holder.SaveableStateProvider(shown.entry.id) {
                    val top=shown.entry.page
                    if(shown.preferences && shown.level>0) {
                        CompositionLocalProvider(LocalPreferencePane provides true){
                            PullToDismiss("preference-pane",close=n::back){PageContent(top,n.tab)}
                        }
                    } else PageContent(top,n.tab)
                }
            }
        }
    }
}

private val LocalSheetPull=staticCompositionLocalOf<SearchPull?>{null}

@Composable internal fun Modifier.pullTitle():Modifier {
    val pull=LocalSheetPull.current?:return this
    return searchHandle(pull)
}

/** Body gestures reach the sheet only after the current list consumes its
 * scroll. A direct drag on the header works from any scroll position. */
@Composable internal fun PullToDismiss(
    tag:String,
    rounded:Boolean=true,
    entryId:String?=null,
    close:()->Unit,
    content:@Composable ()->Unit,
) {
    val n=nav
    val window=LocalWindowInfo.current.containerSize
    val density=LocalDensity.current
    val scope=rememberCoroutineScope()
    val opened=entryId?:remember{n.stack.last().id}
    val keyboard=LocalSoftwareKeyboardController.current
    val focus=LocalFocusManager.current
    val finish by rememberUpdatedState(close)
    val pull=remember(window.height,density,opened){
        SearchPull(scope,density.density,window.height.coerceAtLeast(1).toFloat()){
            if(n.stack.last().id==opened){
                focus.clearFocus()
                keyboard?.hide()
                finish()
            }
        }
    }
    val top=RoundedCornerShape(topStart=30.dp,topEnd=30.dp)
    Box(Modifier.fillMaxSize().drawBehind {
        drawRect(Color.Black,alpha=(1f-pull.fraction*2.15f).coerceIn(.22f,1f))
    }.pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}}) {
        val border=if(rounded) Modifier.statusBarsPadding().padding(top=8.dp).clip(top) else Modifier
        Box(Modifier.fillMaxSize().testTag(tag).graphicsLayer{
            translationY=pull.distance
            if(!rounded){
                shape=top
                clip=pull.distance>0
            }
        }.then(border).background(canvas).nestedScroll(pull)){
            CompositionLocalProvider(LocalSheetPull provides pull){content()}
        }
    }
}

/** Only a direct gesture can dismiss this page. Momentum from a long list
 * scrolling back to its beginning must never close the search. */
@Stable internal class SearchPull(
    private val scope:CoroutineScope, private val scale:Float,private val height:Float,
    private val finish:()->Unit,
):NestedScrollConnection {
    private var springBack:Job?=null
    private var released=false
    private var closing=false
    private var listRoom=Float.POSITIVE_INFINITY
    private var dragRoom=Float.POSITIVE_INFINITY
    fun listHeight(pixels:Int){
        listRoom=if(pixels>0)pixels.toFloat() else Float.POSITIVE_INFINITY
    }
    var distance by mutableFloatStateOf(0f)
        private set
    val fraction get()=(distance/height).coerceIn(0f,1f)
    fun drag(delta:Float):Float {
        if(closing)return 0f
        released=false
        springBack?.cancel()
        val old=distance
        // Insets can change during this drag. Never make the gesture longer
        // when the keyboard disappears before the finger lifts.
        dragRoom=if(old==0f)listRoom else min(listRoom,dragRoom)
        distance=(distance+delta).coerceIn(0f,height)
        return distance-old
    }
    fun release(velocity:Float) {
        if(closing || released || distance<=0f)return
        released=true
        if(acceptSheetPull(distance,velocity,scale,height,dragRoom)){
            closing=true
            finish()
            return
        }
        springBack=scope.launch{
            animate(distance,0f,velocity.coerceIn(-1400f*scale,315f*scale),
                spring(dampingRatio=.89f,stiffness=415f)) { v,_->distance=v.coerceAtLeast(0f) }
            distance=0f
        }
    }
    override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset =
        if(source==NestedScrollSource.UserInput && distance>0f) Offset(0f,drag(available.y)) else Offset.Zero
    override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset =
        if(source==NestedScrollSource.UserInput && available.y>0f)Offset(0f,drag(available.y)) else Offset.Zero
    override suspend fun onPreFling(available:Velocity):Velocity {
        if(distance<=0f || released)return Velocity.Zero
        release(available.y)
        return Velocity(0f,available.y)
    }
}

internal fun acceptSheetPull(distance:Float,velocity:Float,scale:Float,height:Float,room:Float):Boolean {
    val normal=min(height*.245f,164f*scale)
    val threshold=min(normal,max(48f*scale,room*.38f))
    return velocity> -390f*scale && (distance>threshold || distance>30f*scale && velocity>920f*scale)
}

@Composable internal fun Modifier.searchHandle(pull:SearchPull):Modifier {
    val state=rememberDraggableState{pull.drag(it)}
    return draggable(state,Orientation.Vertical,onDragStopped={v->pull.release(v)})
}
