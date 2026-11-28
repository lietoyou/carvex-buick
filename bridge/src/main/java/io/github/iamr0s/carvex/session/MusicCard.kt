package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** One host connection. Text and selection changes are ordered; slow image work is conflated. */
internal class MusicCard<S:Any>(scope:CoroutineScope,private val encode:(S)->ByteArray?,
    private val text:(Track,Boolean)->Unit,private val image:(ByteArray?)->Unit,
    private val log:(String)->Unit):AutoCloseable {
    data class Artwork<S>(val source:S,val address:String?=null,val fallback:S?=null)
    private data class Request<S>(val ticket:Long,val artwork:Artwork<S>)
    private var ticket=0L
    private var closed=false
    private var track=Track()
    private var lastInput:Artwork<S>?=null
    private var failedAt:Long?=null
    private var jpeg:ByteArray?=null
    private var previousJpeg:ByteArray?=null
    private var finalCover=false
    private var cleared=false
    private var carriedCredit:String?=null
    private var carriedAlbum:String?=null
    private var hostTitle:String?=null
    private var item=0L
    private val jobs=Channel<Request<S>>(Channel.CONFLATED)
    private val worker=scope.launch(Dispatchers.IO){
        for(job in jobs){
            if(!awaiting(job.ticket))continue
            fun read(s:S)=try{encode(s)}catch(_:Exception){null}
            val input=job.artwork
            val primary=read(input.source)
            if(primary!=null){
                publish(job.ticket,primary,if(input.address!=null)"address" else "embedded")
                // A stable URL may still resolve to last track's JPEG. The same report can
                // already contain the new bitmap, so do not discard that evidence.
                if(input.address==null || !awaiting(job.ticket))continue
            }
            if(!awaiting(job.ticket))continue
            val fallback=synchronized(this@MusicCard){
                lastInput?.takeIf{it.address==input.address && it.source==input.source}?.fallback ?: input.fallback
            }?.let(::read)
            if(fallback!=null)publish(job.ticket,fallback,"embedded")
            else if(primary==null) synchronized(this@MusicCard){
                if(awaiting(job.ticket)){failedAt=System.nanoTime();log("Artwork input unreadable")}
            }
        }
    }
    @Synchronized private fun awaiting(request:Long)=!closed && request==ticket && !finalCover
    @Synchronized private fun publish(ticket:Long,bytes:ByteArray,kind:String){
        if(!awaiting(ticket) || jpeg?.contentEquals(bytes)==true)return
        finalCover=previousJpeg?.contentEquals(bytes)!=true
        jpeg=bytes
        if(finalCover){previousJpeg=null;lastInput=null}
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val hash=digest.take(6).joinToString(""){"%02x".format(it)}
        log("Artwork source item=$item source=$kind bytes=${bytes.size} jpegHash=$hash state=${if(finalCover)"selected" else "matches-previous"}")
        image(bytes)
    }
    @Synchronized fun update(delta:Track,presentation:Boolean=false,artwork:(()->Artwork<S>?)?=null){
        if(closed)return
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
        val reason=when{
            different(delta.queueIndex,track.queueIndex)->"queue"
            different(delta.durationMs,track.durationMs)->"duration"
            different(delta.appName,track.appName)->"player"
            artistChanged && !creditCaughtUp->"artist"
            different(delta.album,track.album) && !albumCaughtUp->"album"
            !presentation && different(delta.title,hostTitle)->"host-title"
            else->null
        }
        val changed=reason!=null
        if(changed){
            carriedCredit=track.artist?.takeIf{reason=="duration" && delta.artist==it}
            carriedAlbum=track.album?.takeIf{reason=="duration" && delta.album==it}
            invalidate()
            hostTitle=null
            track=Track()
        }else{
            if(creditCaughtUp)carriedCredit=null
            if(albumCaughtUp)carriedAlbum=null
        }
        val sameHostTitle=!presentation && !changed && delta.title!=null &&
            (delta.title==hostTitle || hostCreditMatches)
        if(!presentation && delta.title!=null)hostTitle=delta.title
        if(changed||(item==0L&&delta.title!=null)){
            item++
            log("Artwork item=$item reason=${reason?:"initial"} queue=${delta.queueIndex?:"?"} durationMs=${delta.durationMs?:"?"} reportsImage=${artwork!=null}")
        }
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
        if(changed || outgoing!=Track())text(outgoing,changed)
        if(changed)image(null)
        if(finalCover || track.title.isNullOrBlank())return
        val input=artwork?.invoke()?:return
        if(input!=lastInput || failedAt?.let{System.nanoTime()-it>=10_000_000_000L}==true){
            failedAt=null
            lastInput=input
            jobs.trySend(Request(ticket,input))
        }
    }
    private fun invalidate(){ticket++;lastInput=null;failedAt=null;previousJpeg=jpeg?:previousJpeg;jpeg=null;finalCover=false;cleared=true}
    @Synchronized fun noItem(){if(!closed){
        if(cleared && track==Track())return
        invalidate();previousJpeg=null;track=Track();hostTitle=null;carriedCredit=null;carriedAlbum=null
        text(Track(title="",artist="",album=""),true);image(null)
    }}
    @Synchronized fun replay(){if(!closed){text(track,true);if(jpeg!=null||cleared)image(jpeg)}}
    @Synchronized override fun close(){closed=true;ticket++;lastInput=null;jpeg=null;previousJpeg=null;jobs.cancel();worker.cancel()}
}
