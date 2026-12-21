package dev.airframe

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*

internal interface CalendarStore {
    val packageName:String
    fun canRead():Boolean
    fun canWrite():Boolean
    fun lists():List<TripCalendar>
    suspend fun events(ref:CalendarRef,includeSource:Boolean,endingAfter:Long?=null):List<DeviceEvent>
    suspend fun source(source:CalendarSource):DeviceEvent?
    fun stillMissing(source:CalendarSource):Boolean
    fun insert(ref:CalendarRef,marker:String,appointment:FlightAppointment):Long
    fun replace(event:DeviceEvent,value:FlightAppointment?):Boolean
}

/** A null provider response must never be treated as an empty calendar. All mutations go
 * through the ordinary app view of CalendarContract. No modification of calendar accounts. */
internal class DeviceCalendars(private val context:Context):CalendarStore {
    override val packageName get()=context.packageName
    private val resolver:ContentResolver get()=context.contentResolver
    private fun has(name:String)=ContextCompat.checkSelfPermission(context,name)==PackageManager.PERMISSION_GRANTED
    override fun canRead()=has(Manifest.permission.READ_CALENDAR)
    override fun canWrite()=canRead() && has(Manifest.permission.WRITE_CALENDAR)

    override fun lists():List<TripCalendar> {
        if(!canRead())throw SecurityException()
        val columns=arrayOf(Calendars._ID,Calendars.ACCOUNT_NAME,Calendars.ACCOUNT_TYPE,
            Calendars.CALENDAR_DISPLAY_NAME,Calendars.CALENDAR_ACCESS_LEVEL,Calendars.CALENDAR_COLOR)
        return checkNotNull(resolver.query(Calendars.CONTENT_URI,columns,
            "${Calendars.SYNC_EVENTS}=1 AND ${Calendars.CALENDAR_ACCESS_LEVEL}>=?",
            arrayOf(Calendars.CAL_ACCESS_READ.toString()),Calendars.CALENDAR_DISPLAY_NAME+" ASC")).use {cursor->
            buildList {
                while(cursor.moveToNext()){
                    val name=cursor.getString(1).orEmpty()
                    val ref=CalendarRef(cursor.getLong(0),name,cursor.getString(2).orEmpty())
                    add(TripCalendar(ref,cursor.getString(3).orEmpty().ifBlank{name.ifBlank{"Calendar"}},
                        cursor.getInt(4)>=Calendars.CAL_ACCESS_CONTRIBUTOR,cursor.getInt(5)))
                }
            }
        }
    }
    override suspend fun events(ref:CalendarRef,includeSource:Boolean,endingAfter:Long?)=
        query(ref,includeSource,null,endingAfter)

    override suspend fun source(source:CalendarSource):DeviceEvent? {
        if(!canRead() || lists().none{it.ref==source.calendar})return null
        return query(source.calendar,true,source.eventId).singleOrNull()
    }

    private suspend fun query(ref:CalendarRef,includeSource:Boolean,id:Long?,endingAfter:Long?=null):List<DeviceEvent> {
        val columns=arrayOf(Events._ID,Events.TITLE,Events.EVENT_LOCATION,Events.DESCRIPTION,Events.DTSTART,
            Events.DTEND,Events.EVENT_TIMEZONE,Events.ALL_DAY,Events.RRULE,Events.STATUS,
            Events.CUSTOM_APP_PACKAGE,Events.CUSTOM_APP_URI,Events.AVAILABILITY,Events.RDATE,Events.EVENT_END_TIMEZONE,Events.HAS_ATTENDEE_DATA,
            Events.SELF_ATTENDEE_STATUS)
        // Let the provider filter historical mail on a routine upcoming-only
        // scan. Always fetch the app's own exports, even if an event moved
        // into the past. Otherwise a harmless edit can look like a deletion.
        val args=mutableListOf(ref.id.toString())
        val where=buildString{
            append("${Events.CALENDAR_ID}=? AND ${Events.DELETED}=0")
            if(!includeSource) {
                append(" AND ${Events.CUSTOM_APP_PACKAGE}=?")
                args+=packageName
            } else if(endingAfter!=null) {
                append(" AND (${Events.DTEND}>=? OR ${Events.CUSTOM_APP_PACKAGE}=?)")
                args+=endingAfter.toString()
                args+=packageName
            }
        }
        val job=currentCoroutineContext()
        val uri=if(id!=null)ContentUris.withAppendedId(Events.CONTENT_URI,id) else Events.CONTENT_URI
        return checkNotNull(resolver.query(uri,columns,where,args.toTypedArray(),null)).use{ c->
            fun text(i:Int)=c.getString(i).orEmpty()
            val expected=c.count
            val events=ArrayList<DeviceEvent>(minOf(expected,512))
            var read=0
            while(c.moveToNext()){
                job.ensureActive()
                read++
                val own=text(10)==packageName
                if(!own && (!includeSource || c.getInt(7)!=0 || text(8).isNotEmpty() || text(13).isNotEmpty()))continue
                val start=c.getLong(4)
                val end=c.getLong(5)
                if(!own && (start<=0 || end<=start || end-start>30*HOUR))continue
                events.add(DeviceEvent(c.getLong(0),ref,text(1).take(EVENT_TITLE_LIMIT+1),text(2).take(320),
                    text(3).take(if(own)8192 else EVENT_NOTES_LIMIT+1),start,end,text(6),c.getInt(7)!=0,
                    text(8).isNotBlank() || text(13).isNotEmpty(),c.getInt(9)==Events.STATUS_CANCELED,
                    text(10),text(11),c.getInt(12)==Events.AVAILABILITY_FREE,text(14),c.getInt(15)!=0,
                    // A declined invitation is still present. Never treat the
                    // owner's response as the organizer cancelling the flight.
                    declined=c.getInt(16)==Attendees.ATTENDEE_STATUS_DECLINED))
            }
            check(read==expected)
            events
        }
    }
    override fun stillMissing(source:CalendarSource):Boolean {
        if(!canRead() || lists().none{it.ref==source.calendar})return false
        // A calendar move or a conversion to an all-day event isn't a deletion.
        val uri=ContentUris.withAppendedId(Events.CONTENT_URI,source.eventId)
        return resolver.query(uri,arrayOf(Events.CALENDAR_ID,Events.DELETED,Events.STATUS),
            null,null,null)?.use { cursor ->
            if(cursor.count==0) true
            else cursor.count==1 && cursor.moveToFirst() && cursor.getLong(0)==source.calendar.id &&
                (cursor.getInt(1)==1 || cursor.getInt(2)==Events.STATUS_CANCELED)
        }?:false
    }

    private fun writable(ref:CalendarRef)=canWrite() && lists().any{it.ref==ref && it.writable}
    private fun values(a:FlightAppointment)=ContentValues().apply {
        put(Events.TITLE,a.title)
        put(Events.EVENT_LOCATION,a.location)
        put(Events.DESCRIPTION,a.body)
        put(Events.DTSTART,a.start)
        put(Events.DTEND,a.end)
        put(Events.EVENT_TIMEZONE,a.startZone)
        put(Events.EVENT_END_TIMEZONE,a.endZone)
        put(Events.ALL_DAY,0)
        put(Events.AVAILABILITY,if(a.free)Events.AVAILABILITY_FREE else Events.AVAILABILITY_BUSY)
        put(Events.STATUS,Events.STATUS_CONFIRMED)
    }
    override fun insert(ref:CalendarRef,marker:String,appointment:FlightAppointment):Long {
        require(marker.startsWith(AIRFRAME_EVENT) && writable(ref))
        val data=values(appointment).apply {
            put(Events.CALENDAR_ID,ref.id)
            put(Events.CUSTOM_APP_PACKAGE,packageName)
            put(Events.CUSTOM_APP_URI,marker)
        }
        val result=checkNotNull(resolver.insert(Events.CONTENT_URI,data))
        return ContentUris.parseId(result).also{check(it>0)}
    }

    override fun replace(event:DeviceEvent,value:FlightAppointment?):Boolean {
        if(event.app!=packageName || !event.marker.startsWith(AIRFRAME_EVENT) ||
            event.repeating || event.allDay || event.canceled || event.attendees || !writable(event.calendar))return false
        // An atomic compare guards against edits made between the read and write.
        val where=listOf(Events._ID,Events.CALENDAR_ID,Events.CUSTOM_APP_PACKAGE,Events.CUSTOM_APP_URI,
            Events.DTSTART,Events.DTEND,Events.TITLE,Events.EVENT_LOCATION,Events.DESCRIPTION,
            Events.EVENT_TIMEZONE,Events.EVENT_END_TIMEZONE,Events.AVAILABILITY)
            .joinToString(" AND "){"$it=?"}+" AND ${Events.DELETED}=0 AND ${Events.ALL_DAY}=0"+
            " AND ${Events.RRULE} IS NULL AND ${Events.RDATE} IS NULL AND ${Events.STATUS}=${Events.STATUS_CONFIRMED}"+
            " AND ${Events.HAS_ATTENDEE_DATA}=0"
        val args=arrayOf(event.id.toString(),event.calendar.id.toString(),packageName,event.marker,
            event.start.toString(),event.end.toString(),event.title,event.location,event.notes,event.zone,event.endZone,
            (if(event.free)Events.AVAILABILITY_FREE else Events.AVAILABILITY_BUSY).toString())
        return if(value==null) resolver.delete(Events.CONTENT_URI,where,args)==1
        else resolver.update(Events.CONTENT_URI,values(value),where,args)==1
    }
}

internal const val AIRFRAME_EVENT="airframe://calendar/"
