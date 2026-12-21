package dev.airframe

import com.google.protobuf.Timestamp
import dev.airframe.wire.Wire.*
import kotlinx.serialization.Serializable
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.min

internal val airportActivities=linkedMapOf(
    9 to "Parking", 10 to "Rental car return", 11 to "Shuttle", 1 to "Check-in",
    3 to "Security", 4 to "Passport control", 8 to "Lounge", 6 to "Boarding", 7 to "Other")

@Serializable
data class PlanPlace(
    val latitude:Double, val longitude:Double, val name:String,
    val zone:String="", val country:String="", val source:Int=1, val quality:Int=0,
    val provider:String="", val accuracy:Int?=null,
) {
    val valid get()=latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
        (latitude!=0.0 || longitude!=0.0) && name.length<=320 && provider.length<=512
    internal fun samePlace(other:PlanPlace?)=other!=null &&
        abs(latitude-other.latitude)<.0001 && abs(longitude-other.longitude)<.0001
    internal fun wire()=RemoteWhenToLeavePlanPlace.newBuilder().setLatitude(latitude).setLongitude(longitude)
        .setLabel(name).setSource(source).setQuality(quality).apply {
            if(zone.isNotEmpty())timeZone=zone
            if(country.isNotEmpty())countryCode=country
            if(provider.isNotEmpty())providerPlaceId=provider
            accuracy?.let{accuracyMeters=it}
        }.build()
    companion object {
        internal fun from(raw:RemoteWhenToLeavePlanPlace):PlanPlace? {
            if(!raw.hasLatitude() || !raw.hasLongitude())return null
            return PlanPlace(raw.latitude,raw.longitude,raw.label,raw.timeZone,raw.countryCode,raw.source,
                raw.quality,raw.providerPlaceId,if(raw.hasAccuracyMeters())raw.accuracyMeters else null)
                .takeIf{it.valid}
        }
    }
}

@Serializable data class AirportActivity(val kind:Int,val seconds:Long)
@Serializable data class PlanOptions(
    val mode:Int=2,
    val travelSeconds:Long=3600,
    val airportSeconds:Long=7200,
    val bufferSeconds:Long=0,
    val activities:List<AirportActivity> = emptyList(),
    val origin:PlanPlace?=null, val destination:PlanPlace?=null,
    val traffic:Boolean=false, val reminders:Boolean=false,
) {
    val drive get()=mode==3
    val itemized get()=activities.isNotEmpty()
    val allowance get()=if(itemized)activities.sumOf{it.seconds} else airportSeconds
    fun target(f:Flight)=min(f.originalStart,f.start)-allowance*1000
    fun leave(f:Flight,estimate:TrafficEstimate?=null):Long? {
        if(drive) {
            val value=estimate ?:return null
            if(value.from!=null && !value.from.samePlace(origin))return null
            val bound=target(f)-bufferSeconds*1000
            return (value.departAt?.takeIf { value.arriveBy?.let{abs(it-bound)<60_000}==true }
                ?:value.duration?.let{bound-it*1000})?.takeIf{it<=bound}
        }
        return target(f)-((if(mode==1)0 else travelSeconds)+bufferSeconds)*1000
    }
    fun valid():Boolean = mode in 1..3 && allowance in 0..86_400L &&
        bufferSeconds in 0..28_800L && (drive || travelSeconds in 0..86_400L) &&
        activities.map{it.kind}.distinct().size==activities.size &&
        activities.all{it.kind in airportActivities && it.seconds in 0..43_200L} &&
        (!drive || origin?.valid==true && destination?.valid==true) && (drive || !traffic)
    internal fun sameAs(other:PlanOptions?):Boolean {
        if(other==null || mode!=other.mode || allowance!=other.allowance ||
            bufferSeconds!=other.bufferSeconds || activities!=other.activities ||
            traffic!=other.traffic || reminders!=other.reminders)return false
        return if(drive) origin?.samePlace(other.origin)==true && destination?.samePlace(other.destination)==true
            else mode==1 || travelSeconds==other.travelSeconds
    }
    internal fun wire(f:Flight,airportId:String):RemoteWhenToLeavePlanInputs {
        if(!valid() || airportId.isBlank() || f.originalStart<=0 || f.manual)
            throw AccessProblem(AccessProblem.Reason.UNSUPPORTED)
        val context=RemoteWhenToLeavePlanFlightContext.newBuilder()
            .setOriginalDeparture(Timestamp.newBuilder().setSeconds(f.originalStart/1000)
                .setNanos((f.originalStart%1000 * 1_000_000L).toInt()))
            .setAirportTimeZone(f.from.zoneName).setDepartureAirportId(airportId)
            .apply{if(f.dep.terminal.isNotBlank()) terminal=f.dep.terminal}
        val allowanceWire=RemoteWhenToLeavePlanAllowance.newBuilder().setMode(if(itemized)2 else 1)
        if(itemized)activities.forEach {
            allowanceWire.addItems(RemoteWhenToLeavePlanAllowanceItem.newBuilder()
                .setActivity(it.kind).setSeconds(it.seconds))
        } else allowanceWire.totalSeconds=allowance
        return RemoteWhenToLeavePlanInputs.newBuilder().setTravelMode(mode)
            .setTrafficUpdatesRequested(traffic).setDepartureRemindersRequested(reminders)
            .setTravelBufferSeconds(bufferSeconds).setAllowance(allowanceWire).setContext(context).apply{
                if(mode==2)manualDurationSeconds=travelSeconds
                if(drive){
                    setOrigin(this@PlanOptions.origin!!.wire())
                    setDestination(this@PlanOptions.destination!!.wire())
                }
            }.build()
    }
    companion object {
        internal fun from(input:RemoteWhenToLeavePlanInputs)=PlanOptions(
            mode=input.travelMode,
            travelSeconds=input.manualDurationSeconds,
            airportSeconds=input.allowance.totalSeconds,
            bufferSeconds=input.travelBufferSeconds,
            activities=if(input.allowance.mode==2) input.allowance.itemsList.map{AirportActivity(it.activity,it.seconds)}
                else emptyList(),
            origin=PlanPlace.from(input.origin),destination=PlanPlace.from(input.destination),
            traffic=input.trafficUpdatesRequested,reminders=input.departureRemindersRequested)
    }
}

@Serializable data class TrafficEstimate(
    val duration:Long?, val normal:Long?, val distance:Long?, val departAt:Long?, val arriveBy:Long?,
    val checked:Long?,val trafficLevel:Int,val from:PlanPlace?=null,
) {
    companion object {
        internal fun from(r:RemoteWhenToLeavePlanEstimate):TrafficEstimate? {
            val duration=r.durationSeconds.takeIf{it in 1..172_800L}
            val departure=r.returnedDeparture.ms ?: r.inferredDeparture.ms
            if(duration==null && departure==null)return null
            return TrafficEstimate(duration,r.staticDurationSeconds.takeIf{it>0},r.distanceMeters.takeIf{it>0},
                departure,r.requestedArrival.ms?:r.returnedArrival.ms,r.checkedAt.ms,r.trafficLevel,PlanPlace.from(r.origin))
        }
    }
}

@Serializable data class SavedLeavePlan(
    val id:String,val inputs:PlanOptions,val displayed:Long?,val traffic:TrafficEstimate?=null,
    val increase:Long=0,val monitoring:Int=0,val freshness:Int=0,val verification:Int=0,
    val failure:Int=0,val collision:Boolean=false,
) {
    companion object {
        internal fun from(plan:RemoteWhenToLeavePlan):SavedLeavePlan {
            val d=plan.derived
            return SavedLeavePlan(plan.planId,PlanOptions.from(plan.inputs),
                d.displayedLeaveAt.ms ?: d.acceptedLeaveAt.ms ?: d.calculation.leaveAt.ms,
                TrafficEstimate.from(d.latestEstimate),d.trafficIncreaseSeconds,d.monitoring,d.freshness,
                d.verification,d.failure)
        }
    }
}

@Serializable data class PlanMutation(val id:String,val options:PlanOptions?,val preview:TrafficEstimate?=null) {
    internal fun matches(plan:SavedLeavePlan?):Boolean =
        if(options==null)plan==null else id==plan?.id && !plan.collision && options.sameAs(plan.inputs)
    internal fun check(original:Flight,current:Flight) {
        val base=original.leavePlan
        if(current.manual || !current.mine || current.cancelled || current.archived ||
            current.originalStart!=original.originalStart || current.dep.terminal!=original.dep.terminal ||
            base?.collision==true || current.leavePlan?.collision==true || base?.id!=current.leavePlan?.id ||
            (base!=null && (!base.inputs.sameAs(current.leavePlan?.inputs) || base.id!=id)) ||
            (base==null && (options==null || original.leaveAt!=null || current.leaveAt!=null)))
            throw AccessProblem(AccessProblem.Reason.CONFLICT)
        if(!id.matches(Regex("[A-Fa-f0-9]{8}(-[A-Fa-f0-9]{4}){3}-[A-Fa-f0-9]{12}")) ||
            options?.valid()==false)throw AccessProblem(AccessProblem.Reason.UNSUPPORTED)
    }
    internal fun project(f:Flight):Flight {
        val upcoming=options?.let{SavedLeavePlan(id,it,it.leave(f,preview),preview)}
        return f.copy(leavePlan=upcoming,leaveAt=upcoming?.displayed)
    }
    internal fun wire(f:Flight,snapshot:Snapshot):WhenToLeavePlanChangeAction =
        WhenToLeavePlanChangeAction.newBuilder().setPlanId(id)
            .setFlight(RemoteWhenToLeavePlanFlightRef.newBuilder().setFlightId(f.id).setKind(1))
            .setOperation(if(options==null)3 else 1).apply{
                options?.let{setInputs(it.wire(f,snapshot.airportIds[f.from.code].orEmpty()))}
            }.build()
}
internal class PlanEstimateProblem(val text:String) : java.io.IOException(text)
internal data class PlanHoliday(val date:LocalDate,val name:String,val observed:Boolean)
