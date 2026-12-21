package dev.airframe

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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


import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.layout.ContentScale
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

private fun squarePhoto(source:ImageDecoder.Source):Bitmap {
    val image=ImageDecoder.decodeBitmap(source){ decoder,info,_->
        val size=info.size
        require(size.width>0 && size.height>0)
        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        val side=max(size.width,size.height)
        if(side>768)decoder.setTargetSize(max(1,(size.width*768L/side).toInt()),max(1,(size.height*768L/side).toInt()))
    }
    val cut=min(image.width,image.height)
    return Bitmap.createBitmap(image,(image.width-cut)/2,(image.height-cut)/2,cut,cut)
}

@Composable internal fun rememberPortrait(id:String):ImageBitmap? {
    // A reused row must not flash the previous person's picture, even for
    // one frame, while a different profile loads.
    val account=state.library.cloud.accountId
    return key(account,id){portraitFor(account,id)}
}

@Composable private fun portraitFor(account:String,id:String):ImageBitmap? {
    val repo=nav.repo
    val active=state.connected
    val online=state.online
    val revision by repo.photoRevision.collectAsState()
    val photo by produceState<ImageBitmap?>(null,account,id,active,online,revision) {
        if(active && id.isNotBlank()) {
            value=withContext(Dispatchers.IO) {
                try {
                    val portrait=repo.avatar(id)?:return@withContext null
                    squarePhoto(ImageDecoder.createSource(ByteBuffer.wrap(portrait))).asImageBitmap()
                }catch(e:CancellationException){throw e}catch(_:Exception){null}
            }
        }else value=null
    }
    return if(active && id.isNotEmpty())photo else null
}

@Composable internal fun TravellerImage(id:String,name:String,size:Int=41,chosen:Boolean=false) {
    val photo=rememberPortrait(id)
    if(photo!=null)Image(photo,null,Modifier.size(size.dp).then(if(chosen)
        Modifier.border(1.4.dp,Color.White.copy(.9f),CircleShape).padding(3.dp) else Modifier).clip(CircleShape),
        contentScale=ContentScale.Crop)
    else PersonIcon(name,size,chosen)
}

@Composable internal fun PersonalMenu(){
    val n=nav
    val cloud=state.library.cloud
    val linked=state.connected
    var open by remember { mutableStateOf(false) }
    Box {
        Box(Modifier.size(40.dp).clip(CircleShape)
            .clickable {if(linked)open=true else n.go(Page.Settings)}
            .semantics { contentDescription=if(linked)"Profile" else "Settings" },
            contentAlignment=Alignment.Center){
            if(cloud.initial.isNotBlank())TravellerImage(cloud.accountId,cloud.initial,40)
            else Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xffb8abff),Color(0xff8362df)))),
                contentAlignment=Alignment.Center){Icon(Icons.Rounded.Person,null,Modifier.size(23.dp),tint=Color.White)}
        }
        DropdownMenu(open,{open=false},shape=RoundedCornerShape(23.dp),containerColor=paper,
            modifier=Modifier.widthIn(min=216.dp)){
            DropdownMenuItem({
                Column{Text(cloud.displayName.ifBlank{"My profile"},fontWeight=FontWeight.Medium,maxLines=1,
                    overflow=TextOverflow.Ellipsis)
                    Text("Edit Profile",color=secondary,fontSize=14.sp)}
            },{open=false;n.go(Page.Profile)},leadingIcon={TravellerImage(cloud.accountId,cloud.initial,34)})
            DropdownMenuItem({Text("Manage Friends")},{open=false;n.go(Page.People())},
                leadingIcon={Icon(Icons.Rounded.PeopleAlt,null)})
            DropdownMenuItem({Text("Settings")},{open=false;n.go(Page.Settings)},leadingIcon={Icon(Icons.Rounded.Settings,null)})
        }
    }
}

private val nationalities=mapOf("US" to "American","GB" to "British","CA" to "Canadian",
    "MX" to "Mexican","AF" to "Afghan","AL" to "Albanian","DZ" to "Algerian","AD" to "Andorran",
    "CN" to "Chinese","BR" to "Brazilian","DE" to "German","ES" to "Spanish","FR" to "French",
    "IN" to "Indian","IR" to "Iranian","IT" to "Italian","JP" to "Japanese","IE" to "Irish",
    "ZA" to "South African","KR" to "South Korean","AU" to "Australian","AE" to "Emirati",
    "CH" to "Swiss","NL" to "Dutch","SE" to "Swedish","NZ" to "New Zealand","TR" to "Turkish")

@Composable private fun Passports(selected:List<String>,done:(List<String>?)->Unit){
    var chosen by remember {mutableStateOf(selected.toSet())}
    var query by remember { mutableStateOf("") }
    val list=remember { countryCodes.map{it to (nationalities[it]?:it.countryName())}.sortedBy{it.second} }
    val shown=remember(query) {
        val term=query.trim()
        list.filter{(id,title)->term.isEmpty() || id.equals(term,true) || title.contains(term,true) ||
            id.countryName().contains(term,true) || id=="US" && term.equals("USA",true)}
    }
    BackHandler{done(null)}
    Column(Modifier.fillMaxSize().background(canvas).statusBarsPadding().navigationBarsPadding().imePadding()){
        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
            IconButton({done(null)}){Icon(Icons.Rounded.Close,"Cancel passport selection")}
            Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally){
                Text("Select Passports",fontSize=18.sp,fontWeight=FontWeight.Bold)
                Label(if(chosen.isEmpty())"Choose all that apply" else "${chosen.size} selected")
            }
            FilledIconButton({done(chosen.sorted())}){Icon(Icons.Rounded.Check,"Apply passports")}
        }
        OutlinedTextField(query,{query=it.take(60)},Modifier.fillMaxWidth().padding(horizontal=15.dp),
            placeholder={Text("Search passports")},leadingIcon={Icon(Icons.Rounded.Search,null)},
            singleLine=true,shape=RoundedCornerShape(17.dp))
        val rows=rememberLazyListState()
        LaunchedEffect(query){rows.scrollToItem(0)}
        LazyColumn(Modifier.weight(1f),state=rows,contentPadding=PaddingValues(12.dp)){
            items(shown,key={it.first}){(code,label)->
                val on=code in chosen
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable {
                    chosen=if(on)chosen-code else chosen+code
                }.semantics{this.selected=on}.padding(vertical=14.dp,horizontal=11.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(13.dp)){
                    Text(countryFlag(code),fontSize=24.sp)
                    Text(label,Modifier.weight(1f),fontSize=18.sp,fontWeight=FontWeight.Medium)
                    Icon(if(on)Icons.Rounded.CheckCircle else Icons.Rounded.Circle,null,tint=if(on)tint else divider)
                }
            }
            if(shown.isEmpty())item{Label("No matching passports",Modifier.padding(18.dp))}
        }
    }
}

@Composable internal fun ProfileEditor(){
    val n=nav
    val cloud=state.library.cloud
    val id=cloud.accountId
    val original=remember(id){cloud.profile}
    val originalPhoto=rememberPortrait(id)
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var editable by rememberSaveable(id){mutableStateOf(original.name)}
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    var remove by remember { mutableStateOf(false) }
    var countries by rememberSaveable(id){mutableStateOf(original.countries)}
    var selecting by remember {mutableStateOf(false)}
    var saving by remember {mutableStateOf(false)}
    var reading by remember {mutableStateOf(false)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){uri:Uri?->
        if(uri!=null)scope.launch{
            reading=true
            try{
                picture=withContext(Dispatchers.IO){squarePhoto(ImageDecoder.createSource(context.contentResolver,uri))}
                remove=false
            }catch(e:CancellationException){throw e}catch(_:Exception){n.message("Can’t open this photo. Choose a different image.")}
            finally{reading=false}
        }
    }
    if(selecting){
        Passports(countries){next->selecting=false;if(next!=null)countries=next}
        return
    }
    val name=editable.trim()
    val updated=name!=original.name || picture!=null || remove || countries.toSet()!=original.countries.toSet()
    val image=picture?.asImageBitmap()?:if(!remove)originalPhoto else null
    val connected=state.connected
    PageColumn("Edit Profile",action={
        if(saving)CircularProgressIndicator(Modifier.size(24.dp),strokeWidth=2.dp)
        else FilledIconButton({
            if(!updated)n.back() else {
                saving=true
                val entry=n.stack.last()
                val nextPhoto=picture
                n.run {
                    try {
                        val jpeg=withContext(Dispatchers.Default){nextPhoto?.let{photo->
                            ByteArrayOutputStream().use{stream->
                                check(photo.compress(Bitmap.CompressFormat.JPEG,90,stream))
                                stream.toByteArray()
                            }
                        }}
                        val first=if(name==original.name)original.first else name.substringBefore(" ")
                        n.repo.savePeople(PeopleChange.Profile(id,original,name,first,countries,jpeg,remove))
                        if(n.stack.last()==entry)n.back()
                    } finally { saving=false }
                }
            }
        },enabled=connected && name.isNotBlank() && !reading) { Icon(Icons.Rounded.Check,"Save profile") }
    }){
        Column(Modifier.fillMaxWidth().padding(top=18.dp),horizontalAlignment=Alignment.CenterHorizontally){
            if(image!=null)Image(image,"Your photo",Modifier.size(91.dp).clip(CircleShape),contentScale=ContentScale.Crop)
            else PersonIcon(name.ifBlank{"?"},91)
            Row{
                TextButton({
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },enabled=!saving && !reading){Text(if(image==null)"Add Photo" else "Change Photo",color=tint)}
                if(image!=null)TextButton({picture=null;remove=originalPhoto!=null},enabled=!saving && !reading){
                    Text("Remove Photo",color=red)
                }
            }
        }
        OutlinedTextField(editable,{editable=it.filterNot(Char::isISOControl).take(100)},
            Modifier.fillMaxWidth().testTag("profile-name"),label={Text("Name")},singleLine=true,
            enabled=!saving,shape=RoundedCornerShape(17.dp))
        SheetCard{
            Line(Icons.Rounded.Badge,"Passport",value=when{
                !original.countriesEditable -> "Review in Flighty"
                countries.isEmpty()->"None"
                countries.size>3->"${countries.size} selected"
                else->countries.joinToString(" "){countryFlag(it)}
            },click=if(original.countriesEditable && !saving)({selecting=true}) else null)
        }
        Label("Choose the countries that issued your passports for border control guidance on connections.")
        if(updated)Label("Saving updates your Flighty profile on all connected devices. Friends can see your name and photo.")
    }
}
