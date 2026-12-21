package dev.airframe

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Disabling a launcher alias can finish its task on some devices even with DONT_KILL_APP.
 * Keep the real navigation stack in its own task. Never forward external extras through an icon. */
class LaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val quick=FlightShortcut.allowed(intent.component?.className,intent.action)
        startActivity(Intent(this,FlightsActivity::class.java).apply {
            action=Intent.ACTION_MAIN
            if(quick==null)addCategory(Intent.CATEGORY_LAUNCHER)
            else putExtra(OPEN_FLIGHT,quick.action)
            flags=Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if(quick!=null)addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        })
        finish()
    }
}
