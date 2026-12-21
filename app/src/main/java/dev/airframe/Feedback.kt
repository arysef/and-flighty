package dev.airframe

import dev.airframe.wire.Wire.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

internal enum class RequestKind(val label:String) {
    ISSUE("Report Data Issue"), AIRPORT("Request an airport"), AIRLINE("Request an airline"),
    AIRCRAFT("Request an aircraft type"), SCHEDULE("Report a missing flight"),
    GENERAL("Send Feedback")
}

internal enum class FlightProblem(val label:String) {
    TERMINAL("Wrong terminal"), GATE("Wrong gate"), DEPARTURE("Departure status"),
    ARRIVAL("Arrival status"), DELAY("Delay missing"), CANCEL_MISSING("Cancellation missing"),
    CANCEL_WRONG("Incorrectly cancelled"), AIRCRAFT("Aircraft type"), TAIL("Tail number"),
    MISSING("Missing data"), OTHER("Other")
}

internal data class RequestForm(
    val kind:RequestKind, val name:String="",val iata:String="",val icao:String="",
    val privateFlight:Boolean=false,val flight:Flight?=null,val issues:Set<FlightProblem> = emptySet(),
    val from:String="",val to:String="",val departure:String="",val arrival:String="",
    val message:String="",val email:String="",
) {
    companion object {
        fun missing(target:Lookup?,day:LocalDate):RequestForm {
            val route=target as? Lookup.Route
            val number=target as? Lookup.Number
            return RequestForm(RequestKind.SCHEDULE,
                name=number?.let{it.carrier+" "+it.digits}.orEmpty(),
                from=route?.from?.takeUnless{route.fromCity}.orEmpty(),
                to=route?.to?.takeUnless{route.toCity}.orEmpty(),departure="$day ")
        }
    }

    internal fun scheduleWire(id:String,index:AirportIndex):FlightSearchFeedbackChangeAction {
        val number=Lookup.parse(name) as Lookup.Number
        return FlightSearchFeedbackChangeAction.newBuilder().apply{
            this.id=id
            flightNumber=number.carrier+" "+number.digits
            departureAirport=requireNotNull(index[from]).code
            arrivalAirport=requireNotNull(index[to]).code
            departureTime=stamp(requireNotNull(instant(from,departure,index)))
            arrivalTime=stamp(requireNotNull(instant(to,arrival,index)))
            isNew=true
            isPrivateAviation=privateFlight
            if(message.isNotBlank())additionalComments=message.trim()
            if(this@RequestForm.email.isNotBlank())email=this@RequestForm.email
        }.build()
    }

    private fun instant(code:String,raw:String,index:AirportIndex):Long? {
        val port=index[code]?:return null
        val local=runCatching{LocalDateTime.parse(raw.trim().replace(' ','T'))}.getOrNull()?:return null
        val zone=runCatching{ZoneId.of(port.zoneName)}.getOrNull()?:return null
        // Do not invent a departure in a daylight-saving gap or choose one of two possible instants.
        if(local.year !in 1903..2200)return null
        val offset=zone.rules.getValidOffsets(local).singleOrNull()?:return null
        return local.toInstant(offset).toEpochMilli()
    }

    fun invalid(index:AirportIndex):String? {
        if(message.length>1800 || name.length>120 || message.contains('\u0000'))return "Check the length of your report."
        if(email.isNotEmpty() && !email.validAddress())return "Check the email address or leave it blank."
        return when(kind){
            RequestKind.GENERAL -> if(message.isBlank())"Enter your feedback." else null
            RequestKind.ISSUE -> when{
                flight==null || issues.isEmpty() -> "Select what looks wrong."
                FlightProblem.CANCEL_MISSING in issues && FlightProblem.CANCEL_WRONG in issues ->
                    "Choose one cancellation issue."
                FlightProblem.OTHER in issues && message.isBlank() -> "Describe what looks wrong."
                else->null
            }
            RequestKind.SCHEDULE -> {
                val a=index[from]
                val b=index[to]
                val start=instant(from,departure,index)
                val end=instant(to,arrival,index)
                when{
                    Lookup.parse(name) !is Lookup.Number->"Enter the airline and flight number."
                    a==null || b==null || a.code==b.code->"Choose two different airport codes."
                    start==null || end==null->"Enter valid, unambiguous local dates and times at each airport."
                    end<=start || end-start>30*HOUR->"Check the arrival date and local time."
                    else->null
                }
            }
            else->when{
                name.isBlank()->"Enter a name."
                iata.isNotEmpty() && !iata.matches(Regex(if(kind==RequestKind.AIRLINE)"[A-Z0-9]{2}" else "[A-Z0-9]{3}"))->"Check the IATA code."
                icao.isNotEmpty() && !icao.matches(Regex(when(kind){
                    RequestKind.AIRCRAFT->"[A-Z0-9]{2,4}"
                    RequestKind.AIRLINE->"[A-Z]{3}"
                    else->"[A-Z0-9]{4}"
                }))->"Check the ICAO code."
                else->null
            }
        }
    }

    // A summary is also available offline through Android's chooser. No account,
    // shared profile, private ticket field or diagnostics are copied into the text.
    fun summary():String=buildList{
        add(kind.label)
        if(kind==RequestKind.ISSUE)flight?.let{ f->
            add("${f.code} · ${f.from.code} → ${f.to.code} · ${f.travelDate}")
            add(issues.joinToString{it.label})
        }
        if(name.isNotBlank())add(name.trim())
        if(kind==RequestKind.SCHEDULE){
            add(from+"  "+departure.trim()+" local")
            add(to+"  "+arrival.trim()+" local")
        }
        if(iata.isNotBlank())add("IATA · "+iata)
        if(icao.isNotBlank())add("ICAO · "+icao)
        if(privateFlight)add("Private aviation")
        if(message.isNotBlank())add(message.trim())
        if(email.isNotBlank())add(email)
    }.joinToString("\n")
}

/** A support request is a single foreground action. Never enter it in the durable flight outbox. */
internal class FlightFeedback(val account:String,val form:RequestForm) {
    private val id=UUID.randomUUID().toString()
    fun validate(s:Snapshot,index:AirportIndex) {
        if(account.isBlank() || s.accountId!=account)throw AccessProblem(AccessProblem.Reason.IDENTITY)
        if(s.skipped!=0)throw AccessProblem(AccessProblem.Reason.PARTIAL)
        if(form.invalid(index)!=null || form.kind==RequestKind.GENERAL)
            throw AccessProblem(AccessProblem.Reason.UNSUPPORTED)
        if(form.kind==RequestKind.ISSUE){
            val f=requireNotNull(form.flight)
            val row=s.own(f.id)
            if(row==null || f.user!=account || f.recordId.isBlank() || f.recordId!=row.recordId ||
                row.manual || row.random || row.travelDate!=f.travelDate || row.from.code!=f.from.code ||
                row.to.code!=f.to.code)throw AccessProblem(AccessProblem.Reason.CONFLICT)
        }
    }

    fun wire(s:Snapshot,index:AirportIndex,time:Long):SyncRequestProto {
        validate(s,index)
        val change=SyncChangeRequestProto.newBuilder().setTimestamp(stamp(time))
        val comments=form.message.trim()
        val mail=form.email
        when(form.kind){
            RequestKind.ISSUE-> {
                val choices=form.issues
                change.flightFeedbackReportAction=FlightFeedbackReportAction.newBuilder().apply{
                    flightId=requireNotNull(form.flight).id
                    if(FlightProblem.TERMINAL in choices)wrongTerminal=true
                    if(FlightProblem.GATE in choices)wrongGate=true
                    if(FlightProblem.DEPARTURE in choices)wrongDepartureStatus=true
                    if(FlightProblem.ARRIVAL in choices)wrongArrivalStatus=true
                    if(FlightProblem.DELAY in choices)notShowingDelay=true
                    if(FlightProblem.CANCEL_MISSING in choices)notShowingCancellation=true
                    if(FlightProblem.CANCEL_WRONG in choices)showingWrongCancellation=true
                    if(FlightProblem.AIRCRAFT in choices)wrongAircraftType=true
                    if(FlightProblem.TAIL in choices)wrongTailNumber=true
                    if(FlightProblem.MISSING in choices)dataMissing=true
                    if(FlightProblem.OTHER in choices)otherIssue=true
                    if(comments.isNotEmpty())additionalComments=comments
                }.build()
            }
            RequestKind.AIRPORT->change.airportSearchFeedbackAction=AirportSearchFeedbackAction.newBuilder().apply{
                id=this@FlightFeedback.id
                name=form.name.trim()
                if(form.iata.isNotBlank())iata=form.iata
                if(form.icao.isNotBlank())icao=form.icao
                isNew=true
                isPrivateAviation=form.privateFlight
                if(mail.isNotEmpty())email=mail
                if(comments.isNotEmpty())additionalComments=comments
            }.build()
            RequestKind.AIRLINE->change.airlineSearchFeedbackAction=AirlineSearchFeedbackAction.newBuilder().apply{
                id=this@FlightFeedback.id
                name=form.name.trim()
                if(form.iata.isNotBlank())iata=form.iata
                if(form.icao.isNotBlank())icao=form.icao
                isNew=true
                isPrivateAviation=form.privateFlight
                if(mail.isNotEmpty())email=mail
                if(comments.isNotEmpty())additionalComments=comments
            }.build()
            RequestKind.AIRCRAFT->change.aircraftTypeSearchFeedbackAction=AircraftTypeSearchFeedbackAction.newBuilder().apply{
                id=this@FlightFeedback.id
                name=form.name.trim()
                if(form.iata.isNotBlank())iata=form.iata
                if(form.icao.isNotBlank())icao=form.icao
                isNew=true
                isPrivateAviation=form.privateFlight
                if(mail.isNotEmpty())email=mail
                if(comments.isNotEmpty())additionalComments=comments
            }.build()
            RequestKind.SCHEDULE->change.flightSearchFeedbackChangeAction=form.scheduleWire(id,index)
            RequestKind.GENERAL->throw AccessProblem(AccessProblem.Reason.UNSUPPORTED)
        }
        return SyncRequestProto.newBuilder().addChanges(change).build()
    }
}
