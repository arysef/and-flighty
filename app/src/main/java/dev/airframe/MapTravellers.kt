package dev.airframe

/** An airport belongs to the selected route. It never identifies a person's
 * whereabouts. Only the account receiving a share may resolve that share.
 * Keep profile pictures and flight records out of the navigation stack. */
internal data class TravellerTarget(val account:String,val key:String)

internal fun Library.resolveTraveller(target:TravellerTarget,me:Boolean,at:Long):MapTraveller? {
    if(cloud.accountId!=target.account)return null
    val route=visible.firstOrNull{it.key==target.key}?:return null
    return mapTravellers(listOf(route),me,at).singleOrNull()
}

internal data class MapTraveller(
    val key:String,
    val filter:String,
    val portrait:String,
    val name:String,
    val initial:String,
    val anchor:Point,
    val route:String,
) {
    val action get()=if(filter=="mine") "Show my flights, $route" else "Show $name’s flights, $route"
}

internal fun MapTraveller.acceptsRelease(underFinger:MapTraveller?,offered:Boolean,travel:Float,slop:Float)=
    offered && (underFinger==this || travel<=slop)

internal fun Library.mapTravellers(routes:List<Flight>,includeMe:Boolean,at:Long):List<MapTraveller> {
    if(routes.isEmpty())return emptyList()
    val people=travelFriends().filter{it.accessible}.associateBy{it.id}
    val current=visible.associateBy{it.key}
    val seen=hashSetOf<String>()
    val result=ArrayList<MapTraveller>(4)
    for(ref in routes) {
        val f=current[ref.key]?:continue
        if(!f.onTripList(at) || f.cancelled || !f.hasRoute)continue
        val dep=f.from.pos?:continue
        val arr=f.destination.pos?:continue
        val me=f.mine && includeMe
        val friend=if(!f.mine && (f.sharedTraveler || cloud.accountId=="sample" && f.user.startsWith("guest-")))
            people[f.user] else null
        if(!me && friend==null)continue
        val filter=friend?.id?:"mine"
        if(!seen.add(filter))continue
        val arriving=f.arr.runway.actual?.let{it<=at}==true || f.arr.gateTime.actual?.let{it<=at}==true
        result.add(MapTraveller(f.key,filter,friend?.id?:cloud.accountId,friend?.name?:"Me",
            friend?.initial?:cloud.initial.ifBlank{"M"},if(arriving)arr else dep,
            f.from.code+" to "+f.destination.code))
        if(result.size==4)break
    }
    return result
}

/** Prefer one journey per passenger before showing their subsequent legs.
 * With the optional personal overlay the selected friend still faces the
 * camera, even when the owner's flight departs first. */
internal fun friendsMapRoutes(sorted:List<Flight>,selected:String):List<Flight> {
    if(sorted.isEmpty())return emptyList()
    val arranged=if(selected.isEmpty() || selected=="mine" || selected=="today" || selected=="following")
        sorted else sorted.sortedBy {it.user!=selected}
    val first=arranged.distinctBy { when {
        it.mine -> "mine"
        it.sharedTraveler || it.user.startsWith("guest-") -> "friend|"+it.user
        else -> "following"
    } }.take(4)
    if(first.size==4 || first.size==sorted.size)return first
    return first+arranged.filterNot{it in first}.take(4-first.size)
}

/** Portrait layout in dp, shared by the spherical and vector maps. Keep the
 * previous leader direction while panning. Circular hit targets may touch,
 * but their nearest centers always select the visibly tapped passenger. */
internal data class PortraitSlot(val x:Float,val y:Float,val direction:Int) {
    fun distanceSquared(px:Float,py:Float)=(x-px)*(x-px)+(y-py)*(y-py)
}

private val directions=arrayOf(
    0f to -32f, -32f to -6f, 32f to -6f, 0f to 34f,
    -25f to -26f, 25f to -26f, -27f to 26f, 27f to 26f,
    -42f to -30f, 42f to -30f, -44f to 19f, 44f to 19f,
    0f to -53f, 0f to 53f, -47f to -8f, 47f to -8f,
    -27f to 16f, 27f to 16f, -27f to -16f, 27f to -16f,
)

internal fun FlatViewport.portrait(x:Float,y:Float,prior:Int,others:List<PortraitSlot>,
                                   covered:(Float,Float)->Boolean):PortraitSlot? {
    if(x !in 0f..width || y !in bar..height)return null
    for(i in -1..directions.lastIndex) {
        if(i<0 && prior !in directions.indices || i>=0 && i==prior)continue
        val index=if(i<0)prior else i
        val dx=directions[index].first
        val dy=directions[index].second
        val px=x+dx
        val py=y+dy
        if(blocked(px,py,17f,17f) || others.any{it.distanceSquared(px,py)<41f*41f} || covered(px,py))continue
        // A second leader must never cross the face of another pin.
        if(others.any {a->
            val u=(((a.x-x)*dx+(a.y-y)*dy)/(dx*dx+dy*dy)).coerceIn(0f,1f)
            a.distanceSquared(x+u*dx,y+u*dy)<18f*18f
        })continue
        return PortraitSlot(px,py,index)
    }
    return null
}
