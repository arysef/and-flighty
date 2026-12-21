package dev.airframe

import dev.airframe.wire.Wire.*
import dev.airframe.AccessProblem.Reason
import kotlinx.serialization.Serializable

@Serializable data class AirportFavorite(
    val code:String,val airportId:String,val record:String,val notifications:Int,
    val updated:Long?,val ambiguous:Boolean=false,
)

/** Null removes a favorite. Existing notification settings are never inferred.
 * Only a separately requested alert preference changes a saved notification flag. */
@Serializable data class AirportEdit(
    val code:String,val portId:String,val owner:String,val source:AirportFavorite?,
    val desired:Int?,val operation:String=java.util.UUID.randomUUID().toString(),
    val attempted:Boolean=false,val problem:String?=null,
) {
    fun satisfied(s:Snapshot):Boolean {
        if(s.accountId!=owner || owner.isBlank() || s.skipped!=0 || s.airportIds[code]!=portId)return false
        val current=s.stars[code]
        if(current!=null && (current.airportId!=portId || current.ambiguous))return false
        return current?.notifications==desired
    }
    internal fun prepare(s:Snapshot,at:Long):SyncRequestProto? {
        if(s.accountId!=owner || owner.isBlank())throw AccessProblem(Reason.IDENTITY)
        if(s.skipped>0)throw AccessProblem(Reason.PARTIAL)
        if(s.airportIds[code]!=portId || portId.isBlank())throw AccessProblem(Reason.UNKNOWN_AIRPORT)
        if(satisfied(s))return null
        if(attempted || problem!=null)throw AccessProblem(Reason.UNVERIFIED)
        val fresh=s.stars[code]
        if(fresh!=source || fresh!=null && (fresh.ambiguous || fresh.airportId!=portId || fresh.record.isBlank()) ||
            desired!=null && desired !in 0..1)throw AccessProblem(Reason.CONFLICT)
        val request=SyncChangeRequestProto.newBuilder().setTimestamp(stamp(at))
        when {
            desired==null -> request.deleteFavoriteAirportAction=DeleteFavoriteAirportAction.newBuilder()
                .setAirportId(portId).build()
            fresh==null -> request.createFavoriteAirportAction=CreateFavoriteAirportAction.newBuilder()
                .setAirportId(portId).setNotifications(desired).build()
            else -> request.updateFavoriteAirportAction=UpdateFavoriteAirportAction.newBuilder()
                .setAirportId(portId).setNotifications(desired).build()
        }
        return SyncRequestProto.newBuilder().addChanges(request).build()
    }
}

internal fun Library.deviceAirport(code:String)=cloud.airportIds[code].isNullOrBlank() &&
    code !in cloud.stars && airportEdits.none{it.code==code}

internal fun Library.airportChange(code:String,desired:Int?):Library {
    val before=cloud.stars[code]
    val id=cloud.airportIds[code]?:throw AccessProblem(Reason.UNKNOWN_AIRPORT)
    val previous=airportEdits.singleOrNull{it.code==code}
    if(previous!=null && (previous.attempted || previous.problem!=null))throw AccessProblem(Reason.PENDING)
    if(cloud.accountId.isBlank() || id.isBlank())throw AccessProblem(Reason.IDENTITY)
    val change=AirportEdit(code,id,cloud.accountId,before,desired)
    val rest=airportEdits.filterNot{it.code==code}
    // An unsent add followed by an unstar cancels locally, and vice versa.
    return copy(favorites=favorites-code,airportEdits=if(change.satisfied(cloud))rest else rest+change)
}

internal fun Library.hasWrites()=pendingChanges.sendable()!=null || airportEdits.any{it.problem==null}
