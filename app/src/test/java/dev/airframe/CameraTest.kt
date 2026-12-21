package dev.airframe

import androidx.compose.ui.geometry.Offset
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class CameraTest {
    @Test fun estimatedViewCentersTheMarkerAcrossTheDateLineAndLeavesRoomToZoomOut() {
        val area=MapWindow(1080f,2340f,465f)
        val point=Point(52.0,-178.0)
        val center=Point(54.0,179.0)
        val home=GlobePose(1080f,center,540f,750f,1350f)
        val globe=home.estimateView(point,area)
        assertEquals(point,globe.center)
        assertEquals(465f,globe.y,0f)
        assertTrue(globe.r>home.r)
        val flat=ChartPose(1080f,center,510f,470f,14f).estimateView(point,area)
        assertEquals(540f,flat.x+3f*flat.pixels*cos(Math.toRadians(54.0)).toFloat(),.01f)
        assertEquals(465f,flat.y+2f*flat.pixels,.01f)
        assertTrue(flat.pixels>14f)
    }

    @Test fun retainedViewportsBelongToOneVisitProfileAndRoute() {
        val store=MapRestoration()
        val route=listOf("globe",Point(30.0,75.0))
        val other=listOf("globe",Point(30.0,75.1))
        val view=store.restore("open","mine",route)
        view.flat.zoom.floatValue=2.8f
        view.sphere.refitted=true
        fun stash()=store.retain("open","mine",route,view)
        stash()
        assertNotSame(view,store.restore("next","mine",route))
        val same=store.restore("open","mine",route)
        assertSame(view,same)
        assertTrue(same.sphere.refitted)
        assertEquals(2.8f,same.flat.zoom.floatValue,0f)
        assertNotSame(view,store.restore("open","mine",route))
        stash()
        assertNotSame(view,store.restore("open","other",route))
        stash()
        assertNotSame(view,store.restore("open","mine",other))
    }

    @Test fun changingTheWindowKeepsTheVisibleCenterOfTheEarthAndTheChart() {
        for(oldMiddle in listOf(485f,803f,2340f*.464f)){
            val original=MapWindow(1080f,2340f,oldMiddle)
            val home=first.copy(x=532f,y=oldMiddle+199f,r=1234f)
            val anchor=Basis(home.center).fromScreen((540f-home.x)/home.r,(home.y-oldMiddle)/home.r)!!
            val chart=ChartPose(1080f,home.center,661f,oldMiddle-184f,28f)
            val saved=SavedGlobe().also{it.hold(home,original)}
            val flat=ChartCamera().also{it.locked=original to chart}
            for(new in listOf(MapWindow(2340f,1080f,1080f*.464f),MapWindow(880f,1410f,511f),
                MapWindow(1080f,1540f,649f),MapWindow(1494f,753f,159f))){
                val ball=checkNotNull(saved.view(new.width,new.height){new})
                val mark=ball.pixel(anchor)
                assertEquals(new.width/2,mark.x,.01f)
                assertEquals(new.middle,mark.y,.01f)
                val map=flat.base(chart.copy(width=new.width),new.height){new}
                assertEquals(new.width/2,map.x+(540f-chart.x)/chart.pixels*map.pixels,.01f)
                assertEquals(new.middle,map.y+(oldMiddle-chart.y)/chart.pixels*map.pixels,.01f)
                assertEquals(ball.r/home.r,flat.factor,.00001f)
            }
            // A sheet pull has the same canvas size. It uncovers land
            // without panning, then rotating back recovers the same pixels.
            assertSame(home,saved.view(1080f,2340f){error("Unexpected reflow")})
            assertSame(chart,flat.base(chart,2340f){error("Unexpected reflow")})
            assertEquals(1f,flat.factor,0f)
        }
    }

    @Test fun paperProjectionAndFullMapMeetAtTheSamePlace(){
        for(polar in listOf(false,true)){
            val paper=PassportProjection(polar)
            for(lat in listOf(-53.1,-20.0,0.0,37.0,68.2,84.5,89.1)) for(lon in listOf(-179.9,-76.4,0.0,125.3,179.98)){
                val mark=paper.location(paper.x(lon),paper.y(lat))
                assertEquals(lat,mark.lat,4e-5)
                assertEquals(lon,mark.lon,4e-5)
            }
        }
        val page=PassportProjection()
        val initial=PassportViewport()
        assertNull(initial.focus(page))
        val equator=PassportFocus(Point(.01,120.0),2.3f)
        val globe=GlobePose(1080f,Point(26.0,31.0),540f,920f,500f)
        assertTrue(equator.globe(globe).r>1.5f*globe.r)
        val flat=ChartPose(720f,Point(21.0,-7.0),360f,820f,7.4f)
        assertTrue(equator.chart(flat,.92f).pixels>1.5f*flat.pixels)
        for(lon in listOf(-179.6,2.55,179.3)){
            val x=page.x(lon)/PassportProjection.WIDTH
            val y=page.y(48.76)/PassportProjection.HEIGHT
            val enlarged=initial.transform(x,y,.5f-x,.5f-y,8f)
            val target=checkNotNull(enlarged.focus(page))
            // Offsets are clipped to the edges of the paper.
            val actual=page.location((.5f-enlarged.left)*PassportProjection.WIDTH/enlarged.zoom,
                (.5f-enlarged.top)*PassportProjection.HEIGHT/enlarged.zoom)
            assertEquals(actual.lon,target.place.lon,1e-4)
            assertEquals(48.76,target.place.lat,1e-4)
            val home=GlobePose(1080f,Point(33.0,-1.0),540f,920f,513f)
            val pose=target.globe(home)
            assertEquals(target.place,pose.center)
            assertTrue(pose.r>home.r)
            val base=ChartPose(1080f,Point(21.0,-7.0),540f,920f,8f)
            val chart=target.chart(base,.85f)
            assertTrue(chart.pixels>base.pixels)
            val cx=chart.x+wrapped(target.place.lon-base.center.lon).toFloat()*.85f*chart.pixels
            val cy=chart.y-(target.place.lat-base.center.lat).toFloat()*chart.pixels
            assertEquals(base.x,cx,.01f)
            assertEquals(base.y,cy,.01f)
        }
    }

    @Test fun passportZoomHonorsTheAnchorAndNeverPullsPastThePaper(){
        val initial=PassportViewport()
        val first=initial.transform(.18f,.8f,0f,0f,2.5f)
        assertEquals(.18f,first.left+.18f*first.zoom,.00001f)
        assertEquals(.8f,first.top+.8f*first.zoom,.00001f)
        val limit=first.transform(.18f,.8f,90f,-90f,100f)
        assertEquals(8f,limit.zoom,0f)
        assertEquals(0f,limit.left,0f)
        assertEquals(1-limit.zoom,limit.top,0f)
        assertEquals(limit,limit.transform(.3f,.4f,0f,0f,Float.NaN))
        for(i in 0..20){
            val frame=limit.fit(i/20f)
            assertTrue(frame.left<=0f && frame.top<=0f)
            assertTrue(frame.left+frame.zoom>=.9999f && frame.top+frame.zoom>=.9999f)
        }
        assertEquals(initial,limit.fit(1f))
        assertEquals(initial,first.transform(.18f,.8f,0f,0f,.4f))
        assertEquals(initial,initial.transform(.3f,.2f,.1f,.4f,.1f))
    }

    private val first=GlobePose(1080f,Point(19.0,-128.0),534f,1120f,1072f)
    private fun GlobePose.pixel(mark:Vector3)=Basis(center).let{
        Offset(x+r*mark.dot(it.right),y-r*mark.dot(it.up))
    }
    @Test fun pinchAnchorIsPreservedAndTranslationFollowsTheFinger(){
        for(mid in listOf(Offset(550f,530f),Offset(229f,412f),Offset(815f,1200f))) {
            val original=Basis(first.center).fromScreen((mid.x-first.x)/first.r,(first.y-mid.y)/first.r)!!
            for(k in listOf(1f,1.6f,1.14f,.87f)) {
                val move=Offset(92f,31f)
                val pose=first.transform(mid,move,k,first.r)
                assertTrue((pose.pixel(original)-mid-move).getDistance()<.05f)
                assertEquals((first.r*k).toDouble(),pose.r.toDouble(),.02)
            }
        }
    }
    @Test fun oneHandGestureKeepsGeographyUnderTheSecondTapAcrossRefreshRates(){
        for(start in listOf(first,first.copy(center=Point(-34.0,179.1)))) {
            for(anchor in listOf(Offset(346f,463f),Offset(662f,580f),Offset(853f,725f))) {
                val original=Basis(start.center).fromScreen((anchor.x-start.x)/start.r,(start.y-anchor.y)/start.r)!!
                for(frames in listOf(2,15,60,120,240)) {
                    var pose=start
                    val zoom=OneHandZoom(24f,3f,true)
                    for(i in 0..frames*2) {
                        val dy=-444f*(1f-abs(i.toFloat()/frames-1))
                        pose=pose.transform(anchor,Offset.Zero,zoom.step(dy),start.r)
                        val drift=(pose.pixel(original)-anchor).getDistance()
                        assertTrue("Drifted $drift px at sample $i of $frames",drift<.2f)
                        if(i==frames)assertEquals(start.r*2f,pose.r,.12f)
                    }
                    assertEquals(start.r,pose.r,.12f)
                    assertEquals(start.y,pose.y,.12f)
                }
            }
        }
    }

    @Test fun onlyLongMapReturnsNeedExtraTime() {
        val clock=MapReturnTiming()
        for(i in 0..5) {
            val first=1024f
            val last=(1024 shl i).toFloat()
            clock.record(first,last)
            val normal=clock.extraMs
            clock.record(last,first)
            assertEquals(normal,clock.extraMs)
            assertTrue(normal in 0..232)
            if(i==0)assertEquals(0,normal)
            if(i>=3)assertTrue(normal>155)
        }
        clock.record(320f,300f)
        assertEquals(0,clock.extraMs)
        val mini=ChartPose(720f,Point(15.0,75.0),680f,330f,110f)
        val far=mini.copy(x=360f,y=500f,pixels=6.875f)
        assertEquals(27.5f,mini.mix(far,.5f).pixels,.001f)
        val reverse=far.mix(mini,.5f)
        val forward=mini.mix(far,.5f)
        assertEquals(reverse.x,forward.x,.001f)
        assertEquals(reverse.y,forward.y,.001f)
    }

    @Test fun namesSharingASpaceWithTheFullAirportTagTakeTurns(){
        var old=1f
        var fresh=0f
        for(i in -1..101) {
            val t=cityProgress(i/100f)
            val preview=previewOnlyCity(t)
            val expanded=expandedOnlyCity(t)
            assertTrue(t in 0f..1f)
            assertTrue(preview in 0f..old)
            assertTrue(expanded in fresh..1f)
            assertEquals(0f,preview*expanded,0f)
            if(i<=0)assertEquals(1f,preview,0f)
            if(i>41)assertEquals(1f,expanded,0f)
            old=preview
            fresh=expanded
        }
    }

    @Test fun scaleFadesCityNamesAndExpansionFadesStationTags() {
        val t=androidx.compose.runtime.mutableStateOf(0f)
        val bridge=MapTravel(t,t,900f,first,null,true)
        for(i in 0..100) {
            t.value=i/100f
            assertTrue(bridge.stationOpacity in 0f..1f)
            if(i>=20)assertEquals(1f,bridge.stationOpacity,0f)
            if(i==10)assertEquals(.5f,bridge.stationOpacity,.001f)
        }
        t.value=0f
        assertEquals(0f,bridge.stationOpacity,0f)
        val levels=listOf(7_500_000 to .57f,3_000_000 to .73f,930_000 to 1.25f,540_000 to 1.85f,100_000 to 3f)
        for((pop,threshold) in levels)for(minimum in listOf(.57f,.81f,1.16f)) {
            val start=max(minimum,threshold)
            var last=0f
            for(step in -5..120) {
                val alpha=placeVisibility(start*(1f+.001f*step),minimum,pop,false)
                assertTrue(alpha in last..1f && alpha-last<=.017f)
                if(step<=0)assertEquals(0f,alpha,0f)
                last=alpha
            }
            assertEquals(1f,last,0f)
        }
        assertEquals(1f,placeVisibility(.75f,.57f,0,true),0f)
        assertEquals(0f,placeVisibility(.75f,.57f,0,false),0f)
    }

    @Test fun manuallyFramedGeographyIsRetainedThroughExpansion(){
        val frame=androidx.compose.runtime.mutableStateOf(1f)
        val default=first.copy(r=868f,center=Point(18.5,-107.0),y=1112f)
        for(opening in listOf(960f,1576f))for(radius in listOf(710f,1291f,2810f))
        for(q in listOf(-.17f,.04f,.25f,.49f,.77f)){
            val start=first.copy(x=540f,r=radius,y=opening*.5f+q*radius,center=Point(-12.0,-120.0))
            val anchor=Basis(start.center).fromScreen(0f,q)!!
            val handoff=MapTravel(frame,frame,opening,start,null,true)
            val full=handoff.globeTarget(default,2340f)
            val projected=full.pixel(anchor)
            assertEquals(540f,projected.x,.01f)
            assertEquals(2340f*.464f,projected.y,.02f)
            assertEquals(start.r,full.r,0f)
            assertTrue(full.y-full.r<=2340f*.12f+.1f)
            assertEquals(start,start.mix(full,0f))
            assertEquals(full,start.mix(full,1f))
            val rotated=default.copy(width=2340f)
            assertSame(rotated,handoff.globeTarget(rotated,1080f))
        }
        assertSame(default,MapTravel(frame,frame,800f,first,null,false).globeTarget(default,2340f))
        val zoom=OneHandZoom(18f,3f,true)
        val pivot=Offset(320f,650f)
        val closer=first.transform(pivot,Offset.Zero,zoom.step(-360f),first.r)
        assertFalse(first.framedLike(closer))
        assertTrue(first.framedLike(closer.transform(pivot,Offset.Zero,zoom.step(0f),first.r)))
    }

    @Test fun aFlatChartBelongsToOneAccountTabAndGeographicCenter() {
        val charts=TabCharts()
        val a=Point(41.0,-74.0)
        val b=Point(43.0,-102.0)
        val personal=charts.at("one",Section.TRIPS,a)
        personal.zoom.floatValue=2.4f
        assertNotSame(personal,charts.at("one",Section.FRIENDS,a))
        assertNotSame(personal,charts.at("one",Section.PASSPORT,a))
        assertSame(personal,charts.at("one",Section.TRIPS,a))
        assertEquals(1f,charts.at("one",Section.TRIPS,b).zoom.floatValue,0f)
        assertNotSame(personal,charts.at("one",Section.TRIPS,a))
        val book=charts.at("one",Section.PASSPORT,a)
        assertNotSame(book,charts.at("two",Section.PASSPORT,a))
        assertNotSame(book,charts.at("one",Section.PASSPORT,a))
    }

    @Test fun flatMapOpensAtTheSameScaleAndDoesNotReuseUnrelatedGeometry(){
        val frame=androidx.compose.runtime.mutableStateOf(1f)
        val preview=ChartPose(720f,Point(25.0,179.0),290f,428f,11.37f)
        val handoff=MapTravel(frame,frame,766f,null,preview,true)
        val fit=preview.copy(x=360f,y=637f,pixels=4.1f)
        val target=handoff.chartTarget(fit,1280f)
        assertEquals(preview.x,target.x,0f)
        assertEquals(preview.y+1280f*.464f-383f,target.y,.001f)
        assertEquals(preview.pixels,target.pixels,0f)
        assertEquals((target.y+preview.y)/2,preview.mix(target,.5f).y,.001f)
        val changed=fit.copy(center=Point(32.0,35.0))
        assertSame(changed,handoff.chartTarget(changed,1280f))
        assertSame(changed,preview.mix(changed,.2f))
    }

    @Test fun aThumbInTheStarFieldCannotZoomTheEarthOutOfSight() {
        for(h in listOf(450f,975f,1550f)) {
            val start=first.copy(y=h*.464f+first.r)
            val sky=Offset(522f,h*.105f)
            for(steps in listOf(1,8,100)) {
                var pose=start
                val zoom=OneHandZoom(24f,3f,true)
                for(i in 0..steps*2) {
                    val dy=-1050f*(1f-abs(i.toFloat()/steps-1f))
                    pose=pose.transform(sky,Offset.Zero,zoom.step(dy),start.r,h)
                    assertEquals(start.y-start.r,pose.y-pose.r,.075f)
                    if(i==steps)assertTrue(pose.r>start.r*5f)
                }
                assertEquals(start.r,pose.r,.075f)
            }
            var pose=start
            repeat(70) { turn ->
                val high=(turn/2)%2==0
                val anchor=Offset(487f,if(high)h*.02f else h*.98f)
                pose=pose.transform(anchor,Offset.Zero,if(turn%2==0)6f else .19f,start.r,h)
                val reach=min(pose.r*.4f,h*.35f)
                assertTrue(pose.y-pose.r<=h-reach+.01f)
                assertTrue(pose.y+pose.r>=reach-.01f)
                assertTrue(pose.center.lat.isFinite() && pose.center.lon.isFinite())
            }
        }
    }

    @Test fun shortWayAcrossPacificAndBoundsInEmptySpace(){
        val left=first.copy(center=Point(14.0,179.0))
        val right=first.copy(center=Point(14.0,-178.0),r=510f)
        assertEquals(left,left.mix(right,0f))
        assertEquals(right,left.mix(right,1f))
        assertTrue(abs(left.mix(right,.5f).center.lon)>178)
        val moved=first.transform(Offset.Zero,Offset(15000f,-6000f),27f,first.r)
        assertEquals(first.width*18,moved.r,.0001f)
        assertTrue(moved.center.lat in -90.0..90.0)
        assertTrue(moved.center.lon in -180.0..180.0)
        assertEquals(right.copy(width=800f),left.mix(right.copy(width=800f),.1f))
    }
    @Test fun imageryOnlyAdaptsAfterSlowFramesAndFinishesAtNativeResolution(){
        val q=GlobeQuality()
        var frame=1L
        fun motion(ms:Long)=q.scale(true,frame.also{frame+=ms*1_000_000})
        repeat(120){assertEquals(1,motion(9))}
        assertEquals(1,motion(80))
        assertEquals(1,motion(80))
        assertEquals(3,motion(80))
        assertEquals(1,q.scale(false,frame))
        frame+=5_000_000_000
        assertEquals(3,motion(16))
        repeat(37){motion(16)}
        assertEquals(1,motion(16))
        assertEquals(1,q.scale(false,frame))
    }

    @Test fun aRouteChangeKeepsTheDepartingLabelsOnlyDuringItsOwnTransition(){
        val motion=GlobeMotion(first,Section.TRIPS,Section.TRIPS,false)
        val next=first.copy(center=Point(39.0,-82.0))
        assertEquals(first,motion.evaluate(next,null))
        assertTrue(motion.carryNames)
        assertEquals(1f,motion.labelOpacity!!,0f)
        assertEquals(0f,motion.incoming,0f)
        motion.interrupt()
        assertEquals(1f,motion.incoming,0f)
        assertNull(motion.labelOpacity)
        val shared=GlobeMotion(first,Section.FRIENDS,Section.TRIPS,false)
        assertFalse(shared.carryNames)
        val still=GlobeMotion(first,Section.TRIPS,Section.TRIPS,false)
        still.evaluate(first,null)
        assertEquals(1f,still.incoming,0f)
        assertEquals(1f,still.geographic,0f)
        assertNull(still.labelOpacity)
        val rotated=GlobeMotion(first,Section.TRIPS,Section.TRIPS,false)
        rotated.evaluate(next.copy(width=700f),null)
        assertEquals(1f,rotated.incoming,0f)
    }

    @Test fun oceanTitlesAvoidRoutesAndSettleWithoutJumpingOnPan(){
        val point=Point(10.0,-100.0)
        val center=point.vector()
        for(d in listOf(1f,2.625f,3.5f)) {
            val pose=GlobePose(400f*d,point,200f*d,180f*d,250f*d)
            val row=TransitNetwork.Stroke((-9..9).map{Point(10.0,-100.0+it).vector()},TravelTier.Frequent)
            val port=TransitNetwork.Dot(center,TravelTier.Several)
            val busy=TransitNetwork(listOf(row),listOf(port))
            fun shift(rest:Float,water:Boolean=true,pan:Float=0f)=
                GlobeTitles(pose,d,rest*d,570*d,busy)
                    .shift(center,44*d,34*d,water,(200+pan)*d,180*d)/d
            val low=shift(360f)
            assertTrue(low>=19f && low<=33f)
            assertTrue(shift(360f,false)<0f)
            assertEquals(0f,shift(201f),0f)
            assertTrue(shift(360f,pan=8f) in .90f*low..low)
            assertEquals(0f,shift(360f,pan=140f),0f)
            val empty=GlobeTitles(pose,d,360*d,570*d,TransitNetwork(emptyList(),emptyList()))
            assertEquals(0f,empty.shift(center,40*d,34*d,true),0f)
        }
    }

    @Test fun crossingKeepsGeographyAndNeverResurrectsTheDepartingCities(){
        val out=GlobeMotion(first,Section.TRIPS,Section.PASSPORT,false)
        out.evaluate(first.copy(r=640f),null)
        assertEquals(0f,out.traced,0f)
        assertEquals(1f,out.labelOpacity!!,0f)
        assertEquals(0f,out.incoming,0f)
        assertEquals(0f,out.atlas,0f)
        assertEquals(1f,out.geographic,0f)
        out.interrupt()
        assertNull(out.labelOpacity)
        assertEquals(1f,out.incoming,0f)
        val back=GlobeMotion(first,Section.PASSPORT,Section.TRIPS,false)
        back.evaluate(first.copy(r=1776f),null)
        assertEquals(1f,back.retreat,0f)
        assertEquals(1f,back.atlas,0f)
        assertEquals(1f,back.traced,0f)
        assertEquals(1f,back.geographic,0f)
        assertEquals(0f,back.incoming,0f)
        back.interrupt()
        assertEquals(0f,back.retreat,0f)
        assertEquals(1f,back.incoming,0f)
    }

    @Test fun tabTransitionCanBeInterruptedWithoutSnapping(){
        val next=first.copy(center=Point(40.0,-92.0),r=710f)
        val motion=GlobeMotion(first,Section.TRIPS,Section.PASSPORT,false)
        assertEquals(first,motion.evaluate(next,null))
        val dragged=first.transform(Offset(380f,650f),Offset(155f,90f),1.13f,first.r)
        motion.interrupt()
        assertEquals(dragged,motion.evaluate(next,dragged))
        val back=GlobeMotion(dragged,Section.PASSPORT,Section.TRIPS,true)
        assertEquals(dragged,back.evaluate(first,null))
    }
}
