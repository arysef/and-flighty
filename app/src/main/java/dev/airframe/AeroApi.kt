package dev.airframe

import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl

internal data class RouteQuery(val ident:String, val from:String, val to:String, val scheduled:Long)
internal class PlanUnavailable(val hint:String):Exception(hint)
internal fun interface FiledRouteSource {
    suspend fun fetch(query:RouteQuery, key:String):List<Point>
}

private val endpoint="https://aeroapi.flightaware.com/aeroapi/".toHttpUrl()
internal object AeroApi:FiledRouteSource by AeroRouteClient(endpoint)

private const val NO_MATCH="FlightAware couldn’t confirm this flight and departure time."
private const val NO_PLAN="FlightAware has no complete filed route for this flight yet."
private const val BAD_REPLY="FlightAware returned an unreadable response."
private const val MAX_REPLY=256L*1024

/** One explicit lookup. A flight number alone can refer to several legs, days or diversions. */
internal class AeroRouteClient(private val root:HttpUrl):FiledRouteSource {
    init {
        require(root==endpoint || root.host=="localhost" || root.host=="127.0.0.1")
    }
    // Independent of all sync clients, with no shared headers, cookies, cache or credentials.
    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(4,TimeUnit.SECONDS).readTimeout(6,TimeUnit.SECONDS)
            .callTimeout(10,TimeUnit.SECONDS)
            .addNetworkInterceptor { chain ->
                // OkHttp can follow a 503 with Retry-After: 0 even with connection retries disabled.
                val request=chain.request()
                if(request.tag(AtomicBoolean::class.java)?.getAndSet(true)!=false)
                    throw IOException("Automatic retry disabled")
                chain.proceed(request)
            }.build()
    }

    override suspend fun fetch(query:RouteQuery,key:String):List<Point> {
        val airport=Regex("[A-Z]{3}")
        if(!query.ident.matches(Regex("[A-Z]{3}[0-9]{1,4}[A-Z]?")) ||
            !airport.matches(query.from) || !airport.matches(query.to) ||
            query.from==query.to || query.scheduled<=0)throw PlanUnavailable(NO_MATCH)
        // Reject header controls and accidental pastes of bearer tokens or JWTs locally.
        if(key.length !in 1..256 || key.any { it !in '!'..'~' } || key.count { it=='.' }>=2)
            throw PlanUnavailable("Enter a FlightAware AeroAPI key.")
        val scheduled=Instant.ofEpochMilli(query.scheduled).truncatedTo(ChronoUnit.MINUTES)
        val lookup=root.newBuilder().addPathSegment("flights").addPathSegment(query.ident)
            .addQueryParameter("ident_type","designator")
            .addQueryParameter("start",scheduled.minusSeconds(3600).toString())
            .addQueryParameter("end",scheduled.plusSeconds(3600).toString())
            .addQueryParameter("max_pages","1").build()
        val id=match(get(lookup,key),query,scheduled)
        val route=root.newBuilder().addPathSegment("flights").addPathSegment(id).addPathSegment("route").build()
        val fixes=get(route,key)["fixes"] as? JsonArray ?: throw PlanUnavailable(NO_PLAN)
        if(fixes.size !in 1..256)throw PlanUnavailable(NO_PLAN)
        return fixes.map { entry ->
            val fix=entry as? JsonObject ?: throw PlanUnavailable(NO_PLAN)
            val type=(fix["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            if(type.isNullOrEmpty() || type.equals("UNKNOWN",true))throw PlanUnavailable(NO_PLAN)
            // Preserve every turn or discard the entire response, including any gap.
            fun coordinate(name:String,limit:Double):Double {
                val raw=fix[name] as? JsonPrimitive
                return raw?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it in -limit..limit }
                    ?: throw PlanUnavailable(NO_PLAN)
            }
            Point(coordinate("latitude",90.0),coordinate("longitude",180.0))
        }
    }

    private fun match(page:JsonObject,query:RouteQuery,scheduled:Instant):String {
        val links=page["links"]
        if(page["num_pages"]!=JsonPrimitive(1) || (links!=JsonNull && (links as? JsonObject)?.get("next")!=JsonNull))
            throw PlanUnavailable(NO_MATCH)
        val flights=page["flights"] as? JsonArray ?: throw PlanUnavailable(NO_MATCH)
        val rows=flights.map { it as? JsonObject ?: throw PlanUnavailable(NO_MATCH) }
        val flight=rows.singleOrNull { row ->
            (row.part("ident_icao") ?: row.part("ident"))==query.ident &&
                (row["origin"] as? JsonObject)?.part("code_iata")==query.from &&
                (row["destination"] as? JsonObject)?.part("code_iata")==query.to &&
                row.part("scheduled_out")?.let { time ->
                    runCatching { Instant.parse(time).truncatedTo(ChronoUnit.MINUTES) }.getOrNull()
                }==scheduled
        } ?: throw PlanUnavailable(NO_MATCH)
        val id=(flight["fa_flight_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw PlanUnavailable(NO_MATCH)
        if(!id.matches(Regex("[A-Za-z0-9_-]{1,128}")) || rows.count { it.part("fa_flight_id")==id }!=1 ||
            listOf("cancelled","diverted","blocked","position_only").any { flight[it]!=JsonPrimitive(false) } ||
            flight["actual_out"]!=JsonNull || flight["actual_off"]!=JsonNull)
            throw PlanUnavailable(NO_MATCH)
        return id
    }

    private suspend fun get(url:HttpUrl,key:String):JsonObject {
        currentCoroutineContext().ensureActive()
        return suspendCancellableCoroutine { cont ->
            val request=Request.Builder().url(url).header("x-apikey",key).header("Accept","application/json")
                .tag(AtomicBoolean::class.java,AtomicBoolean()).build()
            val call=client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object:Callback {
                override fun onFailure(call:Call,e:IOException) {
                    cont.resumeWithException(PlanUnavailable("Couldn’t reach FlightAware. Check your connection."))
                }
                override fun onResponse(call:Call,response:Response) {
                    // Read and decode off the UI thread. Never surface a provider's raw text or headers.
                    cont.resumeWith(runCatching {
                        try {
                            response.use { decode(it) }
                        } catch(e:PlanUnavailable) {
                            throw e
                        } catch(_:Exception) {
                            throw PlanUnavailable(BAD_REPLY)
                        }
                    })
                }
            })
        }
    }

    private fun decode(response:Response):JsonObject {
        when(response.code) {
            200 -> Unit
            401,403 -> throw PlanUnavailable("Check your FlightAware AeroAPI key and access level.")
            404 -> throw PlanUnavailable(NO_PLAN)
            429 -> throw PlanUnavailable("FlightAware’s request limit was reached. Try later.")
            else -> throw PlanUnavailable("FlightAware couldn’t complete this lookup.")
        }
        val body=response.body ?: throw PlanUnavailable(BAD_REPLY)
        val source=body.source()
        if(body.contentLength()>MAX_REPLY || source.request(MAX_REPLY+1))throw PlanUnavailable(BAD_REPLY)
        return Json.parseToJsonElement(source.readUtf8()) as? JsonObject ?: throw PlanUnavailable(BAD_REPLY)
    }
}
