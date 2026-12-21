package dev.airframe

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class FlightsActivity : ComponentActivity() {
    private var startFlight by mutableStateOf<String?>(null)

    // Speculative layout is expendable. Skip it while a finger is down and
    // while a scroll or camera is still settling after input. No touch data
    // leaves the activity and normal event dispatch is unchanged.
    private var busyUntil=0L
    internal val readyForLayout get()=android.os.SystemClock.uptimeMillis()>=busyUntil
    override fun dispatchTouchEvent(event:android.view.MotionEvent):Boolean {
        busyUntil=when(event.actionMasked) {
            android.view.MotionEvent.ACTION_UP,android.view.MotionEvent.ACTION_CANCEL ->
                android.os.SystemClock.uptimeMillis()+575L
            else -> Long.MAX_VALUE
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) startFlight = intent?.getStringExtra(OPEN_FLIGHT)
        val repo = repository()
        setContent {
            val state by repo.ui.collectAsStateWithLifecycle()
            AirApp(repo, state, startFlight) { startFlight = null }
        }
    }

    override fun onStart() {
        super.onStart()
        repository().foreground(true)
        val app=applicationContext
        lifecycleScope.launch(Dispatchers.IO){FlightShortcut.publish(app)}
    }

    override fun onStop() {
        repository().foreground(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startFlight = intent.getStringExtra(OPEN_FLIGHT)
    }
}
