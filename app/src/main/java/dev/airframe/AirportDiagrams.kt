package dev.airframe

import android.graphics.Path
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.abs

/** FAA AIS aircraft movement areas and building outlines. These static shapes
 * are context only. They cannot resolve a terminal, gate assignment or route. */
internal class AirportDiagram(val edition:String,val layers:List<List<FloatArray>>,val corners:List<WorldPoint>) {
    val paths:List<Path> by lazy { pathsWhere{_,_->true} }
    inline fun pathsWhere(include:(Int,Int)->Boolean):List<Path> =
        layers.mapIndexed { layer,rings -> Path().apply {
            for(index in rings.indices)if(include(layer,index)){
                val ring=rings[index]
                moveTo(ring[0],ring[1])
                for(i in 2 until ring.size step 2)lineTo(ring[i],ring[i+1])
                close()
            }
        }}
}

internal class AirportDiagrams(private val open:()->InputStream) {
    private data class FileSlot(val offset:Long,val size:Int)
    private val entries=linkedMapOf<String,FileSlot>()
    val edition:String
    val ports:Set<String> get()=entries.keys
    init {
        DataInputStream(open().buffered()).use{input->
            require(input.readInt()==0x41464431)
            val length=input.readUnsignedByte()
            edition=ByteArray(length).also{input.readFully(it)}.decodeToString()
            val n=input.readUnsignedShort()
            var offset=7L+length+8L*n
            repeat(n){
                val code=ByteArray(4).also{input.readFully(it)}.decodeToString().trimEnd('\u0000')
                val size=input.readInt()
                require(size in 6..500000 && code !in entries)
                entries[code]=FileSlot(offset,size)
                offset+=size
            }
        }
    }

    fun forAirport(port:Airport):AirportDiagram? {
        val record=entries[port.code]?:return null
        val center=port.pos?.mercator()?:return null
        val bytes=ByteArray(record.size)
        DataInputStream(open()).use{stream->
            var offset=record.offset
            while(offset>0){val n=stream.skip(offset);require(n>0);offset-=n}
            stream.readFully(bytes)
        }
        val input=DataInputStream(ByteArrayInputStream(bytes))
        var minX=Double.POSITIVE_INFINITY;var maxX=Double.NEGATIVE_INFINITY
        var minY=Double.POSITIVE_INFINITY;var maxY=Double.NEGATIVE_INFINITY
        fun difference():Int{
            var result=0
            for(shift in 0..28 step 7){
                val byte=input.readUnsignedByte()
                result=result or ((byte and 127) shl shift)
                if(byte<128)return (result ushr 1) xor -(result and 1)
            }
            throw IllegalArgumentException("Invalid airport outline")
        }
        val layers=List(3){
            val rings=ArrayList<FloatArray>()
            while(true){
                val count=input.readUnsignedShort()
                if(count==0)break
                require(count in 3..32768)
                val ring=FloatArray(2*count)
                var x=input.readInt()
                var y=input.readInt()
                for(i in 0 until count){
                    if(i>0){x+=difference();y+=difference()}
                    val p=Point(y/500000.0,x/500000.0).mercator().relativeTo(center)
                    if(abs(p.x)>35000.0 || abs(p.y)>35000.0)return null
                    minX=minOf(minX,p.x);maxX=maxOf(maxX,p.x)
                    minY=minOf(minY,p.y);maxY=maxOf(maxY,p.y)
                    ring[2*i]=p.x.toFloat()
                    ring[2*i+1]=-p.y.toFloat()
                }
                rings.add(ring)
            }
            rings
        }
        require(input.available()==0)
        if(!minX.isFinite())return null
        return AirportDiagram(edition,layers,listOf(WorldPoint(minX,minY),WorldPoint(maxX,maxY)))
    }
}
