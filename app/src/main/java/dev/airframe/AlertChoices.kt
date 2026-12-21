package dev.airframe

import kotlinx.serialization.Serializable

@Serializable data class AlertChoices(
    val noticeStatus:Boolean,
    val noticeGate:Boolean,
    val noticeAircraft:Boolean,
    val noticeInbound:Boolean,
    val noticePredictions:Boolean,
    val noticePlan:Boolean,
)
internal val Settings.personalChoices get()=AlertChoices(
    noticeStatus,noticeGate,noticeAircraft,noticeInbound,noticePredictions,noticePlan)
internal fun Settings.choices(friends:Boolean) =
    if(friends)friendChoices ?: personalChoices else personalChoices

internal fun Settings.changeAlerts(friends:Boolean,edit:(AlertChoices)->AlertChoices):Settings {
    val options=edit(choices(friends))
    return if(friends)copy(friendChoices=options) else copy(
        noticeStatus=options.noticeStatus, noticeGate=options.noticeGate, noticeAircraft=options.noticeAircraft,
        noticeInbound=options.noticeInbound,noticePredictions=options.noticePredictions,noticePlan=options.noticePlan)
}

internal fun Settings.enableAlerts(friends:Boolean,on:Boolean):Settings {
    val personal=if(friends)alerts && personalAlerts else on
    val shared=if(friends)on else alerts && friendAlerts
    return copy(alerts=personal || shared,personalAlerts=personal,friendAlerts=shared)
}

internal fun Library.changesAfter(old:Library,settings:Settings,t:Long):List<Alert>{
    val alerts=alertsBetween(old.visible,visible,settings,t,cloud.friends)
    if(settings.sample || !settings.alerts || !settings.friendAlerts || old.cloud.accountId!=cloud.accountId ||
        old.cloud.refreshedAt<=0L || t-old.cloud.refreshedAt !in 0..DAY || cloud.friends.isEmpty())return alerts
    // A newly shared profile can have many years of history. Announce only genuinely new,
    // upcoming trips from an existing visible connection that requested this category.
    val keys=old.visible.mapTo(hashSetOf()){it.key}
    val people=cloud.friends.filter{friend->friend.accessible && friend.alerts?.newTrips==true &&
        old.cloud.friends.any{it.id==friend.id && it.accessible && it.alerts?.newTrips==true}}.associateBy{it.id}
    val additions=visible.filter{it.sharedTraveler && it.user in people && it.key !in keys && !it.archived &&
        !it.random && !it.isPast(t) && it.phase(t)!=Phase.CANCELLED &&
        (it.addedAt?:0)>old.cloud.refreshedAt && it.addedAt!!<=t+MINUTE }
    return alerts+additions.groupBy{it.user}.map{(id,trips)->
        val f=trips.minBy{it.start}
        val prefix=people.getValue(id).first+" · "
        Alert(f.key,prefix+if(trips.size==1)"New flight" else trips.size.toString()+" new flights",
            f.code+" · "+f.routeName+" · "+f.from.format(f.originalStart,"MMM d"),"friend-added")
    }
}
