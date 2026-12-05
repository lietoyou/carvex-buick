package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate.Track
import io.github.iamr0s.carvex.carplay.core.MusicFrameTrace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.security.MessageDigest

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

// The same QQ Music JPEG preceded six different covers in session 7a09eefa.
internal fun qqTransitionCover(owner:String, jpeg:ByteArray):Boolean {
    if(owner!="com.tencent.qqmusic" || jpeg.size!=3073)return false
    val prefix=ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(jpeg)).long ushr 16
    return prefix==0x5ff1eaed84f1L
}

/** Each mode has exactly one text source. Only the player may supply image bytes. */
internal class MusicCard<S:Any>(private val scope:CoroutineScope,private val encode:(S)->ByteArray?,
    private val text:(Track,MusicFrameTrace)->Unit,private val image:(ByteArray)->Unit,
    private val newItem:(Track,ByteArray?,MusicFrameTrace)->Unit,private val log:(String)->Unit,
    private val firstFrameBudgetMs:Long=250,
    private val playerGapMs:Long=1200,
    private val transitionCover:(String,ByteArray)->Boolean=::qqTransitionCover,
    private val playerTime:()->Long=android.os.SystemClock::elapsedRealtime,
    /** A track change holds the card until the new cover is in hand, so the receiver never pairs
     *  the new title with the previous image. Bounded: past this the blank frame goes out. */
    private val switchWaitMs:Long=firstFrameBudgetMs):AutoCloseable {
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
    private var lastVehicleKeyNs:Long?=null
    private var vehicleKey=0
    /** Encoded JPEGs by track identity: a switch back to a known track must not re-decode. */
    private val encoded=object:LinkedHashMap<String,ByteArray>(8,0.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,ByteArray>)=size>8
    }
    // Opaque references let a journal compare text across callbacks without storing that text.
    private val recentTitles=LinkedHashMap<String,Long>(32,0.75f,true)
    private var nextTitleRef=0L
    private fun titleRef(title:String?):Long? {
        if(title.isNullOrEmpty())return null
        recentTitles[title]?.let{return it}
        if(recentTitles.size>=32)recentTitles.remove(recentTitles.keys.first())
        return (++nextTitleRef).also{recentTitles[title]=it}
    }
    @Synchronized fun trackKey(usage:Int){
        vehicleKey=usage
        lastVehicleKeyNs=System.nanoTime()
        log("MusicTrace input=vehicle-key usage=${usage.toString(16)} item=$item")
    }
    private fun titleRole(value:String?):String=when{
        value==null->"absent"
        value.isEmpty()->"empty"
        mode==MusicCardMode.PLAYER->if(value==direct?.song?.title)"song" else "lyric"
        value==hostTitle || value==observedTitle || value==selected?.title->"song"
        else->"host-display"
    }
    private fun submitItem(t:Track,bytes:ByteArray?,action:String){
        val role=titleRole(t.title)
        val tag=MusicFrameTrace(item,action,role,titleRef(t.title))
        log("MusicTrace item=$item decision=$action title=$role titleRef=${tag.titleRef?:"-"} coverBytes=${bytes?.size?:0}")
        newItem(t,bytes,tag)
    }
    private fun submitText(t:Track,action:String){
        val role=titleRole(t.title)
        val tag=MusicFrameTrace(item,action,role,titleRef(t.title))
        if(t.title!=null)log("MusicTrace item=$item decision=$action title=$role titleRef=${tag.titleRef?:"-"}")
        text(t,tag)
    }

    @Synchronized fun setMode(next:MusicCardMode){
        if(closed || next==mode)return
        val hadItem=track!=Track()
        resetCard()
        mode=next
        log("Music card mode=$next")
        if(next==MusicCardMode.PLAYER && activePlayer(reports)!=null)refreshPlayer()
        else {
            players=reports?.map{it.song}
            if(hadItem)submitItem(Track(title="",artist="",album=""),null,"mode-clear")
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
            val now=playerTime()
            log("MusicTrace item=${item+1} input=player-new oldItem=$item oldElapsedMs=${old?.clock?.at(now)} oldDurationMs=${old?.song?.duration} "+
                "newElapsedMs=${current.clock.at(now)} status=${current.clock.status} titleChanged=${old?.song?.title!=s.title} "+
                "songRef=${titleRef(s.title)} lineRef=${titleRef(current.line)?:"-"} mediaIdKnown=${s.mediaId!=null} mediaIdChanged=${old?.song?.mediaId!=s.mediaId} playerQueueId=${current.queueId}")
            hostTitle=s.title
            track=Track(title=s.title,artist=s.artist,album=s.album,durationMs=s.duration,
                elapsedMs=current.clock.at(playerTime()),status=current.clock.status)
            begin(track,"player-session")
        }else {
            if(old!=null && (s.duration!=old.song.duration || s.mediaId!=old.song.mediaId || current.queueId!=old.queueId))
                log("MusicTrace item=$item input=player-identity decision=same-item durationChanged=${s.duration!=old.song.duration} mediaIdChanged=${s.mediaId!=old.song.mediaId} queueChanged=${current.queueId!=old.queueId}")
            if(resumed && first!=null)armFirstFrame()
        }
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
        submitItem(Track(title="",artist="",album=""),null,"player-clear")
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
            if(delta!=Track())submitText(delta,when{
                delta.title!=null->"display-update"
                delta.status!=null->"playback-update"
                delta==Track(elapsedMs=pos)->"progress"
                else->"metadata-update"
            })
        }else if(title!=previous.title)log("MusicTrace item=$item decision=hold-display title=${titleRole(title)} titleRef=${titleRef(title)} until=first")
        display.nextMs?.let{ms->
            val revision=report
            lyricTimer=scope.launch{delay(ms);synchronized(this@MusicCard){
                if(!closed && direct===revision)renderPlayer()
            }}
        }
    }
    private fun elapsed()=(System.nanoTime()-since)/1_000_000
    private fun persistentId(original:Track,song:PlayerSong<S>?):Long {
        val key=if(song!=null && !song.mediaId.isNullOrBlank())
            listOf("player",song.owner,song.mediaId,song.title)
        else listOf("metadata",song?.owner?:original.appName,song?.title?:original.title,
            song?.artist?:original.artist,song?.album?:original.album,(song?.duration?:original.durationMs)?.toString())
        val digest=MessageDigest.getInstance("SHA-256")
        for(part in key){
            val bytes=part.orEmpty().toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        return ByteBuffer.wrap(digest.digest()).long.let{if(it==0L)1L else it}
    }
    private fun release(song:PlayerSong<S>?=selected){
        val original=first?:return
        if(original.title.isNullOrBlank())return
        first=null;timer?.cancel();timer=null
        val id=persistentId(original,song)
        track=track.copy(persistentId=id)
        val titleState=when{original.title.isNullOrBlank()->"empty";placeholderTitle(original.title)->"placeholder";else->"present"}
        log("Artwork item=$item firstMs=${elapsed()} source=${if(jpeg==null)"blank" else "player"} titleState=$titleState persistentId=${id.toULong().toString(16)}")
        submitItem(track.copy(title=original.title?:track.title),jpeg,"first")
        if(original.title!=null && track.title!=original.title)submitText(Track(title=track.title),"immediate-after-first")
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
    private fun matchingPlayer():PlayerSong<S>? {
        val matches=if(mode==MusicCardMode.PLAYER)players.orEmpty() else players.orEmpty().filter{song->
            song.matches(hostTitle?:identityTitle,track.artist,track.durationMs,track.album) ||
                song.matches(track.title,track.artist,track.durationMs,track.album)
        }
        return matches.singleOrNull()
    }
    /** 按曲目身份缓存，不把封面对象本身算进去：同一个 PlayerCover 每次元数据回调都会重建，
     *  带上它的 hashCode 会让“切回听过的歌”永远命中不了。 */
    private fun coverKey(song:PlayerSong<S>)=listOf(song.owner,song.mediaId ?: song.title,song.artist ?: "",
        song.duration?.toString() ?: "").joinToString("|")
    private fun hash(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b).take(6)
        .joinToString(""){"%02x".format(it)}
    private fun choose(){
        if(track.title.isNullOrBlank())return
        val candidate=matchingPlayer()
        if(candidate!=null)observedTitle=candidate.title
        if(candidate==selected)return
        decoded?.cancel();selected=candidate
        val src=candidate?.cover?:return
        val key=coverKey(candidate)
        val generation=item
        val epoch=gapEpoch
        decoded=scope.launch(Dispatchers.IO){
            val bytes=runCatching{encode(src)}.getOrNull()
            val transition=bytes!=null && transitionCover(candidate.owner,bytes)
            synchronized(this@MusicCard){
                if(closed || generation!=item || epoch!=gapEpoch || selected!==candidate)return@synchronized
                if(bytes==null){log("Artwork item=$item player=${candidate.owner} unreadable");return@synchronized}
                if(transition){
                    // QQ Music's transition JPEG is not this item's cover. While the card waits for
                    // the real image it must not end the wait; after the frame it is only a no-op.
                    log("Artwork item=$item player=${candidate.owner} transition-cover action=${if(first!=null)"keep-waiting" else "keep-current"}")
                    return@synchronized
                }
                if(jpeg?.contentEquals(bytes)==true)return@synchronized
                jpeg=bytes;encoded[key]=bytes
                log("Artwork item=$item player=${candidate.owner} readyMs=${elapsed()} bytes=${bytes.size} hash=${hash(bytes)}")
                if(first!=null)release() else image(bytes)
            }
        }
    }
    private fun begin(t:Track,reason:String){
        val switching=identityTitle!=null || first!=null
        resetArtwork();item++;since=System.nanoTime();first=t;identityTitle=t.title
        val keyAge=lastVehicleKeyNs?.let{(since-it)/1_000_000}
        log("Artwork item=$item reason=$reason queue=${t.queueIndex?:"?"} durationMs=${t.durationMs?:"?"} mode=$mode lastVehicleKey=${lastVehicleKeyNs?.let{vehicleKey.toString(16)}?:"none"} keyAgeMs=${keyAge?:"-"}")
        // A skip replaces the old item's cover before any decode for the new item.
        // 车机只在曲目帧里认封面，所以切歌时要等这一首自己的图再发首帧：标题和封面一起到。
        // 听过的曲目直接用缓存，零等待；预算内没等到图才退回空帧，免得播放器不说话时卡片被冻住。
        if(switching){
            val match=matchingPlayer()
            val cached=match?.let{coverKey(it)}?.let{encoded[it]}
            if(cached!=null){
                jpeg=cached
                log("Artwork item=$item player=${match?.owner} cache=switch bytes=${cached.size} hash=${hash(cached)}")
                release(match)
            } else if(players!=null)armFirstFrame(switchWaitMs)
            else release(match)
        } else if(players!=null)armFirstFrame()
    }
    private fun armFirstFrame(budgetMs:Long=firstFrameBudgetMs){
        val generation=item
        val epoch=gapEpoch
        timer=scope.launch{delay((budgetMs-elapsed()).coerceAtLeast(0));synchronized(this@MusicCard){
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
        else if(first!=null && first?.title.isNullOrBlank() && !track.title.isNullOrBlank()){
            // CarWith can report the new duration before it supplies the new title.
            first=track
            identityTitle=track.title
            release(matchingPlayer())
        }else if(first==null && outgoing!=Track())submitText(outgoing,if(presentation)"host-presentation" else "host-update")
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
        submitItem(Track(title="",artist="",album=""),null,"host-clear")
    }}
    @Synchronized fun replay(){if(!closed && gap==null && first==null && track!=Track())submitItem(track,jpeg,"session-replay")}
    @Synchronized override fun close(){closed=true;resetCard();players=null;reports=null}
}
