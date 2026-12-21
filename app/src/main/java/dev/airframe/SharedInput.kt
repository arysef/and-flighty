package dev.airframe

import dev.airframe.wire.Wire.SharingSubscribeFlightResponseProto
import java.time.LocalDate
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Public entry points can propose an action. No external Intent, grant, raw
 * message, HTML, contact or attachment is retained or forwarded to the app. */
class SharedInput private constructor(
    val codes:List<String>,val date:LocalDate?,val live:LiveFlightLink?,val invitation:String?,
) {
    val empty get()=codes.isEmpty() && live==null && invitation==null
    companion object {
        private val url=Regex("""(?i)(?:[a-z][a-z0-9+.-]{0,19}://|www\.)[^\s<>"']+""")
        private val number=Regex("""(?i)(?<![\p{L}\p{N}@.])([A-Z]{2,3}|[0-9][A-Z]|[A-Z][0-9])[\u00a0 \t#-]{0,3}([0-9]{1,4}[A-Z]?)(?![\p{L}\p{N}@])""")
        private val time=Regex("""(?i)\b(?:[01]?[0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9])?(?:\s*[ap]\.?m\.?)?(?!\d)|\b(?:1[012]|[1-9])\s*[ap]\.?m\.?\b""")
        private val route=Regex("""(?i)(?<![\p{L}\p{N}])([A-Z]{3,4})\)?\s*(?:[→➝—–/⇒➜-]|->|to)\s*\(?([A-Z]{3,4})(?![\p{L}\p{N}])""")
        private val dates=Regex("""(?i)\b(?:(?:19|20)[0-9]{2}-[0-9]{2}-[0-9]{2}|today|tomorrow|yesterday|(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:tember|t)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\.? [0-9]{1,2}(?:st|nd|rd|th)?)\b""")
        private val reserved=Regex("""(?i)\b(?:gate|seat|row|zone|ticket|terminal|boarding group|bay|stand|reservation|pnr|ref(?:erence)?|confirmation|room|check.in|booking|code|locator|belt)\s*(?:[:#-]\s*)?$""")
        private val words=setOf("TO","ON","IN","AS","AT","BY","IS","OR","AM","PM","AN","IT","OF","DAY","AND","FOR","VIA","THE","FL","ARR","DEP","PST","EST","CST","UTC","GMT","FROM","TIME","GATE","SEAT","CREW","BOOK","ZONE","ROOM","NAME","DATE","DEPT","YOUR","NEXT","WITH","STOP","CITY")
        private fun invitation(text:String):String? {
            if(!flightyWebUrl(text))return null
            val u=text.toHttpUrlOrNull()?:return null
            if(u.host.startsWith("live."))return null
            val intent=u.pathSegments.firstOrNull()?.lowercase(Locale.ROOT)
            if(intent !in listOf("invite","invitation","friends","friend","connect","addfriend","join") &&
                u.queryParameter("invite")==null && u.host.substringBefore('.') !in setOf("friends","invite"))return null
            if(u.pathSegments.size<2 && u.queryParameter("invite")==null && u.host.substringBefore('.') !in setOf("friends","invite"))return null
            return invitationCode(text)
        }
        fun parse(raw:String,today:LocalDate=LocalDate.now()):SharedInput {
            val text=raw.take(16384).replace('\u00a0',' ')
            val links=url.findAll(text).take(24).map{it.value.trimEnd(')','.',',',';',']','!')}.distinct().toList()
            val live=links.mapNotNull{LiveFlightLink.from(it)}.distinctBy{it.code}.singleOrNull()
            val invitation=links.mapNotNull{invitation(it)}.distinct().singleOrNull()
            val normalized=normalizeWrittenDates(text.replace(url," "))
            val allDates=dates.findAll(normalized).map{it.value}.distinct().take(3).toList()
            val day=allDates.singleOrNull()?.let{
                val fixed=it.replace(".","").replace(Regex("""(?i)(?<=\d)(?:th|rd|nd|st)$"""),"")
                    .replace(Regex("(?i)^sept "),"Sep ")
                departureDay(fixed,today)
            }
            val left=normalized.replace(dates," · ").replace(time," · ")
            val codes=linkedSetOf<String>()
            for(m in number.findAll(left)) {
                val prefix=m.groupValues[1]
                val carrier=prefix.uppercase(Locale.US)
                val digits=m.groupValues[2].uppercase(Locale.US)
                val pos=m.range.first
                val before=left.substring(maxOf(0,pos-32),pos)
                if(reserved.containsMatchIn(before) || !digits.any{it in '1'..'9'} ||
                    carrier.lowercase(Locale.ROOT) in monthNames || carrier in words &&
                    (prefix!=carrier || digits.length<=2 && left.getOrNull(m.range.last+1)==':'))continue
                if(prefix.length==3 && carrier!=prefix)continue
                if(left.getOrNull(m.range.last+1)=='/' && digits.length<=2)continue
                codes.add(carrier+digits)
                if(codes.size>=8)break
            }
            if(codes.isEmpty())for(m in route.findAll(left)){
                val from=m.groupValues[1].uppercase(Locale.US)
                val to=m.groupValues[2].uppercase(Locale.US)
                if(from!=to && from !in words && to !in words)
                    codes.add(if(from.length==3 && to.length==3)from+to else "$from $to")
                if(codes.size>=8)break
            }
            return SharedInput(codes.toList(),day,live,invitation)
        }
    }
}

/** The link identifier is independent of authenticated flight IDs. Never
 * treat a URL as a base for a service request or infer a sharing URL. */
class LiveFlightLink private constructor(val code:String,val url:String) {
    fun matches(f:Flight)=f.liveUrl()?.let {from(it)?.code}==code
    companion object {
        fun from(value:String):LiveFlightLink? {
            if(!value.startsWith("https://") || value.length>240 || value.any{it.isWhitespace()} ||
                '%' in value || '\\' in value || '@' in value || "/." in value)return null
            val u=value.toHttpUrlOrNull()?:return null
            if(!u.isHttps || u.host !in setOf("live.flighty.app","live.flighty.com") || u.port!=443 ||
                u.username.isNotEmpty() || u.password.isNotEmpty() || u.fragment!=null || u.query!=null)return null
            val key=u.pathSegments.singleOrNull()?.takeIf{it.matches(Regex("[A-Za-z0-9_-]{4,128}"))}?:return null
            return LiveFlightLink(key,u.toString())
        }
    }
}

internal class SharedReceipt private constructor(private val regular:Set<String>,private val manual:Set<String>) {
    fun checked(s:Snapshot,before:Snapshot?=null):Boolean {
        if(s.accountId.isBlank() || s.skipped!=0)return false
        val own=s.flights.filter{it.user==s.accountId && it.inLog && it.recordId.isNotBlank()}
        if(before!=null && before.accountId!=s.accountId)return false
        fun has(id:String,man:Boolean):Boolean {
            val wasMine=before?.flights.orEmpty().any{it.user==s.accountId && it.manual==man && it.id==id && it.mine}
            return own.any{it.manual==man && it.id==id && it.mine==wasMine}
        }
        return regular.all{has(it,false)} && manual.all{has(it,true)}
    }
    companion object {
        fun read(raw:SharingSubscribeFlightResponseProto,owner:String):SharedReceipt {
            val scheduled=raw.userFlightList.filter{!it.hasDeleted() && it.userId==owner && !it.random}.map{it.flight.id}
            val manual=raw.manualFlightsList.filter{!it.hasDeleted() && it.userId==owner}.map{it.id}
            val ids=scheduled+manual
            if(owner.isBlank() || ids.isEmpty() || ids.size>1000 || ids.any{it.isBlank()})
                throw AccessProblem(AccessProblem.Reason.UNVERIFIED)
            return SharedReceipt(scheduled.toSet(),manual.toSet())
        }
    }
}
