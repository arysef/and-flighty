package dev.airframe

import dev.airframe.wire.Wire.*
import kotlinx.serialization.Serializable

@Serializable data class TravelFriend(
    val id:String,val first:String,val name:String,val receives:Boolean,val sends:Boolean,
    val incomingHidden:Boolean=false,val outgoingHidden:Boolean=false,
    val incomingManaging:Boolean=false,val outgoingManaging:Boolean=false,
    val canDelegate:Boolean=false,val outgoingRevision:Long?=null,
    val incomingRevision:Long?=null,val profileRevision:Long?=null,
    val alerts:FriendAlerts?=null,
) {
    val accessible get()=receives && !incomingHidden
    val initial get()=first.trim().take(1).uppercase().ifBlank{"?"}
}

internal fun RemoteProfile.displayFirst()=firstName.trim().ifBlank{fullName.trim().substringBefore(' ')}
internal fun peopleFrom(connections:List<RemoteConnectedFriendRelationship>,owner:String,
                        profiles:Map<String,RemoteProfile>):List<TravelFriend> {
    val incoming=connections.filter{it.receiverUserId==owner && it.senderUserId!=owner}.associateBy{it.senderUserId}
    val outgoing=connections.filter{it.senderUserId==owner && it.receiverUserId!=owner}.associateBy{it.receiverUserId}
    return (incoming.keys+outgoing.keys).filter{it.isNotBlank()}.map {id->
        val from=incoming[id]
        val to=outgoing[id]
        val profile=profiles[id]
        val first=listOf(profile?.displayFirst(),from?.senderProfile?.displayFirst(),to?.receiverProfile?.displayFirst(),
            from?.senderFirstName,to?.receiverFirstName).firstOrNull{!it.isNullOrBlank()}?:"Friend"
        val full=listOf(profile?.fullName,from?.senderProfile?.fullName,to?.receiverProfile?.fullName)
            .firstOrNull{!it.isNullOrBlank()}?:first
        TravelFriend(id,first,full,from!=null,to!=null,from?.senderHidingFlights==true,to?.senderHidingFlights==true,
            from?.delegatesAccess==true,to?.delegatesAccess==true,to?.canBeDelegated==true,to?.updated?.ms,
            from?.updated?.ms,profile?.updated?.ms)
    }.sortedBy {it.name.lowercase()}
}

internal fun Library.travelFriends():List<TravelFriend> {
    val people=cloud.friends
    val examples=visible.filter{it.user.startsWith("guest-") && it.owner.isNotBlank() && cloud.accountId=="sample"}
        .distinctBy{it.user}.map{TravelFriend(it.user,it.owner,it.owner,true,false)}
    return (people+examples).distinctBy{it.id}.arranged(friendOrder)
}

/** Names never serve as keys. Apply the preferred order to the current
 * relationships, then append new friends alphabetically. */
internal fun List<TravelFriend>.arranged(ids:List<String>):List<TravelFriend> {
    val rank=ids.distinct().withIndex().associate{it.value to it.index}
    return sortedWith(compareBy<TravelFriend>{rank[it.id]?:Int.MAX_VALUE}
        .thenBy{it.first.lowercase()}.thenBy{it.name.lowercase()}.thenBy{it.id})
}

internal fun Library.reorderFriends(account:String,order:List<String>):Library {
    if(account!=cloud.accountId)return this
    val visible=travelFriends().filter{it.accessible}
    val ids=visible.arranged(order).map{it.id}
    return copy(friendOrder=if(order.isEmpty())emptyList() else ids)
}

internal fun List<String>.moveFriend(id:String,index:Int):List<String> {
    val before=indexOf(id)
    if(before<0 || index !in indices || before==index)return this
    return toMutableList().apply{add(index,removeAt(before))}

}

internal fun Library.friendsFlights(person:String,includeMine:Boolean,meEverywhere:Boolean):List<Flight> {
    val members=travelFriends().filter{it.accessible}.mapTo(hashSetOf()){it.id}
    return visible.filter {f->
        !f.archived && when {
            f.mine -> includeMine && (person.isEmpty() || meEverywhere || person=="mine")
            person=="mine" -> false
            f.user in members -> person.isEmpty() || f.user==person
            f.user==cloud.accountId || f.user=="saved" || f.user=="local" -> person.isEmpty() || person=="following"
            else->false
        }
    }
}
