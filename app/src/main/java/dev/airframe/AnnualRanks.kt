package dev.airframe

import android.content.Context
import dev.airframe.wire.Wire.CLIUserStatsDistributionsProto as Tables
import dev.airframe.wire.Wire.CLIUserStatsDistributionsProtoMetricThresholds as Series
import java.io.File
import java.time.Year
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class YearMetric(val tag:Int) {
    FLIGHTS(0),METERS(1),SECONDS(2),SHORTEST(3),LONGEST(4),AIRPORTS(5),COUNTRIES(6),
    NEW_AIRPORTS(7),NEW_COUNTRIES(8),REPEAT_PLANE(9),FAVORITE_PLANE(10),REUNION(11),AIRLINES(12)
}

private typealias Curve=List<Pair<Int,Long>>
private typealias ComparisonMap=Map<YearMetric,Curve>

private fun List<Series>.curves():ComparisonMap=groupBy{it.metric}.mapNotNull{(tag,raw)->
    val name=YearMetric.entries.firstOrNull{it.tag==tag}?:return@mapNotNull null
    val group=raw.singleOrNull()?:return@mapNotNull null
    val pairs=group.thresholdsList.map{it.topPercent to it.value}.sortedBy{it.first}
    if(pairs.size !in 1..100 || pairs.any{it.first !in 1..100 || it.second<0})return@mapNotNull null
    if(pairs.zipWithNext().any{(a,b)->a.first==b.first ||
        (if(name==YearMetric.SHORTEST)a.second>b.second else a.second<b.second)})return@mapNotNull null
    name to pairs
}.toMap()

/** Never infer a population percentile from the user's own flights, or carry a badge
 * to a year, airline or airport outside the supplied comparison population. */
internal class AnnualRanks private constructor(
    val year:Int,val generated:Long?,val calculation:Int,private val overall:ComparisonMap,
    private val airlines:Map<String,ComparisonMap>,private val airports:Map<String,ComparisonMap>,
) {
    fun top(year:Int,metric:YearMetric,actual:Long?,airline:String?=null,airport:String?=null):Int? {
        if(year!=this.year || actual==null || actual<=0 || airline!=null && airport!=null)return null
        val rows=when {
            airline!=null->airlines[airline.lowercase(Locale.ROOT)]
            airport!=null->airports[airport.lowercase(Locale.ROOT)]
            else->overall
        }?.get(metric)?:return null
        return rows.firstOrNull { (percent,threshold) ->
            percent<=20 && threshold>0 && (if(metric==YearMetric.SHORTEST)actual<=threshold else actual>=threshold)
        }?.first
    }

    companion object {
        const val LIMIT=4*1024*1024
        fun decode(raw:ByteArray,latest:Int=Year.now().value):AnnualRanks? {
            if(raw.isEmpty() || raw.size>LIMIT)return null
            val tables=try {
                val buffer=if(raw.size>2 && raw[0]==31.toByte() && raw[1]==139.toByte()) {
                    GZIPInputStream(raw.inputStream()).use{stream->
                        val bytes=java.io.ByteArrayOutputStream()
                        val chunk=ByteArray(32768)
                        while(true) {
                            val n=stream.read(chunk)
                            if(n<0)break
                            if(bytes.size()+n>LIMIT)return null
                            bytes.write(chunk,0,n)
                        }
                        bytes.toByteArray()
                    }
                }else raw
                Tables.parseFrom(buffer)
            }catch(_:Exception){return null}
            if(tables.schemaVersion!=1 || tables.year !in 2000..latest || tables.calculationVersion<=0)return null
            val main=tables.thresholdsList.curves()
            if(main.isEmpty())return null
            val airlines=tables.airlineThresholdsList.groupBy{it.airlineId.lowercase(Locale.ROOT)}
                .mapNotNull{(id,group)->group.singleOrNull()?.takeIf{id.isNotBlank()}?.let{id to it.thresholdsList.curves()}}.toMap()
            val airports=tables.airportThresholdsList.groupBy{it.airportId.lowercase(Locale.ROOT)}
                .mapNotNull{(id,group)->group.singleOrNull()?.takeIf{id.isNotBlank() && it.hasFlightCount()}
                    ?.let{id to listOf(it.flightCount).curves().filterKeys{key->key==YearMetric.FLIGHTS}}}.toMap()
            return AnnualRanks(tables.year,tables.generatedAt.ms,tables.calculationVersion,main,airlines,airports)
        }
    }
}

/** The asset is an aggregate distribution. Do not store the URL or add account
 * statistics to the request. Publish replacement data only after parsing. */
internal class YearlyDistributions(context:Context) {
    private val root=File(context.noBackupFilesDir,"review-curves")
    private val gate=Mutex()
    private val cache=linkedMapOf<Int,AnnualRanks>()
    private var nextCheck=0L
    private fun file(year:Int)=File(root,"$year.bin")
    private fun load(year:Int):AnnualRanks?{
        cache[year]?.let{return it}
        val f=file(year)
        if(!f.isFile || f.length() !in 1L..AnnualRanks.LIMIT.toLong())return null
        return try{AnnualRanks.decode(f.readBytes())?.takeIf{it.year==year}?.also{cache[year]=it}}catch(_:Exception){null}
    }
    suspend fun fetch(year:Int,repo:Repository,online:Boolean):AnnualRanks?=withContext(Dispatchers.IO){
        gate.withLock {
            val ui=repo.ui.value
            if(!ui.connected || ui.settings.sample || year !in 2000..Year.now().value)return@withLock null
            val prior=load(year)
            val now=System.currentTimeMillis()
            if(!online || now<nextCheck || prior!=null && now-file(year).lastModified() in 0..DAY)
                return@withLock prior
            nextCheck=now+10*MINUTE
            try {
                val sources=repo.catalog().assetsList.filter{it.kind==7}
                    .sortedByDescending{it.created.ms?:0L}.take(4)
                for(source in sources){
                    val ext=source.downloadUrl.substringBefore('?').substringAfterLast('.').lowercase(Locale.ROOT)
                    if(ext !in setOf("bin","pb","protobuf","gz"))continue
                    val data=repo.media(source.downloadUrl,ext,AnnualRanks.LIMIT)
                    val parsed=AnnualRanks.decode(data)?:continue
                    if(!repo.ui.value.connected || repo.ui.value.settings.sample)break
                    val old=load(parsed.year)
                    if(old?.generated!=null && old.generated>(parsed.generated?:0L))continue
                    ensureActive()
                    root.mkdirs()
                    val temp=File.createTempFile("table",".tmp",root)
                    try {
                        temp.outputStream().use{it.write(data);it.fd.sync()}
                        if(temp.renameTo(file(parsed.year)))cache[parsed.year]=parsed
                    }finally{temp.delete()}
                }
                if(cache.containsKey(year))nextCheck=now+4*HOUR
            } catch(e:CancellationException){throw e}catch(_:Exception){
                // A missing or out-of-date asset leaves the personal report fully usable.
            }
            cache[year]?:prior
        }
    }
    suspend fun clear()=withContext(Dispatchers.IO){
        gate.withLock{
            nextCheck=0;cache.clear()
            root.listFiles()?.forEach{it.delete()}
            root.delete()
        }
    }
}
