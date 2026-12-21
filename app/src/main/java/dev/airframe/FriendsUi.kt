package dev.airframe

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*
import kotlinx.coroutines.*

import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState

@Composable internal fun PersonIcon(name:String,size:Int=32,chosen:Boolean=false) {
    val shape=CircleShape
    Box(Modifier.size(size.dp)
        .then(if(chosen)Modifier.border(1.4.dp,Color.White.copy(.9f),shape).padding(3.dp) else Modifier)
        .clip(shape).background(Brush.linearGradient(listOf(Color(0xffc1affd),Color(0xff8c69ed)))),
        contentAlignment=Alignment.Center){
        Text(name.trim().take(1).uppercase(Locale.US),color=Color.White,
            fontWeight=FontWeight.Medium,fontSize=(size*.43f).sp,lineHeight=(size*.54f).sp)
    }
}

@Composable internal fun FriendsCustomize() {
    var open by remember{mutableStateOf(false)}
    val n=nav
    val library=state.library
    val canOrder=remember(library){library.travelFriends().count{it.accessible}>1}
    val self=prefs.showMeInFriends
    val me=prefs.showMeEverywhere
    Box {
        RoundIcon(Icons.Rounded.MoreHoriz,"Customize Friends",{open=true},size=38,fill=divider)
        DropdownMenu(open,{open=false},shape=RoundedCornerShape(21.dp)){
            Label("Customize tab",Modifier.padding(start=17.dp,top=7.dp,bottom=6.dp))
            for(i in 0..1)DropdownMenuItem({
                Column{
                    Text(if(i==0)"Friends" else "All Flights")
                    Label(if(i==0)"Friends only" else "Include your flights")
                }
            },{n.prefs{it.copy(showMeInFriends=i==1)};open=false},
                leadingIcon={if((i==1)==self)Icon(Icons.Rounded.Check,null) else Spacer(Modifier.width(24.dp))})
            HorizontalDivider(color=divider)
            DropdownMenuItem({Text("Show Me Everywhere")},{n.prefs{it.copy(showMeEverywhere=!me)}},
                enabled=self,trailingIcon={Switch(me && self,null,enabled=self)})
            if(canOrder)DropdownMenuItem({Text("Reorder Friends")},{open=false;n.findFriend(true)},
                leadingIcon={Icon(Icons.Rounded.Reorder,null)})
            DropdownMenuItem({Text("Manage Friends")},{open=false;n.go(Page.People())},leadingIcon={Icon(Icons.Rounded.Group,null)})
        }
    }
}

@Composable internal fun FriendStrip(people:List<TravelFriend>,selected:String,today:Boolean,lib:Library,choose:(String)->Unit) {
    val n=nav
    val list=remember(lib){lib.visible.any{it.user==lib.cloud.accountId && !it.mine && !it.archived}}
    val row=rememberLazyListState()
    val showSelf=prefs.showMeInFriends
    val visible=remember(people){people.filter{it.accessible}}
    val picker=n.chooser.request!=null
    val jump=n.chooser.result
    LaunchedEffect(jump,picker){
        if(jump!=null && !picker) {
            if(jump.account==lib.cloud.accountId && visible.any{it.id==jump.id} &&
                n.page==Page.Home && n.tab==Section.FRIENDS)choose(jump.id)
            if(n.chooser.result===jump)n.chooser.result=null
        }
    }
    val entries=remember(visible,today,showSelf,list) {
        val sameName=visible.groupingBy{it.first}.eachCount()
        buildList {
            if(today)add("today" to "Today")
            add("" to "Everyone")
            if(showSelf)add("mine" to "Me")
            visible.forEach { p->add(p.id to if(sameName[p.first]==1)p.first else p.name) }
            if(list)add("following" to "Following")
        }
    }
    // A picker result or a globe tap may be many screens away. Place an
    // offscreen target immediately, before the sheet uncovers the row.
    // Only glide the short distance needed for a partly visible chip.
    val margin=with(LocalDensity.current){12.dp.roundToPx()}
    LaunchedEffect(entries,selected,picker,margin) {
        if(picker)return@LaunchedEffect
        val index=entries.indexOfFirst {it.first==selected}
        if(index<0)return@LaunchedEffect
        fun visibleItem()=row.layoutInfo.visibleItemsInfo.firstOrNull {it.index==index}
        val before=row.layoutInfo
        val first=visibleItem()
        if(first==null || first.offset>=before.viewportEndOffset ||
            first.offset+first.size<=before.viewportStartOffset) {
            row.scrollToItem(index,-before.viewportSize.width/4)
        }
        val layout=row.layoutInfo
        val item=visibleItem() ?:return@LaunchedEffect
        val left=item.offset-layout.viewportStartOffset-margin
        val right=item.offset+item.size-layout.viewportEndOffset+margin
        val distance=when {
            left<0 || item.size>layout.viewportSize.width-2*margin -> left
            right>0 -> right
            else -> 0
        }
        if(distance!=0)row.animateScrollBy(distance.toFloat(),tween(182,easing=FastOutSlowInEasing))
    }
    LazyRow(Modifier.fillMaxWidth().testTag("friend-filter"),state=row,contentPadding=PaddingValues(start=14.dp,end=16.dp,bottom=10.dp),
        horizontalArrangement=Arrangement.spacedBy(3.dp),verticalAlignment=Alignment.CenterVertically){
        itemsIndexed(entries,key={_,p->"person-"+p.first}){i,(id,label)->
            val on=id==selected
            val bg by animateColorAsState(if(on)divider else Color.Transparent,tween(155),label="Filter")
            val jump=(id.isBlank() || id=="today") && visible.isNotEmpty()
            val manage=id.isNotBlank() && id!="today" && id!="mine" && id!="following"
            Row(Modifier.clip(CircleShape).background(bg).combinedClickable(
                onClick={choose(id)},
                onLongClickLabel=when{jump->"Jump to friend";manage->"Manage friend";else->null},
                onLongClick=when{jump->{ {n.findFriend(false,selected)} };manage->{ {n.go(Page.People(id))} };else->null})
                .semantics{this.selected=on}.padding(start=if(i==0)10.dp else 6.dp,end=10.dp,top=9.dp,bottom=9.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                if(id=="following") UnknownTraveller(21)
                else if(id.isNotBlank() && id!="today")TravellerImage(if(id=="mine")lib.cloud.accountId else id,
                    if(id=="mine")lib.cloud.initial.ifBlank{"M"} else label,21)
                Text(label,fontSize=16.sp,fontWeight=if(on)FontWeight.SemiBold else FontWeight.Medium,
                    color=if(on)ink else secondary,maxLines=1)
            }
        }
        item("friends-add"){
            Row(Modifier.clip(CircleShape).clickable{n.go(Page.Invitations)}.padding(horizontal=7.dp,vertical=8.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Icon(Icons.Rounded.AddCircle,null,Modifier.size(22.dp),tint=secondary)
                Text("Add Friend",fontSize=16.sp,color=secondary,fontWeight=FontWeight.Medium)
            }
        }
    }
}

@Composable internal fun EmptyFriends(id:String,people:List<TravelFriend>) {
    val n=nav
    val person=people.firstOrNull{it.id==id}
    val canView=people.any{it.accessible} && id!="mine" && id!="following"
    val heading=when{
        person!=null->person.first+" Has No\nUpcoming Flights"
        id=="mine"->"No Upcoming Flights"
        id=="following"->"No Flights to Follow"
        else->"No One Has Any Flights"
    }
    Column(Modifier.fillMaxWidth().padding(top=49.dp,bottom=37.dp,start=15.dp,end=15.dp),
        verticalArrangement=Arrangement.spacedBy(9.dp),horizontalAlignment=Alignment.CenterHorizontally){
        Text(heading,fontSize=21.sp,lineHeight=26.sp,fontWeight=FontWeight.Medium,textAlign=TextAlign.Center)
        if(person==null)Text("Tap search to add a friend’s flight.",Modifier.clickable{n.go(Page.Search)},
            fontSize=17.sp,color=secondary,textAlign=TextAlign.Center)
        if(canView)Row(Modifier.clip(CircleShape).clickable {n.go(Page.FriendPassports(id))}
            .padding(horizontal=7.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
            val color=if(night)Color(0xff9884ff) else iris
            Icon(Icons.Rounded.Book,null,Modifier.size(21.dp),tint=color)
            Spacer(Modifier.width(6.dp))
            Text(if(person!=null)"Explore "+person.first+"’s Passport" else "Explore friends’ Passports",
                fontSize=16.sp,color=color,fontWeight=FontWeight.Medium,textAlign=TextAlign.Center)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ShareTrips(rows:List<Flight>,own:Boolean){
    val n=nav
    val connected=state.connected
    val clock24=prefs.clock24
    val at=now
    val sample=prefs.sample
    var open by remember{mutableStateOf(false)}
    val title=if(own)"My Flights" else "Friends’ Flights"
    RoundIcon(Icons.Rounded.IosShare,"Share "+title,{open=true},size=39,fill=divider)
    var chooseLive by remember{mutableStateOf(false)}
    if(chooseLive)AppBottomSheet(onDismissRequest={chooseLive=false},containerColor=canvas,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        LiveGroupSheet(rows){chooseLive=false}
    }
    if(open)AppBottomSheet(onDismissRequest={open=false},containerColor=canvas){
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
            .padding(horizontal=17.dp).padding(bottom=19.dp),
            verticalArrangement=Arrangement.spacedBy(11.dp)){
            Text(title,fontWeight=FontWeight.Bold,fontSize=23.sp)
            val account=state.library.cloud.accountId
            val personal=rows.filter{it.user==account || it.user=="local" || it.user=="saved"}
            if(personal.isNotEmpty()){
                val body=personal.joinToString("\n\n"){it.shareText(at,clock24,sample,false)}
                val share=airportShare(title,body)
                SheetCard {
                    Line(Icons.Rounded.IosShare,"Share upcoming flights","Flight times and status only"){open=false;share()}
                    if(personal.size==1 && personal[0].liveUrl()!=null) {
                        val sendLink=airportShare("Share live flight",personal[0].shareText(at,clock24,sample,true))
                        Rule(52)
                        Line(Icons.Rounded.Link,"Share live flight",personal[0].code){open=false;sendLink()}
                    }else if(connected && personal.any{it.user==account && !it.sharedTraveler && it.liveUrl()?.let(LiveFlightLink::from)!=null}){
                        Rule(52)
                        Line(Icons.Rounded.Link,"Live Share","Choose flights to share"){open=false;chooseLive=true}
                    }
                }
            }
            SheetCard {
                if(connected) {
                    Line(Icons.Rounded.Refresh,"Refresh flights","Check for changes"){
                        open=false
                        n.run{if(!n.repo.refresh())n.message(n.repo.ui.value.issue?:"Unable to refresh right now.")}
                    }
                    Rule(52)
                }
                Line(Icons.Rounded.PersonAdd,"Add a friend","Connect and share flights"){open=false;n.go(Page.Invitations)}
                Rule(52)
                Line(Icons.Rounded.Add,"Add flight","Find an airline or route"){open=false;n.go(Page.Search)}
            }
        }
    }
}

@Composable internal fun FriendCards(member:String) {
    val n=nav
    val lib=state.library
    val time=now
    val people=remember(lib){lib.travelFriends().filter{it.accessible}}
    if(people.isEmpty()){
        PageColumn("Flight Friends"){Label("No Passports are currently shared.")}
        return
    }
    val pager=rememberPagerState(initialPage=people.indexOfFirst{it.id==member}.coerceAtLeast(0)){people.size}
    val scope=rememberCoroutineScope()
    val current=people[pager.currentPage.coerceIn(people.indices)]
    var lit by rememberSaveable{mutableStateOf(false)}
    val head=Color(0xff240768)
    val shade=Brush.verticalGradient(listOf(head,Color(0xff845dda),Color(0xff533498),Color(0xff221152)))
    Box(Modifier.fillMaxSize().background(shade).statusBarsPadding().navigationBarsPadding()){
        Column(Modifier.fillMaxSize().padding(top=9.dp),horizontalAlignment=Alignment.CenterHorizontally){
            Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.SpaceBetween){
                RoundIcon(Icons.Rounded.Close,"Close passports",n::back,size=41,fill=Color.Black.copy(.25f),fg=Color.White)
                TravellerImage(current.id,current.first,47)
                RoundIcon(if(lit)Icons.Rounded.FlashlightOff else Icons.Rounded.FlashlightOn,"Passport light",{lit=!lit},
                    size=41,fill=if(lit)Color.White else Color.Black.copy(.25f),fg=if(lit)iris else Color.White)
            }
            Text(current.first,color=Color.White,fontSize=20.sp,fontWeight=FontWeight.SemiBold,
                modifier=Modifier.padding(vertical=6.dp))
            HorizontalPager(pager,key={people[it].id},modifier=Modifier.weight(1f).fillMaxWidth(),pageSpacing=10.dp,
                contentPadding=PaddingValues(horizontal=14.dp)){i->
                val person=people[i]
                val book=remember(lib,person,time/MINUTE){LogBook(lib.visible,0,time,person.id)}
                val light by animateFloatAsState(if(lit)1f else 0f,tween(310),label="Inspection light")
                val color=lerp(Color(0xff170733),Color(0xff351189),light)
                val gradient=Brush.verticalGradient(listOf(Color(0xff281859),color,Color(0xff080217),Color(0xff210447),Color(0xff0c031e)))
                Column(Modifier.fillMaxWidth().widthIn(max=490.dp).shadow(18.dp,RoundedCornerShape(23.dp))
                    .background(gradient).clickable{n.go(Page.Report(0,ReportType.PASSPORT,person.id))}
                    .verticalScroll(rememberScrollState()).padding(vertical=12.dp)){
                    PassportRibbon(book,small=true)
                    Box(Modifier.fillMaxWidth().graphicsLayer{alpha=.68f+light*.32f}){
                        PassportMap(book,Modifier.fillMaxWidth().padding(top=6.dp),foil=!lit)
                        if(lit)Box(Modifier.matchParentSize().background(
                            Brush.linearGradient(listOf(Color.Transparent,Color(0x43beeaff),Color.Transparent))))
                    }
                    Spacer(Modifier.height(12.dp))
                    FlagMedallions(book,small=true)
                    Spacer(Modifier.height(17.dp))
                    Column(Modifier.padding(horizontal=15.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
                        FitLine(person.first.uppercase(Locale.US)+"’S FLIGHT PASSPORT",17,Color.White,Modifier.fillMaxWidth())
                        Text("PASSPORT  •  PASS  •  PASAPORTE",color=lavender,fontSize=10.sp)
                        PassportNumbers(book,compact=true)
                        if(book.flights.isEmpty())Text("No shared flight history available",color=lavender,fontSize=13.sp)
                        TravelMark(book,small=true)
                    }
                }
            }
            Text("Tap for details",Modifier.clickable{n.go(Page.Report(0,ReportType.PASSPORT,current.id))}.padding(10.dp),
                fontSize=15.sp,color=Color.White)
            LazyRow(Modifier.padding(bottom=13.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                itemsIndexed(people){i,p->Box(Modifier.clip(CircleShape).clickable{scope.launch{pager.animateScrollToPage(i)}}){
                    TravellerImage(p.id,p.first,40,current.id==p.id)
                }}
            }
        }
    }
}

@Composable internal fun FriendDirectory(member:String) {
    val n=nav
    val lib=state.library
    val people=remember(lib){lib.travelFriends()}
    val person=people.firstOrNull{it.id==member}
    if(member.isNotEmpty()){
        if(person==null)PageColumn("Manage Friend"){
            Blank(Icons.Rounded.PeopleOutline,"Connection unavailable","You’re no longer connected.")}
        else FriendSettings(person)
        return
    }
    PageColumn("Flight Friends",action={
        Button({n.go(Page.Invitations)},contentPadding=PaddingValues(horizontal=14.dp,vertical=5.dp)){
            Text("Add Friend",fontWeight=FontWeight.SemiBold)
        }
    }){
        Text("Choose who can see your flights and which alerts you receive.",fontSize=17.sp,color=secondary,
            lineHeight=24.sp,modifier=Modifier.padding(horizontal=4.dp,vertical=8.dp))
        if(people.count{it.accessible}>1)TextButton({n.findFriend(true)}){
            Icon(Icons.Rounded.Reorder,null,Modifier.size(19.dp))
            Spacer(Modifier.width(7.dp))
            Text("Reorder Friends")
        }
        if(people.isNotEmpty())SheetCard{
            people.forEachIndexed{i,p->
                if(i!=0)Rule(68)
                Row(Modifier.fillMaxWidth().clickable{n.go(Page.People(p.id))}.padding(15.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    TravellerImage(p.id,p.first,41)
                    Column(Modifier.weight(1f)){
                        Text(p.name,fontWeight=FontWeight.SemiBold,fontSize=17.sp)
                        Label(when{p.accessible && p.sends && !p.outgoingHidden->"Sharing both ways"
                            p.accessible->"Shares flights with you";p.sends && !p.outgoingHidden->"You share flights"
                            else->"Sharing paused"})
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint=secondary)
                }
            }
        }
        if(people.isEmpty())Blank(Icons.Rounded.PeopleAlt,"Travel together",
            "Invite a friend to share flights and explore their Passport.","Add Friend"){n.go(Page.Invitations)}
        SheetCard{
            Line(Icons.Rounded.Search,"Follow a flight","Track a trip without adding it to Passport"){n.home(Section.FRIENDS);n.go(Page.Search)}
            if(people.any{it.accessible}){
                Rule(52)
                Line(Icons.Rounded.Book,"Friends’ Passports","Explore shared flights"){n.go(Page.FriendPassports())}
            }
        }
    }
}

@Composable internal fun UnknownTraveller(side:Int) {
    val stroke=secondary
    Box(Modifier.size(side.dp).drawBehind {
        val dp=side/37f
        val line=(2.15f*dp).dp.toPx()
        drawCircle(stroke.copy(.87f),radius=(size.minDimension-line)*.5f,
            style=androidx.compose.ui.graphics.drawscope.Stroke(width=line,
                cap=StrokeCap.Round,pathEffect=PathEffect.dashPathEffect(floatArrayOf(line*1.55f,line*2.42f))))
    }.clearAndSetSemantics{contentDescription="Following"},contentAlignment=Alignment.Center) {
        Icon(Icons.Rounded.QuestionMark,null,Modifier.size((side*.6f).dp),tint=secondary)
    }
}
