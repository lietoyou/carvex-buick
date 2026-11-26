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
    private data class Request<S>(val ticket:Long,val source:S)
    private var ticket=0L
    private var closed=false
    private var track=Track()
    private var source:S?=null
    private var failedAt:Long?=null
    private var jpeg:ByteArray?=null
    private var lyricArtist:String?=null
    private var item=0L
    private val jobs=Channel<Request<S>>(Channel.CONFLATED)
    private val worker=scope.launch(Dispatchers.IO){
        for(job in jobs){
            if(!synchronized(this@MusicCard){!closed&&job.ticket==ticket})continue
            val result=try{encode(job.source)}catch(_:Exception){null}
            synchronized(this@MusicCard){
                if(!closed&&job.ticket==ticket){
                    if(result==null){failedAt=System.nanoTime();log("Artwork input unreadable")}
                    else if(jpeg?.contentEquals(result)!=true){
                        jpeg=result
                        log("Artwork source item=$item bytes=${result.size} jpegHash="+
                            java.security.MessageDigest.getInstance("SHA-256").digest(result).take(6).joinToString(""){"%02x".format(it)})
                        image(result)
                    }
                }
            }
        }
    }
    @Synchronized fun update(delta:Track,input:S?=null,reportsImage:Boolean=false){
        if(closed)return
        fun <T> different(a:T?,b:T?)=a!=null&&b!=null&&a!=b
        val fieldsChanged=different(delta.artist,track.artist)||
            different(delta.album,track.album)||different(delta.queueIndex,track.queueIndex)||
            different(delta.appName,track.appName)||different(delta.durationMs,track.durationMs)
        // CarWith can put "song-artist" in artist and successive lyric lines in title.
        // Establish that convention from a matching displayed header, never from a hyphen in an artist alone.
        val artist=delta.artist
        val header=artist!=null&&artist.indexOf('-') in 1 until artist.lastIndex&&
            delta.title?.replace(SPACED_DASH,"-")==artist.replace(SPACED_DASH,"-")
        val lyricOnly=!fieldsChanged&&artist!=null&&(header||artist==lyricArtist)
        val changed=fieldsChanged||(different(delta.title,track.title)&&!lyricOnly)
        if(changed){
            invalidate()
            lyricArtist=null
            track=Track()
        }
        if(header)lyricArtist=artist
        if(changed||(item==0L&&delta.title!=null)){
            item++
            log("Artwork item=$item queue=${delta.queueIndex?:"?"} durationMs=${delta.durationMs?:"?"} reportsImage=$reportsImage")
        }
        track=track.copy(title=delta.title?:track.title,artist=delta.artist?:track.artist,
            album=delta.album?:track.album,durationMs=delta.durationMs?:track.durationMs,
            elapsedMs=delta.elapsedMs?:track.elapsedMs,appName=delta.appName?:track.appName,
            queueIndex=delta.queueIndex?:track.queueIndex,queueCount=delta.queueCount?:track.queueCount)
        text(delta,changed)
        // An image with no item identity cannot be safely attached to the last song.
        if(!reportsImage||delta.title.isNullOrBlank())return
        if(input==null){if(!lyricOnly&&(source!=null||jpeg!=null))invalidate();return}
        if(input!=source||failedAt?.let{System.nanoTime()-it>=10_000_000_000L}==true){
            failedAt=null;source=input;jobs.trySend(Request(++ticket,input))
        }
    }
    private fun invalidate(){ticket++;source=null;failedAt=null;jpeg=null;image(null)}
    @Synchronized fun noItem(){if(!closed){invalidate();track=Track();lyricArtist=null;text(Track(title="",artist="",album=""),true)}}
    @Synchronized fun replay(){if(!closed){text(track,true);jpeg?.let(image)}}
    @Synchronized override fun close(){closed=true;ticket++;source=null;jpeg=null;jobs.cancel();worker.cancel()}
    private companion object { val SPACED_DASH=Regex("""\s*-\s*""") }
}
