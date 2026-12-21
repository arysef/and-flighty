package dev.airframe

import com.google.protobuf.ByteString
import dev.airframe.wire.Wire.*
import java.util.Locale
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable data class FriendAlerts(val tier:Int,val newTrips:Boolean,val default:Boolean=false)
@Serializable data class TravellerProfile(
    val name:String="",val first:String="",val updated:Long?=null,
    val countries:List<String> = emptyList(),val countriesUpdated:Long?=null,
    val countriesEditable:Boolean=true,
)

internal val countryCodes by lazy {Locale.getISOCountries().toSet()+"XK"}
internal fun travellerProfile(profile:RemoteProfile?,first:String,details:RemoteUserDetails?):TravellerProfile {
    val supplied=details?.passportsList.orEmpty()
    val known=supplied.filter{it in countryCodes}.distinct()
    return TravellerProfile(profile?.fullName.orEmpty().trim().ifEmpty{first},first,profile?.updated?.ms,
        known,details?.updated?.ms,known.size==supplied.size)
}

internal fun flightyWebUrl(text:String):Boolean {
    val url=text.toHttpUrlOrNull()?:return false
    return text.startsWith("https://") && url.isHttps && url.port==443 &&
        url.username.isEmpty() && url.password.isEmpty() && url.fragment==null &&
        listOf("flighty.com","flightyapp.com","flighty.app").any{url.host==it || url.host.endsWith(".$it")}
}
private val codeFormat=Regex("[a-zA-Z0-9_-]{4,128}")
internal fun invitationCode(input:String):String? {
    val raw=input.trim()
    if(raw.matches(codeFormat))return raw
    if(!flightyWebUrl(raw))return null
    val url=raw.toHttpUrlOrNull()?:return null
    val parts=url.pathSegments.filter{it.isNotEmpty()}
    if(parts.any{it.lowercase() in listOf("flight","flights","share","airport","route")})return null
    return (url.queryParameter("invite")?:url.queryParameter("token")?:parts.lastOrNull())
        ?.takeIf{it.matches(codeFormat)}
}

internal class InviteLink(val url:String,val expires:Long?,val remaining:Int?)
internal class InvitePreview(val code:String,val personId:String,val name:String,val expires:Long?,val status:Int) {
    fun issue(time:Long,owner:String):String?=when{
        status==1 -> "This invitation was already used."
        status==3 || (personId.isNotBlank() && personId==owner) -> "That’s your own invitation."
        status==4 || expires!=null && expires<=time -> "This invitation has expired. Ask for a new one."
        status==5 -> "This invitation has reached its limit."
        status!=0 || name.isBlank() || personId.isBlank()-> "This invitation isn’t available."
        else -> null
    }
}

internal sealed class PeopleChange(val owner:String) {
    class Profile(account:String,val before:TravellerProfile,val name:String,val first:String,
                  val passports:List<String>,val image:ByteArray?=null,val remove:Boolean=false):PeopleChange(account){
        val changedName get()=name!=before.name || first!=before.first
        val changedCountries get()=passports.toSet()!=before.countries.toSet()
        val changedAvatar get()=image!=null || remove
    }
    class Friend(account:String,val before:TravelFriend,val choice:FriendChoice):PeopleChange(account)
}
internal sealed interface FriendChoice {
    data class Hidden(val hide:Boolean):FriendChoice
    data class Alerts(val value:FriendAlerts):FriendChoice
    data object Remove:FriendChoice
}

private fun mismatch():Nothing=throw AccessProblem(AccessProblem.Reason.PEOPLE_CHANGED)
internal fun PeopleChange.build(current:Snapshot,time:Long):SyncRequestProto {
    if(current.accountId!=owner || owner.isBlank())throw AccessProblem(AccessProblem.Reason.IDENTITY)
    if(current.skipped>0)throw AccessProblem(AccessProblem.Reason.PARTIAL)
    val batch=SyncRequestProto.newBuilder()
    fun change(set:SyncChangeRequestProto.Builder.()->Unit) {
        val c=SyncChangeRequestProto.newBuilder().setTimestamp(stamp(time)).apply(set)
        batch.addChanges(c)
    }
    when(this) {
        is PeopleChange.Profile->{
            if(before!=current.profile)mismatch()
            if(changedName){
                require(name.isNotBlank() && name.length<=100 && first.isNotBlank() && first.length<=100 &&
                    (name+first).none{it.isISOControl()})
                change {setProfileUpdateDetailsAction(ProfileUpdateDetailsAction.newBuilder()
                    .setFirstName(first).setFullName(name))}
            }
            if(changedCountries){
                require(before.countriesEditable && passports.size==passports.distinct().size && passports.all{it in countryCodes})
                change{setUserDetailsUpdateAction(UserDetailsUpdateAction.newBuilder().addAllPassports(passports))}
            }
            if(image!=null){
                require(!remove && image.size in 4..1_048_576)
                change{setProfileUploadAvatarAction(ProfileUploadAvatarAction.newBuilder()
                    .setImageData(ByteString.copyFrom(image)))}
            }else if(remove)change{setProfileRemoveAvatarAction(ProfileRemoveAvatarAction.getDefaultInstance())}
        }
        is PeopleChange.Friend->{
            val id=before.id
            if(id.isBlank() || id==owner || current.friends.singleOrNull{it.id==id}!=before)mismatch()
            when(val option=choice){
                is FriendChoice.Hidden->{
                    if(!before.sends || before.outgoingManaging || before.outgoingHidden==option.hide)mismatch()
                    change {setConnectedFriendRelationshipHideChangeAction(
                        ConnectedFriendRelationshipHideChangeAction.newBuilder().setOtherUserId(id).setHidingMyFlights(option.hide))}
                }
                is FriendChoice.Alerts->{
                    if(!before.receives || option.value.tier !in 0..3 || option.value.default)mismatch()
                    change {setConnectedFriendPushSettingChangeAction(ConnectedFriendPushSettingChangeAction.newBuilder()
                        .setFollowedUserId(id).setTier(option.value.tier).setNewFlightAlert(option.value.newTrips))}
                }
                FriendChoice.Remove->change{setConnectedFriendRelationshipRevokeChangeAction(
                    ConnectedFriendRelationshipRevokeChangeAction.newBuilder().setOtherUserId(id))}
            }
        }
    }
    require(batch.changesCount in 1..3)
    return batch.build()
}

internal fun PeopleChange.reflected(latest:Snapshot):Boolean {
    if(latest.accountId!=owner || latest.skipped!=0)return false
    return when(this){
        is PeopleChange.Profile ->
            (!changedName || latest.profile.name==name && latest.profile.first==first) &&
                (!changedCountries || latest.profile.countriesEditable && latest.profile.countries.toSet()==passports.toSet())
        is PeopleChange.Friend->{
            val person=latest.friends.singleOrNull{it.id==before.id}
            when(val option=choice){
                is FriendChoice.Hidden->person?.sends==true && person.outgoingHidden==option.hide
                is FriendChoice.Alerts->person?.alerts==option.value
                FriendChoice.Remove->person==null && latest.flights.none{it.user==before.id}
            }
        }
    }
}
