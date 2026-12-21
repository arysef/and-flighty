package dev.airframe

import dev.airframe.wire.Wire.*
import kotlinx.serialization.Serializable
import kotlin.math.*

@Serializable enum class StepPurpose {
    GENERAL, WALK, TRAIN, BUS, CAR, CLAIM, RECHECK, SECURITY, PASSPORT, CUSTOMS, LOUNGE
}

@Serializable data class TransferStage(
    val title:String,val description:String,val purpose:StepPurpose,
    val low:Int?=null,val high:Int?=null,
    // The service sends an integer duration with no published unit. Preserve it
    // without showing guessed minutes to a traveler. Sample steps specify minutes.
    val minutes:Boolean=false,
)

private val oldTypes=listOf(StepPurpose.GENERAL,StepPurpose.LOUNGE,StepPurpose.PASSPORT,
    StepPurpose.SECURITY,StepPurpose.TRAIN,StepPurpose.BUS)
private val newTypes=listOf(StepPurpose.GENERAL,StepPurpose.WALK,StepPurpose.TRAIN,StepPurpose.BUS,
    StepPurpose.CAR,StepPurpose.CLAIM,StepPurpose.RECHECK,StepPurpose.SECURITY,
    StepPurpose.PASSPORT,StepPurpose.CUSTOMS)

private fun stage(title:String,description:String,type:Int,low:Int,high:Int,legacy:Boolean):TransferStage? {
    val meaning=(if(legacy)oldTypes else newTypes).getOrNull(type)?:StepPurpose.GENERAL
    if(title.isBlank() && description.isBlank() && meaning==StepPurpose.GENERAL)return null
    return TransferStage(title.trim(),description.trim(),meaning,low.takeIf{it>0},high.takeIf{it>0})
}

/** Service versions can attach steps directly to the connection or send a
 * separate, independently versioned record. Match only within one traveler's
 * accessible rows and never revive a deleted guide from an older payload. */
internal fun transferGuides(data:List<SyncResponseData>,owner:String,friends:Set<String>):List<Connection> {
    fun known(user:String)=user==owner || user in friends
    fun key(user:String,first:String,second:String)=Triple(user,first,second)
    val guides=data.asSequence().filter{it.hasRemoteConnectionSteps()}.map{it.remoteConnectionSteps}
        .filter{known(it.userId)}.groupBy{ it.userId to it.id.ifBlank{it.connectionId+"|"+it.flightIdA+"|"+it.flightIdB} }
        .values.map{group->group.maxWith(compareBy<RemoteConnectionSteps>{
            max(it.updated.ms?:it.created.ms?:0L,it.deleted.ms?:0L)
        }.thenBy{it.deleted.ms!=null})}
    val direct=data.asSequence().filter{it.hasRemoteConnection()}.map{it.remoteConnection}
        .filter{known(it.userId)}.groupBy{it.userId to it.id.ifBlank{it.flightIdA+"|"+it.flightIdB}}
        .values.map{group->group.maxWith(compareBy<RemoteConnection>{
            max(it.updated.ms?:it.created.ms?:0L,it.deleted.ms?:0L)
        }.thenBy{it.deleted.ms!=null})}
    val output=linkedMapOf<Triple<String,String,String>,Connection>()
    val consumed=mutableSetOf<RemoteConnectionSteps>()
    fun make(row:RemoteConnection?,guide:RemoteConnectionSteps?) {
        val person=row?.userId?:guide?.userId?:return
        val a=row?.flightIdA?:guide?.flightIdA?:return
        val b=row?.flightIdB?:guide?.flightIdB?:return
        if(a.isBlank() || b.isBlank() || a==b || row?.deleted?.ms!=null)return
        val m=row?.mctDetails
        val stages=when{
            guide!=null && (guide.deleted.ms!=null || guide.state!=1)->emptyList()
            guide!=null -> guide.stepsList.mapNotNull{
                stage(it.title,it.description,it.type,it.estimatedMinTimeDuration,it.estimatedMaxTimeDuration,false)
            }
            else->row?.stepsList.orEmpty().mapNotNull{
                stage(it.title,it.description,it.type,it.estimatedMinTimeDuration,it.estimatedMaxTimeDuration,true)
            }
        }
        val entry=Connection(person,a,b,m?.mctMinutes?.takeIf{it>0},stages.map{it.title},
            row?.id?:guide?.connectionId.orEmpty(),row?.waitingAirport?.iata.orEmpty(),
            m?.mctRangeMin?.takeIf{it>0},m?.mctRangeMax?.takeIf{it>0},m?.mctRelaxedMin?.takeIf{it>0},
            stages,guide!=null && guide.deleted.ms==null && guide.state==0,
            listOfNotNull(row?.updated?.ms,guide?.updated?.ms).maxOrNull())
        val tag=key(person,a,b)
        if(tag !in output || (output[tag]?.updated?:0)<(entry.updated?:0))output[tag]=entry
    }
    for(row in direct){
        val matching=guides.filter {g->
            g.userId==row.userId &&
                (g.connectionId.isBlank() || g.connectionId==row.id) &&
                (g.flightIdA.isBlank() || g.flightIdA==row.flightIdA) &&
                (g.flightIdB.isBlank() || g.flightIdB==row.flightIdB) &&
                (g.connectionId.isNotBlank() || g.flightIdA.isNotBlank() && g.flightIdB.isNotBlank())
        }
        consumed.addAll(matching)
        make(row,matching.maxByOrNull{max(it.updated.ms?:it.created.ms?:0L,it.deleted.ms?:0L)})
    }
    for(g in guides)if(g !in consumed && g.deleted.ms==null && direct.none{it.userId==g.userId &&
        (g.connectionId.isNotBlank() && g.connectionId==it.id ||
            g.flightIdA==it.flightIdA && g.flightIdB==it.flightIdB)})make(null,g)
    return output.values.toList()
}

/** Index of the flight arriving at the stop. A short stop on a same-day round
 * trip is a second airport visit, including when the return contains a stop. */
internal fun roundTripStop(rows:List<Flight>,index:Int):Boolean{
    val start=rows.getOrNull(index)?:return false
    if(start.dateOnly || start.cancelled)return false
    var last=start
    for(i in index+1 until rows.size){
        val next=rows[i]
        if(next.dateOnly || next.cancelled || next.user!=start.user || next.mine!=start.mine ||
            last.destination.code!=next.from.code || next.originalStart<last.originalEnd ||
            next.originalEnd-start.originalStart>DAY)return false
        if(next.destination.code==start.from.code)return true
        last=next
    }
    return false
}

internal enum class StopKind(val label:String){
    CHANGE("Connection"), AIRPORTS("Airport change"), LAYOVER("Layover")
}
internal enum class TransferStatus(val label:String){
    UNKNOWN(""), RELAXED("Relaxed"), NORMAL("Normal"), TIGHT("Tight"), RISK("At risk"),
    CANCELED("Canceled"), DIVERTED("Airport changed"), OVERLAP("Overlap")
}

internal data class Transfer(val arrival:Flight,val departure:Flight,val guide:Connection?,val kind:StopKind) {
    val scheduled get()=departure.originalStart-arrival.originalEnd
    val span get()=departure.start-arrival.end
    val label get()=if(kind==StopKind.AIRPORTS)arrival.to.code+" → "+departure.from.code else arrival.to.code
    val difference get()=guide?.minimum?.let{span-it*MINUTE}
    val length get()=if(span<0)duration(-span)+" overlap" else duration(span)
    private val a=arrival.phase(Long.MAX_VALUE)
    private val b=departure.phase(Long.MAX_VALUE)
    val valid get()=status!=TransferStatus.CANCELED && status!=TransferStatus.DIVERTED
    val status:TransferStatus get(){
        if(a==Phase.CANCELLED || b==Phase.CANCELLED)return TransferStatus.CANCELED
        if(a==Phase.DIVERTED || b==Phase.DIVERTED)return TransferStatus.DIVERTED
        if(span<0)return TransferStatus.OVERLAP
        val m=guide?.minimum?.takeIf{it>0}?:return TransferStatus.UNKNOWN
        val elapsed=span/MINUTE
        if(elapsed<m)return TransferStatus.RISK
        val peak=guide.rangeMax?.takeIf{it>=m && (guide.rangeMin?:0)<=it}
        val relaxed=guide.relaxedMin?.takeIf{it>max(m,peak?:0)}
        return when{
            relaxed!=null && elapsed>=relaxed -> TransferStatus.RELAXED
            peak==null -> TransferStatus.UNKNOWN
            elapsed<=peak -> TransferStatus.TIGHT
            else -> TransferStatus.NORMAL
        }
    }
    fun timeRemaining(t:Long):Long? = if(valid && arrival.end<=t && departure.start>t &&
        departure.dep.gateTime.actual==null && arrival.arr.gateTime.actual!=null &&
        departure.guidance(t).before)departure.start-t else null

    fun countdown(t:Long):String? = timeRemaining(t)?.let {
        val mins=(it+MINUTE-1)/MINUTE
        duration(mins*MINUTE)+" to gate departure"
    }
}

/** Connections remain useful while the next leg is waiting, even after
 * putting the first leg away. Don't infer one when two arrivals could match. */
internal fun List<Transfer>.leadingTo(previous:Flight?,next:Flight,at:Long):Transfer? {
    val inbound=filter { it.departure.key == next.key }
    if(previous!=null)inbound.firstOrNull{it.arrival.key==previous.key}?.let{return it}
    return inbound.singleOrNull{it.timeRemaining(at)!=null && !it.arrival.onTripList(at)}
}

internal fun Library.transfers():List<Transfer> {
    val rows=visible.filter{!it.dateOnly && !it.random}
    val connections=linkedMapOf<Pair<String,String>,Transfer>()
    val records=mutableMapOf<Pair<String,String>,Flight>()
    for(f in rows){
        records[f.user to f.id]=f
        if(f.recordId.isNotEmpty())records[f.user to f.recordId]=f
    }
    fun put(a:Flight,b:Flight,record:Connection?){
        if(a.key==b.key || a.user!=b.user || a.mine!=b.mine || a.sharedTraveler!=b.sharedTraveler ||
            a.arr.gateTime.best==null || b.dep.gateTime.best==null)return
        val span=b.originalStart-a.originalEnd
        val samePort=a.to.code==b.from.code
        if(record==null) {
            if(span !in 0..DAY || a.guidance(Long.MAX_VALUE).disrupted || b.guidance(Long.MAX_VALUE).disrupted)return
            if(!samePort && cloud.metros.values.none{it.airports.containsAll(listOf(a.to.code,b.from.code))})return
        }else if(record.airport.isNotBlank() && record.airport!=a.to.code && record.airport!=b.from.code)return
        val kind=when{
            !samePort->StopKind.AIRPORTS
            record!=null->StopKind.CHANGE
            span>=8*HOUR->StopKind.LAYOVER
            else->StopKind.CHANGE
        }
        connections.putIfAbsent(a.key to b.key,Transfer(a,b,record,kind))
    }
    for(guide in cloud.connections){
        val a=records[guide.user to guide.first]?:continue
        val b=records[guide.user to guide.second]?:continue
        put(a,b,guide)
    }
    // A user's ungrouped follows can belong to entirely different people.
    val people=rows.filter{it.mine || it.sharedTraveler || it.user.startsWith("guest-")}
        .groupBy{it.user to it.mine}
    for(group in people.values) {
        val sorted=group.sortedBy{it.originalStart}
        for(i in 1 until sorted.size){
            val a=sorted[i-1];val b=sorted[i]
            if(a.key to b.key in connections || roundTripStop(sorted,i-1))continue
            put(a,b,null)
        }
    }
    return connections.values.toList()
}
