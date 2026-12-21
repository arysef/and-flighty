package dev.airframe

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.SizeF
import android.view.View
import android.widget.ImageView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Exercise a real AppWidgetHost on a disposable emulator. Cleanup is limited to our test host. */
@RunWith(AndroidJUnit4::class)
class WidgetHostTest {
    @get:Rule val ui=createAndroidComposeRule<FlightsActivity>()
    private val device get()=InstrumentationRegistry.getInstrumentation()
    private fun shell(cmd:String)=ParcelFileDescriptor.AutoCloseInputStream(device.uiAutomation
        .executeShellCommand(cmd)).bufferedReader().use{it.readText().trim()}
    private val repo get()=ui.activity.repository()
    @Before fun guard(){
        Assume.assumeTrue(ui.activity.packageName=="dev.airframe.personal.debug" && Build.HARDWARE=="ranchu")
        Assume.assumeTrue(shell("getprop ro.kernel.qemu")=="1")
        runBlocking{repo.waitReady()}
        Assume.assumeTrue(repo.ui.value.settings.sample && !repo.ui.value.connected)
        // A prior scenario may have removed the airborne leg altogether.
        // Only restore our debug sample, never a connected library.
        if (android.os.Build.HARDWARE=="ranchu" &&
            repo.ui.value.library.visible.none { it.id=="coast" && it.end >= System.currentTimeMillis()+30*MINUTE }) {
            runBlocking { repo.resetDemo() }
            ui.waitForIdle()
        }
    }
    @Test fun clickWidgetThroughHostOpensSavedFlightAndPassport(){
        val context=ui.activity
        val manager=AppWidgetManager.getInstance(context)
        val hostId=0x442064
        val pkg=context.packageName
        val installed=manager.installedProviders.filter{it.provider.packageName==pkg}
        assertEquals(WidgetKind.entries.size,installed.size)
        val host=ui.runOnUiThread{AppWidgetHost(context,hostId)}
        val ids=mutableListOf<Int>()
        fun sizes(w:Int,h:Int)=Bundle().apply{
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,w)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,h)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH,w)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT,h)
            putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY,AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
            if(Build.VERSION.SDK_INT>=31)putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES,
                arrayListOf(SizeF(w.toFloat(),h.toFloat()),SizeF(343f,162f)))
        }
        val user=shell("am get-current-user").toInt()
        val bindPermission=shell("appwidget grantbind --package $pkg --user $user")
        try {
            assertFalse(bindPermission,bindPermission.contains("ERROR"))
            ui.runOnUiThread {host.startListening()}
            for(kind in listOf(WidgetKind.NEXT,WidgetKind.PASS,WidgetKind.MEMORY)) {
                val id=host.allocateAppWidgetId()
                ids+=id
                assertTrue("bind "+kind.route,manager.bindAppWidgetIdIfAllowed(id,kind.component(context),sizes(260,145)))
                val view=ui.runOnUiThread{host.createView(context,id,manager.getAppWidgetInfo(id))}
                runBlocking{TripWidgets.publish(context.applicationContext,repo,true)}
                // RemoteViews can be rebound asynchronously during a resize. Sample the
                // same actual view, size, and listener in a single main-thread turn.
                fun readyWidth(): Int? {
                    val tap=view.findViewById<View>(R.id.tile_tap) ?: return null
                    if (!tap.hasOnClickListeners() || tap.contentDescription.isNullOrBlank() ||
                        view.findViewById<View>(R.id.tile_hint)?.visibility!=View.GONE) return null
                    return view.findViewById<ImageView>(R.id.tile_art)?.drawable?.intrinsicWidth
                }
                var first:Int?=null
                ui.waitUntil(7000){ui.runOnUiThread{first=readyWidth();first!=null}}
                manager.updateAppWidgetOptions(id,sizes(135,125))
                runBlocking{TripWidgets.publish(context.applicationContext,repo)}
                ui.waitUntil(7000){
                    ui.runOnUiThread {
                        val next=readyWidth()
                        if(next==null || next==first) false
                        else {
                            assertTrue(kind.route,view.findViewById<View>(R.id.tile_tap).performClick())
                            true
                        }
                    }
                }
                if(kind==WidgetKind.MEMORY){
                    ui.waitUntil(7000){ui.onAllNodesWithTag("passport-list").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithText("All-Time").assertIsDisplayed()
                }else{
                    ui.waitUntil(7000){ui.onAllNodesWithContentDescription("Close flight").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithText("AA 16").assertExists()
                    ui.onNodeWithContentDescription("Close flight").performClick()
                }
            }
        }finally{
            ui.runOnUiThread{
                for(id in ids)host.deleteAppWidgetId(id)
                host.stopListening()
                host.deleteHost()
            }
            shell("appwidget revokebind --package $pkg --user $user")
        }
    }
    @Test fun sampleRendersAndInAppPrivacyControls(){
        val time=java.time.Instant.parse("2026-12-19T04:00:00Z").toEpochMilli()
        val state=repo.ui.value.copy(library=Sample.library(repo.index,time))
        val context=ui.activity
        val folder=File(context.cacheDir,"widget-samples")
        val save=InstrumentationRegistry.getArguments().getString("render")=="yes"
        if(save)folder.mkdirs()
        for(kind in WidgetKind.entries){
            val original=widgetData(state,kind,false,time)
            for((w,h)in listOf(345 to 160,156 to 152,257 to 66,118 to 108,540 to 270,232 to 130)){
                val data=if(w==232)original.copy(primary="Gate C113  ·  INTERNATIONAL",secondary="Seat 14F  ·  DEMO42",
                    arrival="11:59 PM +1",badge="Last known")else original
                val b=drawTripTile(context,if(kind==WidgetKind.MEMORY)repo.map else null,kind,data,
                    w.toFloat(),h.toFloat(),night=w!=156)
                assertTrue(b.width*b.height<272000)
                assertTrue(android.graphics.Color.alpha(b.getPixel(b.width/2,b.height/2))>230)
                if(save)File(folder,"${kind.route}-$w.png").outputStream().use{b.compress(Bitmap.CompressFormat.PNG,100,it)}
            }
        }
        try{
            ui.onNodeWithContentDescription("Settings").performClick()
            ui.onNodeWithText("Home Screen Widgets").performScrollTo().performClick()
            ui.waitUntil(5000){ui.onAllNodesWithTag("widget-preview-next").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("Show Friends’ Flights").performScrollTo().performClick()
            ui.waitUntil(5000){repo.ui.value.settings.widgetHomeFriends!=state.settings.widgetHomeFriends}
            ui.onNodeWithContentDescription("Back").performClick()
            ui.onNodeWithText("Lock Screen Widgets").performScrollTo().performClick()
            ui.onNodeWithText("Show seat and booking code").performScrollTo().performClick()
            ui.waitUntil(5000){repo.ui.value.settings.widgetTicket!=state.settings.widgetTicket}
            assertEquals(state.settings.widgetLockFriends,repo.ui.value.settings.widgetLockFriends)
        } finally {runBlocking{repo.settings{state.settings}}}
    }
}
