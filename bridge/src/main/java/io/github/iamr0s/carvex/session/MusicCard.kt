package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class PlayerSong<S>(val owner:String,val title:String,val artist:String?,val duration:Long?,
    val album:String?,val mediaId:String?,val cover:S?){
    fun matches(line:String?,credit:String?,ms:Long?,record:String?):Boolean {
        if(ms!=null && duration!=null && ms!=duration)return false
        if(!record.isNullOrBlank() && !album.isNullOrBlank() && !record.equals(album,true))return false
        val composite=artist!=null && (credit.equals("$title-$artist",true)||credit.equals("$title - $artist",true))
        return composite || (line?.trim().equals(title,true) &&
            (credit.isNullOrBlank() || artist.isNullOrBlank() || credit.trim().equals(artist,true)))
    }
}

/** Each mode has exactly one text source. Only the player may supply image bytes. */
internal class MusicCard<S:Any>(private val scope:CoroutineScope,private val encode:(S)->ByteArray?,
    private val text:(Track)->Unit,private val image:(ByteArray)->Unit,
    private val newItem:(Track,ByteArray?)->Unit,private val log:(String)->Unit,
    private val firstFrameBudgetMs:Long=250,
    private val playerGapMs:Long=1200,
    private val playerTime:()->Long=android.os.SystemClock::elapsedRealtime):AutoCloseable {
    private var closed=false
    private var track=Track()
    private var players:List<PlayerSong<S>>?=null
    private var selected:PlayerSong<S>?=null
    private var decoded:Job?=null
    private var timer:Job?=null
    private var first:Track?=null
    private var identityTitle:String?=null
    private var observedTitle:String?=null
    private var jpeg:ByteArray?=null
    private var carriedCredit:String?=null
    private var carriedAlbum:String?=null
    private var hostTitle:String?=null
    private var item=0L
    private var since=0L
    private var mode=MusicCardMode.MIXED
    private var reports:List<PlayerReport<S>>?=null
    private var direct:PlayerReport<S>?=null
    private var gap:Job?=null
    private var gapEpoch=0L
    private var lyricTimer:Job?=null
    private var timeline=TimedLyrics.parse(null)

    @Synchronized fun setMode(next:MusicCardMode){
        if(closed || next==mode)return
        val hadItem=track!=Track()
        resetCard()
        mode=next
        log("Music card mode=$next")
        if(next==MusicCardMode.PLAYER && activePlayer(reports)!=null)refreshPlayer()
        else {
            players=reports?.map{it.song}
            if(hadItem)newItem(Track(title="",artist="",album=""),null)
        }
    }
    @Synchronized fun sessions(value:List<PlayerReport<S>>?){
        if(closed)return
        reports=value
        if(mode==MusicCardMode.PLAYER)refreshPlayer() else players(value?.map{it.song})
    }
    private fun refreshPlayer(){
        val current=activePlayer(reports)
        val old=direct
        if(current==null){
            if(old!=null){
                if(reports==null)clearPlayer("access-unavailable")
                else if(gap==null)holdPlayerGap()
            }
            return
        }
        val resumed=gap!=null
        if(resumed){
            cancelGap()
            log("Music card player gap recovered item=$item sameItem=${old!=null && current.sameItem(old)}")
        }
        val fresh=old==null || !current.sameItem(old)
        if(fresh || current.lyrics!=old.lyrics)timeline=TimedLyrics.parse(current.lyrics)
        direct=current
        players=listOf(current.song)
        val s=current.song
        if(fresh){
            hostTitle=s.title
            track=Track(title=s.title,artist=s.artist,album=s.album,durationMs=s.duration,
                elapsedMs=current.clock.at(playerTime()),status=current.clock.status)
            begin(track,"player-session")
        }else if(resumed && first!=null)armFirstFrame()
        choose()
        renderPlayer()
    }
    // A skip can briefly leave no eligible MediaSession. Only a sustained absence is a clear.
    private fun holdPlayerGap(){
        val epoch=++gapEpoch
        val state=reports.orEmpty().joinToString(","){it.clock.status?.name?:"?"}.ifEmpty{"no-metadata"}
        log("Music card player gap held item=$item state=$state budgetMs=$playerGapMs")
        timer?.cancel();timer=null;lyricTimer?.cancel();lyricTimer=null
        if(decoded?.isCompleted!=true)selected=null
        decoded?.cancel();decoded=null
        gap=scope.launch{delay(playerGapMs);synchronized(this@MusicCard){
            if(!closed && gapEpoch==epoch && activePlayer(reports)==null)clearPlayer("no-active-player")
        }}
    }
    private fun cancelGap(){gapEpoch++;gap?.cancel();gap=null}
    private fun clearPlayer(reason:String){
        log("Music card clear item=$item reason=$reason")
        resetCard()
        newItem(Track(title="",artist="",album=""),null)
    }
    private fun renderPlayer(){
        if(gap!=null)return
        lyricTimer?.cancel();lyricTimer=null
        val report=direct?:return
        val now=playerTime()
        val display=timeline.display(report.clock,now)
        val title=display.line?:report.line?:report.song.title
        val previous=track
        val pos=report.clock.at(now)
        track=track.copy(title=title,artist=report.song.artist,album=report.song.album,
            durationMs=report.song.duration,elapsedMs=pos,status=report.clock.status)
        if(first==null){
            val delta=Track(title=title.takeIf{it!=previous.title},
                artist=track.artist.orEmpty().takeIf{track.artist!=previous.artist},
                album=track.album.orEmpty().takeIf{track.album!=previous.album},
                durationMs=track.durationMs?.takeIf{it!=previous.durationMs},
                elapsedMs=pos?.takeIf{it!=previous.elapsedMs},status=track.status?.takeIf{it!=previous.status})
            if(delta!=Track())text(delta)
        }
        display.nextMs?.let{ms->
            val revision=report
            lyricTimer=scope.launch{delay(ms);synchronized(this@MusicCard){
                if(!closed && direct===revision)renderPlayer()
            }}
        }
    }
    private fun elapsed()=(System.nanoTime()-since)/1_000_000
    private fun release(){
        val original=first?:return
        first=null;timer?.cancel();timer=null
        val titleState=when{original.title.isNullOrBlank()->"empty";placeholderTitle(original.title)->"placeholder";else->"present"}
        log("Artwork item=$item firstMs=${elapsed()} source=${if(jpeg==null)"blank" else "player"} titleState=$titleState")
        newItem(track.copy(title=original.title?:track.title),jpeg)
        if(original.title!=null && track.title!=original.title)text(Track(title=track.title))
    }
    @Synchronized fun players(reports:List<PlayerSong<S>>?){
        if(closed)return
        players=reports
        // If both tracks have the same duration and credits, the player may corroborate
        // the host's new title one callback after the host. A lyric alone is not a skip.
        if(item>0 && isNewTitle(track.title,track))begin(track,"player-title")
        choose()
        if(reports==null)release()
    }
    private fun isNewTitle(line:String?,t:Track):Boolean {
        val old=observedTitle?:return false
        return !old.equals(line,true) && players.orEmpty().any{
            it.title.equals(line,true) && it.matches(line,t.artist,t.durationMs,t.album)
        }
    }
    private fun choose(){
        if(first==null && track.title.isNullOrBlank())return
        val matches=if(mode==MusicCardMode.PLAYER)players.orEmpty() else players.orEmpty().filter{song->
            song.matches(hostTitle?:identityTitle,track.artist,track.durationMs,track.album) ||
                song.matches(track.title,track.artist,track.durationMs,track.album)
        }
        val candidate=matches.singleOrNull()
        if(candidate!=null)observedTitle=candidate.title
        if(candidate==selected)return
        decoded?.cancel();selected=candidate
        val src=candidate?.cover?:return
        val generation=item
        val epoch=gapEpoch
        decoded=scope.launch(Dispatchers.IO){
            val bytes=runCatching{encode(src)}.getOrNull()
            synchronized(this@MusicCard){
                if(closed || generation!=item || epoch!=gapEpoch || selected!==candidate)return@synchronized
                if(bytes==null){log("Artwork item=$item player=${candidate.owner} unreadable");return@synchronized}
                if(jpeg?.contentEquals(bytes)==true)return@synchronized
                jpeg=bytes
                log("Artwork item=$item player=${candidate.owner} readyMs=${elapsed()} bytes=${bytes.size}")
                if(first!=null)release() else image(bytes)
            }
        }
    }
    private fun begin(t:Track,reason:String){
        resetArtwork();item++;since=System.nanoTime();first=t;identityTitle=t.title
        log("Artwork item=$item reason=$reason queue=${t.queueIndex?:"?"} durationMs=${t.durationMs?:"?"}")
        if(players!=null)armFirstFrame()
    }
    private fun armFirstFrame(){
        val generation=item
        val epoch=gapEpoch
        timer=scope.launch{delay((firstFrameBudgetMs-elapsed()).coerceAtLeast(0));synchronized(this@MusicCard){
            if(!closed && epoch==gapEpoch && item==generation)release()
        }}
    }
    @Synchronized fun update(delta:Track,presentation:Boolean=false){
        if(closed || mode!=MusicCardMode.MIXED)return
        fun <T> different(a:T?,b:T?)=a!=null&&b!=null&&a!=b
        // The vehicle Intent's song is a display line, not a track identifier. CarWith can
        // also alternate plain credits with exactly "title-artist" on entry/exit from lyrics.
        fun matchesCredit(credit:String?,title:String?,artist:String?)=
            credit!=null && title!=null && artist!=null && (credit=="$title-$artist" || credit=="$title - $artist")
        val hostCreditMatches=matchesCredit(track.artist,delta.title,delta.artist)
        val artistChanged=different(delta.artist,track.artist) &&
            !matchesCredit(delta.artist,track.title,track.artist) &&
            !matchesCredit(delta.artist,hostTitle,track.artist) && !hostCreditMatches
        // Duration may arrive one callback ahead of the credits and cached cover.
        val creditCaughtUp=presentation && carriedCredit!=null && carriedCredit==track.artist &&
            artistChanged && delta.durationMs!=null && delta.durationMs==track.durationMs
        val albumCaughtUp=presentation && carriedAlbum!=null && carriedAlbum==track.album &&
            different(delta.album,track.album) && delta.durationMs!=null && delta.durationMs==track.durationMs
        // CarWith sends a composite song/artist credit with lyrics. A different display
        // title with the same *plain* verified artist is a song change, not a lyric.
        val old=selected
        val plainTitleChanged=presentation && old?.artist!=null && delta.artist==old.artist &&
            track.artist==old.artist && !old.artist.contains(old.title) &&
            !delta.title.isNullOrBlank() && delta.title!=old.title && track.title==old.title
        val reason=when{
            different(delta.queueIndex,track.queueIndex)->"queue"
            different(delta.durationMs,track.durationMs)->"duration"
            different(delta.appName,track.appName)->"player"
            artistChanged && !creditCaughtUp->"artist"
            different(delta.album,track.album) && !albumCaughtUp->"album"
            !presentation && different(delta.title,hostTitle)->"host-title"
            plainTitleChanged || (presentation && isNewTitle(delta.title,delta))->"player-title"
            else->null
        }
        val changed=reason!=null
        if(changed){
            carriedCredit=track.artist?.takeIf{reason=="duration" && delta.artist==it}
            carriedAlbum=track.album?.takeIf{reason=="duration" && delta.album==it}
            hostTitle=null
            track=Track()
        }else{
            if(creditCaughtUp)carriedCredit=null
            if(albumCaughtUp)carriedAlbum=null
        }
        val sameHostTitle=!presentation && !changed && delta.title!=null &&
            (delta.title==hostTitle || hostCreditMatches)
        if(!presentation && delta.title!=null)hostTitle=delta.title
        val start=changed || (identityTitle==null && track.title==null && delta.title!=null && first==null)
        // In lyrics mode title is the live display line; the stable song credit is separate.
        val outgoing=delta.copy(
            title=delta.title?.takeUnless{sameHostTitle || it==track.title},
            artist=delta.artist?.takeUnless{it==track.artist || (sameHostTitle && hostCreditMatches)},
            album=delta.album?.takeUnless{it==track.album},
            durationMs=delta.durationMs?.takeUnless{it==track.durationMs},
            appName=delta.appName?.takeUnless{it==track.appName},
            queueIndex=delta.queueIndex?.takeUnless{it==track.queueIndex},
            queueCount=delta.queueCount?.takeUnless{it==track.queueCount})
        track=track.copy(title=outgoing.title?:track.title,artist=outgoing.artist?:track.artist,
            album=outgoing.album?:track.album,durationMs=outgoing.durationMs?:track.durationMs,
            elapsedMs=outgoing.elapsedMs?:track.elapsedMs,appName=outgoing.appName?:track.appName,
            queueIndex=outgoing.queueIndex?:track.queueIndex,queueCount=outgoing.queueCount?:track.queueCount)
        if(start)begin(track,reason?:"initial")
        if(first==null && !start && outgoing!=Track())text(outgoing)
        choose()
        if(players==null)release()
    }
    private fun resetArtwork(){timer?.cancel();decoded?.cancel();selected=null;jpeg=null;first=null;identityTitle=null;observedTitle=null}
    private fun resetCard(){
        cancelGap();resetArtwork();item++;lyricTimer?.cancel();lyricTimer=null;direct=null;timeline=TimedLyrics.parse(null)
        track=Track();hostTitle=null;carriedCredit=null;carriedAlbum=null
    }
    @Synchronized fun noItem(){if(!closed && mode==MusicCardMode.MIXED){
        resetCard()
        newItem(Track(title="",artist="",album=""),null)
    }}
    @Synchronized fun replay(){if(!closed && gap==null && first==null && track!=Track())newItem(track,jpeg)}
    @Synchronized override fun close(){closed=true;resetCard();players=null;reports=null}
}
