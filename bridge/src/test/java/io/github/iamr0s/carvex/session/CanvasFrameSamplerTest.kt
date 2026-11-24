package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.sessioncore.FrameSample
import org.junit.Assert.*
import org.junit.Test

class CanvasFrameSamplerTest {
    @Test fun staticInputCanHaveCompositorRepeatsAndIndependentCodecOutput() {
        val meter=CanvasFrameSampler()
        val first=meter.sample(10,25,20,12)
        assertEquals(FrameSample(25,null),first.input)
        val next=meter.sample(2_000_000_010,25,22,15)
        assertEquals(FrameSample(25,0.0),next.input)
        assertEquals(FrameSample(22,1.0),next.composed)
        assertEquals(FrameSample(15,1.5),next.encoded)
    }

    @Test fun directSurfaceHasNoInventedInputAndNewEncoderGetsFreshBaseline() {
        val direct=CanvasFrameSampler().sample(300,null,null,3)
        assertNull(direct.input)
        assertNull(direct.composed)
        assertNull(direct.encoded.fps)
        assertEquals(FrameSample(0,null),CanvasFrameSampler().sample(400,0,0,0).input)
    }
}
