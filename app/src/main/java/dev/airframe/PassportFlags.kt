package dev.airframe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.IOException
import java.util.Locale

/** Country art has no user data. Decode off the UI thread and keep at most
 * a small working set shared by the on-screen report and annual artwork. */
internal object PassportFlags {
    private val cache=object:LruCache<String,Bitmap>(3*1024*1024){
        override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount
    }
    fun load(context:Context,code:String):Bitmap? {
        if(code.length!=2 || code.any{it !in 'A'..'Z'})return null
        cache.get(code)?.let{return it}
        return try {
            val path="flags/"+code.lowercase(Locale.ROOT)+".webp"
            context.assets.open(path).use { BitmapFactory.decodeStream(it) }?.also {
                it.prepareToDraw()
                cache.put(code,it)
            }
        } catch(_:IOException){null}
    }
}
