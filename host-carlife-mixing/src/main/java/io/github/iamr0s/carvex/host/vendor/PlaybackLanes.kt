package io.github.iamr0s.carvex.host.vendor

/** Keep a shared playback lane up while either of its original sources is active. */
internal class PlaybackLanes(private val sharedVoice:Boolean) {
    private val live=BooleanArray(4)
    fun lane(source:Int)=if(sharedVoice && source==3)1 else source
    @Synchronized fun pcm(source:Int):Boolean {
        val was=live[source]
        live[source]=true
        return sharedVoice && source!=2 && !was
    }
    @Synchronized fun state(source:Int,on:Boolean):Boolean {
        live[source]=on
        return if(sharedVoice && source!=2)live[1]||live[3] else on
    }
}
