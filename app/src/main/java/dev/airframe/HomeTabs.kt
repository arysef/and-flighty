package dev.airframe

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.delay

/** Only the projected route under the currently visible sheet. This is scoped
 * to one Home visit and account. It never contains a flight or account ID. */
internal class LabelPosition(val label:MapLabel,val dx:Float,val dy:Float,val visibility:Float=1f)
internal class TransitLine(val points:List<Vector3>) {
    val labels=ArrayList<LabelPosition>()
}
internal class TabMap {
    var line:TransitLine?=null
    var network:TransitLayer?=null
}
internal val LocalTabMap=staticCompositionLocalOf<TabMap?> { null }

/**
 * Measure the first Passport panel after Home settles. A precomposed slot
 * is never placed. Its list cannot draw, take focus, or intercept taps, and
 * the globe is created only on activation with the current camera and sheet.
 * Navigation and changes to the active account discard the whole host.
 */
@Composable internal fun HomeTabs(section: Section) = key(state.library.cloud.accountId) {
    val n = nav
    val holder = rememberSaveableStateHolder()
    val activity=androidx.activity.compose.LocalActivity.current as? FlightsActivity
    val layout = remember { SubcomposeLayoutState() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val passport: @Composable () -> Unit = {
        WarmPanel(hidden=n.tab!=Section.PASSPORT,after=260L){
            holder.SaveableStateProvider(Section.PASSPORT.name) { Home(Section.PASSPORT) }
        }
    }
    val visible = n.page == Page.Home && section != Section.PASSPORT
    LaunchedEffect(visible, size) {
        if (visible && size.width > 0 && size.height > 0) {
            delay(1150)
            withFrameNanos { }
            if (activity?.readyForLayout!=true || n.page != Page.Home || n.tab == Section.PASSPORT) return@LaunchedEffect
            val slot = layout.precompose(Section.PASSPORT, passport)
            val bounds = Constraints.fixed(size.width, size.height)
            for (i in 0 until slot.placeablesCount) slot.premeasure(i, bounds)
        }
    }

    val map = remember { TabMap() }
    CompositionLocalProvider(LocalTabMap provides map) {
        SubcomposeLayout(layout, Modifier.fillMaxSize().onSizeChanged { size = it }) { bounds ->
            val body = if (section == Section.PASSPORT) subcompose(section, passport)
            else subcompose(section) { holder.SaveableStateProvider(section.name) { Home(section) } }
            val tab = body.single().measure(bounds)
            layout(tab.width, tab.height) { tab.place(0, 0) }
        }
    }
}
