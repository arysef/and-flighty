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


import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag

private val shareInk=Color(0xff191925)
private val shareLight=Color(0xffefeff6)
private val shareAction=Color(0xff165ddf)

@Composable private fun ShareOptions(choices:List<Pair<String,ImageVector?>>,selected:String,choose:(String)->Unit) {
    val scroll=rememberScrollState()
    val density=LocalDensity.current
    val measure=rememberTextMeasurer()
    val style=LocalTextStyle.current.copy(fontWeight=FontWeight.SemiBold,fontSize=14.sp,lineHeight=17.sp)
    BoxWithConstraints(Modifier.fillMaxWidth()){
    val widths=remember(measure,style,choices,density){
        choices.map{ (label,_)-> with(density){measure.measure(label,style,maxLines=1).size.width.toDp()} }
    }
    val gap=6.dp
    val room=maxWidth-18.dp-gap*(choices.size-1)
    val textWidth=widths.fold(0.dp){a,b->a+b}
    val images=22.dp*choices.count{it.second!=null}
    val full=textWidth+images+14.dp*choices.size<=room
    val padding=((room-textWidth-if(full)images else 0.dp)/(2*choices.size)).coerceIn(6.dp,14.dp)
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal=8.dp,vertical=2.dp),
        horizontalArrangement=Arrangement.spacedBy(gap,Alignment.CenterHorizontally),
        verticalAlignment=Alignment.CenterVertically) {
        choices.forEach{(text,image)->
            val active=text==selected
            val tint=if(active)Color.White else shareInk
            Row(Modifier.heightIn(min=41.dp).clip(CircleShape)
                .background(if(active)shareInk else shareLight)
                .selectable(selected=active,role=Role.RadioButton){choose(text)}
                .padding(horizontal=padding,vertical=7.dp),verticalAlignment=Alignment.CenterVertically) {
                if(full && image!=null) {
                    Icon(image,null,Modifier.size(17.dp),tint=tint)
                    Spacer(Modifier.width(5.dp))
                }
                Text(text,color=tint,style=style,maxLines=1)
            }
        }
    }
    }
}

@Composable internal fun ShareCanvas(print:SharePrint,white:Boolean,at:MutableState<Placement>,
                                     interactive:Boolean=true) {
    val movable=print.format!=ShareShape.CUTOUT
    val hint=if(movable)"Drag to move or pinch to resize. Double tap to reset." else "Transparent background"
    val pattern=if(white)Color(0xffafafba)else Color(0xffddddde)
    val base=if(white)Color(0xff80808c)else Color(0xffefeff1)
    val input=if(!interactive)Modifier else Modifier.testTag("share-preview").semantics{
            contentDescription="Passport preview. $hint"
            if(movable) {
                customActions=listOf(
                    CustomAccessibilityAction("Reset"){at.value=print.initial;true},
                    CustomAccessibilityAction("Enlarge"){at.value=at.value.copy(size=at.value.size*1.15f).constrain(print.aspect,print.subjectAspect);true},
                    CustomAccessibilityAction("Shrink"){at.value=at.value.copy(size=at.value.size*.85f).constrain(print.aspect,print.subjectAspect);true})
            }
        }.pointerInput(print){
            if(movable)detectTapGestures(onDoubleTap={at.value=print.initial})
        }.pointerInput(print){
            if(movable)detectTransformGestures{focus,pan,scale,angle->
                at.value=at.value.transform(print.aspect,print.subjectAspect,
                    focus.x/size.width-.5f,focus.y/size.height-.5f,
                    pan.x/size.width,pan.y/size.height,scale,angle)
            }
        }
    Canvas(Modifier.aspectRatio(print.aspect).clip(RoundedCornerShape(12.dp)).then(input)) {
        if(!movable){
            drawRect(base)
            val unit=size.width/24
            for(x in 0..23) for(y in (x%2)..ceil(size.height/unit).toInt() step 2)
                drawRect(pattern,Offset(x*unit,y*unit),Size(unit,unit))
        }
        print.draw(drawContext.canvas.nativeCanvas,size.width,size.height,at.value)
    }
}

private data class Illustration(val page:Int,val kind:ShareSubject,val ink:Boolean)
private class Drawing(val option:Illustration,val bitmap:Bitmap)
private class SaveRequest(val print:SharePrint,val at:Placement)

// Retain the selected photo and any handoff to Files through Activity recreation.
// A fresh session must not inherit another passport's picture. No photo or URI
// belongs in the saved-state bundle, shared preferences or the trip library.
private class EditorMedia(val id:String,val account:String,night:Boolean){
    var photo by mutableStateOf<Bitmap?>(null)
    var backdrop by mutableStateOf(if(night)ShareBackdrop.NIGHT else ShareBackdrop.DAY)
    var pending:SaveRequest?=null
}

private class ShareHolder:androidx.lifecycle.ViewModel(){
    var media:EditorMedia?=null
    fun open(id:String,account:String,night:Boolean):EditorMedia =
        media?.takeIf{it.id==id && it.account==account}?:EditorMedia(id,account,night).also{media=it}
}

@Composable private fun rememberMedia(year:Int,night:Boolean):EditorMedia{
    val activity=androidx.activity.compose.LocalActivity.current
    val account=state.library.cloud.accountId
    val id=rememberSaveable(year,account){java.util.UUID.randomUUID().toString()}
    val holder=androidx.lifecycle.viewmodel.compose.viewModel{ ShareHolder() }
    val media=remember(holder,id,account){holder.open(id,account,night)}
    DisposableEffect(activity,media){
        onDispose{
            if(activity?.isChangingConfigurations!=true && holder.media===media)holder.media=null
        }
    }
    return media
}

private val placementSaver=listSaver<Placement,Float>(
    save={listOf(it.size,it.x,it.y,it.tilt)},
    restore={Placement(it[0],it[1],it[2],it[3])}
)

private data class PreviewKey(val art:Illustration,val format:ShareShape,val background:ShareBackdrop,
                              val photo:Bitmap?)
private class PrintFrame(val key:PreviewKey,val print:SharePrint,val white:Boolean,val at:MutableState<Placement>)

@Composable private fun SharePreview(frame:PrintFrame?,error:Boolean,ready:Boolean){
    // Keep the last image until its replacement is ready. Only the current
    // artwork is interactive and eligible for copy, save or share.
    var prior by remember{mutableStateOf<PrintFrame?>(null)}
    if(frame!=null && frame!==prior)SideEffect{prior=frame}
    val display=frame?:prior.takeUnless{error}
    if(display==null){
        var waiting by remember{mutableStateOf(false)}
        LaunchedEffect(error){delay(220);waiting=true}
        if(!error && waiting)CircularProgressIndicator(color=shareAction,modifier=Modifier.size(24.dp))
        return
    }
    // Replace a preview with the full-size plate in place. When two
    // same-size images do change, keep the outgoing background opaque
    // while the incoming one fades up so the white sheet cannot flash.
    AnimatedContent(display,contentKey={it.key},label="Passport preview",
        contentAlignment=Alignment.Center,transitionSpec={
            if(abs(initialState.print.aspect-targetState.print.aspect)<.001f)
                (fadeIn(tween(169)) togetherWith fadeOut(tween(1,170))).using(null)
            else (fadeIn(tween(163))+scaleIn(tween(178),initialScale=.947f) togetherWith
                    fadeOut(tween(112))+scaleOut(tween(137),targetScale=.968f)).using(null)
        }){target->
        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
            ShareCanvas(target.print,target.white,target.at,interactive=ready && target===frame)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ReviewShare(year:TravelYear,selected:Int,dark:Boolean,plates:VisiblePages,close:()->Unit) {
    val context=LocalContext.current
    val earth=nav.repo.map
    val scope=rememberCoroutineScope()
    var index by rememberSaveable{mutableIntStateOf(selected)}
    val page=index.coerceIn(year.pages.indices)
    val leaf=year.pages[page]
    var format by rememberSaveable{mutableStateOf(ShareShape.STORY)}
    var kind by rememberSaveable{mutableStateOf(ShareSubject.PAGE)}
    val item=if(kind==ShareSubject.AWARD && leaf.percentile==null)ShareSubject.STAMP else kind
    val media=rememberMedia(year.year,dark)
    val photo=media.photo
    val backdrop=media.backdrop
    var light by rememberSaveable{mutableStateOf(dark)}
    var white by rememberSaveable{mutableStateOf(dark)}
    var busy by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf("")}
    var error by remember{mutableStateOf(false)}
    val option=Illustration(page,item,when(item){
        ShareSubject.PAGE->light
        ShareSubject.STAMP->white
        ShareSubject.AWARD->false
    })
    var art by remember(year){mutableStateOf<Drawing?>(null)}
    val ready=art?.takeIf{it.option==option}?.bitmap
    val image=ready?:if(item==ShareSubject.PAGE && !error)plates.lookup(page,light) else null
    val visible=remember(image,item,format,backdrop,photo) {
        image?.let{SharePrint(it,item,format,backdrop,photo)}
    }
    val print=visible.takeIf{ready!=null}
    val place=rememberSaveable(format,backdrop,item,photo,stateSaver=placementSaver){
        mutableStateOf(visible?.initial?:Placement())
    }
    val frame=remember(visible,white,place,option){
        visible?.let { PrintFrame(PreviewKey(option,format,backdrop,photo),it,white,place) }
    }
    LaunchedEffect(place,visible?.aspect) {
        if(visible!=null && place.value==Placement())place.value=visible.initial
    }
    fun fail(message:String){error=true;status=message}
    fun done(message:String){error=false;status=message}
    fun task(problem:String,block:suspend ()->Unit) {
        if(busy)return
        busy=true;status=""
        scope.launch {
            try{block()}catch(e:CancellationException){throw e}
            catch(_:Exception){fail(problem)}catch(_:OutOfMemoryError){fail("Close other apps and try again.")}
            finally{busy=false}
        }
    }
    LaunchedEffect(year,option){
        status=""
        error=false
        if(art?.option==option)return@LaunchedEffect
        try{
            art=withContext(Dispatchers.Default){
                val painter=YearArt(context.applicationContext,earth,year,light,page)
                val bitmap=if(item==ShareSubject.PAGE)painter.render(1080) else painter.cutout(1080,white,item==ShareSubject.AWARD)
                bitmap.prepareToDraw()
                Drawing(option,bitmap)
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){fail("Can’t draw this page. Try another stat.")}
        catch(_:OutOfMemoryError){fail("Not enough memory to render. Try closing other apps.")}
    }
    val choosePhoto=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){uri:Uri?->
        if(uri!=null)task("Choose another photo. This image couldn’t be opened."){
            val picked=withContext(Dispatchers.IO){passportPhoto(context,uri)}
            media.photo=picked;media.backdrop=ShareBackdrop.PHOTO
            if(kind==ShareSubject.PAGE)kind=ShareSubject.STAMP
            white=true
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")){uri->
        val request=media.pending
        media.pending=null
        if(uri!=null && request!=null){
            task("Couldn’t save. Choose a writable folder and try again.") {
                withContext(Dispatchers.IO){
                    requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).buffered().use{request.print.write(it,request.at)}
                }
                done("Saved as PNG")
            }
        }
    }
    fun give(copy:Boolean) {
        print?:return
        val selectedPosition=place.value
        task(if(copy)"Couldn’t copy this image." else "Couldn’t share. Check that a sharing app is available.") {
            val uri=withContext(Dispatchers.IO){print.publish(context.applicationContext,selectedPosition)}
            val name="${year.year} Flight Passport"
            val clip=ClipData.newUri(context.contentResolver,name,uri)
            if(copy){
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                done("Image copied")
            }else {
                val send=Intent(Intent.ACTION_SEND).apply {
                    type="image/png"
                    putExtra(Intent.EXTRA_STREAM,uri)
                    clipData=clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send,name))
            }
        }
    }
    val sheet=rememberModalBottomSheetState(skipPartiallyExpanded=true,confirmValueChange={!busy || it!=SheetValue.Hidden})
    AppBottomSheet(onDismissRequest={if(!busy)close()},modifier=Modifier.statusBarsPadding(),sheetState=sheet,containerColor=Color.White,
        contentColor=shareInk,dragHandle=null) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.986f).padding(bottom=6.dp),
            horizontalAlignment=Alignment.CenterHorizontally) {
            Box(Modifier.padding(top=7.dp).size(39.dp,4.dp).background(shareInk.copy(.19f),CircleShape))
            Row(Modifier.fillMaxWidth().padding(horizontal=7.dp),verticalAlignment=Alignment.CenterVertically) {
                IconButton({close()},enabled=!busy){Icon(Icons.Rounded.Close,"Close sharing")}
                Text("Share ${year.year} Passport",Modifier.weight(1f),fontWeight=FontWeight.SemiBold,
                    fontSize=17.sp,lineHeight=20.sp,color=shareInk,textAlign=TextAlign.Center)
                IconButton({print?.let{place.value=it.initial}},enabled=print!=null && format!=ShareShape.CUTOUT) {
                    Icon(Icons.Rounded.RestartAlt,"Reset placement")
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)){
                val small=maxHeight<510.dp
                // Leave room for all three rows and their touch targets at large
                // text sizes. Only exceptionally short windows need to scroll.
                val previewHeight=(maxHeight-181.dp-21.dp*(LocalDensity.current.fontScale-1f).coerceAtLeast(0f))
                    .coerceIn(153.dp,255.dp)
                val controls: @Composable ()->Unit={
                    val subjects=ShareSubject.entries.filter{it!=ShareSubject.AWARD || leaf.percentile!=null}
                    ShareOptions(subjects.map{it.title to when(it) {
                        ShareSubject.PAGE->Icons.AutoMirrored.Rounded.MenuBook
                        ShareSubject.STAMP->Icons.Rounded.Approval
                        ShareSubject.AWARD->Icons.Rounded.WorkspacePremium
                    }}+if(item==ShareSubject.PAGE)listOf((if(light)"Blacklight" else "Daylight") to Icons.Rounded.FlashlightOn)
                        else if(item==ShareSubject.STAMP)listOf((if(white)"White ink" else "Dark ink") to Icons.Rounded.InvertColors)
                        else emptyList(),item.title){value->
                        val choice=subjects.firstOrNull{it.title==value}
                        if(choice!=null)kind=choice else if(item==ShareSubject.PAGE)light=!light else white=!white
                    }
                    ShareOptions(ShareShape.entries.map{it.title to null},format.title){value->
                        format=ShareShape.entries.first{it.title==value}
                        status=""
                    }
                    if(format!=ShareShape.CUTOUT)ShareOptions(ShareBackdrop.entries.map {
                        it.title to when(it) {
                            ShareBackdrop.DAY->Icons.Rounded.LightMode
                            ShareBackdrop.NIGHT->Icons.Rounded.DarkMode
                            ShareBackdrop.PHOTO->Icons.Rounded.Photo
                        }},backdrop.title){label->
                        val picked=ShareBackdrop.entries.first{it.title==label}
                        if(picked==ShareBackdrop.PHOTO) {
                            try{choosePhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))}
                            catch(_:Exception){fail("Couldn’t open Photos.")}
                        } else {
                            media.backdrop=picked
                            white=picked==ShareBackdrop.NIGHT
                            status=""
                        }
                    }
                }
                Column(Modifier.fillMaxSize().then(if(small)Modifier.verticalScroll(rememberScrollState())else Modifier),
                    horizontalAlignment=Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth().then(if(small)Modifier.height(previewHeight)else Modifier.weight(1f)),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
                        IconButton({index=page-1},enabled=page>0 && !busy){
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft,"Previous stat")
                        }
                        Box(Modifier.weight(1f).fillMaxHeight(),contentAlignment=Alignment.Center) {
                            key(year){SharePreview(frame,error,print!=null)}
                        }
                        IconButton({index=page+1},enabled=page<year.pages.lastIndex && !busy){
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,"Next stat")
                        }
                    }
                    val desc=when {
                        status.isNotBlank()->status
                        format==ShareShape.CUTOUT->"Transparent PNG"
                        else->"Drag to move  ·  Pinch to resize"
                    }
                    Text(desc,Modifier.padding(horizontal=12.dp,vertical=6.dp).semantics{liveRegion=LiveRegionMode.Polite},
                        color=if(status.isNotBlank() && error)Color(0xffb00e32)else shareInk.copy(.72f),
                        fontSize=13.sp,lineHeight=16.sp,textAlign=TextAlign.Center)
                    controls()
                }
            }
            HorizontalDivider(Modifier.padding(top=7.dp),color=shareInk.copy(.11f))
            val enabled=print!=null && !busy
            Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=6.dp),
                horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically){
                @Composable fun Action(text:String,icon:ImageVector,primary:Boolean=false,execute:()->Unit) {
                    val tint=if(primary)Color.White else shareAction
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(17.dp))
                        .background(if(primary)shareAction else Color.Transparent)
                        .clickable(enabled=enabled,role=Role.Button,onClick=execute)
                        .padding(vertical=7.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        Icon(icon,null,tint=tint.copy(if(enabled)1f else .55f),modifier=Modifier.size(23.dp))
                        Text(text,fontSize=14.sp,lineHeight=18.sp,color=tint.copy(if(enabled)1f else .55f),fontWeight=FontWeight.SemiBold)
                    }
                }
                Action("Copy",Icons.Rounded.ContentCopy){give(true)}
                Action("Save",Icons.Rounded.Download){
                    if(print!=null){
                        media.pending=SaveRequest(print,place.value)
                        try{export.launch("Passport-${year.year}-${leaf.kind.name.lowercase()}.png")}
                        catch(_:Exception){media.pending=null;fail("Couldn’t open Files.")}
                    }
                }
                Action("Share",Icons.Rounded.IosShare,true){give(false)}
            }
        }
    }
}
