package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.TouchSample
import io.github.iamr0s.carvex.sessioncore.CursorSpace

data class CanvasSize(val width:Int,val height:Int) {
    init { require(width>1 && height>1) }
    fun fits(inner:CanvasSize,x:Int,y:Int)=x in 0..width-inner.width && y in 0..height-inner.height
}

/** Null dimensions follow the selected /info display, independently of the other layer. */
data class CanvasLayout(val canvas:CanvasSize?=null,val content:CanvasSize?=null,val left:Int=0,val bottom:Int=0) {
    init {
        require(left>=0 && bottom>=0)
        require(canvas==null || (left<canvas.width && bottom<canvas.height))
        require(canvas==null || content==null || canvas.fits(content,left,bottom))
        require(canvas!=null || content!=null || (left==0 && bottom==0))
    }

    fun resolve(receiver:CanvasSize,supportsCanvas:(CanvasSize)->Boolean,onFallback:(String)->Unit):CastViewport {
        val outer=canvas?:receiver
        val inner=content?:receiver
        val reason=when {
            !outer.fits(inner,left,bottom)->"CarWith rectangle outside canvas"
            outer!=receiver && !supportsCanvas(outer)->"AVC encoder does not support canvas"
            else->return CastViewport(outer.width,outer.height,inner.width,inner.height,left,bottom)
        }
        onFallback(reason)
        return CastViewport(receiver.width,receiver.height,receiver.width,receiver.height,0,0)
    }
}

/** GL uses (left,bottom); Android touch coordinates start at the top left. */
data class CastViewport(val width:Int,val height:Int,val inputWidth:Int,val inputHeight:Int,val left:Int,val bottom:Int) {
    init { require(CanvasSize(width,height).fits(CanvasSize(inputWidth,inputHeight),left,bottom)) }
    val fullCanvas get()=width==inputWidth && height==inputHeight
    private val top get()=height-bottom-inputHeight

    fun cursorSpace(receiverWidth:Int,receiverHeight:Int)=CursorSpace(
        (inputWidth-1f)*(receiverWidth-1)/(width-1), (inputHeight-1f)*(receiverHeight-1)/(height-1))

    fun map(sample:TouchSample,receiverWidth:Int,receiverHeight:Int):TouchSample? {
        fun axis(value:Float,receiver:Int,canvas:Int,offset:Int):Float =
            if(receiver==canvas)value-offset else value/(receiver-1)*(canvas-1)-offset
        val x=axis(sample.x,receiverWidth,width,left)
        val y=axis(sample.y,receiverHeight,height,top)
        if(!(x>=0 && x<inputWidth && y>=0 && y<inputHeight))return null
        return sample.copy(x=x.coerceAtMost(inputWidth-1f),y=y.coerceAtMost(inputHeight-1f))
    }
}
