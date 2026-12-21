package dev.airframe

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class Settings(
    val sample: Boolean = true,
    val clock24: Boolean = false,
    val kilometers: Boolean = false,
    val alerts: Boolean = false,
    val friendAlerts: Boolean = false,
    val showMeInFriends:Boolean=false,
    val showMeEverywhere:Boolean=false,
    val appearance: String = "System",
    val noticeGate: Boolean = true,
    val noticeStatus: Boolean = true,
    val noticeAircraft: Boolean = true,
    val noticeInbound: Boolean = true,
    val noticePredictions: Boolean = true,
    val noticePlan: Boolean = false,
    val mapStyle: String = "Globe",
    val mapLabels: Boolean = true,
    val mapRoutes: Boolean = true,
    val airfieldImagery: Boolean = true,
    val radarProduct: Int = -1,
    val publicPositions:Boolean=false,
    val keepFlightTracks:Boolean=false,
    val speedUnit:String="mph",
    val flightAltitudeUnit:String="ft",
    val calendars:CalendarConfig=CalendarConfig(),
    val widgetHomeFriends:Boolean=false,
    val widgetLockFriends:Boolean=false,
    val widgetTicket:Boolean=false,
    val publicTraffic:Boolean=false,
    val personalAlerts:Boolean=true,
    val friendChoices:AlertChoices?=null,
    val liveFriends:Boolean=false,
    val dragUpToZoomIn:Boolean=true,
    val onlineImagery:Boolean=true,
    val lastGlobeStyle:String="Globe",
)

// Flat is a projection. Returning to the globe should preserve the chosen lighting,
// including Day / Night saved by older versions with no lastGlobeStyle field.
internal fun Settings.selectMapStyle(style:String):Settings {
    val remembered=when {
        style!="Flat" -> style
        mapStyle!="Flat" -> mapStyle
        else -> lastGlobeStyle
    }
    return copy(mapStyle=style,lastGlobeStyle=remembered)
}

internal fun Settings.toggleProjection() =
    selectMapStyle(if(mapStyle=="Flat") lastGlobeStyle else "Flat")

/**
 * All snapshots and the optional session use distinct authenticated envelopes. Store them in small
 * ordered chunks to stay below CursorWindow limits for large accounts.
 */
internal class Cache(context: Context, private val dbName: String = "airframe.db") :
    SQLiteOpenHelper(context, dbName, null, 1), java.io.Closeable {
    private val codec = Json { ignoreUnknownKeys = true }
    private val alias = "airframe-private-v1-$dbName"
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                generateKey()
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE cache(name TEXT NOT NULL, seq INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(name,seq))"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Unsupported cache version")
    }

    private fun seal(name: String, plain: String): ByteArray {
        val packed = ByteArrayOutputStream()
        GZIPOutputStream(packed).use { it.write(plain.toByteArray()) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(name.toByteArray())
        check(cipher.iv.size == 12)
        return cipher.iv + cipher.doFinal(packed.toByteArray())
    }

    private fun unseal(name: String, bytes: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(name.toByteArray())
        return GZIPInputStream(cipher.doFinal(bytes, 12, bytes.size - 12).inputStream())
            .reader()
            .use { it.readText() }
    }

    @Synchronized
    private fun read(name: String): String? {
        val data = ByteArrayOutputStream()
        readableDatabase
            .rawQuery("SELECT bytes FROM cache WHERE name=? ORDER BY seq", arrayOf(name))
            .use { cursor -> while (cursor.moveToNext()) data.write(cursor.getBlob(0)) }
        return if (data.size() == 0) null else unseal(name, data.toByteArray())
    }

    @Synchronized
    private fun commit(changes: Map<String, String?>,clearTrackArchive:Boolean=false) {
        val chunks = changes.mapValues { (k, v) -> v?.let { seal(k, it) } }
        val db = writableDatabase
        db.beginTransaction()
        try {
            if(clearTrackArchive)db.delete("cache","name GLOB 'saved-track-*'",null)
            for ((name, bytes) in chunks) {
                db.delete("cache", "name=?", arrayOf(name))
                if (bytes == null) continue
                val size = 256 * 1024
                for (start in bytes.indices step size) {
                    val row =
                        ContentValues().apply {
                            put("name", name)
                            put("seq", start / size)
                            put("bytes", bytes.copyOfRange(start, minOf(bytes.size, start + size)))
                        }
                    db.insertOrThrow("cache", null, row)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun readSettings(): Settings =
        read("settings")?.let { codec.decodeFromString<Settings>(it) } ?: Settings()

    @Synchronized
    fun library(sample: Boolean): Library? {
        val lib = read(if (sample) "sample" else "personal")?.let { codec.decodeFromString<Library>(it) }
            ?: return null
        if (sample) return lib
        // A small encrypted journal lets a tap commit without recompressing an entire flight history.
        return read("outbox")?.let { lib.copy(pendingChanges = codec.decodeFromString(it)) } ?: lib
    }

    // A large airport's three-day board can be bigger than a whole account. Store directions
    // independently, off the main snapshot's hot path, and keep even the airport codes encrypted.
    @Serializable
    private data class BoardSlot(val key:String, val slot:Int, val time:Long)
    private fun boardIndex():List<BoardSlot> =
        read("board-index")?.let {codec.decodeFromString<List<BoardSlot>>(it)}.orEmpty()

    @Synchronized
    fun board(key:String):BoardSnapshot? {
        val slot=boardIndex().firstOrNull {it.key==key} ?:return null
        val data=read("board-"+slot.slot) ?:return null
        return codec.decodeFromString<BoardSnapshot>(data).takeIf {it.cacheKey==key}
    }

    @Synchronized
    fun saveBoard(board:BoardSnapshot) {
        val old=boardIndex()
        val free=(0 until 12).firstOrNull{ i->old.none{it.slot==i} }
        val slot=old.firstOrNull{it.key==board.cacheKey}?.slot ?: free ?: old.minBy{it.time}.slot
        val updated=old.filterNot{it.slot==slot}+BoardSlot(board.cacheKey,slot,board.fetched)
        commit(mapOf("board-index" to codec.encodeToString(updated),"board-"+slot to codec.encodeToString(board)))
    }

    fun airportFeed():AirportFeed? = read("airport-feed")?.let {codec.decodeFromString<AirportFeed>(it)}
    fun saveAirportFeed(feed:AirportFeed) = commit(mapOf("airport-feed" to codec.encodeToString(feed)))

    fun saveOutbox(changes: List<PendingChange>) =
        commit(mapOf("outbox" to codec.encodeToString(changes)))

    fun calendarState():CalendarJournal=read("calendar")?.let{codec.decodeFromString<CalendarJournal>(it)}?:CalendarJournal()
    fun saveCalendarState(data:CalendarJournal)=commit(mapOf("calendar" to codec.encodeToString(data)))

    fun credential() = read("connection")

    fun trails():FlightTrails=read("flight-trails")?.let{codec.decodeFromString<FlightTrails>(it)}?:FlightTrails()
    fun savedTracks()=read("saved-track-index")?.let{codec.decodeFromString<SavedTracks>(it)}?:SavedTracks()
    fun savedTrack(slot:String)=read("saved-track-"+slot)?.let{codec.decodeFromString<RetainedTrail>(it)}
    fun discardTrackArchive()=commit(emptyMap(),clearTrackArchive=true)

    // Change the index, its affected per-flight chunks and the active cache
    // together. Opening a ticket never requires reading all past positions.
    fun saveTrails(book:FlightTrails,archive:TrackChanges?=null) {
        val changes=mutableMapOf("flight-trails" to
            book.takeIf{it.rows.isNotEmpty()}?.let{codec.encodeToString(it)})
        if(archive!=null) {
            changes["saved-track-index"]=archive.updated.takeIf{it.index.isNotEmpty()}?.let{codec.encodeToString(it)}
            for((slot,track)in archive.writes)
                changes["saved-track-"+slot]=track?.let{codec.encodeToString(it)}
        }
        commit(changes)
    }

    fun saveSettings(s: Settings) = commit(mapOf("settings" to codec.encodeToString(s))+
        if(!s.publicPositions || s.sample)mapOf("flight-trails" to null) else emptyMap(),
        clearTrackArchive=!s.recordTracks)

    fun saveLibrary(l: Library, sample: Boolean) =
        if (sample) commit(mapOf("sample" to codec.encodeToString(l)))
        else commit(mapOf("personal" to codec.encodeToString(l), "outbox" to null))

    fun saveConnection(session: String?, lib: Library, prefs: Settings) =
        commit(
            mapOf(
                "connection" to session,
                "airport-feed" to null,
                "flight-trails" to null,
                "outbox" to null,
                "personal" to codec.encodeToString(lib),
                "settings" to codec.encodeToString(prefs),
            ) + (if(session!=null) emptyMap() else
                ((0 until 12).associate { "board-"+it to null } + ("board-index" to null) + ("calendar" to null))),
            clearTrackArchive=session==null || !prefs.recordTracks,
        )
}
