package io.github.iamr0s.carvex.wallpaper

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Order and units match the BOX OFF enhanced editor's two 18-value profiles. */
internal enum class Knob(val range: IntRange, val initial: Int) {
    EXPOSURE(-200..200,0), HIGHLIGHTS(-100..100,0), SHADOWS(-100..100,0), WARMTH(-100..100,0),
    GAMMA(20..300,100), BRIGHTNESS(-100..100,0), CONTRAST(-100..100,0), SATURATION(-100..100,0),
    EDGE_WIDTH(1..100,20), EDGE_LIGHT(-100..100,25), EDGE_SAT(-100..100,8), EDGE_CURVE(25..500,100),
    MASK_ALPHA(0..50,20), MASK_STRENGTH(0..100,100),
    EDGE_ON(0..1,0), MASK_ON(0..1,0), MASK_GRADIENT(0..1,0), PROTECT(0..1,1)
}

internal class Tone private constructor(private val v: IntArray) {
    operator fun get(k: Knob) = v[k.ordinal]
    fun with(k: Knob, value: Int) = Tone(v.clone().apply { this[k.ordinal] = value.coerceIn(k.range) })
    val active get() = Knob.entries.take(8).any { this[it]!=it.initial } || this[Knob.EDGE_ON]!=0 || this[Knob.MASK_ON]!=0
    fun resetEdge() = Tone(v.clone().apply { for (i in 8..11) this[i]=Knob.entries[i].initial })
    fun widePreset() = Tone(v.clone().apply {
        for (i in 8..17) this[i]=Knob.entries[i].initial
        for (k in listOf(Knob.EDGE_ON,Knob.MASK_ON,Knob.MASK_GRADIENT)) this[k.ordinal]=1
    })
    fun pack() = v.joinToString(",")
    override fun equals(other: Any?) = other is Tone && v.contentEquals(other.v)
    override fun hashCode() = v.contentHashCode()
    companion object {
        val DEFAULT = Tone(Knob.entries.map { it.initial }.toIntArray())
        fun unpack(raw: String?): Tone {
            if(raw==null) return DEFAULT
            val fields=raw.trimEnd(',').split(',')
            if(fields.size!=Knob.entries.size) return DEFAULT
            return Tone(IntArray(fields.size) { i ->
                fields[i].toIntOrNull()?.coerceIn(Knob.entries[i].range) ?: return DEFAULT
            })
        }
    }
}

/** Per-column factors are shared by all scanlines. Positions are relative to the complete live
 * canvas or the exported crop, not the scaled/translated source photograph. */
internal class ToneRows(t:Tone, width:Int) {
    private val exposure=2.0.pow(t[Knob.EXPOSURE]/100.0).toFloat()
    private val red=1f+.18f*t[Knob.WARMTH]/100f
    private val blue=1f-.18f*t[Knob.WARMTH]/100f
    private val highlights=t[Knob.HIGHLIGHTS]/100f
    private val shadows=t[Knob.SHADOWS]/100f
    private val gamma=t[Knob.GAMMA]/100f
    private val brightness=t[Knob.BRIGHTNESS]/100f
    private val contrast=1f+t[Knob.CONTRAST]/100f
    private val saturation=1f+t[Knob.SATURATION]/100f
    private val protect=t[Knob.MASK_ON]!=0 && t[Knob.PROTECT]!=0
    private val mask=FloatArray(width)
    private val edgeLight=FloatArray(width)
    private val edgeSat=FloatArray(width)

    init {
        for(x in 0 until width) {
            val position=x.toFloat()/max(1,width-1)
            val ramp=(position/(t[Knob.EDGE_WIDTH]/100f)).coerceIn(0f,1f)
            val edge=if(t[Knob.EDGE_ON]==0) 0f else (1f-ramp*ramp*(3f-2f*ramp)).pow(t[Knob.EDGE_CURVE]/100f)
            edgeLight[x]=1f+edge*t[Knob.EDGE_LIGHT]/100f
            edgeSat[x]=1f+edge*t[Knob.EDGE_SAT]/100f
            var opacity=t[Knob.MASK_ALPHA]/100f
            if(t[Knob.MASK_GRADIENT]!=0) {
                val delta=if(position<.5f) .04f*(1f-2f*position) else -.05f*(2f*position-1f)
                opacity=(opacity+delta*min(1f,opacity*5f)).coerceIn(0f,.5f)
            }
            mask[x]=if(t[Knob.MASK_ON]==0) 1f else 1f+t[Knob.MASK_STRENGTH]/100f*(1f/(1f-opacity)-1f)
        }
    }

    fun apply(row:IntArray) {
        for(x in row.indices) {
            val pixel=row[x]
            var r=(pixel ushr 16 and 255)/255f
            var g=(pixel ushr 8 and 255)/255f
            var b=(pixel and 255)/255f
            var gain=mask[x]
            val peak=max(r,max(g,b))
            if(protect && gain>1f && peak>.72f/gain) {
                val start=.72f/gain
                val v=((peak-start)/(1f-start)).coerceIn(0f,1f)
                val slope=gain*(1f-start)/.28f
                gain=(.72f+.28f*v*slope/(1f+v*(slope-1f)))/peak
            }
            gain*=exposure
            r*=gain; g*=gain; b*=gain
            if(shadows!=0f || highlights!=0f) {
                val l=luma(r,g,b).coerceIn(0f,1f)
                val lift=shadows*(1f-l)*(1f-l)*l + highlights*l*l*(1f-l)
                r+=lift; g+=lift; b+=lift
            }
            r*=red; b*=blue
            if(gamma!=1f) {
                r=max(0f,r).pow(gamma); g=max(0f,g).pow(gamma); b=max(0f,b).pow(gamma)
            }
            var gray=luma(r,g,b)
            r=((gray+(r-gray)*saturation-.5f)*contrast+.5f+brightness)*edgeLight[x]
            g=((gray+(g-gray)*saturation-.5f)*contrast+.5f+brightness)*edgeLight[x]
            b=((gray+(b-gray)*saturation-.5f)*contrast+.5f+brightness)*edgeLight[x]
            gray=luma(r,g,b)
            row[x]=0xff000000.toInt() or (channel(gray+(r-gray)*edgeSat[x]) shl 16) or
                (channel(gray+(g-gray)*edgeSat[x]) shl 8) or channel(gray+(b-gray)*edgeSat[x])
        }
    }
    private fun luma(r:Float,g:Float,b:Float)=.2126f*r+.7152f*g+.0722f*b
    private fun channel(v:Float)=(v.coerceIn(0f,1f)*255f).roundToInt()
}
