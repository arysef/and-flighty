package dev.airframe

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import java.util.UUID

/** Keep private links off activity records and saved state. Only an opaque
 * handle for a single delivery crosses our own activity boundary. */
internal object ShareInbox {
    private var pending:Pair<String,SharedInput>?=null

    @Synchronized fun offer(share:SharedInput):String {
        val key="shared-"+UUID.randomUUID()
        pending=key to share
        return key
    }
    @Synchronized fun take(key:String):SharedInput? {
        val entry=pending?.takeIf{it.first==key}?:return null
        pending=null
        return entry.second
    }
}

class ReceiveFlightsActivity:Activity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        try{
            if(savedInstanceState!=null || intent.action!=Intent.ACTION_SEND ||
                intent.type!="text/plain")return
            val input=try{intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.take(16384)?.toString()}
                catch(_:RuntimeException){null}?:return
            val token=ShareInbox.offer(SharedInput.parse(input))
            setIntent(Intent())
            try {
                startActivity(Intent(this,FlightsActivity::class.java).apply{
                    action=Intent.ACTION_MAIN
                    putExtra(OPEN_FLIGHT,token)
                    flags=Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                })
            }catch(_:RuntimeException){ShareInbox.take(token)}
        }finally{finish()}
    }
}
