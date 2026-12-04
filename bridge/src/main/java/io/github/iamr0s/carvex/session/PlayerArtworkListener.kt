package io.github.iamr0s.carvex.session

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate
import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate.PlaybackStatus
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/** System access to active media sessions. No notification contents are consumed. */
class PlayerArtworkListener : NotificationListenerService() {
    override fun onListenerConnected() { connected.value=true }
    override fun onListenerDisconnected() { connected.value=false }
    override fun onDestroy() { connected.value=false; super.onDestroy() }

    companion object {
        private val connected=MutableStateFlow(false)
        fun hasPlayerAccess(context:Context):Boolean =
            context.getSystemService(NotificationManager::class.java)
                ?.isNotificationListenerAccessGranted(ComponentName(context,PlayerArtworkListener::class.java))==true

        /** Caller runs on Main; listeners live only for the current projection attempt. */
        internal suspend fun observe(context:Context,excludedPackage:String?,update:(List<PlayerReport<PlayerCover>>?)->Unit,log:(String)->Unit) {
            val manager=context.getSystemService(MediaSessionManager::class.java)?:run{
                update(null);log("Artwork MediaSession service unavailable");return
            }
            val component=ComponentName(context,PlayerArtworkListener::class.java)
            val main=Handler(Looper.getMainLooper())
            var serial=0L
            fun subscribe():PlayerSubscription {
                val listeners=mutableMapOf<MediaSession.Token,Pair<MediaController,MediaController.Callback>>()
                val songs=mutableMapOf<MediaSession.Token,PlayerReport<PlayerCover>>()
                val ids=mutableMapOf<MediaSession.Token,Long>()
                var priority=emptyList<MediaSession.Token>()
                var previous:List<PlayerReport<PlayerCover>>?=null
                var inventory:String?=null
                var open=true
                fun publish(){
                    val reports=priority.mapNotNull(songs::get)
                    val counts="eligible=${priority.size} listening=${listeners.size} metadata=${reports.size}"
                    if(counts!=inventory){inventory=counts;log("Artwork MediaSession sessions $counts")}
                    if(reports!=previous){previous=reports;update(reports)}
                }
                fun metadata(c:MediaController,m:MediaMetadata?){
                    val report=runCatching{m?.let{read(it,c.packageName,ids.getValue(c.sessionToken),c.playbackState)}}.getOrNull()
                    val before=songs[c.sessionToken]?.song
                    val song=report?.song
                    if(report==null)songs.remove(c.sessionToken) else songs[c.sessionToken]=report
                    if(song!=null && (before?.title!=song.title || before.cover?.generation!=song.cover?.generation ||
                            (before.cover==null)!=(song.cover==null))){
                        // Which field supplied the cover decides how stale it can be: tagged art is
                        // published with the item, an icon fallback usually trails it.
                        log("Artwork metadata player=${song.owner} source=${song.cover?.source?:"none"} "+
                            "bitmap=${song.cover?.bitmap!=null} generation=${song.cover?.generation?:0} "+
                            "uri=${song.cover?.uri?.scheme?:"absent"} size=${song.cover?.bitmap?.let{"${it.width}x${it.height}"}?:"-"}")
                    }
                }
                fun snapshotPlayer(c:MediaController){
                    try{metadata(c,c.metadata)}
                    catch(_:SecurityException){songs.remove(c.sessionToken);log("Artwork MediaSession player=${c.packageName} metadata access denied")}
                }
                fun sync(controllers:List<MediaController>){
                    if(!open)return
                    val eligible=controllers.filterNot{it.packageName==context.packageName || it.packageName==excludedPackage}
                    priority=eligible.map{it.sessionToken}
                    val tokens=priority.toSet()
                    for(t in listeners.keys-tokens){
                        listeners.remove(t)?.let{(c,cb)->runCatching{c.unregisterCallback(cb)}}
                        songs.remove(t);ids.remove(t)
                    }
                    for(c in eligible){
                        val token=c.sessionToken
                        if(token in listeners){
                            if(token !in songs)snapshotPlayer(c)
                            continue
                        }
                        val cb=object:MediaController.Callback(){
                            override fun onMetadataChanged(m:MediaMetadata?){
                                if(open && listeners[token]?.second===this){
                                    metadata(c,m);publish()
                                }
                            }
                            override fun onPlaybackStateChanged(state:PlaybackState?){
                                if(!open || listeners[token]?.second!==this)return
                                val old=songs[token]?:return
                                songs[token]=old.copy(clock=clock(state),queueId=queue(state))
                                publish()
                            }
                            override fun onSessionDestroyed(){
                                if(open && listeners[token]?.second===this){
                                    listeners.remove(token);songs.remove(token);ids.remove(token)
                                    priority=priority-token;publish()
                                }
                            }
                        }
                        try {
                            c.registerCallback(cb,main)
                            listeners[token]=c to cb
                            ids[token]=++serial
                            snapshotPlayer(c)
                        } catch(_:SecurityException){log("Artwork MediaSession player=${c.packageName} callback access denied")}
                    }
                    publish()
                }
                val changes=MediaSessionManager.OnActiveSessionsChangedListener{sync(it.orEmpty())}
                manager.addOnActiveSessionsChangedListener(changes,component,main)
                return object:PlayerSubscription{
                    override fun snapshot(){sync(manager.getActiveSessions(component))}
                    override fun close(){
                        open=false
                        runCatching{manager.removeOnActiveSessionsChangedListener(changes)}
                        listeners.values.forEach{(c,cb)->runCatching{c.unregisterCallback(cb)}}
                    }
                }
            }
            val access=PlayerSessionAccess(::subscribe,{NotificationListenerService.requestRebind(component)},{update(null)},log)
            try{
                while(currentCoroutineContext().isActive){
                    val bound=connected.value
                    val next=access.check(hasPlayerAccess(context),bound)
                    withTimeoutOrNull(next){connected.first{it!=bound}}
                }
            }finally{access.close()}
        }
        private fun clock(state:PlaybackState?):PlayerClock{
            val status=when(state?.state){
                PlaybackState.STATE_PLAYING->PlaybackStatus.PLAYING
                PlaybackState.STATE_PAUSED,PlaybackState.STATE_BUFFERING,PlaybackState.STATE_CONNECTING->PlaybackStatus.PAUSED
                PlaybackState.STATE_ERROR,PlaybackState.STATE_NONE,PlaybackState.STATE_STOPPED->PlaybackStatus.STOPPED
                else->null
            }
            return PlayerClock(status,state?.position?.takeIf{it in 0..0xffffffffL},state?.lastPositionUpdateTime?:0,
                state?.playbackSpeed?:0f)
        }
        private fun queue(state:PlaybackState?)=state?.activeQueueItemId?.takeIf{it>=0}
        private fun read(m:MediaMetadata,owner:String,id:Long,state:PlaybackState?):PlayerReport<PlayerCover>?{
            fun text(vararg keys:String)=keys.firstNotNullOfOrNull{
                NowPlayingUpdate.textOrNull(m.getString(it)?.trim())?.takeIf(String::isNotEmpty)
            }
            val artist=text("ucar.media.metadata.UCAR_ARTIST",MediaMetadata.METADATA_KEY_ARTIST,MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            val title=playerTrackTitle(text("ucar.media.metadata.UCAR_TITLE"),text(MediaMetadata.METADATA_KEY_TITLE),
                text(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),!artist.isNullOrBlank())?:return null
            val taggedArt=listOf("art" to MediaMetadata.METADATA_KEY_ART,"album_art" to MediaMetadata.METADATA_KEY_ALBUM_ART)
                .firstNotNullOfOrNull{(name,key)->m.getBitmap(key)?.takeIf{!it.isRecycled}?.let{name to it}}
            val taggedArtUri=listOf("art_uri" to MediaMetadata.METADATA_KEY_ART_URI,"album_art_uri" to MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                .firstNotNullOfOrNull{(name,key)->text(key)?.let{name to it}}
            val taggedBitmap=taggedArt?.second
            val taggedUri=taggedArtUri?.second
            val iconRaw=if(taggedBitmap==null && taggedUri==null) m.description.iconUri?.toString()
                ?: (if(owner=="com.ximalaya.ting.android") text("hicar.media.metadata.ICON_URL") else null) else null
            val raw=taggedUri ?: iconRaw
            val uri=raw?.takeIf{it.length in 1..4096}?.let{
                val u=Uri.parse(it)
                if(u.scheme=="content"&&!u.authority.isNullOrBlank()&&u.userInfo==null)u
                else PlayerCover.secureCoverAddress(it)?.let{safe->Uri.parse(safe.toString())}
            }
            val iconBitmap=if(taggedBitmap==null && (taggedUri==null || uri==null))
                m.description.iconBitmap?.takeUnless{it.isRecycled} else null
            val bitmap=taggedBitmap ?: iconBitmap
            val source=taggedArt?.first ?: taggedArtUri?.first ?: when{
                bitmap==null -> "none"
                iconRaw!=null || uri!=null -> "icon_uri"
                else -> "icon"
            }
            val cover=if(uri!=null||bitmap!=null)PlayerCover(bitmap,bitmap?.generationId?:0,uri,owner,source) else null
            val song=PlayerSong(owner,title,artist,m.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf{it in 1..0xffffffffL},
                text(MediaMetadata.METADATA_KEY_ALBUM),text(MediaMetadata.METADATA_KEY_MEDIA_ID),cover)
            val lyrics=m.getString("ucar.media.metadata.LYRICS_WHOLE")?.takeIf{it.isNotBlank() && it.length<=131072}
                ?: (m.getString("android.media.metadata.LYRIC")
                    ?: if(owner=="com.miui.player")m.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION) else null)
                    ?.takeIf{it.length<=131072}
            val line=text("ucar.media.metadata.LYRICS_LINE") ?: if(owner=="com.miui.player")
                text(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.takeUnless{it==title} else null
            return PlayerReport(id,song,clock(state),line,lyrics,queue(state))
        }
    }
}
