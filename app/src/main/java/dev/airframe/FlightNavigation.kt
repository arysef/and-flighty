package dev.airframe

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

/** The source stays in the display list. No bitmaps, pixel readback or global window blur. */
internal fun Modifier.navigationBackdrop(source:GraphicsLayer?):Modifier {
    if(source==null)return this
    return drawWithContent {
        val frame=this
        source.record { frame.drawContent() }
        drawLayer(source)
    }
}

/** Sample only the strip underneath the controls. Both controls share one blur. */
@Composable
private fun BoxScope.GlassStrip(source:GraphicsLayer?,bottom:Float,dark:Boolean,rtl:Boolean) {
    if (source==null || Build.VERSION.SDK_INT<31)return
    val d=LocalDensity.current
    val blur=remember(d){with(d){val r=13.dp.toPx();BlurEffect(r,r,TileMode.Clamp)}}
    Box(Modifier.matchParentSize().drawWithCache {
        val gap=10.dp.toPx()
        val search=60.dp.toPx()
        val r=size.height/2
        val edge=size.width-gap-search
        val shape=Path().apply {
            addRoundRect(RoundRect(if(rtl)size.width-edge else 0f,0f,if(rtl)size.width else edge,size.height,CornerRadius(r)))
            addOval(Rect(Offset(if(rtl)search/2 else size.width-search/2,r),search/2))
        }
        onDrawWithContent {clipPath(shape){this@onDrawWithContent.drawContent()}}
    }) {
        Canvas(Modifier.matchParentSize().graphicsLayer{renderEffect=blur;clip=true}){
            if(source.size.width==0)return@Canvas
            val x=(size.width-source.size.width)*.5f
            val y=size.height-source.size.height+bottom
            translate(x,y){drawLayer(source)}
            drawRect(if(dark)Color(0x330b0e17) else Color(0x3affffff))
        }
    }
}

/** Small silhouettes drawn in a 32 by 28 grid. Holes reveal the actual selection material. */
@Composable private fun FlightGlyph(tab:Section,tone:Color,modifier:Modifier) {
    val plane=remember{planePath.asComposePath()}
    val compass=remember{Path().apply{
        moveTo(6f,4f);lineTo(21.6f,1.7f);quadraticTo(24f,1.6f,24f,4.3f)
        lineTo(24f,22f);quadraticTo(24f,23.9f,22.5f,24.2f);lineTo(6f,26f);close()
    }}
    val pin=remember{Path().apply{
        moveTo(0f,11f)
        cubicTo(-2f,9f,-9f,4f,-9f,-1f)
        cubicTo(-9f,-13f,9f,-13f,9f,-1f)
        cubicTo(9f,4f,2f,9f,0f,11f);close()
    }}
    Canvas(modifier.graphicsLayer{compositingStrategy=CompositingStrategy.Offscreen}){
        scale(size.width/32f,size.height/28f,pivot=Offset.Zero){
            val cut=BlendMode.Clear
            fun avatar(x:Float,y:Float,r:Float){
                val at=Offset(x,y)
                drawCircle(Color.Black,r+1.36f,at,blendMode=cut)
                drawCircle(tone,r,at)
                drawCircle(Color.Black,r*.33f,Offset(x,y-r*.23f),blendMode=cut)
                drawArc(Color.Black,180f,180f,true,Offset(x-r*.62f,y+r*.22f),Size(1.24f*r,.86f*r),blendMode=cut)
            }
            when(tab){
                Section.TRIPS->{
                    drawCircle(tone,11.64f,Offset(12.6f,13.5f))
                    translate(11.5f,13.45f) {
                        rotate(90f,Offset.Zero){scale(.53f,.54f,Offset.Zero){drawPath(plane,Color.Black,blendMode=cut)}}
                    }
                    avatar(23.7f,19.9f,7.03f)
                }
                Section.FRIENDS->{
                    translate(11f,12f) { rotate(-24f,Offset.Zero){
                        drawPath(pin,tone)
                        drawCircle(Color.Black,3.9f,Offset(0f,-1f),blendMode=cut)
                    }}
                    translate(22.1f,16f){
                        drawPath(pin,Color.Black,style=Stroke(3f),blendMode=cut)
                        drawPath(pin,tone)
                        drawCircle(Color.Black,3.23f,Offset(0f,-3.34f),blendMode=cut)
                        drawArc(Color.Black,180f,180f,true,Offset(-5.1f,.79f),Size(10.2f,7.1f),blendMode=cut)
                    }
                }
                Section.PASSPORT ->{
                    drawRoundRect(tone,Offset(9f,4f),Size(18f,22f),CornerRadius(2f))
                    drawPath(compass,Color.Black,style=Stroke(2.4f),blendMode=cut)
                    drawPath(compass,tone)
                    val line=Stroke(1.09f)
                    drawCircle(Color.Black,5.67f,Offset(14.48f,13f),style=line,blendMode=cut)
                    drawOval(Color.Black,Offset(12f,7.6f),Size(5f,10.8f),style=line,blendMode=cut)
                    drawLine(Color.Black,Offset(8.9f,13.55f),Offset(20.1f,12.45f),1.19f,blendMode=cut)
                    drawLine(Color.Black,Offset(11f,21.9f),Offset(18f,21.2f),1.3f,StrokeCap.Round,blendMode=cut)
                }
            }
        }
    }
}

@Composable internal fun BottomBar(
    modifier:Modifier=Modifier,searching:Boolean=false,backdrop:GraphicsLayer?=null,onSearch:(()->Unit)?=null
) {
    val n=nav
    val dark=night
    val rtl=LocalLayoutDirection.current==LayoutDirection.Rtl
    val feedback=LocalHapticFeedback.current
    val density=LocalDensity.current
    val bottom=WindowInsets.navigationBars.getBottom(density)+with(density){9.dp.toPx()}
    val base=when{
        backdrop==null->if(dark)Color(0xf52c2c31) else Color(0xf5fafafa)
        dark->Color(0x9a34343b)
        else->Color(0xb6f8f8fc)
    }
    val inactive=if(dark)Color(0xfffafaff) else Color(0xff22222b)
    val blue=if(dark)Color(0xff2aa7ff) else Color(0xff0061dc)
    val border=Brush.linearGradient(if(dark) listOf(Color(0x46ffffff),Color(0x0affffff),Color(0x22ffffff))
        else listOf(Color.White,Color(0x14000000),Color(0x93ffffff)))
    val selected=if(dark)Color(0xad070910) else Color(0xd8ffffff)
    var dragged by remember{mutableIntStateOf(-1)}
    val active=if(dragged!=-1)dragged else if(!searching)n.tab.ordinal else -1
    val selector=animateFloatAsState(if(active<0)n.tab.ordinal.toFloat() else active.toFloat(),
        spring(if(dragged==-1).77f else .91f,if(dragged==-1)486f else 1280f),label="Tab travel")
    val alpha=animateFloatAsState(if(active<0)0f else 1f,tween(145),label="Tab selection")
    val choose:(Section)->Unit={tab-> if(searching)n.home(tab) else n.tab=tab }
    val currentChoose by rememberUpdatedState(choose)
    // Keep the map visible along the sides of the inset cards. Text that passes
    // underneath the glass fades into the card before it reaches the system bar.
    val edge=if(!searching && (n.tab==Section.PASSPORT ||
        prefs.globeEnabled))8.dp else 0.dp
    val surface=canvas
    Box(modifier.fillMaxWidth().drawWithCache {
        val inset=edge.toPx()
        // Keep the fade tied to the glass, including with three-button
        // navigation. A percentage of the entire inset lets text peek out
        // between the controls and a tall system bar.
        val wash=Brush.verticalGradient(0f to surface.copy(alpha=0f),
            .26f to surface.copy(alpha=.74f),.46f to surface.copy(alpha=.98f),1f to surface,
            endY=(size.height-bottom-2.dp.toPx()).coerceAtLeast(1f))
        onDrawBehind{drawRect(wash,Offset(inset,0f),Size((size.width-inset*2).coerceAtLeast(0f),size.height))}
    }.safeMapSides().navigationBarsPadding().padding(vertical=9.dp),contentAlignment=Alignment.Center){
        Box(Modifier.widthIn(max=496.dp).fillMaxWidth().padding(horizontal=17.dp)) {
            GlassStrip(backdrop,bottom,dark,rtl)
            val glass=Modifier.shadow(if(backdrop==null)7.dp else 2.dp,CircleShape,clip=false)
                .clip(CircleShape).background(base).border(.84.dp,border,CircleShape)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Row(Modifier.weight(1f).then(glass).heightIn(min=60.dp).padding(4.dp)
                    .selectableGroup().pointerInput(rtl){
                        fun pick(x:Float){
                            val index=(3f*x/size.width).toInt().coerceIn(0,2)
                            val target=if(rtl)2-index else index
                            if(target!=dragged){
                                if(dragged>=0)feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                dragged=target
                            }
                        }
                        detectHorizontalDragGestures(onDragStart={pick(it.x)},onDragCancel={dragged=-1},
                            onDragEnd={ val target=dragged;dragged=-1
                                if(target>=0)currentChoose(Section.entries[target]) }){change,_ ->
                            pick(change.position.x)
                        }
                    }.drawBehind{
                        val third=size.width/3f
                        val i=selector.value
                        val x=if(rtl)2f-i else i
                        val stretch=third*.071f*abs(sin(i*PI.toFloat()))
                        val r=CornerRadius(size.height*.5f)
                        drawRoundRect(selected,Offset(x*third-stretch,0f),Size(third+2*stretch,size.height),
                            r,alpha=alpha.value)
                    },verticalAlignment=Alignment.CenterVertically) {
                    for(tab in Section.entries) {
                        val chosen=active==tab.ordinal
                        val content by animateColorAsState(if(chosen)blue else inactive,tween(132),label="Tab color")
                        val interaction=remember{MutableInteractionSource()}
                        val pressed by interaction.collectIsPressedAsState()
                        val iconSize=animateFloatAsState(if(pressed).87f else if(chosen)1.05f else 1f,
                            spring(.62f,652f),label="Tab press")
                        Column(Modifier.weight(1f).clip(CircleShape)
                            .semantics { this.selected=chosen }
                            .combinedClickable(interactionSource=interaction,indication=null,role=Role.Tab,
                                onLongClickLabel=if(chosen)"Back to map" else null,
                                onLongClick=if(chosen && !searching){{n.returnToMap()}} else null,
                                onClick={choose(tab)})
                            .heightIn(min=52.dp).padding(vertical=3.dp,horizontal=1.dp),
                            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                            FlightGlyph(tab,content,Modifier.size(28.dp,25.dp).graphicsLayer{
                                scaleX=iconSize.value;scaleY=iconSize.value
                            })
                            BasicText(tab.title,style=TextStyle(fontSize=11.sp,lineHeight=14.sp,
                                fontWeight=FontWeight.SemiBold,color=content),maxLines=1,
                                autoSize=TextAutoSize.StepBased(8.sp,11.sp,.5.sp))
                        }
                    }
                }
                Box(Modifier.size(60.dp).testTag("search-button").then(glass).clickable(interactionSource=null,indication=MapPress,role=Role.Button) {
                    if(searching)onSearch?.invoke() else n.go(Page.Search)
                },contentAlignment=Alignment.Center){
                    Icon(Icons.Rounded.Search,if(searching)"New search" else "Search",Modifier.size(29.dp),
                        tint=if(searching)blue else inactive)
                }
            }
        }
    }
}
