package dev.airframe

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.util.zip.InflaterInputStream
import kotlin.math.*

internal const val REGION_LAKE=1
internal const val REGION_RIVER=2
internal const val REGION_ROAD=3
internal const val REGION_HIGHWAY=4
private const val REGION_CITY=5
internal const val REGION_SIZE=150
internal data class RegionCity(val point:WorldPoint,val name:String,val population:Int)
internal class RegionLine(val kind:Int,val points:DoubleArray,val route:String="")
internal class RegionCell(
    val west:Double,val north:Double,val relief:ByteArray,
    val lines:List<RegionLine>,val cities:List<RegionCity>,
)

/** Five-degree cells, indexed north to south. Select by projected width in
 * metres and wrap east/west independently at the international date line. */
internal fun regionKeys(center:WorldPoint,side:Int):List<Int> {
    val half=side*.59
    fun column(x:Double)=floor((x/WORLD_M+.5)*72).toInt()
    fun row(y:Double)=floor((90.0-WorldPoint(0.0,y).geographic().lat)/5).toInt().coerceIn(0,35)
    return buildList {
        for(y in row(center.y+half)..row(center.y-half)) {
            for(x in column(center.x-half)..column(center.x+half))
                add(y*72+Math.floorMod(x,72))
        }
    }.distinct().sorted()
}

/** The compressed asset is never read into a single byte array. Eight cells
 * cover the displayed area and one more row. No position or query goes to disk. */
internal class RegionAtlas(private val open:()->InputStream) {
    private val recent=object:LinkedHashMap<Int,RegionCell>(10,.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<Int,RegionCell>?) = size>8
    }
    private val offsets by lazy {
        DataInputStream(BufferedInputStream(open(),16384)).use { src ->
            check(src.readInt()==0x41464D32) { "Unsupported map version" }
            val list=IntArray(72*36+1)
            list[0]=4*list.size
            for (i in 1..list.lastIndex) {
                val length=src.readInt()
                check(length in 0..500_000)
                list[i]=list[i-1]+length
            }
            list
        }
    }

    fun around(center:WorldPoint,side:Int)=cells(regionKeys(center,side))

    @Synchronized
    internal fun cells(keys:List<Int>):List<RegionCell> {
        require(keys.all{it in 0 until 72*36})
        // A single view can straddle more than eight cells. The cache
        // eviction policy must not remove the west edge from this draw.
        val result=HashMap<Int,RegionCell>(keys.size)
        for(id in keys)recent[id]?.let{result[id]=it}
        val waiting=keys.filter { offsets[it+1]>offsets[it] && it !in result }.distinct().sorted()
        if(waiting.isNotEmpty())DataInputStream(open()).use { src ->
            var cursor=0
            for(i in waiting) {
                var left=offsets[i]-cursor
                while(left>0) {
                    val done=src.skipBytes(left)
                    if(done<=0)throw EOFException("Map index outside asset")
                    left-=done
                }
                val bytes=ByteArray(offsets[i+1]-offsets[i])
                src.readFully(bytes)
                val cell=decode(i,bytes)
                result[i]=cell
                recent[i]=cell
                cursor=offsets[i+1]
            }
        }
        return keys.mapNotNull(result::get)
    }

    private fun decode(i:Int,bytes:ByteArray):RegionCell {
        val west=(i%72)*5.0-180.0
        val north=90.0-(i/72)*5.0
        val relief=ByteArray(REGION_SIZE*REGION_SIZE/2)
        val lines=ArrayList<RegionLine>()
        val cities=ArrayList<RegionCity>()
        DataInputStream(BufferedInputStream(InflaterInputStream(bytes.inputStream()))).use { src ->
            src.readFully(relief)
            fun point():WorldPoint {
                val lon=west+2.5+src.readShort()/5000.0
                val lat=north-2.5+src.readShort()/5000.0
                return Point(lat,lon).mercator()
            }
            while(true) {
                val kind=src.readUnsignedByte()
                if(kind==0)break
                check(kind in REGION_LAKE..REGION_CITY)
                val count=src.readUnsignedShort()
                if(kind==REGION_CITY) {
                    check(count==1)
                    val where=point()
                    val population=src.readInt()
                    val name=ByteArray(src.readUnsignedByte())
                    src.readFully(name)
                    cities.add(RegionCity(where,String(name,Charsets.UTF_8),population))
                } else {
                    val coordinates=DoubleArray(count*2)
                    for(j in 0 until count) {
                        val at=point()
                        coordinates[j*2]=at.x
                        coordinates[j*2+1]=at.y
                    }
                    val label=if(kind==REGION_HIGHWAY) {
                        val value=ByteArray(src.readUnsignedByte())
                        src.readFully(value)
                        String(value,Charsets.US_ASCII)
                    }else ""
                    lines.add(RegionLine(kind,coordinates,label))
                }
            }
            check(src.read()==-1)
        }
        return RegionCell(west,north,relief,lines,cities)
    }
}
