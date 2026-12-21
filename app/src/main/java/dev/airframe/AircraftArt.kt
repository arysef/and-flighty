package dev.airframe

import android.graphics.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.graphics.PathParser
import kotlin.math.min

// Most fins are stripes or purely pictorial. Fins with type must be
// viewed in their original direction. Keep a ranked group facing together.
private val letteredFins=setOf(
    "2T","3J","4N","9K","AB","AI","AK","AL","BD","BT","C6","D7","FJ","FL","HQ","HV",
    "IU","JQ","KL","KQ","LF","LG","LL","LO","MM","MO","NH","NK","P5","PD","SK","SY",
    "TP","TR","U2","VJ","VX","VZ","WG","XN","XP","Y9","Z4"
)

internal val Flight.letteredFin get()=carrier.uppercase() in letteredFins

/** All three placements use the same illustration. Fit both axes, including
 * winglets, nacelles and the highest point of the vertical stabilizer. */
@Composable internal fun AircraftProfile(f:Flight, modifier:Modifier=Modifier,faceRight:Boolean=f.letteredFin) {
    val context=LocalContext.current
    val spec=remember(f.equipment){f.equipment.family()}
    val image=remember(f.carrier,f.airlineName,spec,faceRight) {
        val tail=tailResource(f.carrier)?.let { BitmapFactory.decodeResource(context.resources,it) }
        aircraftPicture(f,tail,spec,faceRight)
    }
    Canvas(modifier.aspectRatio(image.width.toFloat()/image.height).semantics {
        contentDescription="${f.airlineName} ${f.typeName} aircraft illustration"
    }) {
        drawContext.canvas.nativeCanvas.fitAircraft(image,RectF(0f,0f,size.width,size.height))
    }
}

internal fun android.graphics.Canvas.fitAircraft(art:Picture,inset:RectF){
    if(inset.isEmpty || art.height==0 || art.width==0)return
    val scale=min(inset.width()/art.width,inset.height()/art.height)
    val count=save()
    translate(inset.centerX()-art.width*scale*.5f,inset.centerY()-art.height*scale*.5f)
    scale(scale,scale)
    drawPicture(art)
    restoreToCount(count)
}

internal fun aircraftPicture(f:Flight,tail:Bitmap?,shape:AircraftFamily=f.equipment.family(),
                             faceRight:Boolean=f.letteredFin):Picture {
    val image=Picture()
    val canvas=image.beginRecording(1000,shape.height)
    try { SideElevation(canvas,shape,f.carrier,f.airlineName,faceRight).draw(tail) }
    finally { image.endRecording() }
    return image
}

/** Original side elevations. Only the type and operator go into the picture.
 * Neither ticket information nor a registration is engraved into the art. */
private class SideElevation(
    val c:android.graphics.Canvas, val spec:AircraftFamily,
    val carrier:String, val airline:String, val faceRight:Boolean
) {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val depth=spec.depth.toFloat()
    private val pod=spec.nacelle.toFloat()
    private val belly=spec.height-13f-when(spec.mount){
        Power.TWIN,Power.QUAD->pod*.72f
        Power.PROP->depth*.23f
        Power.REAR->0f
    }
    private val roof=belly-depth
    private val tailEnd=roof+.31f*depth
    private val brand=when(carrier) {
        "DL","BA","AS","UA","LH","AF","AC","B6"->0xff112c59
        "AA"->0xff394553
        "WN"->0xff1944bf
        "QF","LX"->0xffc8222c
        "EK"->0xffa87a30
        "KL"->0xff007eb9
        "F9","EI"->0xff167959
        else->0xff1b4877
    }

    private fun color(argb:Long) {
        p.shader=null
        p.style=Paint.Style.FILL
        p.color=argb.toInt()
    }
    private fun gradient(from:Float,to:Float,vararg colors:Long){
        color(0xffffffff)
        p.shader=LinearGradient(0f,from,0f,to,colors.map{it.toInt()}.toIntArray(),null,Shader.TileMode.CLAMP)
    }
    private fun path(source:String):Path{
        val q=PathParser.createPathFromPathData(source)
        c.drawPath(q,p)
        return q
    }
    private fun rect(x:Float,y:Float,w:Float,h:Float,r:Float)=c.drawRoundRect(x,y,x+w,y+h,r,r,p)
    private inline fun layer(body:()->Unit) {
        val count=c.save()
        try {body()} finally {c.restoreToCount(count)}
    }

    fun draw(tail:Bitmap?){
        if(faceRight){
            c.translate(1000f,0f)
            c.scale(-1f,1f)
        }
        fin(tail)
        layer{
            // The fuselage is defined in sections 100 drawing units deep.
            c.translate(0f,roof)
            c.scale(1f,depth/100f)
            body()
            if(!spec.tTail) {
                gradient(13f,57f,0xfff9fcff,0xffc1cbd4,0xff4b5864)
                path("M827 40 L950 10 L986 11 Q989 12 986 14 L906 39 L877 46 Z")
                color(0xa8ffffff)
                path("M841 38 L950 10 L979 11 L932 15 Z")
            }
            if(spec.mount!=Power.PROP)wing()
        }
        when(spec.mount){
            Power.PROP -> propeller()
            Power.REAR -> engine(698f,roof+depth*.24f,pod,2.68f)
            Power.TWIN,Power.QUAD -> {
                if(spec.mount==Power.QUAD)engine(483f,belly-.52f*pod,pod*.89f,2.16f)
                val x=when(spec){
                    AircraftFamily.B777,AircraftFamily.B777_LONG->295f
                    AircraftFamily.B747,AircraftFamily.B748,AircraftFamily.A340,AircraftFamily.A380->274f
                    AircraftFamily.A321,AircraftFamily.A321_NEO->365f
                    else->341f
                }
                engine(x,belly-pod*.29f,pod,if(spec.mount==Power.QUAD)2.28f else 2.12f)
            }
        }
    }

    private fun fin(bitmap:Bitmap?) {
        val w=when {
            spec.tTail->151f
            spec.height>=278->196f
            spec.height<243->157f
            else->179f
        }
        val end=if(spec.tTail)966f else 946f
        val top=if(spec.tTail)21f else 9f
        if(bitmap!=null)layer {
            color(0xffffffff)
            c.translate(end,top)
            c.scale(-1f,1f)
            c.drawBitmap(bitmap,null,RectF(0f,0f,w,tailEnd-top),p)
        } else layer {
            c.translate(end-w,top)
            c.scale(w/180f,(tailEnd-top)/155f)
            color(brand)
            path("M0 155 Q38 120 143 3 Q146 0 150 0 L177 0 Q181 0 179 8 L141 155 Z")
            color(0x64ffffff)
            path("M17 155 L161 24 L68 155 Z")
            color(0x4a07172c)
            path("M132 155 L167 9 L179 7 L141 155 Z")
        }
        if(spec.tTail){
            gradient(9f,30f,0xfff0f5fc,0xffacbbc9,0xff596a7b)
            path("M818 19 L920 10 Q949 8 973 12 L989 15 L984 18 L911 25 L826 24 Z")
        }
    }

    private fun body() {
        val crown=when {
            spec.jumbo -> "M17 60 Q18 41 44 30 L71 19 Q93 -33 144 -37 L304 -37 Q351 -37 384 -13 Q402 0 446 0 "
            spec==AircraftFamily.A380->"M16 61 Q19 46 43 41 Q64 0 145 0 "
            spec.nose==Nose.POINTED->"M16 57 Q21 48 50 35 L74 13 Q94 0 142 0 "
            spec.nose==Nose.ROUND->"M17 59 Q18 45 45 36 Q74 0 139 0 "
            spec.nose==Nose.REGIONAL->"M14 58 Q23 48 57 37 Q95 0 150 0 "
            else->"M15 58 Q23 47 61 32 C88 8 113 0 165 0 "
        }
        val back=if(spec.tTail)
            "L784 0 Q902 1 969 28 Q983 35 966 39 Q892 59 788 92 Q761 100 721 100 "
        else "L737 0 C829 0 912 9 971 28 Q985 33 970 38 L837 81 Q794 100 721 100 "
        val palette=when(carrier) {
            "WN" -> longArrayOf(0xff617aee,0xff2b5ede,0xff224ebf,0xff18388f,0xff142864,0xffaf212e)
            "KL" -> longArrayOf(0xffbcefff,0xff4eb9f2,0xff47b9ed,0xffe8eef6,0xffc1d1d9,0xff8e9daf)
            "AA" -> longArrayOf(0xffbec8d3,0xfff4f6f7,0xffe1e6eb,0xffbec8d0,0xff8594a2,0xff526477)
            else -> longArrayOf(0xffe0e9f2,0xffffffff,0xfffbfbfc,0xffedf0f3,0xffccd5e0,0xff75859b)
        }
        gradient(if(spec.jumbo)-36f else 0f,101f,*palette)
        val hull=path(crown+back+"L159 100 Q88 99 43 85 Q5 72 16 57 Z")
        layer{
            c.clipPath(hull)
            if(carrier in setOf("DL","BA","AS","B6","UA","LH","WN","AC")) {
                color(if(carrier=="WN")0xffe83735 else if(carrier=="UA")0xff8398ad else brand)
                path("M14 69 Q71 89 194 83 L646 83 Q765 83 877 53 L973 20 L990 106 L13 106 Z")
                if(carrier=="WN" || carrier=="UA"){
                    color(if(carrier=="WN")0xffffc72c else 0xff0076d1)
                    path("M37 74 Q140 85 238 79 L653 79 Q785 78 893 47 Q792 90 669 86 L203 86 Q79 85 37 74 Z")
                }
            }
            color(0x67ffffff)
            if(!spec.jumbo)path("M75 21 Q103 8 164 7 L735 8 L177 12 Z")
            color(0x20425c73)
            path("M609 87 Q823 90 978 32 L976 87 L723 111 Z")
            cockpit()
            markings()
        }
    }

    private fun cockpit()=layer {
        val nose=spec.nose
        c.translate(when {
            spec.jumbo->98f
            nose==Nose.POINTED->51f
            nose==Nose.ROUND->48f
            else->64f
        },when {
            spec.jumbo->-22f
            spec==AircraftFamily.A380->30f
            nose==Nose.POINTED->20f
            else->19f
        })
        if(nose==Nose.MASK) {
            color(0xff17232f)
            path("M-8 17 Q5 -6 23 -4 L48 -3 Q60 0 48 19 L-2 21 Z")
        }
        gradient(0f,16f,0xff485763,0xff1e2e3b,0xff14222e)
        path("M-3 16 L14 0 L23 0 L12 16 Z")
        path("M15 16 L26 0 L36 1 L34 16 Z")
        path("M37 16 L39 2 L49 6 L48 16 Z")
        color(0xb1ecf9ff)
        path("M17 13 L26 1 L33 2 L25 4 Z")
    }

    private fun markings() {
        val twoDeck=spec==AircraftFamily.A380
        val word=when(carrier) {
            "AA" -> "American"
            "DL" -> "DELTA"
            "UA" -> "UNITED"
            "AS" -> "Alaska"
            "WN" -> "Southwest"
            "BA" -> "BRITISH AIRWAYS"
            "LH" -> "Lufthansa"
            else -> airline.takeIf{it.length<=21}?:carrier
        }
        val wide=spec.windows>=46
        val wordX=if(carrier=="DL")179f else 149f
        p.typeface=Typeface.create("sans-serif",when(carrier){"AS"->Typeface.BOLD_ITALIC;"AA","BA"->Typeface.NORMAL;else->Typeface.BOLD})
        p.textSize=if(twoDeck)17f else if(wide)22f else 29f
        val maxWord=if(spec.mount==Power.PROP)123f else 187f
        if(p.measureText(word)>maxWord)p.textSize*=maxWord/p.measureText(word)
        val wordEnd=wordX+p.measureText(word)
        val y=when {twoDeck->44f;spec.jumbo->36f;else->42f}
        color(if(carrier=="WN")0xffffffff else brand)
        layer {
            if(faceRight)c.scale(-1f,1f,(wordX+wordEnd)*.5f,y)
            c.drawText(word,wordX,y,p)
        }
        if(carrier=="AA")layer {
            c.translate(wordEnd+3f,y)
            c.scale(p.textSize/30f,p.textSize/30f)
            color(0xffdc2435);path("M0 -24 L11 -24 L19 -11 L10 -11 Z")
            color(0xff008acc);path("M11 -10 L19 -10 L25 0 L17 0 Z")
        }
        if(carrier=="DL"){
            color(0xffd9223c)
            path("M146 42 L159 18 L173 42 L159 34 Z")
            color(0xff9e1a37);path("M146 44 L159 36 L173 44 Z")
        }
        val doors=when {
            spec.mount==Power.PROP->floatArrayOf(125f,751f)
            spec.mount==Power.REAR->floatArrayOf(121f,555f)
            wide->floatArrayOf(122f,329f,508f,666f,773f)
            spec==AircraftFamily.A321 || spec==AircraftFamily.A321_NEO || spec==AircraftFamily.B757->
                floatArrayOf(116f,350f,576f,761f)
            else->floatArrayOf(116f,415f,438f,760f)
        }
        val level=if(twoDeck)58f else 46f
        val windowWidth=when{wide->5.7f;spec.windows<32->9f;else->7.4f}
        val end=if(spec.mount==Power.REAR)670f else 758f
        fun window(x:Float,row:Float){
            color(0xf536485a)
            rect(x,row,windowWidth,if(wide)8f else 11f,windowWidth*.42f)
            color(0x7bddf3ff)
            rect(x+.8f,row+.5f,windowWidth-.9f,2.1f,1f)
        }
        for(i in 0 until spec.windows){
            val x=145f+i*(end-145f)/spec.windows
            if(doors.any{x>it-windowWidth-2f && x<it+17f})continue
            if(carrier!="AA" || x<wordEnd || x>wordEnd+30f || twoDeck)window(x,level)
            if(twoDeck && x>=172f)window(x,16f)
            if(spec.jumbo && x in 168f..306f)window(x,-19f)
        }
        for(x in doors){
            val upper=if(twoDeck)49f else 22f
            color(0xff8793a0);p.style=Paint.Style.STROKE;p.strokeWidth=1.1f
            rect(x,upper,14f,if(twoDeck)30f else 54f,3.8f)
            color(0xff4c6077);rect(x+4.5f,level,5f,7f,1.6f)
            color(0xffca4b54);rect(x+8f,level+10f,4f,1.4f,.5f)
        }
        color(0x7994a2ad)
        p.style=Paint.Style.STROKE;p.strokeWidth=1f
        for(x in listOf(160f,621f,693f))rect(x,72f,37f,16f,2.5f)
    }

    private fun wing()=layer {
        if(spec.mount==Power.REAR) {
            c.translate(102f,6f)
            c.scale(.91f,.91f)
        }
        gradient(13f,102f,0xfff3f8ff,0xffacb8c4,0xffedf2f6,0xff7d8d9b,0xff4b5863)
        if(spec.wing==WingTip.CURVED || spec.wing==WingTip.RAKED) {
            path("M355 84 C486 75 637 37 746 -2 L795 -9 Q698 36 590 86 L530 95 L423 94 Z")
            color(0xa8ffffff)
            path("M391 82 Q625 42 746 -2 L783 -6 Q622 53 391 82 Z")
            color(0xff6f7b86)
            path("M434 90 Q572 74 738 14 L594 84 L524 94 Z")
        } else {
            path("M356 84 L527 68 L733 17 L760 18 L616 78 L521 96 L416 95 Z")
            color(0xff727e89)
            path("M452 87 L706 38 L612 77 L511 95 Z")
            color(0xffeff4fc)
            path("M430 79 L727 18 L745 18 L580 61 Z")
        }
        color(0xff42505e)
        path("M546 88 L572 85 L565 94 L546 95 Z")
        path("M597 79 L622 75 L614 85 L596 86 Z")
        color(brand)
        when(spec.wing){
            WingTip.SWEPT->path("M717 22 Q735 17 745 -8 L764 -46 L774 -47 L763 12 Q759 24 728 30 Z")
            WingTip.FENCE->path("M727 21 L748 -3 L758 -4 L755 16 L752 35 L739 25 Z")
            WingTip.SPLIT->path("M716 22 L739 3 L769 -38 L783 -39 L755 14 L766 47 L752 43 L737 26 Z")
            WingTip.CURVED->if(spec==AircraftFamily.A350 || spec==AircraftFamily.B787)
                path("M717 10 Q786 -18 815 -47 Q809 -31 787 -13 L748 4 Z")
                else path("M736 5 Q772 -5 788 -31 L807 -56 L818 -56 L798 -13 Q788 0 751 9 Z")
            WingTip.RAKED->{
                color(0xffc3d0db)
                path("M698 17 L780 -7 L829 -12 L788 -2 Z")
            }
            WingTip.STRAIGHT->Unit
        }
    }

    private fun engine(x:Float,y:Float,h:Float,ratio:Float)=layer {
        c.translate(x,y)
        c.scale(h*ratio/128f,h/54f)
        val flat=spec==AircraftFamily.B737 || spec==AircraftFamily.B737_SHORT || spec==AircraftFamily.B737_LONG
        val engine=when(carrier){
            "DL","BA","AS","B6","UA","AF"->brand
            "AA"->0xffa8b2be
            "WN"->0xffe82c35
            "KL"->0xff32b6fd
            else->0xffd8e0ea
        }
        if(spec.mount!=Power.REAR) {
            gradient(-8f,30f,0xff657784,0xffefeff4,0xff5f6f7d)
            path("M40 7 L109 -13 L150 -5 L96 28 L61 26 Z")
        }
        gradient(9f,50f,0xff59646e,0xff323c46,0xff171f28)
        path("M78 9 L114 16 L116 36 L86 42 L72 41 Z")
        color(0xff434e58)
        path("M108 20 L128 26 L113 30 Z")
        gradient(0f,54f,0xffacb8c2,0xff6d7e8e,0xff3f4b59)
        val cowling=when {
            flat->"M0 8 Q4 -1 23 1 L67 3 Q88 6 94 15 L91 37 Q81 46 64 47 L11 46 Q0 46 0 8 Z"
            spec.chevrons->"M0 9 Q5 0 22 0 L86 5 L93 8 L86 13 L95 17 L86 22 L94 26 L86 31 L93 35 L84 39 L90 43 Q75 53 61 53 L11 51 Q0 49 0 9 Z"
            else->"M0 8 Q6 -1 22 0 L70 3 Q88 5 95 16 L91 40 Q81 52 63 53 L9 51 Q-2 50 0 8 Z"
        }
        val casing=path(cowling)
        layer {
            c.clipPath(casing)
            color(engine)
            c.drawRect(10f,-2f,100f,55f,p)
            gradient(2f,53f,0x6699bace,0x77ffffff,0x18ffffff,0x400a1c2b,0xa3000c1a)
            c.drawRect(10f,-2f,100f,55f,p)
            color(0x6642515f)
            p.strokeWidth=.9f
            c.drawLine(70f,2f,68f,53f,p)
            color(0x89ffffff)
            rect(18f,10f,44f,1.4f,.6f)
        }
        gradient(1f,52f,0xffa5acb4,0xffeef4fd,0xffa9adb3,0xff62686c)
        val bottom=if(flat)46f else 51f
        c.drawOval(0f,1f,15f,bottom,p)
        color(0xff1f2932)
        c.drawOval(1f,5f,10f,bottom-3f,p)
        color(0xff828d96)
        c.drawOval(4f,24f,8f,29f,p)
    }

    private fun propeller()=layer {
        c.translate(0f,roof)
        c.scale(1f,depth/100f)
        gradient(-20f,32f,0xfff7fbff,0xffbccbd7,0xff657788)
        path("M307 15 L422 -6 L690 -13 L722 -9 L437 22 L327 26 Z")
        color(brand)
        path("M650 -12 L710 -14 L722 -9 L658 -4 Z")
        gradient(-2f,57f,0xff97adbf,0xfffcfdff,0xff9cabb9,0xff465260)
        path("M315 29 Q326 12 348 7 L413 1 L520 0 L446 21 L396 44 Q364 56 318 48 Z")
        color(0xff263544)
        path("M386 32 L438 25 L432 35 L389 41 Z")
        color(0x3b192e40)
        c.drawOval(294f,-37f,326f,113f,p)
        color(0xe5263544)
        path("M306 35 Q293 -8 310 -38 L314 -38 L314 33 L319 43 Q324 83 308 113 L304 113 L306 48 Z")
        color(0xffe4b849)
        rect(307f,-37f,7f,9f,1f)
        rect(304f,103f,7f,9f,1f)
        gradient(26f,49f,0xff8794a0,0xff1d2934,0xff0e1a2b)
        path("M283 36 L302 25 L325 25 L325 48 L302 48 L283 40 Z")
    }
}
