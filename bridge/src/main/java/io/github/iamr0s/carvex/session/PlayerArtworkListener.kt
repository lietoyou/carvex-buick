package io.github.iamr0s.carvex.session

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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

/** System access to active media sessions. No notification contents are consumed. */
class PlayerArtworkListener : NotificationListenerService() {
    override fun onListenerConnected() { connected.value=true }
    override fun onListenerDisconnected() { connected.value=false }
    override fun onDestroy() { connected.value=false; super.onDestroy() }

    companion object {
        private val connected=MutableStateFlow(false)
        /** Caller runs on Main; listeners live only for the current projection attempt. */
        internal suspend fun observe(context:Context,excludedPackage:String?,update:(List<PlayerReport<PlayerCover>>?)->Unit,log:(String)->Unit) {
            val manager=context.getSystemService(MediaSessionManager::class.java)?:return
            val component=ComponentName(context,PlayerArtworkListener::class.java)
            val main=Handler(Looper.getMainLooper())
            connected.collectLatest { granted->
                if(!granted){update(null);log("Artwork MediaSession access unavailable");return@collectLatest}
                val listeners=mutableMapOf<MediaSession.Token,Pair<MediaController,MediaController.Callback>>()
                val songs=mutableMapOf<MediaSession.Token,PlayerReport<PlayerCover>>()
                val ids=mutableMapOf<MediaSession.Token,Long>()
                var serial=0L
                var priority=emptyList<MediaSession.Token>()
                var open=true
                fun publish()=update(priority.mapNotNull(songs::get))
                fun metadata(c:MediaController,m:MediaMetadata?){
                    val report=runCatching{m?.let{read(it,c.packageName,ids.getValue(c.sessionToken),c.playbackState)}}.getOrNull()
                    val before=songs[c.sessionToken]?.song
                    val song=report?.song
                    if(report==null)songs.remove(c.sessionToken) else songs[c.sessionToken]=report
                    if(song!=null && (before?.title!=song.title || (before.cover==null)!=(song.cover==null))){
                        log("Artwork metadata player=${song.owner} bitmap=${song.cover?.bitmap!=null} uri=${song.cover?.uri?.scheme?:"absent"}")
                    }
                }
                fun sync(controllers:List<MediaController>){
                    if(!open)return
                    priority=controllers.map{it.sessionToken}
                    val tokens=priority.toSet()
                    for(t in listeners.keys-tokens){
                        listeners.remove(t)?.let{(c,cb)->c.unregisterCallback(cb)}
                        songs.remove(t);ids.remove(t)
                    }
                    for(c in controllers){
                        val token=c.sessionToken
                        if(token in listeners || c.packageName==context.packageName || c.packageName==excludedPackage)continue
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
                                    listeners.remove(token);songs.remove(token);ids.remove(token);publish()
                                }
                            }
                        }
                        try {
                            c.registerCallback(cb,main)
                            listeners[token]=c to cb
                            ids[token]=++serial
                            metadata(c,c.metadata)
                        } catch(_:SecurityException){songs.remove(token)}
                    }
                    publish()
                }
                val changes=MediaSessionManager.OnActiveSessionsChangedListener{sync(it.orEmpty())}
                try {
                    manager.addOnActiveSessionsChangedListener(changes,component,main)
                    sync(manager.getActiveSessions(component))
                    log("Artwork MediaSession access active sessions=${listeners.size}")
                    awaitCancellation()
                } catch(_:SecurityException){update(null);log("Artwork MediaSession access denied")}
                finally{
                    open=false
                    runCatching{manager.removeOnActiveSessionsChangedListener(changes)}
                    listeners.values.forEach{(c,cb)->runCatching{c.unregisterCallback(cb)}}
                }
            }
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
            val raw=m.description.iconUri?.toString() ?: (if(owner=="com.ximalaya.ting.android") text("hicar.media.metadata.ICON_URL") else null)
            val uri=raw?.takeIf{it.length in 1..4096}?.let{
                val u=Uri.parse(it)
                if(u.scheme=="content"&&!u.authority.isNullOrBlank()&&u.userInfo==null)u
                else PlayerCover.secureCoverAddress(it)?.let{safe->Uri.parse(safe.toString())}
            }
            val bitmap=m.description.iconBitmap?.takeUnless{it.isRecycled}
            val cover=if(uri!=null||bitmap!=null)PlayerCover(bitmap,bitmap?.generationId?:0,uri,owner) else null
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
