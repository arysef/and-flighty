package dev.airframe

import android.app.ActivityManager
import android.content.Context
import android.graphics.*
import android.os.Build
import androidx.annotation.RequiresApi

internal class PlanetTextures(val day: Bitmap, val night: Bitmap, val geography:Bitmap) {
    // An unused surface owns no render node yet. Transfer it once, never
    // share mutable camera uniforms between overlapping detail and home maps.
    private val spare=java.util.concurrent.atomic.AtomicReference<CompiledPlanet?>()

    @RequiresApi(33)
    fun takeSurface()=spare.getAndSet(null)

    @RequiresApi(33)
    fun prepareSurface(){
        if(spare.get()!=null)return
        val ready=runCatching { CompiledPlanet(PlanetShader(this)) }.getOrNull()?:return
        spare.compareAndSet(null,ready)
    }

    companion object {
        // Longitude and latitude match the day/night textures. The red channel
        // marks land, green carries country borders and blue carries regions.
        private fun geography(earth:Earth,width:Int):Bitmap {
            val bitmap=Bitmap.createBitmap(width,width/2,Bitmap.Config.ARGB_8888)
            val canvas=Canvas(bitmap)
            canvas.drawColor(Color.BLACK)
            val land=Land(earth)
            val p=Paint(Paint.ANTI_ALIAS_FLAG)
            canvas.translate(width*.5f,width*.25f)
            canvas.scale(width/360f,-width/360f)
            land.layers[0].fillType=Path.FillType.EVEN_ODD
            p.color=Color.RED
            canvas.drawPath(land.layers[0],p)
            p.color=Color.BLACK
            canvas.drawPath(land.layers[1],p)
            p.style=Paint.Style.STROKE
            p.color=Color.MAGENTA
            p.strokeWidth=208f/width
            canvas.drawPath(land.layers[3],p)
            p.color=Color.YELLOW
            p.strokeWidth=350f/width
            canvas.drawPath(land.layers[2],p)
            bitmap.prepareToDraw()
            return bitmap
        }
        fun load(context: Context,earth:Earth): PlanetTextures? {
            if (Build.VERSION.SDK_INT < 33) return null
            return runCatching {
                val manager = context.getSystemService(ActivityManager::class.java)
                val small = manager.isLowRamDevice || manager.memoryClass < 196
                fun read(name: String) = context.assets.open("map-$name.jpg").use {
                    BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply {
                        inPreferredConfig = Bitmap.Config.RGB_565
                        inSampleSize = if(small) 2 else 1
                        inScaled = false
                    })!!.apply { prepareToDraw() }
                }
                PlanetTextures(read("day"),read("night"),geography(earth,if(small)1024 else 2048)).apply {
                    prepareSurface()
                }
            }.getOrNull()
        }
    }
}

@RequiresApi(33)
internal class PlanetShader(tex: PlanetTextures,weather:WeatherLayer?=null) {
    private val rain=weather?.tiles.orEmpty()
    private val uniforms=rain.indices.joinToString("\n"){
        "uniform shader rain$it; uniform float4 region$it; uniform float2 bounds$it;"
    }
    private val applyRain=rain.indices.joinToString("\n"){i->
        """
        {
            float2 pixel = (st - region$i.xy)*region$i.zw;
            if (pixel.x >= 0.0 && pixel.y >= 0.0 && pixel.x < bounds$i.x && pixel.y < bounds$i.y) {
                half4 weather = rain$i.eval(pixel);
                color = weather.rgb + color*(half(1.0)-weather.a);
            }
        }
        """.trimIndent()
    }
    private val program = RuntimeShader("""
        $uniforms
        uniform shader daytime;
        uniform shader nighttime;
        uniform shader geography;
        uniform shader closeDay;
        uniform shader satellite;
        uniform float4 tileArea;
        uniform float2 tileSize;
        uniform float tileWeight;
        uniform float4 closeArea;
        uniform float2 closeSize;
        uniform float closeStrength;
        uniform float2 mapSize;
        uniform float2 sizePx;
        uniform float3 sphere;
        uniform float3 rightSide;
        uniform float3 topSide;
        uniform float3 frontSide;
        uniform float3 sun;
        uniform float3 lighting;
        half4 main(float2 at) {
            float2 uv = (at - sphere.xy) / float2(sphere.z,-sphere.z);
            float d = dot(uv,uv);
            // Signed distance in physical pixels near the limb. Subpixel
            // coverage keeps the edge still as the radius changes under a thumb.
            float edge = (d-1.0) * sphere.z * .5;
            float3 rim = uv.x*rightSide + uv.y*topSide;
            if (edge > .55) {
                float side = mix(smoothstep(-.19,.23,dot(rim,sun)),lighting.x,lighting.y);
                float veil = exp(-62.*(d-1.0))*(.064+.22*side);
                float ice = exp(-edge*1.25)*(.15+.55*side);
                return half4(half3(.22,.43,.81)*half(veil)+half3(.68,.86,1.)*half(ice),half(veil+ice));
            }
            float depth = sqrt(max(0.0,1.0-d));
            float3 p = rim + depth*frontSide;
            float2 st = float2(0.5 + atan(p.x,p.z)*0.159154943,
                               0.5 - asin(clamp(p.y,-1.0,1.0))*0.318309886);
            half3 a = daytime.eval(sizePx*st).rgb;
            if (closeStrength > 0.) {
                // Longitude wraps at the dateline. Latitude must never wrap.
                float2 delta = st - closeArea.xy;
                delta.x = fract(delta.x + .5) - .5;
                float2 local = delta * closeArea.zw;
                float edgeWeight = 1. - smoothstep(.395,.497,max(abs(local.x),abs(local.y)));
                if (edgeWeight > 0.) {
                    half3 detail = closeDay.eval(closeSize*(local+.5)).rgb;
                    a = mix(a, detail, half(edgeWeight*closeStrength));
                }
            }
            half3 b = nighttime.eval(sizePx*st).rgb;
            float incidence = dot(sun,p);
            float daylight = smoothstep(-0.19,0.23,incidence);
            float lit = mix(daylight,lighting.x,lighting.y);
            half lum = dot(a,half3(0.26,0.59,0.15));
            half lights = max(half(0.0),b.r-b.b*half(0.65));
            half3 geo = geography.eval(mapSize * st).rgb;
            // Preserve mountain detail under the lights without a blue cast in dark areas.
            half3 ground = b*half3(0.71,0.72,0.74) + lum*half3(0.180,0.168,0.209)
                         + half3(0.050,0.045,0.062) + lights*half3(1.16,1.13,0.24);
            // The light map is uniform offshore. Carry the bathymetry into
            // the night palette so a zoom over open water still has texture.
            // Cap shallow colors to avoid bright seams at small islands.
            half shelf = min(half(.42),a.b*half(.68)+lum*half(.32));
            // Wide views keep a quiet, near-black sea under the city lights.
            // Reveal more depth as the user closes in on the coastline.
            half3 wideSea = half3(.066,.075,.09) + shelf*half3(.078,.085,.087);
            half3 nearSea = half3(.047,.078,.116) + shelf*half3(.105,.218,.286);
            half3 sea = mix(wideSea,nearSea,half(lighting.z));
            half3 night = mix(sea,ground,max(geo.r,clamp(lights*half(8.),half(0.),half(1.))));
            half3 day = mix(a,half3(lum),half(0.16))*half(1.10) + half3(0.014,0.051,0.098);
            day *= half(0.76 + 0.24*max(lighting.y,incidence));
            // A broad, subdued ocean reflection follows the sun across
            // longitudes. It stays off the land and out of the night lights.
            float bounce = 2.0*incidence*depth-dot(sun,frontSide);
            float glitter = smoothstep(.77,1.,bounce)*smoothstep(.08,.69,incidence);
            half3 ocean = day*half3(.76,.72,.72)+half3(.096,.158,.124)
                        + half3(.15,.155,.145)*half(glitter);
            day = mix(ocean,day*half(1.035)+half3(.041,.046,.02),geo.r);
            half3 color = mix(night,day,half(lit));
            // Twilight belongs to the moving day/night boundary. Forced day
            // or night has no terminator, even close to the horizon.
            color += half3(.125,.059,.016)*half(4.0*lit*(1.0-lit));
            // At aircraft scale the map is a daylight reference, even at
            // night. Project latitude into the same grid used by the preview.
            if (tileWeight>0. && abs(p.y)<.99627) {
                float mercatorY = log((1.+p.y)/(1.-p.y))*.07957747155;
                float2 local = float2(fract(st.x-tileArea.x+.5)-.5, tileArea.y-mercatorY)*tileArea.zw;
                if (max(abs(local.x),abs(local.y))<.5) {
                    half4 tile = satellite.eval((local+.5)*tileSize);
                    color = color*(half(1.)-half(tileWeight)*tile.a)+tile.rgb*half(tileWeight);
                }
            }
            $applyRain
            color = mix(color,half3(.48,.19,.39),geo.g*half(.20));
            color = mix(color,half3(.43,.48,.68),geo.b*half(.13));
            // Shorter wavelengths scatter farther inward. Keep a narrow
            // white-blue cap on the sunlit limb, a quiet indigo edge at night.
            float grazing = 1.-depth;
            float haze = grazing*grazing;
            float cap = haze*haze;
            cap = cap*cap;
            color *= half(.76 + .24*smoothstep(.0,.75,depth));
            color = mix(color,half3(.46,.64,.83),half(haze*(.081+.69*lit)));
            color = mix(color,half3(.84,.94,1.),half(cap*(.115+.77*lit)));
            half alpha = half(1.-smoothstep(-.55,.55,edge)*(.90-.37*lit));
            return half4(color*alpha,alpha);
        }
    """.trimIndent())
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val initial=BitmapShader(tex.day,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP)
    private var patch:SatellitePatch?=null
    private fun satellite(image:SatellitePatch?,amount:Float) {
        if(patch!==image) {
            if(image==null)program.setInputShader("satellite",initial)
            else {
                val a=image.area
                val b=image.pixels
                program.setInputShader("satellite",BitmapShader(b,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP)
                    .apply{setFilterMode(BitmapShader.FILTER_MODE_LINEAR)})
                program.setFloatUniform("tileArea",(.5+a.center.x/WORLD_M).toFloat(),(a.center.y/WORLD_M).toFloat(),
                    (WORLD_M/a.width).toFloat(),(WORLD_M/a.height).toFloat())
                program.setFloatUniform("tileSize",b.width.toFloat(),b.height.toFloat())
            }
            patch=image
        }
        program.setFloatUniform("tileWeight",amount)
    }
    private var active:GlobeDetail?=null
    private var sharpness=0f
    private fun detail(image:GlobeDetail?,strength:Float) {
        if(active!==image){
            if(image==null)program.setInputShader("closeDay",initial)
            else {
                val area=image.window
                val pixels=image.pixels
                program.setInputShader("closeDay",BitmapShader(pixels,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP)
                    .apply{setFilterMode(BitmapShader.FILTER_MODE_LINEAR)})
                program.setFloatUniform("closeSize",pixels.width.toFloat(),pixels.height.toFloat())
                program.setFloatUniform("closeArea",area.x,area.y,
                    144f/area.level.across,72f/area.level.down)
            }
            active=image
        }
        if(sharpness!=strength){
            program.setFloatUniform("closeStrength",strength)
            sharpness=strength
        }
    }
    init {
        fun shader(b: Bitmap) = BitmapShader(b,Shader.TileMode.REPEAT,Shader.TileMode.CLAMP).apply {
            setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        }
        program.setInputShader("satellite",initial)
        program.setFloatUniform("tileArea",0f,0f,1f,1f)
        program.setFloatUniform("tileSize",1f,1f)
        program.setFloatUniform("tileWeight",0f)
        program.setInputShader("closeDay",initial)
        program.setFloatUniform("closeSize",1f,1f)
        program.setFloatUniform("closeArea",0f,0f,1f,1f)
        program.setFloatUniform("closeStrength",0f)
        program.setInputShader("daytime", shader(tex.day))
        program.setInputShader("nighttime", shader(tex.night))
        program.setInputShader("geography",shader(tex.geography))
        program.setFloatUniform("mapSize",tex.geography.width.toFloat(),tex.geography.height.toFloat())
        program.setFloatUniform("sizePx",tex.day.width.toFloat(),tex.day.height.toFloat())
        rain.forEachIndexed {i,tile->
            val grid=tile.grid
            val pixels=tile.pixels
            program.setInputShader("rain$i",BitmapShader(pixels,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP)
                .apply{setFilterMode(BitmapShader.FILTER_MODE_LINEAR)})
            program.setFloatUniform("bounds$i",pixels.width.toFloat(),pixels.height.toFloat())
            program.setFloatUniform("region$i",((grid.west+180)/360).toFloat(),((90-grid.north)/180).toFloat(),
                (pixels.width*360/grid.width).toFloat(),(pixels.height*180/grid.height).toFloat())
        }
        paint.shader=program
    }

    private val surface by lazy {
        RenderNode("Globe imagery").apply { setUseCompositingLayer(true,null) }
    }

    private data class Frame(val x:Float,val y:Float,val r:Float,val focus:Point,
        val sun:Vector3,val style:String,val width:Float,val height:Float)
    private var rendered:Frame?=null

    fun render(c: Canvas, x: Float, y: Float, r: Float, basis: Basis, light: Vector3,
               style:String, divisor:Int, width:Float, height:Float, stationary:Boolean,
               terrain:GlobeDetailState?=null,satelliteImage:SatellitePatch?=null,satelliteAlpha:Float=0f) {
        // Route strokes and place names change while the camera is stationary.
        // Reuse one composited ground layer across those frames and Home tabs.
        val zoom=globeZoom(r,width,height)
        val weight=terrain?.opacity(zoom)?:0f
        detail(if(weight>0f)terrain?.image else null,weight)
        if(satelliteAlpha>0f || patch!=null)satellite(satelliteImage.takeIf{satelliteAlpha>0f},satelliteAlpha)
        val key=if(stationary && divisor==1 && weight==0f && satelliteAlpha==0f)Frame(x,y,r,basis.center,light,style,width,height) else null
        if(key!=null && key==rendered && surface.hasDisplayList()) {
            c.drawRenderNode(surface)
            return
        }
        rendered=null
        program.setFloatUniform("sphere",x/divisor,y/divisor,r/divisor)
        program.setFloatUniform("rightSide",basis.right.floats())
        program.setFloatUniform("topSide",basis.up.floats())
        program.setFloatUniform("frontSide",basis.forward.floats())
        program.setFloatUniform("sun",light.floats())
        // Night lights resolve entire cities at globe scale. Fade to the
        // daylight relief before a city becomes one large blurred light.
        val daylight=if(style=="Night")0f else mapFade((zoom-7f)/15f)
        program.setFloatUniform("lighting", if(style=="Night") 0f else 1f,
            if (style=="Day" || style=="Night") 1f else daylight,
            mapFade((zoom-.86f)/1.24f))
        if(divisor==1 && key==null) {
            c.drawCircle(x,y,r*1.061f,paint)
            return
        }
        val scale=divisor.toFloat()
        surface.setPosition(0,0,kotlin.math.ceil(width/scale).toInt(),kotlin.math.ceil(height/scale).toInt())
        val layer=surface.beginRecording()
        try {
            layer.drawCircle(x/scale,y/scale,r*1.061f/scale,paint)
        } finally { surface.endRecording() }
        rendered=key
        val count=c.save()
        c.scale(scale,scale)
        c.drawRenderNode(surface)
        c.restoreToCount(count)
    }
}

@RequiresApi(33)
internal class CompiledPlanet(val shader:PlanetShader?=null,val unavailable:Boolean=false)

/** Home tabs have one map camera. Reuse its render surface without recompiling
 * when a tab leaves composition. Detail overlays own independent render nodes. */
@RequiresApi(33)
internal class HomePlanets {
    private var source:PlanetTextures?=null
    private var ready=mutableMapOf<WeatherLayer?,CompiledPlanet>()
    fun surfaces(tex:PlanetTextures?):MutableMap<WeatherLayer?,CompiledPlanet>{
        if(source!==tex) {
            source=tex
            ready=mutableMapOf()
        }
        return ready
    }
}

/** Shader assembly and compilation can cost several frames on a new GPU. Continue displaying
 * the old frame while a new radar product is prepared, with no device work on the click path. */
@RequiresApi(33)
@androidx.compose.runtime.Composable
internal fun rememberPlanet(tex:PlanetTextures?,layer:WeatherLayer?,home:HomePlanets?=null):CompiledPlanet {
    // produceState keeps its initial value across key changes. Key the whole
    // surface so the frame that receives textures already has an Earth.
    return androidx.compose.runtime.key(tex,home) {
        val shaders=androidx.compose.runtime.remember{
            val set=home?.surfaces(tex)?:mutableMapOf<WeatherLayer?,CompiledPlanet>()
            if(set[null]==null)tex?.takeSurface()?.let{set[null]=it}
            set
        }
        val state=androidx.compose.runtime.produceState(shaders[layer]?:shaders[null]?:CompiledPlanet(),layer){
            if(tex==null)return@produceState
            val current=shaders[layer]
            if(current!=null)value=current
            else {
                shaders[null]?.let{value=it}
                val loaded=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default){
                    runCatching{CompiledPlanet(PlanetShader(tex,layer))}.getOrElse{CompiledPlanet(unavailable=true)}
                }
                shaders.keys.removeAll{it!=null}
                shaders[layer]=loaded
                value=loaded
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default){tex.prepareSurface()}
        }
        state.value
    }
}
