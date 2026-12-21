package dev.airframe

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Flighty's public airport geometry is kept only in the personal client's private files. */
internal class AirportAtlas(
    context:Context,
    private val source:File=File(context.noBackupFilesDir,"airfield-atlas.db"),
) {
    val ink=DiagramCache(context)
    private val gate=Mutex()
    private val runways by lazy {RunwayIndex{context.assets.open(it)}}
    private val diagrams by lazy{AirportDiagrams{context.assets.open("fields.afd")}}
    private val stands by lazy{StandAtlas{context.assets.open(it)}}
    private val passenger by lazy{PassengerMap{context.assets.open(it)}}
    private val cached=android.util.LruCache<String,FieldLayout>(
        if(Runtime.getRuntime().maxMemory()<128L*1024*1024)4 else 14)
    private val downloads=Mutex()
    @Volatile private var generation=0L
    private var nextCheck=0L

    /** Readers own [gate] only while opening local files. The service, the
     * temporary file and validation must never block the bundled airport.
     * A clear during either network request invalidates its download. */
    suspend fun refresh(repo:Repository,force:Boolean=false):Boolean=withContext(Dispatchers.IO) {
        val version=generation
        downloads.withLock fetch@{
            val now=System.currentTimeMillis()
            gate.withLock {
                if(version!=generation)return@fetch false
                if(now<nextCheck || (source.isFile && !force && now-source.lastModified() in 0 until 7*DAY))
                    return@fetch source.isFile
                nextCheck=now+15*MINUTE
            }
            try {
                val map=repo.catalog().assetsList.firstOrNull{it.kind==3} ?:return@fetch false
                gate.withLock {
                    if(version!=generation)return@fetch false
                    if(source.isFile && source.lastModified()>=(map.created.ms ?: Long.MAX_VALUE)) {
                        source.setLastModified(now)
                        nextCheck=now+DAY
                        return@fetch true
                    }
                }
                val bytes=repo.media(map.downloadUrl,"bin",30*1024*1024)
                if(version!=generation || bytes.size<16 ||
                    !bytes.copyOfRange(0,16).contentEquals("SQLite format 3\u0000".toByteArray()))return@fetch false
                val temp=File.createTempFile("atlas",".db",source.parentFile)
                try {
                    temp.outputStream().use { it.write(bytes);it.fd.sync() }
                    if(!valid(temp))return@fetch false
                    gate.withLock {
                        currentCoroutineContext().ensureActive()
                        if(version!=generation || !temp.renameTo(source))return@fetch false
                        nextCheck=now+DAY
                        cached.evictAll()
                        true
                    }
                }finally{temp.delete()}
            }catch(e:CancellationException) {
                // A card may close during a map transition. Let
                // the next visible page finish its first download.
                withContext(NonCancellable) {
                    gate.withLock {if(version==generation)nextCheck=0}
                }
                throw e
            }
        }
    }

    private fun valid(file:File):Boolean = try {
        read(file){db->
            if(!db.rawQuery("PRAGMA quick_check(1)",null).use{it.moveToFirst() && it.getString(0)=="ok"})return@read false
            // A SQLite file with a new schema must not displace a usable
            // atlas. Check both the lookup and the geometry payload.
            db.rawQuery("SELECT blob FROM airport WHERE length(id)>0 AND length(blob) BETWEEN 1 AND 750000 LIMIT 16",null)
                .use { rows->
                    while(rows.moveToNext()){
                        val wire=runCatching { dev.airframe.wire.Wire.AtlasAirport.parseFrom(rows.getBlob(0)) }.getOrNull()
                            ?: continue
                        if(wire.terminalsCount>0 || wire.runwaysCount>0 || wire.boundary.pointsCount>=3)return@read true
                    }
                    false
                }
        }
    }catch(_:android.database.SQLException){false}

    private fun <T> read(file:File=source,block:(SQLiteDatabase)->T):T =
        SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY or
            SQLiteDatabase.NO_LOCALIZED_COLLATORS).use {db->
            db.execSQL("PRAGMA query_only=ON")
            block(db)
        }

    fun peek(a:Airport,id:String?):FieldLayout?=cached.get(a.code+"/"+a.pos+"/"+id.orEmpty())

    suspend fun load(a:Airport,id:String?):FieldLayout?=withContext(Dispatchers.IO) {
        if(a.pos==null)return@withContext null
        val key=a.code+"/"+a.pos+"/"+id.orEmpty()
        cached.get(key)?.let{return@withContext it}
        gate.withLock {
            // A preview and an idle preparation can request the same map.
            cached.get(key)?.let{return@withLock it}
            val bytes=if(id.isNullOrBlank() || !source.isFile)null else try{
                read{db->
                    db.rawQuery("SELECT blob FROM airport WHERE id=? COLLATE NOCASE AND length(blob)<=750000 LIMIT 1",arrayOf(id))
                        .use{if(it.moveToFirst())it.getBlob(0) else null}
                }
            }catch(_:android.database.SQLException){null}
            val diagram=runCatching { diagrams.forAirport(a)?.also{it.paths} }.getOrNull()
            val base=fieldLayout(a,bytes,runways.forAirport(a))?.copy(diagram=diagram)?:return@withLock null
            // Keep the two databases separate. A missing gate may have an
            // unambiguous alternative on a matching community terminal.
            val map=try {
                val fallback=passenger.supplement(base.copy(terminals=emptyList()))
                    .takeIf{it.terminals.isNotEmpty()}?.let{stands.applyTo(it)}
                if(base.terminals.isEmpty()) fallback ?: base
                else stands.applyTo(base).let{if(fallback==null)it else it.copy(alternate=fallback)}
            }catch(_:java.io.IOException){base} catch(_:IllegalArgumentException){base}
            map.also{cached.put(key,it)}
        }
    }

    suspend fun clear()=withContext(Dispatchers.IO){
        gate.withLock {
            generation++
            nextCheck=0
            ink.clear()
            cached.evictAll()
            source.delete()
        }
    }
}