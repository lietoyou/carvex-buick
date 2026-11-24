package io.github.iamr0s.carvex.session

import android.media.MediaCodecInfo.CodecProfileLevel as PL
import android.media.MediaCodecInfo.EncoderCapabilities as EC
import org.junit.Assert.*
import org.junit.Test

class AvcOptionsTest {
    private val base=PL.AVCProfileBaseline
    private val high=PL.AVCProfileHigh
    private val low=PL.AVCLevel31
    private val fullHd=PL.AVCLevel4
    private val max=PL.AVCLevel51
    private val modes=listOf(EC.BITRATE_MODE_VBR,EC.BITRATE_MODE_CBR)
    private val reported=listOf(base to low,high to max)
    private fun select(prefs:AvcOptions,host:AvcOptions=AvcOptions.automatic)=
        prefs.preferredFor(host,reported,modes::contains){_,level->level>=fullHd}

    @Test fun autoAddsNoKeysAndExplicitHostFieldsWin(){
        assertNull(select(AvcOptions.automatic))
        val host=AvcOptions(high,fullHd,EC.BITRATE_MODE_CBR)
        assertNull(select(AvcOptions(base,low,EC.BITRATE_MODE_VBR),host))
        assertEquals(host,select(AvcOptions(base,fullHd,EC.BITRATE_MODE_VBR),host.copy(level=null)))
    }

    @Test fun partialSelectionFindsCompatiblePairOnOneEncoder(){
        assertEquals(AvcOptions(high,fullHd),select(AvcOptions(profile=high)))
        assertEquals(AvcOptions(high,fullHd),select(AvcOptions(level=fullHd)))
        assertNull(select(AvcOptions(base,fullHd))) // High's maximum cannot be used by Baseline.
        assertNull(select(AvcOptions(high,low))) // Listed by encoder, too low for this canvas.
        assertNull(select(AvcOptions(level=PL.AVCLevel52)))
        assertNull(select(AvcOptions(profile=PL.AVCProfileMain)))
    }

    @Test fun bitrateModeAloneDoesNotPinProfileOrLevel(){
        val vbr=AvcOptions(mode=EC.BITRATE_MODE_VBR)
        assertEquals(vbr,select(vbr))
        assertNull(vbr.preferredFor(AvcOptions.automatic,reported,{false}){_,_->true})
        assertEquals(vbr.copy(profile=high),select(vbr,AvcOptions(profile=high)))
    }
}
