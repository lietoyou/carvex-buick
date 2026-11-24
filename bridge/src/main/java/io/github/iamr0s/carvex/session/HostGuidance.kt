package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.NavigationGuidance as Nav
import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate

/** One host session. Binder only updates a snapshot; wire writes run on the feedback worker. */
internal class HostGuidance {
    private data class Fix(val total:Int,val next:Int?,val turn:Int,val road:String?)
    private data class Snapshot(val fix:Fix?,val generation:Long)
    @Volatile private var snapshot=Snapshot(null,0)
    private var subscription:List<Int>?=null
    private val routes=mutableMapOf<Int,Snapshot>()
    private val maneuvers=mutableMapOf<Int,Snapshot>()
    val active:Boolean get()=snapshot.fix!=null

    @Synchronized fun hud(action:Int,synthetic:Boolean,total:Int,next:Int,turn:Int,road:String?) {
        val old=snapshot
        if(synthetic && (action==3 || old.fix==null))return
        if(action==3){
            if(old.fix!=null)snapshot=Snapshot(null,old.generation+1)
        }else if(total>0){
            snapshot=Snapshot(Fix(total,next.takeIf{it>=0},turn,
                NowPlayingUpdate.textOrNull(road?.substringBefore('\u0000')?.trim()?.take(128))),old.generation)
        }
    }

    fun flush(ids:List<Int>?,route:(List<Pair<Int,ByteArray>>)->Boolean,maneuver:(List<Pair<Int,ByteArray>>)->Boolean) {
        if(subscription!==ids){routes.clear();maneuvers.clear();subscription=ids}
        if(ids==null)return
        val current=snapshot
        for(id in ids.distinct().filter{it!=0}){
            val fix=current.fix
            val component=listOf(id)
            if(fix==null){
                if(id in routes && route(Nav.route(Nav.RouteUpdate(component,state=0,beingShown=false)))){
                    routes.remove(id)
                    maneuvers.remove(id)
                }
                continue
            }
            if(routes[id]!=current){
                if(!route(Nav.route(Nav.RouteUpdate(component,state=1,currentRoad=fix.road,
                    distanceRemaining=fix.total.toLong(),distanceToManeuver=fix.next?.toLong(),
                    maneuverList=listOf(1),maneuverCount=1,beingShown=true,sourceName="CarWith",sourceSupports=true))))continue
                routes[id]=current
            }
            val old=maneuvers[id]
            if(old?.fix?.turn!=fix.turn || old.generation!=current.generation || old.fix.road!=fix.road){
                if(maneuver(Nav.maneuver(Nav.ManeuverUpdate(component,index=1,
                        type=turnType(fix.turn),afterRoad=fix.road,distance=fix.next?.toLong()))))maneuvers[id]=current
            }
        }
    }
    companion object {
        // Product-side HUD turn identifiers, not a change to the CarPlay wire schema.
        private val types=intArrayOf(3,3,50,2,48,4,47,1,49,13,14,13,3,14,6,0,0,0,0,0,0,0,0,6,12,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,3)
        fun turnType(code:Int)=types.getOrNull(code)?:0
    }
}
