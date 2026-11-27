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
    private data class Request<S>(val ticket:Long,val source:S,val fallback:S?,val address:String?,val embeddedChanged:Boolean)
    private var ticket=0L
    private var closed=false
    private var track=Track()
    private var source:S?=null
    private var failedAt:Long?=null
    private var jpeg:ByteArray?=null
    private var cleared=false
    private var fallbackSource:S?=null
    private var carriedCredit:String?=null
    private var carriedAlbum:String?=null
    private var hostTitle:String?=null
    private var coverKey:String?=null
    private var item=0L
    private val jobs=Channel<Request<S>>(Channel.CONFLATED)
    private val worker=scope.launch(Dispatchers.IO){
        for(job in jobs){
            if(!synchronized(this@MusicCard){!closed&&job.ticket==ticket})continue
            fun read(s:S)=try{encode(s)}catch(_:Exception){null}
            val embedded=job.fallback?.let(::read)
            if(embedded!=null){
                publish(job.ticket,embedded,"embedded")
                if(job.embeddedChanged)continue
            }
            if(!synchronized(this@MusicCard){!closed&&job.ticket==ticket})continue
            val primary=read(job.source)
            if(primary!=null){
                publish(job.ticket,primary,if(job.address!=null)"address" else "embedded")
            }else synchronized(this@MusicCard){
                if(!closed && job.ticket==ticket){
                    failedAt=System.nanoTime()
                    if(embedded==null)log("Artwork input unreadable")
                }
            }
        }
    }
    @Synchronized private fun publish(ticket:Long,bytes:ByteArray,kind:String){
        if(closed || ticket!=this.ticket || jpeg?.contentEquals(bytes)==true)return
        jpeg=bytes
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val hash=digest.take(6).joinToString(""){"%02x".format(it)}
        log("Artwork source item=$item source=$kind bytes=${bytes.size} jpegHash=$hash")
        image(bytes)
    }
    @Synchronized fun update(delta:Track,input:S?=null,reportsImage:Boolean=false,
        presentation:Boolean=false,imageKey:String?=null,fallback:S?=null){
        if(closed)return
        fun <T> different(a:T?,b:T?)=a!=null&&b!=null&&a!=b
        // The vehicle Intent's song is a display line, not a track identifier. CarWith can
        // also alternate plain credits with exactly "title-artist" on entry/exit from lyrics.
        fun label(t:Track)=if(t.title!=null && t.artist!=null)"${t.title}-${t.artist}" else null
        val artistChanged=different(delta.artist,track.artist) &&
            delta.artist!=label(track) && track.artist!=label(delta)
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
            hostTitle=null;coverKey=null
            track=Track()
        }else{
            if(creditCaughtUp)carriedCredit=null
            if(albumCaughtUp)carriedAlbum=null
        }
        if(!presentation && delta.title!=null)hostTitle=delta.title
        if(changed||(item==0L&&delta.title!=null)){
            item++
            log("Artwork item=$item reason=${reason?:"initial"} queue=${delta.queueIndex?:"?"} durationMs=${delta.durationMs?:"?"} reportsImage=$reportsImage")
        }
        track=track.copy(title=delta.title?:track.title,artist=delta.artist?:track.artist,
            album=delta.album?:track.album,durationMs=delta.durationMs?:track.durationMs,
            elapsedMs=delta.elapsedMs?:track.elapsedMs,appName=delta.appName?:track.appName,
            queueIndex=delta.queueIndex?:track.queueIndex,queueCount=delta.queueCount?:track.queueCount)
        text(delta,changed)
        if(changed)image(null)
        // Separate artwork-only callbacks apply to the current item, never to an empty session.
        if(!reportsImage||track.title.isNullOrBlank())return
        if(input==null)return
        val newEmbedded=fallback!=null && fallback!=fallbackSource && input==source && imageKey==coverKey
        if(input!=source || imageKey!=coverKey || newEmbedded ||
            failedAt?.let{System.nanoTime()-it>=10_000_000_000L}==true){
            failedAt=null;source=input;coverKey=imageKey;fallbackSource=fallback
            jobs.trySend(Request(++ticket,input,fallback,imageKey,newEmbedded))
        }
    }
    private fun invalidate(){ticket++;source=null;fallbackSource=null;failedAt=null;jpeg=null;cleared=true}
    @Synchronized fun noItem(){if(!closed){
        if(cleared && track==Track())return
        invalidate();track=Track();hostTitle=null;coverKey=null;carriedCredit=null;carriedAlbum=null
        text(Track(title="",artist="",album=""),true);image(null)
    }}
    @Synchronized fun replay(){if(!closed){text(track,true);if(jpeg!=null||cleared)image(jpeg)}}
    @Synchronized override fun close(){closed=true;ticket++;source=null;jpeg=null;jobs.cancel();worker.cancel()}
}
