package dev.airframe

import java.util.UUID
import kotlinx.serialization.Serializable

internal val Settings.recordTracks:Boolean
    get()=publicPositions && keepFlightTracks && !sample

/** The index is encrypted with the other profile data. The SQLite names are
 * random so they disclose no account, aircraft, airport, date or itinerary. */
@Serializable
internal data class SavedTrack(val identity:TrackIdentity,val slot:String,val last:Long)

/** Only positions actually observed by this phone. A saved leg must have at
 * least one continuous interval. No attempt to fill the gaps from a timetable. */
internal val Observations.observedMillis:Long
    get() {
        var span=0L
        for(i in 1 until samples.size){
            val elapsed=samples[i].time-samples[i-1].time
            if(elapsed in 1..OBSERVATION_GAP)span+=elapsed
        }
        return span
    }

internal data class TrackChanges(
    val updated:SavedTracks,
    val writes:Map<String,RetainedTrail?>,
)

@Serializable
internal data class SavedTracks(val owner:String="",val index:Map<String,SavedTrack> = emptyMap()) {
    fun fileFor(id:String,leg:CommercialTrack):String? {
        if(owner!=id || id.isEmpty())return null
        val ref=index[leg.flightId]?:return null
        return ref.slot.takeIf{ref.identity==leg.identity && ref.last<=leg.due}
    }

    /** Filter against confirmed membership. A swipe creates an optimistic
     * edit which can be rejected or undone, so never purge on that alone. */
    fun reconcile(library:Library,live:FlightTrails,now:Long):TrackChanges {
        val cloud=library.cloud
        val id=cloud.accountId
        val recent=if(id.isNotBlank() && id==live.owner)live.rows else emptyList()
        if(index.isEmpty() && recent.isEmpty())return TrackChanges(SavedTracks(),emptyMap())
        val relevant=index.keys + recent.map{it.identity.flightId}
        val mine=cloud.flights.asSequence().filter{it.user==id && it.id in relevant}
            .map{f->library.edits[f.key]?.apply(f)?:f}.filter{it.mine && !it.sharedTraveler}
            .groupBy{it.id}.mapNotNull{(key,flights)->
                val flight=flights.singleOrNull()?:return@mapNotNull null
                val track=CommercialTrack.landed(flight,cloud.carriers,now)?:return@mapNotNull null
                key to track
            }.toMap()
        val changes=linkedMapOf<String,RetainedTrail?>()
        val keep=index.filter{(key,ref)->
            val retain=mine[key]?.let{fileFor(id,it)}==ref.slot
            if(!retain)changes[ref.slot]=null
            retain
        }.toMutableMap()
        for(row in recent){
            val key=row.identity.flightId
            if(key in keep)continue
            val leg=mine[key]?.takeIf{it.identity==row.identity}?:continue
            val samples=row.samples.takeLast(1440).filter{it.time in leg.off..leg.due}
            if(Observations(samples).observedMillis<=0 || (1 until samples.size).any{
                samples[it-1].time>=samples[it].time
            })continue
            val ref=SavedTrack(row.identity,UUID.randomUUID().toString(),samples.last().time)
            changes[ref.slot]=RetainedTrail(row.identity,samples)
            keep[key]=ref
        }
        val next=if(keep.isEmpty())SavedTracks() else SavedTracks(id,keep)
        return TrackChanges(next,changes)
    }
}
