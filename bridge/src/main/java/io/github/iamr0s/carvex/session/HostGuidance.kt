package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.NavigationGuidance as Nav
import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate

/** Binder only publishes snapshots. One session worker serializes all wire writes. */
internal class HostGuidance(private val changed:()->Unit={}) {
    private data class Fix(val next:Int?,val turn:Int,val road:String?)
    private data class Snapshot(val fix:Fix?,val generation:Long,val totals:RouteTotals?=null,val enabled:Boolean=true)
    @Volatile private var snapshot=Snapshot(null,0)
    private var ended=false
    private var subscription:List<Int>?=null
    private val routes=mutableMapOf<Int,Snapshot>()
    private val maneuvers=mutableMapOf<Int,Snapshot>()
    val active:Boolean get()=snapshot.let{it.enabled && it.fix!=null}
    val sourceGeneration:Long? get()=snapshot.let{if(it.enabled && it.fix!=null)it.generation else null}

    @Synchronized fun hud(action:Int,synthetic:Boolean,next:Int,turn:Int,road:String?) {
        val old=snapshot
        if(synthetic)return
        if(action==3){
            ended=true
            if(old.fix!=null)snapshot=old.copy(fix=null,generation=old.generation+1,totals=null)
        }else if(action in 1..2 && (next>=0 || turn>0 || !road.isNullOrBlank())){
            if(ended && action!=1)return
            ended=false
            snapshot=old.copy(fix=Fix(next.takeIf{it>=0},turn,
                NowPlayingUpdate.textOrNull(road?.substringBefore('\u0000')?.trim()?.take(128))))
        }
        if(snapshot!=old)changed()
    }

    @Synchronized fun setEnabled(value:Boolean){
        if(snapshot.enabled!=value)snapshot=snapshot.copy(enabled=value,generation=snapshot.generation+1,totals=null)
    }
    @Synchronized fun totals(generation:Long,value:RouteTotals){
        if(sourceGeneration==generation && snapshot.totals!=value){snapshot=snapshot.copy(totals=value);changed()}
    }

    fun flush(ids:List<Int>?,route:(List<Pair<Int,ByteArray>>)->Boolean,maneuver:(List<Pair<Int,ByteArray>>)->Boolean,mask:Int=0):Boolean {
        if(subscription!==ids){routes.clear();maneuvers.clear();subscription=ids}
        val current=snapshot
        val fix=current.fix.takeIf{current.enabled}
        // Even coalesced stop/start must retire the old route before publishing its replacement.
        val retiring=routes.filterValues{it.generation!=current.generation}.keys.toList()
        if(retiring.isNotEmpty()){
            for(id in retiring)if(route(Nav.route(Nav.RouteUpdate(listOf(id),state=0,beingShown=false)))){
                routes.remove(id);maneuvers.remove(id)
            }
            if(fix!=null && retiring.none{it in routes})changed()
            return false
        }
        if(ids==null || fix==null)return fix!=null
        for(id in ids.distinct().filter{it!=0}){
            val component=listOf(id)
            if(routes[id]!=current){
                val remaining=current.totals?.meters
                val next=fix.next?.toLong()
                if(!route(Nav.route(Nav.RouteUpdate(component,state=1,
                    eta=current.totals?.arrivalEpochSeconds,timeRemaining=current.totals?.seconds,
                    distanceRemaining=remaining,distanceDisplay=remaining?.let(::displayDistance),distanceUnits=remaining?.let(::units),
                    distanceToManeuver=next,distanceToManeuverDisplay=next?.let(::displayDistance),distanceToManeuverUnits=next?.let(::units),
                    maneuverList=listOf(1),maneuverCount=1,beingShown=true,sourceName="CarWith",sourceSupports=true),mask)))continue
                routes[id]=current
            }
            val old=maneuvers[id]
            if(old?.fix!=fix || old.generation!=current.generation){
                if(maneuver(Nav.maneuver(Nav.ManeuverUpdate(component,index=1,
                        type=turnType(fix.turn),afterRoad=fix.road,distance=fix.next?.toLong()))))maneuvers[id]=current
            }
        }
        return true
    }
    companion object {
        private fun displayDistance(meters:Long)=if(meters<1000)meters.toString() else "${meters/1000}.${meters%1000/100}"
        private fun units(meters:Long)=if(meters<1000)2 else 0
        // Product-side HUD turn identifiers, not a change to the CarPlay wire schema.
        private val types=intArrayOf(3,3,50,2,48,4,47,1,49,13,14,13,3,14,6,0,0,0,0,0,0,0,0,6,12,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,3)
        fun turnType(code:Int)=types.getOrNull(code)?:0
    }
}

data class RouteTotals(val meters:Long?,val seconds:Long?,val arrivalEpochSeconds:Long?)

/** One optional map subscription per visible route, closed on stop, disable or disconnect. */
internal class GuidanceSource(private val open:((RouteTotals)->Unit)->AutoCloseable):AutoCloseable {
    private var generation:Long?=null
    private var handle:AutoCloseable?=null
    private var closed=false
    @Synchronized fun sync(guidance:HostGuidance){
        val next=guidance.sourceGeneration
        if(closed || generation==next)return
        handle?.close();handle=null;generation=next
        if(next!=null)handle=open{guidance.totals(next,it)}
    }
    @Synchronized override fun close(){closed=true;handle?.close();handle=null}
}
