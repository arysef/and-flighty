package dev.airframe

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// Keep press feedback local to the control. A large row needs much less
// scaling than a small button for the same visual displacement.
internal val MapPress=PressFeedback(.92f)
internal val RowPress=PressFeedback(.981f)
internal data class PressFeedback(private val amount:Float) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Touch(interactionSource,amount)
    private class Touch(private val source: InteractionSource,private val amount:Float) : Modifier.Node(), DrawModifierNode {
        private val scale = Animatable(1f)
        private var outlined = false
        override fun onAttach() {
            outlined = false
            coroutineScope.launch {
                scale.snapTo(1f)
                source.interactions.collectLatest { change ->
                    when(change) {
                        is FocusInteraction.Focus, is HoverInteraction.Enter -> outlined=true
                        is FocusInteraction.Unfocus, is HoverInteraction.Exit -> outlined=false
                    }
                    val down=change is PressInteraction.Press
                    if(down)scale.snapTo(amount)
                    else scale.animateTo(if(outlined).98f else 1f,tween(155,easing=FastOutSlowInEasing))
                }
            }
        }
        override fun ContentDrawScope.draw() {
            scale(scale.value) {
                this@draw.drawContent()
                if(outlined)drawRoundRect(Color.White.copy(.75f),cornerRadius=CornerRadius(if(amount>.95f)14.dp.toPx() else size.minDimension/2f),
                    style=Stroke(2.dp.toPx()))
            }
        }
    }
}

internal fun Modifier.mapPress(click:()->Unit) = clickable(interactionSource=null,
    indication=MapPress,role=Role.Button,onClick=click)
