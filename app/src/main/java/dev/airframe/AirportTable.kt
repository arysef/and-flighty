package dev.airframe

import java.io.DataInputStream
import java.io.InputStream

/** Only the compact offset table stays on the heap. The two underlying TSV
 * assets are packaged uncompressed so Android can seek directly to a field. */
internal class AirportTable(private val name:String,private val open:(String)->InputStream){
    private val keys:IntArray
    private val offsets:IntArray
    val header:String

    init {
        DataInputStream(open("$name.idx").buffered()).use{input->
            require(input.readInt()==0x41495231)
            val size=input.readUnsignedShort()
            val count=input.readUnsignedShort()
            header=ByteArray(size).also(input::readFully).decodeToString()
            keys=IntArray(count)
            offsets=IntArray(count+1)
            for(i in 0 until count){
                keys[i]=input.readInt()
                offsets[i]=input.readInt()
                require(offsets[i]>=0 && (i==0 || (keys[i]>keys[i-1] && offsets[i]>offsets[i-1])))
            }
            offsets[count]=input.readInt()
            require(count>0 && offsets[count]>offsets[count-1])
        }
    }

    operator fun get(code:String):String?{
        if(code.length !in 3..4 || code.any{it.code>127})return null
        var key=0
        for(i in 0..3)key=(key shl 8) or (code.getOrNull(i)?.code?:0)
        val i=keys.binarySearch(key)
        if(i<0)return null
        val length=offsets[i+1]-offsets[i]
        if(length !in 1..500_000)return null
        val bytes=ByteArray(length)
        DataInputStream(open("$name.tsv")).use{stream->
            var left=offsets[i].toLong()
            while(left>0){
                val moved=stream.skip(left)
                if(moved<=0)return null
                left-=moved
            }
            stream.readFully(bytes)
        }
        val block=bytes.decodeToString().trimEnd('\n')
        // A mismatched table must never borrow the next airport's records.
        return block.takeIf{it.lineSequence().all{row->row.startsWith(code+"\t")}}
    }
}
