package io.github.iamr0s.carvex.carplay.core

/** One accepted MainHigh stream; observed only by the serial heartbeat callback. */
internal class MusicReceiverFeedback(private val connectionId:Long) {
    private var previous:Long?=null
    private var lastState=""
    private var replies=0L

    fun observe(body:ByteArray):String? {
        var sample:Long?=null
        val state=when {
            body.isEmpty()->"empty"
            body.size>64*1024->"oversize"
            else->{
                val streams=try{Plist.dictionary(body)["streams"] as? List<*>}catch(_:Exception){null}
                if(streams==null)"no-stream-list" else {
                    val stream=streams.filterIsInstance<Map<*,*>>().singleOrNull {
                        it["type"]==102L && it["streamConnectionID"]==connectionId
                    }
                    sample=when(val value=stream?.get("sampleTime")){
                        is Long->value.takeIf{it>=0}
                        is Double->value.takeIf{it>=0 && it<9_007_199_254_740_992.0 && it==it.toLong().toDouble()}?.toLong()
                        else->null
                    }
                    val prior=previous
                    when {
                        stream==null->"no-unique-match"
                        sample==null->"no-sample"
                        prior==null->"first"
                        sample>prior->"advancing"
                        sample==prior->"unchanged"
                        else->"backward"
                    }
                }
            }
        }
        previous=sample
        replies++
        val changed=state!=lastState
        lastState=state
        return if(changed||replies%10==0L)
            "Music receiver feedback type=102 state=$state sampleTime=${sample?:"none"} replies=$replies"
        else null
    }
}
