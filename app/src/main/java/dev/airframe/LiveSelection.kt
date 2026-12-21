package dev.airframe

import kotlinx.serialization.json.*

/** A live group contains URLs the owner's account already returned for the
 * explicitly selected flights. No generated flight IDs, ticket data or names. */
internal class LiveSelection(val owner:String,rows:List<Flight>) {
    private val members=rows.toList()
    private val links=rows.map{it.liveUrl()?.let(LiveFlightLink::from)?.url}
    private val eligible=rows.all{it.user==owner && !it.sharedTraveler && !it.archived && !it.random}

    fun urls(current:Snapshot):List<String>{
        if(owner.isBlank() || owner!=current.accountId)throw AccessProblem(AccessProblem.Reason.IDENTITY)
        if(current.skipped!=0)throw AccessProblem(AccessProblem.Reason.PARTIAL)
        if(!eligible || links.size<2 || links.size!=links.distinct().size || null in links)
            throw AccessProblem(AccessProblem.Reason.UNSUPPORTED)
        return members.mapIndexed{i,prior->
            val now=current.flights.singleOrNull{it.key==prior.key && it.recordId==prior.recordId && it.user==owner}
            if(now==null || prior.recordId.isBlank() || now.archived || now.random || now.sharedTraveler ||
                now.mine!=prior.mine || now.travelDate!=prior.travelDate || now.from.code!=prior.from.code ||
                now.to.code!=prior.to.code ||
                now.liveUrl()?.let(LiveFlightLink::from)?.url!=links[i])
                throw AccessProblem(AccessProblem.Reason.CONFLICT)
            requireNotNull(links[i])
        }
    }
    fun payload(current:Snapshot)=buildJsonObject {
        put("items",buildJsonArray { urls(current).forEach{add(it)} })
    }.toString().encodeToByteArray()
}

internal fun readGroupLink(bytes:ByteArray):String {
    fun reject():Nothing=throw AccessProblem(AccessProblem.Reason.UNVERIFIED)
    if(bytes.size !in 1..8192)reject()
    val body=bytes.decodeToString().trim()
    val json=runCatching{Json.parseToJsonElement(body)}.getOrNull()
    val text=when(json){
        is JsonObject-> {
            if(json["error"]?.let{it!=JsonNull && it.toString()!="false"}==true ||
                json["success"]?.toString()=="false" || json["ok"]?.toString()=="false")reject()
            listOf("url","link","shareUrl","sharingUrl","share_url").mapNotNull{
                (json[it] as? JsonPrimitive)?.contentOrNull
            }.distinct().singleOrNull()
        }
        is JsonPrimitive->json.contentOrNull
        null->body
        else->null
    }
    return text?.let(LiveFlightLink::from)?.url?:reject()
}
