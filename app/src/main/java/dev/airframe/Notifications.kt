package dev.airframe

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.*
import kotlinx.coroutines.*

internal const val LIVE_ID = 4181
internal const val OPEN_FLIGHT = "open_flight"

internal class NoticeCenter(private val app: Context) {
    private val system = app.getSystemService(NotificationManager::class.java)

    init {
        system.createNotificationChannel(
            NotificationChannel("tracking", "Flight progress", NotificationManager.IMPORTANCE_LOW)
        )
        system.createNotificationChannel(
            NotificationChannel("changes", "Flight alerts", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    private fun base(channel: String, key: String) =
        Notification.Builder(app, channel)
            .setContentIntent(
                PendingIntent.getActivity(
                    app,
                    key.hashCode(),
                    Intent(app, FlightsActivity::class.java)
                        .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(OPEN_FLIGHT, key),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
            .setSmallIcon(R.drawable.ic_plane)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setColor(Color.rgb(18, 100, 238))
            .setShowWhen(false)

    @SuppressLint("MissingPermission")
    fun post(alert: Alert) {
        if (!system.areNotificationsEnabled()) return
        val notice =
            base("changes", alert.key)
                .setContentTitle(alert.title)
                .setContentText(alert.body)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_EVENT)
                .build()
        system.notify("changes", (alert.key + alert.category).hashCode(), notice)
    }

    fun clearChanges() {
        system.activeNotifications
            .filter { it.tag == "changes" }
            .forEach { system.cancel(it.tag, it.id) }
    }

    fun progress(f: Flight, s: DisplayState, now: Long): Notification {
        val prefix =
            when {
                s.settings.sample -> "Sample · "
                !s.online -> "Offline · "
                s.stale(f,now) -> "Saved · "
                !s.connected -> "Local · "
                else -> ""
            }
        val view=f.guidance(now)
        val title = "$prefix${f.code}   ${f.from.code} → ${view.code}"
        val percent = (100 * f.progress(now)).toInt()
        val detail = f.trackingSummary(now,s.settings.clock24)
        val stop =
            PendingIntent.getService(
                app,
                0,
                Intent(app, MonitorService::class.java).setAction("STOP"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val b =
            base("tracking", f.key)
                .setContentTitle(title)
                .setContentText(detail)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null, "Stop tracking", stop).build())
        if (view.disrupted || view.phase==Phase.UNCONFIRMED || f.pendingReport(now,view.phase)!=null) return b.build()
        if (Build.VERSION.SDK_INT >= 36) {
            val style =
                Notification.ProgressStyle()
                    .addProgressSegment(
                        Notification.ProgressStyle.Segment(100).setColor(Color.rgb(11, 111, 245))
                    )
                    .setProgress(percent)
                    .setProgressTrackerIcon(Icon.createWithResource(app, R.drawable.ic_plane))
            b.setStyle(style)
                .setShortCriticalText(
                    when {
                        s.settings.sample -> "Demo"
                        f.phase(now).flying && now < f.end ->
                            duration(f.end - now).replace(" ", "").take(7)
                        else -> view.code
                    }
                )
                .addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
        } else b.setProgress(100, percent, false)
        return b.build()
    }
}

class MonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ticker: Job? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val repo = repository()
        val key = intent?.getStringExtra("flight")
        val f = repo.ui.value.library.visible.firstOrNull { it.key == key }
        if (intent?.action == "STOP" || f == null) {
            finish()
            return START_NOT_STICKY
        }
        val notices = NoticeCenter(this)
        val start = SystemClock.elapsedRealtime()
        val first = notices.progress(f, repo.ui.value, System.currentTimeMillis())
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(LIVE_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(LIVE_ID, first)
        } catch (_: RuntimeException) {
            finish()
            return START_NOT_STICKY
        }
        repo.monitoring(f.key)
        ticker?.cancel()
        ticker =
            scope.launch {
                // Leave headroom below Android's rolling data-sync service budget.
                while (isActive && SystemClock.elapsedRealtime() - start < 5 * HOUR + 45 * MINUTE) {
                    delay(30000)
                    val state = repo.ui.value
                    val current =
                        state.library.visible.firstOrNull { it.key == key && !it.archived } ?: break
                    val now = System.currentTimeMillis()
                    if (current.phase(now)==Phase.CANCELLED || !current.onTripList(now)) break
                    refreshNotification(notices.progress(current, state, now))
                }
                finish()
            }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun refreshNotification(n: Notification) {
        getSystemService(NotificationManager::class.java).notify(LIVE_ID, n)
    }

    private fun finish() {
        ticker?.cancel()
        repository().monitoring(null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        finish()
    }

    override fun onDestroy() {
        scope.cancel()
        repository().monitoring(null)
        super.onDestroy()
    }
}
