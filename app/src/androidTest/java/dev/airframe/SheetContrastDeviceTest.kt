package dev.airframe

import android.os.Build
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SheetContrastDeviceTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()

    @Test @OptIn(ExperimentalMaterial3Api::class)
    fun sheetButtonsFollowTheSheetWithoutChangingTheUnderlyingActivity() {
        var modal:Window?=null
        val background=mutableStateOf<Color?>(Color(0xff15151c))
        fun iconsOnLight(w:Window)=WindowCompat.getInsetsController(w,w.decorView)
            .isAppearanceLightNavigationBars
        val original=ui.runOnIdle {iconsOnLight(ui.activity.window)}
        ui.setContent {
            background.value?.let { color->
                AppBottomSheet(onDismissRequest={background.value=null},containerColor=color) {
                    val view=LocalView.current
                    SideEffect{modal=(view.parent as DialogWindowProvider).window}
                    Text("Sheet")
                }
            }
        }
        for(light in listOf(false,true,false)){
            ui.runOnIdle {background.value=if(light)Color.White else Color(0xff15151c)}
            ui.waitForIdle()
            ui.runOnIdle {
                val window=checkNotNull(modal)
                assertNotSame(ui.activity.window,window)
                assertEquals(light,iconsOnLight(window))
                if(Build.VERSION.SDK_INT<29){
                    assertFalse(WindowCompat.getInsetsController(window,window.decorView).isAppearanceLightStatusBars)
                    @Suppress("DEPRECATION")
                    assertEquals(light,android.graphics.Color.green(window.navigationBarColor)>180)
                }
            }
        }
        ui.runOnIdle {background.value=null}
        ui.waitForIdle()
        assertEquals(original,ui.runOnIdle{iconsOnLight(ui.activity.window)})
    }
}
