package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.TouchSample

/** Local composition geometry; the receiver still owns its HID coordinate space. */
data class CastViewport(val width:Int=3082,val height:Int=814,val inputWidth:Int=2400,
    val inputHeight:Int=720,val left:Int=340,val top:Int=94) {
    init {
        require(listOf(width,height,inputWidth,inputHeight).all { it in 128..8192 && it%2==0 })
        require(inputWidth<=width && inputHeight<=height)
        require(left in 0..width-inputWidth && top in 0..height-inputHeight && left%2==0 && top%2==0)
    }
    val bottom get()=height-top-inputHeight

    fun map(sample:TouchSample,receiverWidth:Int,receiverHeight:Int):TouchSample? {
        fun axis(value:Float,receiver:Int,canvas:Int,offset:Int):Float =
            if(receiver==canvas)value-offset else value/(receiver-1)*(canvas-1)-offset
        val x=axis(sample.x,receiverWidth,width,left)
        val y=axis(sample.y,receiverHeight,height,top)
        if(!(x>=0 && x<inputWidth && y>=0 && y<inputHeight))return null
        return sample.copy(x=x.coerceAtMost(inputWidth-1f),y=y.coerceAtMost(inputHeight-1f))
    }
}
