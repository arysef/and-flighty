package dev.airframe

import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.*

private const val COLUMNS=144
private const val SPAN=360.0/COLUMNS
private const val CELL_COUNT=COLUMNS*COLUMNS/2
private const val ROWS=24

/** A 600 x 600 part of NASA's 500 m Blue Marble. The index is north to
 * south. The westernmost and easternmost cells meet at the date line. */
internal class SurfaceCell(val id:Int,val webp:ByteArray) {
    val west=(id%COLUMNS)*SPAN-180.0
    val north=90.0-(id/COLUMNS)*SPAN

    /** This is a latitude/longitude image. Subdivide in latitude before
     * projecting so the ground stays registered with the Mercator track. */
    internal fun mesh(center:WorldPoint):FloatArray {
        val mesh=FloatArray((ROWS+1)*4)
        val middle=Point(north-SPAN/2,west+SPAN/2).mercator().relativeTo(center)
        val left=(middle.x-WORLD_M/(2*COLUMNS)).toFloat()
        val right=(middle.x+WORLD_M/(2*COLUMNS)).toFloat()
        for(i in 0..ROWS) {
            val y=(center.y-Point(north-i*SPAN/ROWS,0.0).mercator().y).toFloat()
            mesh[4*i]=left
            mesh[4*i+1]=y
            mesh[4*i+2]=right
            mesh[4*i+3]=y
        }
        return mesh
    }

    fun draw(c:Canvas,center:WorldPoint,paint:Paint):Boolean {
        val b=BitmapFactory.decodeByteArray(webp,0,webp.size)?:return false
        return try {
            if(b.width!=600 || b.height!=600)false else {
                c.drawBitmapMesh(b,1,ROWS,mesh(center),0,null,0,paint)
                true
            }
        } finally {
            // The regional renderer draws into a software bitmap on a worker.
            // Keep at most one decoded 600 x 600 source alive during this pass.
            if(!c.isHardwareAccelerated)b.recycle()
        }
    }
}

internal fun surfaceKeys(center:WorldPoint,side:Int):List<Int> {
    require(side in 1..(2*WORLD_M/COLUMNS).toInt())
    val half=side*.5
    fun column(x:Double)=floor((x/WORLD_M+.5)*COLUMNS).toInt()
    fun row(y:Double)=floor((90.0-WorldPoint(0.0,y).geographic().lat)/SPAN)
        .toInt().coerceIn(0,COLUMNS/2-1)
    return buildList {
        for(y in row(center.y+half)..row(center.y-half))
            for(x in column(center.x-half)..column(center.x+half))
                add(y*COLUMNS+Math.floorMod(x,COLUMNS))
    }.sorted()
}

/** An uncompressed Android asset permits seeks without inflating the world.
 * A regional square spans at most three rows and three columns. An airborne transition can
 * request a larger window without retaining those cells after the draw. */
internal class BlueMarble(private val open:()->InputStream) {
    private val recent=object:LinkedHashMap<Int,SurfaceCell>(8,.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<Int,SurfaceCell>?)=size>6
    }
    private val offsets by lazy {
        DataInputStream(BufferedInputStream(open(),16384)).use { src ->
            check(src.readInt()==0x41464931) { "Unsupported surface version" }
            val list=IntArray(CELL_COUNT+1)
            list[0]=4*list.size
            for(i in 1..CELL_COUNT){
                val length=src.readInt()
                check(length in 20..512_000)
                list[i]=Math.addExact(list[i-1],length)
            }
            list
        }
    }

    fun around(center:WorldPoint,side:Int):List<SurfaceCell> = read(surfaceKeys(center,side))

    @Synchronized fun read(keys:List<Int>):List<SurfaceCell> {
        require(keys.size in 1..16 && keys.all { it in 0 until CELL_COUNT })
        val result=HashMap<Int,SurfaceCell>(keys.size)
        for(id in keys)recent[id]?.let{result[id]=it}
        // Scan in file order, then return the caller's requested spatial
        // order. Keep the normal map cache small even around the dateline.
        val missing=keys.filterNot{it in result}.distinct().sorted()
        if(missing.isNotEmpty()) {
            val index=offsets
            DataInputStream(open()).use { src ->
                var cursor=0
                for(id in missing){
                    val step=index[id]-cursor
                    check(src.skipBytes(step)==step) { "Truncated surface" }
                    val data=ByteArray(index[id+1]-index[id])
                    src.readFully(data)
                    val cell=SurfaceCell(id,data)
                    result[id]=cell
                    if(keys.size<=4)recent[id]=cell
                    cursor=index[id+1]
                }
            }
        }
        return keys.map{result.getValue(it)}
    }
}
