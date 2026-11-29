package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate
import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate.PlaybackStatus
import kotlin.math.ceil

enum class MusicCardMode { MIXED, PLAYER }

internal fun placeholderTitle(title:String?)=title=="未知歌曲" ||
    title.equals("unknown song",true) || title.equals("unknown track",true)

internal fun playerTrackTitle(car:String?,standard:String?,display:String?,credited:Boolean):String? {
    val title=car?:standard?:display?:return null
    if(!placeholderTitle(title))return title
    // Display text may be a lyric; only the other song-title field can correct a sentinel.
    if(standard!=null && !placeholderTitle(standard))return standard
    return title.takeIf{credited}
}

internal data class PlayerClock(val status:PlaybackStatus?,val position:Long?,val stamp:Long,val speed:Float){
    fun at(now:Long):Long?=position?.let{
        val delta=if(status==PlaybackStatus.PLAYING && stamp>0 && speed.isFinite())
            ((now-stamp).coerceAtLeast(0)*speed.toDouble()).toLong() else 0L
        (it+delta).coerceIn(0,0xffffffffL)
    }
}

internal data class PlayerReport<S>(val session:Long,val song:PlayerSong<S>,val clock:PlayerClock,
    val line:String?=null,val lyrics:String?=null,val queueId:Long?=null){
    fun sameItem(other:PlayerReport<S>)=session==other.session && song.owner==other.song.owner &&
        song.title==other.song.title && song.artist==other.song.artist &&
        (song.mediaId==null || other.song.mediaId==null || song.mediaId==other.song.mediaId) &&
        (queueId==null || other.queueId==null || queueId==other.queueId)
}

/** In system priority order within each group. A paused player must not mask a playing one. */
internal fun <S> activePlayer(reports:List<PlayerReport<S>>?):PlayerReport<S>? =
    reports?.firstOrNull{it.clock.status==PlaybackStatus.PLAYING}
        ?:reports?.firstOrNull{it.clock.status==PlaybackStatus.PAUSED}
        ?:reports?.firstOrNull{it.clock.status==null}

internal class TimedLyrics private constructor(private val lines:List<Pair<Long,String>>){
    data class Display(val line:String?,val nextMs:Long?)
    fun display(clock:PlayerClock,now:Long):Display{
        val pos=clock.at(now)?:return Display(null,null)
        val search=lines.binarySearchBy(pos){it.first}
        val current=if(search>=0)search else -search-2
        val next=lines.getOrNull(current+1)?.first
        val wait=if(next!=null && clock.status==PlaybackStatus.PLAYING && clock.speed.isFinite() && clock.speed>0 && clock.stamp>0)
            ceil((next-pos)/clock.speed.toDouble()).toLong().coerceAtLeast(1) else null
        return Display(lines.getOrNull(current)?.second?.takeIf(String::isNotBlank),wait)
    }
    companion object {
        private val tag=Regex("""\[(\d{1,3}):([0-5]\d)(?:[.:](\d{1,3}))?]""")
        private val offsetTag=Regex("""(?im)^\s*\[offset:([+-]?\d{1,7})]\s*$""")
        fun parse(raw:String?):TimedLyrics {
            if(raw.isNullOrBlank() || raw.length>131072)return TimedLyrics(emptyList())
            val offset=offsetTag.find(raw)?.groupValues?.get(1)?.toLongOrNull()?:0
            val entries=sortedMapOf<Long,String>()
            for(line in raw.lineSequence()){
                if(line.length>4096 || entries.size>=4096)continue
                var end=0
                val times=mutableListOf<Long>()
                while(true){
                    val match=tag.matchAt(line,end)?:break
                    val (m,s,f)=match.destructured
                    times+=((m.toLong()*60+s.toLong())*1000+f.padEnd(3,'0').toLong()-offset).coerceAtLeast(0)
                    end=match.range.last+1
                }
                if(times.isEmpty())continue
                val text=NowPlayingUpdate.textOrNull(line.substring(end).trim())?:continue
                for(t in times)entries.putIfAbsent(t,text)
            }
            return TimedLyrics(entries.toList())
        }
    }
}
