package dev.airframe

import com.google.protobuf.InvalidProtocolBufferException
import dev.airframe.wire.Wire.*
import java.io.IOException
import java.time.LocalDate
import java.util.*
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import okio.ByteString.Companion.toByteString

// Reduce a Retry-After value to a delay. Never persist raw response headers.
internal fun retryDelay(header:String?,now:Long):Long? {
    val value=header?.trim()?.takeIf{it.isNotEmpty()}?:return null
    if(value.all{it in '0'..'9'}) {
        val seconds=value.toLongOrNull()?:return null
        return seconds.takeIf{it<=Long.MAX_VALUE/1000}?.times(1000)
    }
    return runCatching{
        val expires=java.time.ZonedDateTime.parse(value,java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        (expires.toInstant().toEpochMilli()-now).coerceAtLeast(0L)
    }.getOrNull()
}

class AccessProblem(val reason: Reason, val status: Int? = null,
                    val retryAfterMs:Long?=null) : IOException(reason.text) {
    enum class Reason(val text: String) {
        OFFLINE("Couldn’t reach Flighty. Saved flights are still available."),
        DNS("Couldn’t resolve Flighty’s server address. Check your connection."),
        ROUTE("Couldn’t connect to the Flighty server. Check your network."),
        TLS("Couldn’t verify the secure connection to Flighty."),
        SESSION("Flighty declined this session. Reconnect to refresh your saved flights."),
        IDENTITY("Use the matching Flighty user ID for this account."),
        LIMITED("Flighty asked for a pause. Try again later."),
        CHANGED("Couldn’t read this response. Your saved flights haven’t been replaced."),
        PARTIAL("The full sync didn’t finish. Your previous flights are still saved."),
        UNKNOWN_AIRLINE("The airline isn’t available in this account’s directory."),
        UNKNOWN_AIRPORT("The airport isn’t available in this account’s directory."),
        INVALID("Enter a flight number like AA100, or two airport codes like JFK LHR."),
        SERVICE("Flighty couldn’t complete this request. Try again later."),
        PEOPLE_CHANGED("Someone changed these settings. Refresh and review them before saving."),
        INVITE("This invitation can’t be used. Ask for a new link."),
        CONFLICT("This flight changed on another device. Review the refreshed details before saving."),
        NOT_OWNED("Only your own Flighty records are editable."),
        PENDING("Check the earlier change on this flight before saving again."),
        UNVERIFIED("Save unconfirmed. Check Flighty again before retrying."),
        UNSUPPORTED("This flight is missing details needed to sync the change."),
        SAVING("A change is already being saved."),
        BLOCKED("Flighty declined this change. Check your account before retrying."),
    }
}

private fun fail(reason: AccessProblem.Reason): Nothing = throw AccessProblem(reason)

sealed interface Lookup {
    data class Number(val carrier: String, val digits: String) : Lookup

    data class Route(val from: String, val to: String, val fromCity:Boolean=false, val toCity:Boolean=false) : Lookup

    companion object {
        private val separators=Regex("[ →/–-]")
        private val route=Regex("[A-Z]{6}")
        private val specified=Regex("""([A-Z]{3}|[A-Z][A-Z0-9]{3})[\s→/–\-]+([A-Z]{3}|[A-Z][A-Z0-9]{3})""")
        private val flightNumber=Regex("([A-Z][A-Z0-9]|[0-9][A-Z]|[A-Z]{3})([0-9]{1,5}[A-Z]?)")
        fun parse(raw: String): Lookup? {
            if(raw.isBlank())return null
            val input=raw.trim().uppercase(Locale.US)
            specified.matchEntire(input)?.let{ return Route(it.groupValues[1],it.groupValues[2]) }
            val value = input.replace(separators, "")
            if (route.matches(value)) return Route(value.take(3), value.takeLast(3))
            val m=flightNumber.matchEntire(value) ?: return null
            return Number(m.groupValues[1], m.groupValues[2])
        }
    }
}

/** Direct account operations. Background flight changes must use the durable outbox. */
class FlightService
internal constructor(
    private val index: AirportIndex,
    private val origin: HttpUrl = "https://api.flightyapp.com/".toHttpUrl(),
    private val socketUrl: String = "wss://websockets.flightyapp.com/ws",
    dns: Dns = Dns.SYSTEM,
    private val now: () -> Long = System::currentTimeMillis,
) {
    init {
        require(
            origin.toString() == "https://api.flightyapp.com/" ||
                origin.host in setOf("localhost", "127.0.0.1")
        )
        require(
            socketUrl == "wss://websockets.flightyapp.com/ws" ||
                socketUrl.replaceFirst("ws:", "http:").toHttpUrlOrNull()?.host in
                    setOf("localhost", "127.0.0.1")
        )
    }

    private val http =
        OkHttpClient.Builder()
            // Let OkHttp move on to another address when one family has no route.
            .dns(dns)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .callTimeout(65, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    private val streaming =
        http
            .newBuilder()
            .callTimeout(0, TimeUnit.SECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .build()
    // Full sync negotiates content by the leading schema version. Reversing these
    // tokens drops profiles and shared trips from an otherwise successful sync.
    private val clientDescription = "Flighty 4.12.4 (4909) dev.airframe.personal Airframe/${BuildConfig.VERSION_NAME} (Android; compatible client)"
    private val caps =
        ClientCapabilitiesProto.newBuilder()
            .putGenerations("AIRPORT", 1)
            .putGenerations("WHEN_TO_LEAVE_PLAN", 1)
            .addAllFeatures(listOf(1, 2, 3))
            .build()
            .toByteArray()
            .toByteString()
            .base64Url()
            .trimEnd('=')
    private val proto = "application/x-protobuf".toMediaType()

    private fun request(
        path: String,
        auth: String,
        payload: ByteArray? = null,
        query: String? = null,
        write: Boolean = false,
        binaryLimit: Int? = null,
        removeProfile:Boolean=false,
        shareJson:Boolean=false,
        routeRead:RouteRead?=null,
    ): ByteArray {
        require(!write || routeRead==null)
        if (!auth.matches(Regex("[!-~]{6,16384}"))) fail(AccessProblem.Reason.SESSION)
        val url = origin.newBuilder().encodedPath(path).encodedQuery(query).build()
        val b =
            Request.Builder()
                .url(url)
                .header("User-Agent", clientDescription)
                .header("Authorization", "Bearer $auth")
                .header("Accept", when {shareJson->"application/json";binaryLimit!=null->"*/*";else->proto.toString()})
                .header("X-Flighty-Locale", Locale.getDefault().toString().ifEmpty { "en_US" })
                .header("X-Flighty-Client-Capabilities", caps)
        if (path.startsWith("/v1/sync/")) b.header("X-Flighty-Sent-At", now().toString())
        if (write) {
            // A new address is safe while connecting. Never send a second copy of a POST.
            val bytes = payload ?: ByteArray(0)
            if(shareJson)require(path=="/v1/share" && payload!=null && !removeProfile)
            if(removeProfile)require(payload==null && path=="/v1/user" && query==null)
            b.method(if(removeProfile)"DELETE" else "POST",object : RequestBody() {
                override fun isOneShot() = true
                override fun contentType() = if(shareJson)"application/json".toMediaType() else if (payload == null) null else proto
                override fun contentLength() = bytes.size.toLong()
                override fun writeTo(sink: okio.BufferedSink) { sink.write(bytes) }
            })
        } else if (payload != null) b.post(payload.toRequestBody(proto))
        val call=http.newCall(b.build())
        routeRead?.begin(call)
        return try {
            call.execute().use { response ->
                when (response.code) {
                    401,
                    403 -> fail(AccessProblem.Reason.SESSION)
                    429 -> throw AccessProblem(AccessProblem.Reason.LIMITED,
                        retryAfterMs=retryDelay(response.header("Retry-After"),now()))
                    200 -> Unit
                    202,204 -> if(write)return ByteArray(0) else fail(AccessProblem.Reason.CHANGED)
                    else -> throw AccessProblem(AccessProblem.Reason.SERVICE,response.code,
                        retryDelay(response.header("Retry-After"),now()))
                }
                val source = response.body?.source() ?: fail(AccessProblem.Reason.CHANGED)
                val limit=binaryLimit?.toLong() ?: (20*1024*1024L)
                if ((response.body?.contentLength() ?: -1)>limit || source.request(limit+1))
                    fail(AccessProblem.Reason.PARTIAL)
                source.readByteArray()
            }
        } catch (p: AccessProblem) {
            throw p
        } catch (_: java.net.UnknownHostException) {
            fail(AccessProblem.Reason.DNS)
        } catch (_: javax.net.ssl.SSLException) {
            fail(AccessProblem.Reason.TLS)
        } catch (_: java.net.ConnectException) {
            fail(AccessProblem.Reason.ROUTE)
        } catch (_: IOException) {
            fail(AccessProblem.Reason.OFFLINE)
        } finally {
            routeRead?.finish(call)
        }
    }

    private inline fun <T> decode(block: () -> T): T =
        try {
            block()
        } catch (_: InvalidProtocolBufferException) {
            fail(AccessProblem.Reason.CHANGED)
        }

    private fun nextQuery(raw: String): String {
        val url = origin.resolve(raw) ?: fail(AccessProblem.Reason.PARTIAL)
        if (
            url.host != origin.host ||
                url.port != origin.port ||
                url.scheme != origin.scheme ||
                url.username.isNotEmpty() ||
                url.password.isNotEmpty() ||
                url.fragment != null ||
                url.encodedPath !in listOf("/v1/sync/full", "/")
        )
            fail(AccessProblem.Reason.PARTIAL)
        return url.encodedQuery?.takeIf { it.length in 1..8192 }
            ?: fail(AccessProblem.Reason.PARTIAL)
    }

    fun sync(auth: String, expectedId: String = ""): Snapshot = sync(auth,expectedId,null)

    internal fun sync(auth:String,expectedId:String,routeRead:RouteRead?):Snapshot {
        val seen = mutableSetOf<String>()
        val rows = mutableListOf<SyncResponseData>()
        var cursor: String? = null
        var size = 0
        do {
            if (!seen.add(cursor.orEmpty()) || seen.size > 100) fail(AccessProblem.Reason.PARTIAL)
            val bytes = request("/v1/sync/full", auth, ByteArray(0), cursor,routeRead=routeRead)
            size += bytes.size
            if (size > 48 * 1024 * 1024 || bytes.isEmpty()) fail(AccessProblem.Reason.PARTIAL)
            val page = decode { SyncResponseProto.parseFrom(bytes) }
            rows.addAll(page.dataList)
            if (rows.size > 150000) fail(AccessProblem.Reason.PARTIAL)
            cursor = if (page.pagination.moreData) nextQuery(page.pagination.nextUrl) else null
        } while (cursor != null)
        // The server already authenticated the request. This hint only picks the owner from
        // returned records.
        val hint =
            runCatching {
                    val part =
                        auth.split('.').takeIf { it.size == 3 }?.get(1) ?: return@runCatching null
                    Json.parseToJsonElement(Base64.getUrlDecoder().decode(part).decodeToString())
                        .jsonObject["sub"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                }
                .getOrNull()
        val users =
            rows
                .filter { it.hasRemoteUser() && !it.remoteUser.hasDeleted() }
                .map { it.remoteUser.id }
                .distinct()
        val owner =
            hint?.takeIf { it.isNotBlank() }
                ?: expectedId.ifBlank { users.singleOrNull().orEmpty() }
        if (owner.isBlank() || expectedId.isNotBlank() && expectedId != owner)
            fail(AccessProblem.Reason.IDENTITY)
        val owned =
            rows.any {
                it.remoteUser.id == owner ||
                    it.remoteUserFlight.userId == owner ||
                    it.remoteUserManualFlight.userId == owner ||
                    it.remoteProfile.id == owner
            }
        if (!owned) fail(AccessProblem.Reason.IDENTITY)
        return FlightMapping.snapshot(rows, owner, index, now())
    }

    // An HTTP acknowledgment is never used as the new library. Read it back independently.
    internal fun submit(auth: String, plan: PreparedEdit) {
        val change = plan.edit
        val data = plan.message
        if (data == null) {
            require(change.kind in setOf(ChangeKind.ADD, ChangeKind.FOLLOW))
            val path = "/v1/flight/" + idSegment(change.id) + "/subscribe"
            request(path, auth, query = "is_passenger=" + (change.kind == ChangeKind.ADD), write = true)
        } else {
            require(data.changesCount in 1..2)
            request("/v1/sync/full", auth, data.toByteArray(), write = true)
        }
    }

    private fun acknowledge(path:String,auth:String,body:ByteArray?,remove:Boolean=false) {
        val bytes=request(path,auth,body,write=true,removeProfile=remove)
        if(bytes.isEmpty() || path=="/v1/sync/full")return
        val data=bytes.toString(Charsets.UTF_8).trim()
        if(data.isBlank() || data.equals("ok",true))return
        val result=runCatching{Json.parseToJsonElement(data) as? JsonObject}.getOrNull()
            ?:fail(AccessProblem.Reason.UNVERIFIED)
        if(result["error"]?.let{it !is JsonNull && it.toString()!="false"}==true ||
            result["success"]?.toString()=="false" || result["ok"]?.toString()=="false")
            fail(AccessProblem.Reason.UNVERIFIED)
    }
    internal fun feedback(auth:String,feedback:FlightFeedback,account:Snapshot,airports:AirportIndex) {
        val body=feedback.wire(account,airports,now()).toByteArray()
        val reply=request("/v1/sync/full",auth,body,write=true)
        if(reply.isNotEmpty())decode{SyncResponseProto.parseFrom(reply)}
    }
    internal fun submitRequest(auth:String,request:AccountRequest,account:Snapshot) {
        request.validate(account)
        when(request.type) {
            MailKind.IMPORT->acknowledge("/v1/user/triggerBulkImport",auth,TriggerBulkImportRequestProto.newBuilder()
                .setEmail(request.email).setService(requireNotNull(request.provider).wire).build().toByteArray())
            MailKind.EXPORT->acknowledge("/v1/user/export",auth,TriggerExportRequestProto.newBuilder()
                .setEmail(request.email).build().toByteArray())
            else->acknowledge("/v1/sync/full",auth,request.change(account,now()).toByteArray())
        }
    }
    internal fun unlink(auth:String,request:UnlinkTrip,account:Snapshot) =
        acknowledge("/v1/sync/full",auth,request.change(account,now()).toByteArray())
    internal fun erase(auth:String,review:EraseReview,confirmation:String,account:Snapshot) {
        if(review.kind==EraseKind.ACCOUNT) {
            review.verify(account,confirmation,now())
            acknowledge("/v1/user",auth,null,remove=true)
        }else acknowledge("/v1/sync/full",auth,review.change(account,confirmation,now()).toByteArray())
    }

    internal fun submitAirport(auth:String,edit:AirportEdit,before:Snapshot,at:Long) {
        val change=edit.prepare(before,at)?:return
        request("/v1/sync/full", auth, change.toByteArray(), write=true)
    }

    internal fun changePeople(auth:String,change:PeopleChange,current:Snapshot) {
        request("/v1/sync/full",auth,change.build(current,now()).toByteArray(),write=true)
    }

    private val invites="/v1/connected-friends/invite-links"

    internal fun shareFlights(auth:String,current:Snapshot,selection:LiveSelection):String {
        val bytes=request("/v1/share",auth,selection.payload(current),write=true,shareJson=true)
        return readGroupLink(bytes)
    }

    internal fun createInvitation(auth:String):InviteLink {
        val result=decode{ConnectedFriendsInviteLinkResponseProto.parseFrom(request(invites,
            auth,ConnectedFriendsInviteLinkAcceptRequestProto.getDefaultInstance().toByteArray(),write=true))}
        if(!flightyWebUrl(result.inviteUrl) || result.inviteUrl.length>2048 ||
            (result.expiresAt.ms?:Long.MAX_VALUE)<=now()) fail(AccessProblem.Reason.INVITE)
        return InviteLink(result.inviteUrl,result.expiresAt.ms,result.remainingUses.takeIf{result.hasRemainingUses()})
    }

    internal fun invitePreview(auth:String,raw:String):InvitePreview {
        val code=invitationCode(raw)?:fail(AccessProblem.Reason.INVITE)
        val data=decode{ConnectedFriendsInviteLinkLookupResponseProto.parseFrom(
            request("$invites/${idSegment(code)}",auth))}
        return InvitePreview(code,data.profile.id,data.profile.fullName.trim().ifBlank{data.profile.displayFirst()},
            data.expiresAt.ms,data.status)
    }

    internal fun join(auth:String,preview:InvitePreview,current:Snapshot) {
        if(preview.issue(now(),current.accountId)!=null || current.friends.any{it.id==preview.personId})
            fail(AccessProblem.Reason.INVITE)
        val latest=invitePreview(auth,preview.code)
        if(latest.issue(now(),current.accountId)!=null || latest.personId!=preview.personId || latest.name!=preview.name)
            fail(AccessProblem.Reason.PEOPLE_CHANGED)
        val res=decode {ConnectedFriendsInviteLinkAcceptResponseProto.parseFrom(
            request("$invites/${idSegment(preview.code)}/accept",auth,
                ConnectedFriendsInviteLinkAcceptRequestProto.getDefaultInstance().toByteArray(),write=true))}
        if(res.status!=0) fail(AccessProblem.Reason.INVITE)
    }

    internal fun followShared(auth:String,link:LiveFlightLink,current:Snapshot):SharedReceipt {
        if(current.accountId.isBlank() || current.skipped!=0)fail(AccessProblem.Reason.PARTIAL)
        val response=request("/v1/flight/sharing/"+idSegment(link.code)+"/subscribe",auth,
            query="source=SHARED_WITH_YOU&is_passenger=false",write=true)
        return SharedReceipt.read(decode{SharingSubscribeFlightResponseProto.parseFrom(response)},current.accountId)
    }

    internal fun portrait(auth:String,snapshot:Snapshot,id:String):ByteArray? {
        if(id!=snapshot.accountId && snapshot.friends.none{it.id==id})fail(AccessProblem.Reason.NOT_OWNED)
        return try {
            request("/v1/user/${idSegment(id)}/avatar",auth,binaryLimit=3*1024*1024).takeIf{it.isNotEmpty()}
        }catch(e:AccessProblem){if(e.status in listOf(204,404))null else throw e}
    }

    internal fun aircraft(auth:String,registration:String,day:LocalDate):Equipment? {
        val tail=registration.validRegistration()?:fail(AccessProblem.Reason.UNSUPPORTED)
        if(day.year !in 1903..2200)fail(AccessProblem.Reason.UNSUPPORTED)
        val query=AutocompleteAircraftTypeRequestProto.newBuilder().setTailNumber(tail)
            .setDepartureDate(day.toString()).build()
        val reply=decode{AutocompleteAircraftTypeResponseProto.parseFrom(
            request("/v1/autocomplete/aircraftTypeFromTail",auth,query.toByteArray()))}
        if(!reply.hasAircraftType())return null
        return reply.aircraftType.description()
    }

    fun search(auth: String, cache: Snapshot, query: Lookup, date: LocalDate): List<Flight> {
        val b = SearchRequestProto.newBuilder().setDepartureDate(date.toString())
        when (query) {
            is Lookup.Number -> {
                val ids =
                    cache.carriers
                        .filter { it.code.equals(query.carrier, true) && it.id.isNotBlank() }
                        .distinctBy { it.id }
                val carrier = ids.singleOrNull() ?: fail(AccessProblem.Reason.UNKNOWN_AIRLINE)
                b.flightNumberSearch =
                    SearchRequestProtoFlightNumberSearchProto.newBuilder()
                        .setAirlineId(carrier.id)
                        .setFlightNumber(query.digits)
                        .build()
            }
            is Lookup.Route -> {
                fun airport(code: String,metro:Boolean): SearchRequestProtoRouteSearchProtoAirportOrMetro {
                    if(metro){
                        val city=cache.metros[code]?:fail(AccessProblem.Reason.UNKNOWN_AIRPORT)
                        return SearchRequestProtoRouteSearchProtoAirportOrMetro.newBuilder()
                            .setMetro(SearchRequestProtoRouteSearchProtoMetro.newBuilder().setId(city.code)).build()
                    }
                    val id = cache.airportIds[code] ?: fail(AccessProblem.Reason.UNKNOWN_AIRPORT)
                    return SearchRequestProtoRouteSearchProtoAirportOrMetro.newBuilder()
                        .setAirport(
                            SearchRequestProtoRouteSearchProtoAirport.newBuilder().setId(id)
                        )
                        .build()
                }
                b.routeSearchProto =
                    SearchRequestProtoRouteSearchProto.newBuilder()
                        .setOrigin(airport(query.from,query.fromCity))
                        .setDestination(airport(query.to,query.toCity))
                        .build()
            }
        }
        val result = decode {
            SearchResponseProto.parseFrom(request("/v1/search", auth, b.build().toByteArray()))
        }
        if (result.hasError()) fail(AccessProblem.Reason.LIMITED)
        if (!result.hasResponse()) fail(AccessProblem.Reason.CHANGED)
        val mapper = FlightMapping.from(cache, index)
        // A preview has no account record, so only the response that
        // supplied its own data can establish when it was last checked.
        val fetched=now()
        val flights = result.response.flightsList.mapNotNull { mapper.flight(it)?.copy(checkedAt=fetched) }
        if (flights.isEmpty() && result.response.flightsCount > 0)
            fail(AccessProblem.Reason.CHANGED)
        return flights.sortedBy { it.originalStart }
    }

    private fun idSegment(id: String): String =
        id.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
            ?: fail(AccessProblem.Reason.INVALID)

    fun detail(auth: String, cache: Snapshot, f: Flight): Flight = detail(auth,cache,f,null)

    internal fun detail(auth:String,cache:Snapshot,f:Flight,routeRead:RouteRead?):Flight {
        val res = decode {
            GetSharingLinkResponseProto.parseFrom(request("/v1/flight/" + idSegment(f.id), auth,routeRead=routeRead))
        }
        val raw =
            res.allFlightsList.firstOrNull { it.flight.id == f.id && !it.hasDeleted() }?.flight
                ?: fail(AccessProblem.Reason.CHANGED)
        return operational(cache,f,raw)
    }

    // A content poll is a small read, never a full account, subscription, edit receipt
    // or authority to add/delete a record. Ignore all incidental personal data in it.
    internal fun poll(auth:String,cache:Snapshot,f:Flight,routeRead:RouteRead?=null):Flight {
        if(f.user!=cache.accountId || cache.accountId.isBlank() || !f.mine || f.sharedTraveler ||
            f.manual || f.archived || f.random || f.recordId.isBlank() || cache.own(f.id)!=f)
            fail(AccessProblem.Reason.NOT_OWNED)
        val path="/v1/sync/content/flight/"+idSegment(f.id)
        val page=decode {SyncResponseProto.parseFrom(request(path,auth,ByteArray(0),binaryLimit=2*1024*1024,routeRead=routeRead))}
        if(page.pagination.moreData)fail(AccessProblem.Reason.PARTIAL)
        val row=page.dataList.filter{it.hasRemoteUserFlight()}.map{it.remoteUserFlight}
            .singleOrNull{it.userId==f.user && (it.flight.id==f.id || it.id==f.recordId)}
            ?:fail(AccessProblem.Reason.PARTIAL)
        if(row.hasDeleted() || row.id!=f.recordId || row.flight.id!=f.id || row.archived ||
            row.random || row.hasIsMine() && !row.isMine)
            fail(AccessProblem.Reason.PARTIAL)
        return operational(cache,f,row.flight)
    }

    private fun operational(cache:Snapshot,f:Flight,raw:RemoteFlight):Flight {
        val updated=FlightMapping.from(cache,index).flight(raw) ?: fail(AccessProblem.Reason.CHANGED)
        // Reject an incomplete or older operational payload before it can replace good data.
        if(updated.id!=f.id || updated.from.code!=f.from.code || updated.to.code!=f.to.code ||
            updated.code!=f.code || updated.dep.gateTime.scheduled==null ||
            updated.arr.gateTime.scheduled==null || updated.originalEnd<=updated.originalStart ||
            f.updatedAt!=null && (updated.updatedAt==null || updated.updatedAt<f.updatedAt) ||
            f.dep.gateTime.actual!=null && updated.dep.gateTime.actual==null ||
            f.arr.gateTime.actual!=null && updated.arr.gateTime.actual==null ||
            f.dep.runway.actual!=null && updated.dep.runway.actual==null ||
            f.arr.runway.actual!=null && updated.arr.runway.actual==null)
            fail(AccessProblem.Reason.PARTIAL)
        return updated.copy(
            checkedAt=now(),
            user = f.user,
            owner = f.owner,
            mine = f.mine,
            archived = f.archived,
            ticket = f.ticket,
            recordId = f.recordId,
            sharedTraveler=f.sharedTraveler,
            addedAt=f.addedAt,
            originalId=f.originalId,
            random = f.random,
            importSource = f.importSource,
            leaveAt = f.leaveAt,
            leavePlan = f.leavePlan,
            sharingUrl = f.sharingUrl,
        )
    }

    // Binary content is resolved against the configured service only. Redirects are disabled.
    // The access header never goes to a third-party CDN or to a public map provider.
    internal fun media(auth:String,link:String,extension:String,limit:Int):ByteArray {
        val url=link.toHttpUrlOrNull() ?: fail(AccessProblem.Reason.CHANGED)
        if(url.scheme!=origin.scheme || url.host!=origin.host || url.port!=origin.port ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment!=null ||
            extension !in listOf("webp","bin","pb","protobuf","gz") || !url.encodedPath.endsWith("."+extension,true) ||
            limit !in 1..(32*1024*1024)) fail(AccessProblem.Reason.CHANGED)
        return request(url.encodedPath,auth,query=url.encodedQuery,binaryLimit=limit)
    }

    internal fun estimate(auth:String, cache:Snapshot, flight:Flight, options:PlanOptions):TrafficEstimate {
        val row=cache.own(flight.id) ?: fail(AccessProblem.Reason.NOT_OWNED)
        if(flight.user!=cache.accountId || !row.mine || row.id!=flight.id || row.recordId!=flight.recordId ||
            row.originalStart!=flight.originalStart || row.cancelled || !options.drive)
            fail(AccessProblem.Reason.CONFLICT)
        val id=cache.airportIds[row.from.code] ?: fail(AccessProblem.Reason.UNKNOWN_AIRPORT)
        val payload=options.wire(row,id)
        val res=decode { RemoteWhenToLeavePlanEstimate.parseFrom(request(
            "/v1/when-to-leave/online/"+idSegment(row.id)+"/estimate",auth,payload.toByteArray())) }
        val preview=TrafficEstimate.from(res) ?:throw PlanEstimateProblem("The route service returned no travel time.")
        if(preview.from!=null && !preview.from.samePlace(options.origin))
            throw PlanEstimateProblem("The route starts at a different location. Check the starting point.")
        if(options.leave(row,preview)==null)
            throw PlanEstimateProblem("The route has no departure time that fits this plan.")
        return preview
    }

    internal fun holidays(auth:String, cache:Snapshot, flight:Flight):List<PlanHoliday> {
        val row=cache.own(flight.id) ?:fail(AccessProblem.Reason.NOT_OWNED)
        if(flight.user!=cache.accountId || row.manual || !row.mine)
            fail(AccessProblem.Reason.CONFLICT)
        val res=decode { RemotePublicHolidays.parseFrom(request(
            "/v1/when-to-leave/online/"+idSegment(row.id)+"/holidays",auth)) }
        return res.holidaysList.mapNotNull { day ->
            val date=runCatching { LocalDate.parse(day.date) }.getOrNull() ?:return@mapNotNull null
            if(day.name.isBlank())null else PlanHoliday(date,day.name.take(144),day.observed)
        }
    }

    internal fun catalog(auth:String) = decode {
        GetStaticAssetsResponse.parseFrom(request("/v1/static_assets",auth))
    }

    internal fun radar(auth:String) = decode {
        GetRadarLayersResponseProto.parseFrom(request("/v1/radar/layers",auth))
    }

    internal fun airportHome(auth:String,s:Snapshot,codes:List<String>):AirportFeed {
        val names=codes.distinct().take(45)
        val payload=AirportsHomeRequestProto.newBuilder()
            .addAllAirportIdsToInclude(names.mapNotNull{s.airportIds[it]}).build()
        val res=decode { RemoteAirportsHomeResponseProto.parseFrom(
            request("/v1/airport-status",auth,payload.toByteArray())) }
        return res.feed(FlightMapping.from(s,index),now(),names)
    }

    internal fun airportMarkers(auth:String,s:Snapshot,area:List<Point>):List<AirportSignal> {
        require(area.size in 2..6 && area.all{it.lat in -90.0..90.0 && it.lon in -180.0..180.0})
        val request=AirportsHomeMapRequestProto.newBuilder()
        for(p in area) request.addBoundingBoxCoordinates(RemoteLocation.newBuilder().setLatitude(p.lat).setLongitude(p.lon))
        val result=decode { RemoteAirportsHomeMapResponseProto.parseFrom(
            request("/v1/airport-status/map",auth,request.build().toByteArray())) }
        val mapper=FlightMapping.from(s,index)
        return result.airportsList.mapNotNull {it.signal(mapper)}
    }

    fun airport(auth: String, s: Snapshot, airport: Airport): AirportReport {
        val id = idSegment(s.airportIds[airport.code] ?: fail(AccessProblem.Reason.UNKNOWN_AIRPORT))
        val r = decode {
            RemoteAirportCardResponseProto.parseFrom(request("/v1/airport-status/$id", auth))
        }
        if (
            !r.hasAirport() &&
                !r.hasSummary() &&
                !r.hasDepartureCurrentStatus() &&
                !r.hasArrivalCurrentStatus()
        )
            fail(AccessProblem.Reason.CHANGED)
        return FlightMapping.from(s, index).report(r, airport, now())
    }

    fun board(auth: String, s: Snapshot, airport: Airport, departures: Boolean): BoardSnapshot {
        val id = idSegment(s.airportIds[airport.code] ?: fail(AccessProblem.Reason.UNKNOWN_AIRPORT))
        val dir = if (departures) "DEPARTURE" else "ARRIVAL"
        val r = decode {
            RemoteAirportBoardResponseProto.parseFrom(request("/v1/airport-board/$id/$dir", auth))
        }
        val map = FlightMapping.from(s, index)
        val days=listOf(r.yesterday,r.today,r.tomorrow)
        val fetched=now()
        val flights=days.flatMap{it.flightsList}.mapNotNull { map.flight(it)?.copy(checkedAt=fetched) }.distinctBy { it.id }
            .sortedBy { if (departures) it.originalStart else it.originalEnd }
        val hours=days.flatMap{it.hourlyPerformanceList}.mapNotNull {row->
            row.time.ms?.let{BoardHour(it,row.onTime,row.late15,row.late45,row.canceled,row.diverted)}
        }.sortedBy{it.at}
        val url=r.shareLink.takeIf{it.startsWith("https://flighty.com/")||it.startsWith("https://flighty.app/")}.orEmpty()
        return BoardSnapshot(airport.code,departures,fetched,flights,hours,url,version=1)
    }

    fun listen(auth: String, notify: () -> Unit, state: (Boolean) -> Unit): WebSocket {
        val req =
            Request.Builder()
                .url(socketUrl)
                .header("User-Agent", clientDescription)
                .build()
        return streaming.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (response.request.url.host != req.url.host) {
                        webSocket.cancel()
                        return
                    }
                    val session =
                        FlightyWebsocketsClientMessageRegisterSession.newBuilder().addTokens(auth)
                    webSocket.send(
                        FlightyWebsocketsClientMessage.newBuilder()
                            .setRegisterSession(session)
                            .build()
                            .toByteArray()
                            .toByteString()
                    )
                    state(true)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (bytes.size > 65536) {
                        webSocket.close(1009, "Too large")
                        return
                    }
                    val signal =
                        runCatching {
                                FlightyWebsocketsServerMessage.parseFrom(bytes.toByteArray())
                            }
                            .getOrNull()
                    if (signal?.hasRequestSync() == true) notify()
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    state(false)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    state(false)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    state(false)
                }
            },
        )
    }
}
