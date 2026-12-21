package dev.airframe

/** Android can report a new default network before it reports loss of the old one.
 * Only the current route's capabilities determine whether to start a new listener. */
internal enum class PathChange { WAIT, ONLINE, OFFLINE, HANDOFF }

internal class NetworkRoute<N : Any> {
    private var current:N?=null
    private var serving:N?=null
    @Volatile var online:Boolean?=null
        private set

    fun available(network:N) { current=network }

    fun lost(network:N):PathChange {
        if(current!=null && current!=network)return PathChange.WAIT
        current=null
        return down()
    }

    fun capabilities(network:N,usable:Boolean):PathChange {
        if(current!=network)return PathChange.WAIT
        if(!usable)return down()
        if(online==true && serving==network)return PathChange.WAIT
        val result=if(online==true && serving!=null)PathChange.HANDOFF else PathChange.ONLINE
        serving=network
        online=true
        return result
    }

    private fun down():PathChange {
        if(online==false)return PathChange.WAIT
        online=false
        serving=null
        return PathChange.OFFLINE
    }
}

/** At most one call in the current refresh batch. Neither account writes nor
 * their verification reads ever enter this batch. Closing a superseded route
 * releases a blocked socket as well as preventing the next pagination read. */
internal class RouteRead {
    @Volatile var retired=false
        private set
    private var active:okhttp3.Call?=null

    @Synchronized fun begin(call:okhttp3.Call) {
        if(retired)throw AccessProblem(AccessProblem.Reason.OFFLINE)
        check(active==null)
        active=call
    }

    @Synchronized fun finish(call:okhttp3.Call) {
        if(active===call)active=null
    }

    fun retire() {
        val current=synchronized(this){
            retired=true
            active
        }
        current?.cancel()
    }
}
