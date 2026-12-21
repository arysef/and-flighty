package dev.airframe

import android.os.Build
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/** A Material sheet has its own window. Set the contrast there too so a
 * dark app on a light phone keeps the Back and Home buttons visible.
 * Keep the system flags of the activity underneath the sheet intact. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun AppBottomSheet(
    onDismissRequest:()->Unit,
    modifier:Modifier=Modifier,
    sheetState:SheetState=rememberModalBottomSheetState(),
    containerColor:Color=canvas,
    contentColor:Color=contentColorFor(containerColor),
    dragHandle:(@Composable ()->Unit)?={BottomSheetDefaults.DragHandle()},
    properties:ModalBottomSheetProperties=ModalBottomSheetDefaults.properties,
    content:@Composable ColumnScope.()->Unit,
) {
    ModalBottomSheet(onDismissRequest,modifier,sheetState,containerColor=containerColor,
        contentColor=contentColor,dragHandle=dragHandle,properties=properties) {
        val view=LocalView.current
        val window=(view.parent as? DialogWindowProvider)?.window
        if(window!=null){
            val light=containerColor.luminance()>.5f
            val buttons=remember(window,view){WindowCompat.getInsetsController(window,view)}
            SideEffect{
                if(Build.VERSION.SDK_INT<29){
                    // Android 9 also supplies a separate dark strip above
                    // these dialogs. Keep its clock and connectivity legible.
                    @Suppress("DEPRECATION")
                    window.statusBarColor=0x99000000.toInt()
                    buttons.isAppearanceLightStatusBars=false
                    @Suppress("DEPRECATION")
                    window.navigationBarColor=if(light)0xe6ffffff.toInt() else 0x99000000.toInt()
                }
                buttons.isAppearanceLightNavigationBars=light
            }
        }
        content()
    }
}
