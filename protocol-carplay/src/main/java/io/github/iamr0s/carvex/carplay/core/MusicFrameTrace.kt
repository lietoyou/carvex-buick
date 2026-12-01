package io.github.iamr0s.carvex.carplay.core

/** Local journal context only. Never serialized into an iAP message. */
data class MusicFrameTrace(val item:Long?,val action:String,val titleRole:String,val titleRef:Long?=null) {
    internal fun label()="item=${item?:"-"} action=$action"

    /** Inspect the encoded groups after subscription filtering, not the pre-filter Track. */
    internal fun wire(fields:List<Pair<Int,ByteArray>>):String {
        val keys=mutableListOf<String>()
        var role="absent"
        var art="-"
        var persistent=false
        var queue="-"
        var elapsed="-"
        var status="-"
        for((group,bytes) in fields)for((id,value) in IapWire.parseFieldList(bytes).ordered){
            keys+="$group:${id.toString(16)}"
            when(group to id){
                0 to 0->persistent=true
                0 to 1->role=if(value.size==1 && value[0]==0.toByte())"empty" else titleRole
                0 to 0x1a->art=(value.single().toInt() and 255).toString()
                1 to 0->status=(value.single().toInt() and 255).toString()
                1 to 1->elapsed=unsigned(value).toString()
                1 to 2->queue=unsigned(value).toString()
            }
        }
        val ref=titleRef.takeUnless{role=="absent" || role=="empty"}
        return "${label()} fields=${keys.joinToString(",")} title=$role persistentId=$persistent queue=$queue elapsedMs=$elapsed status=$status file=$art titleRef=${ref?:"-"}"
    }

    private fun unsigned(bytes:ByteArray)=bytes.fold(0L){n,b->(n shl 8) or (b.toLong() and 255)}
    companion object {
        internal val untagged=MusicFrameTrace(null,"unattributed","unknown")
    }
}
