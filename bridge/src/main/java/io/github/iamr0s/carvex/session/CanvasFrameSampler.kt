package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.sessioncore.CanvasFrames
import io.github.iamr0s.carvex.sessioncore.FrameSample

/** One sampler per encoder, read on the metrics timer. A first sample has totals but no rate yet. */
internal class CanvasFrameSampler {
    private var previous:CanvasFrames?=null
    private var previousTime:Long?=null

    fun sample(now:Long, input:Long?, composed:Long?, encoded:Long):CanvasFrames {
        val elapsed=previousTime?.let{now-it}?.takeIf{it>0}
        fun reading(count:Long, prior:FrameSample?)=FrameSample(count,
            if(elapsed!=null && prior!=null)(count-prior.count)*1_000_000_000.0/elapsed else null)
        val result=CanvasFrames(input?.let{reading(it,previous?.input)},composed?.let{reading(it,previous?.composed)},
            reading(encoded,previous?.encoded))
        previous=result
        previousTime=now
        return result
    }
}
