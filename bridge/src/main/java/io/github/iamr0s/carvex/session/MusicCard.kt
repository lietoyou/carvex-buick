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
    private data class Request<S>(val ticket:Long,val source:S,val fallback:S?,val address:String?,
        val previousImages:Set<String>,val previousAddress:String?)
    private var ticket=0L
    private var closed=false
    private var track=Track()
    private var source:S?=null
    private var failedAt:Long?=null
    private var jpeg:ByteArray?=null
    private val itemImages=linkedSetOf<String>()
    private var previousImages=emptySet<String>()
    private var previousAddress:String?=null
    private var fallbackSource:S?=null
    private var carriedCredit:String?=null
    private var carriedAlbum:String?=null
    private var staleLogged=false
    private var verifiedAddress=false
    private var hostTitle:String?=null
    private var coverKey:String?=null
    private var item=0L
    private val jobs=Channel<Request<S>>(Channel.CONFLATED)
    private val worker=scope.launch(Dispatchers.IO){
        for(job in jobs){
            if(!synchronized(this@MusicCard){!closed&&job.ticket==ticket})continue
            fun read(s:S)=try{encode(s)}catch(_:Exception){null}
            fun digest(bytes:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString(""){"%02x".format(it)}
            val primary=read(job.source)
            val primaryHash=primary?.let(::digest)
            val oldPrimary=primaryHash!=null && primaryHash in job.previousImages
            val newAddress=job.address!=null && job.address!=job.previousAddress
            val usablePrimary=primary?.takeUnless { oldPrimary && !newAddress }
            val fallback=if(usablePrimary==null)job.fallback?.let(::read) else null
            val fallbackHash=fallback?.let(::digest)
            val oldFallback=fallbackHash!=null && fallbackHash in job.previousImages
            val result=usablePrimary?:fallback?.takeUnless{oldFallback}
            synchronized(this@MusicCard){
                if(!closed&&job.ticket==ticket){
                    if(usablePrimary==null)failedAt=System.nanoTime()
                    if(usablePrimary!=null && job.address!=null)verifiedAddress=true
                    if(result==null){
                        if(oldPrimary||oldFallback){
                            if(!staleLogged)log("Artwork held item=$item reason=previous-item-bytes")
                            staleLogged=true
                        }else log("Artwork input unreadable")
                    }else if(jpeg?.contentEquals(result)!=true){
                        jpeg=result
                        val hash=requireNotNull(if(usablePrimary!=null)primaryHash else fallbackHash)
                        if(itemImages.add(hash) && itemImages.size>8)itemImages.remove(itemImages.first())
                        val kind=when{usablePrimary==null->"fallback";job.address!=null->"address";else->"embedded"}
                        log("Artwork source item=$item source=$kind bytes=${result.size} jpegHash=${hash.take(12)}")
                        image(result)
                    }
                }
            }
        }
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
            different(imageKey,coverKey) && jpeg!=null->"cover-address"
            else->null
        }
        val changed=reason!=null
        if(changed){
            if(jpeg!=null || coverKey!=null)previousAddress=coverKey
            if(itemImages.isNotEmpty())previousImages=itemImages.toSet()
            itemImages.clear()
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
        // An image with no item identity cannot be safely attached to the last song.
        if(!reportsImage||delta.title.isNullOrBlank())return
        if(input==null || (verifiedAddress && imageKey==null))return
        if(input!=source || (imageKey!=null && imageKey!=coverKey) ||
            (failedAt!=null && fallback!=null && fallback!=fallbackSource) ||
            failedAt?.let{System.nanoTime()-it>=10_000_000_000L}==true){
            failedAt=null;source=input;coverKey=imageKey?:coverKey;fallbackSource=fallback
            jobs.trySend(Request(++ticket,input,fallback,imageKey,previousImages,previousAddress))
        }
    }
    private fun invalidate(){ticket++;source=null;fallbackSource=null;failedAt=null;jpeg=null;staleLogged=false;verifiedAddress=false;image(null)}
    @Synchronized fun noItem(){if(!closed){invalidate();track=Track();hostTitle=null;coverKey=null;previousImages=emptySet();itemImages.clear();previousAddress=null;carriedCredit=null;carriedAlbum=null;text(Track(title="",artist="",album=""),true)}}
    @Synchronized fun replay(){if(!closed){text(track,true);jpeg?.let(image)}}
    @Synchronized override fun close(){closed=true;ticket++;source=null;jpeg=null;jobs.cancel();worker.cancel()}
}
