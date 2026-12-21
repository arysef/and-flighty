package dev.airframe

import android.content.Context

/** Device-wide allowance for the optional public map provider. Only these three
 * numbers persist, independently of accounts, aircraft, searches and settings. */
internal data class ObservationLimit(val day:Long=-1, val used:Int=0, val resume:Long=0)
internal interface ObservationLedger {
    fun read():ObservationLimit
    fun commit(value:ObservationLimit):Boolean
}

internal class MapRequestCounts(private val app:Context) : ObservationLedger {
    // Access only on IO, including opening the preferences file for the first time.
    private val storage by lazy { app.getSharedPreferences("public-map-requests",Context.MODE_PRIVATE) }
    override fun read()=ObservationLimit(storage.getLong("day",-1),storage.getInt("used",0),
        storage.getLong("resume",0))
    override fun commit(value:ObservationLimit)=storage.edit().putLong("day",value.day)
        .putInt("used",value.used).putLong("resume",value.resume).commit()
}

internal class ObservationQuota(private val ledger:ObservationLedger=object:ObservationLedger {
    private var value=ObservationLimit()
    override fun read()=value
    override fun commit(value:ObservationLimit):Boolean {this.value=value;return true}
}) {
    // The service counts requests per IP. Other people on airport Wi-Fi may use
    // the same allowance. The server's Retry-After always takes precedence.
    private companion object {
        val lock=Any()
        const val DAILY=480
    }
    private var pauseUntil=0L

    // During taxi, permit shorter intervals for a visible flight. Keep the
    // last part of the daily allowance for ordinary flight and airport use.
    fun shortInterval(at:Long):Boolean=synchronized(lock) {
        if(at<pauseUntil)return false
        try {
            val count=ledger.read()
            at>=count.resume && (at/DAY>count.day || at/DAY==count.day && count.used in 0 until 300)
        } catch(_:Exception) { false }
    }

    fun reserve(at:Long):Boolean=synchronized(lock) {
        if(at<pauseUntil)return false
        try {
            val day=at/DAY
            val old=ledger.read()
            if(at<old.resume || day<old.day || old.used<0)return false
            val used=if(day==old.day)old.used else 0
            if(used>=DAILY)return false
            // Reserve before I/O. A lost response still used a request.
            ledger.commit(ObservationLimit(day,used+1))
        } catch (_:Exception) { false }
    }

    fun pause(until:Long)=synchronized(lock) {
        pauseUntil=maxOf(pauseUntil,until)
        try {
            val old=ledger.read()
            if(old.resume<pauseUntil)ledger.commit(old.copy(resume=pauseUntil))
        } catch (_:Exception) { /* Continue to respect the in-memory pause. */ }
    }
}
