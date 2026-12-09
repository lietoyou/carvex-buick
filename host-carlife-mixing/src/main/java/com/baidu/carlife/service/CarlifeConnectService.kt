package com.baidu.carlife.service
import android.app.*
import android.content.*
import android.os.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import io.github.iamr0s.carvex.host.mixing.service.MixingServiceDelegate
import io.github.iamr0s.carvex.host.mixing.service.MixingBrand
import io.github.iamr0s.carvex.host.mixing.service.MixingServiceOwner
import io.github.iamr0s.carvex.host.mixing.service.MixingServiceSession
import kotlinx.coroutines.*
import java.util.UUID

class CarlifeConnectService:Service() {
    private lateinit var delegate:MixingServiceDelegate
    private val controller:MixingServiceSession get()=delegate.session
    private val binder=Binder()
    private var disconnectJob:Job?=null
    private var sessionJob:Job?=null
    private var pendingNativeStart:CompletableDeferred<Unit>?=null
    private var hostLease:ServiceConnection?=null
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    override fun onCreate(){
        super.onCreate()
        val owner=application as? MixingServiceOwner
            ?: error("Application must implement MixingServiceOwner")
        delegate=owner.createMixingServiceDelegate(this)
        activeInstance=this
    }
    override fun onBind(intent:Intent?):IBinder=binder // KeepAlive does not establish a session.
    /** 只记录宿主 extras 的 key 和类型，不记录值。 */
    @Suppress("DEPRECATION")
    private fun Intent.describeExtras():String {
        val extras=extras?:return ""
        return extras.keySet().filterNot{it=="internal_token"}.joinToString(","){key->key+"="+(extras.get(key)?.javaClass?.simpleName?:"null")}
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        // 落在任何提前返回之前：被拒的请求也要留痕。
        delegate.log("entry","Intent extras: "+(intent?.describeExtras()?:"none"))
        val internal=intent?.getStringExtra("internal_token")==token(this)
        val fromUi=intent?.getBooleanExtra("from_ui",false)==true
        if(internal&&intent?.action==STOP){
            // 用户主动停止：记住这个意图，之后车机再发起入口也不要自己连回来。
            markManualStop(this)
            if(disconnectJob?.isActive!=true)disconnectJob=scope.launch{
                try{sessionJob?.cancelAndJoin();controller.disconnect()}
                catch(t:CancellationException){throw t}
                catch(t:Exception){delegate.log("entry","Local disconnect failed "+t.javaClass.simpleName+" "+(t.message?:""))}
                finally{
                    releaseNativeHost();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
                    // 界面里按的停止：会话结束后把界面还给自己。CarWith 把我们拉进它的任务，
                    // 它一收工我们会跟着被收走（表现就是"退回桌面"），所以这里另起一个我们自己的任务。
                    if(fromUi)runCatching{
                        packageManager.getLaunchIntentForPackage(packageName)?.let{launch->
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                            startActivity(launch)
                        }
                    }
                }
            }
            return START_NOT_STICKY
        }
        if(disconnectJob?.isActive==true){delegate.log("entry","Connection request ignored while disconnecting");return START_NOT_STICKY}
        val hostRequest = delegate.brand.acceptsHostIntent(
            intent?.getStringExtra("bindPackageName"),
            intent?.getStringExtra("bindClassName"),
            intent?.getStringExtra("manufacturer"),
            intent?.getIntExtra("usb_type", -1) ?: -1,
            intent?.getBooleanExtra("is_box", false) ?: false,
        )
        val userConnect=internal&&intent?.action==CONNECT
        val entry=delegate.brand.sessionEntry(userConnect,hostRequest)
        if(userConnect)clearManualStop(this)
        if(entry!=null&&!userConnect&&manualStopped(this)){
            delegate.log("entry","Manual stop in effect; ignoring host entry until the user connects")
            if(!controller.active&&sessionJob?.isActive!=true)stopSelf(startId)
            return START_NOT_STICKY
        }
        if(entry==null){delegate.log("entry","Unsupported or invalid service entry");if(!controller.active&&sessionJob?.isActive!=true)stopSelf(startId);return START_NOT_STICKY}
        val missing=delegate.missingPermissions()
        if(missing.isNotEmpty()){delegate.log("entry","Required permission missing: "+missing.joinToString());stopSelf(startId);return START_NOT_STICKY}
        try{startForeground(1,notification("准备连接"))}catch(t:Exception){delegate.log("entry","Foreground start failed "+t.javaClass.simpleName);stopSelf(startId);return START_NOT_STICKY}
        if(entry==MixingBrand.Entry.HOST && pendingNativeStart?.complete(Unit)==true)
            delegate.log("entry","Native host start received for current manual connection")
        if(!controller.active&&sessionJob?.isActive!=true)startSession(entry)
        return START_NOT_STICKY
    }
    /** The application owns preparation and session implementation; the service owns their lifetime. */
    private fun startSession(entry:MixingBrand.Entry){
        val nativeStart=if(entry==MixingBrand.Entry.MANUAL_WITH_HOST)CompletableDeferred<Unit>() else null
        pendingNativeStart=nativeStart
        sessionJob=scope.launch{
            try {
                delegate.log("entry","Session entry=$entry")
                if(delegate.brand.needsHostLease)retainNativeHost()
                controller.start(entry.useHostMedia,nativeStart)
                controller.status.distinctUntilChanged().first{status->
                    getSystemService(NotificationManager::class.java).notify(1,notification(status.text))
                    status.failed
                }
                releaseNativeHost();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
            }catch(t:CancellationException){throw t}
            catch(t:Exception){
                releaseNativeHost()
                delegate.entryFailed("Session start failed: "+(t.message?:t.javaClass.simpleName))
                stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
            }finally{
                if(pendingNativeStart===nativeStart)pendingNativeStart=null
                nativeStart?.cancel()
            }
        }
    }
    /** Pins only the host service. No media callbacks or cast request until the receiver is ready. */
    private suspend fun retainNativeHost() {
        val connected=CompletableDeferred<Unit>()
        val connection=object:ServiceConnection {
            private fun lost(reason:String) {
                if(hostLease!==this || disconnectJob?.isActive==true)return
                if(connected.completeExceptionally(IllegalStateException(reason)))return
                sessionJob?.cancel()
                controller.close()
                delegate.entryFailed(reason)
                releaseNativeHost()
                stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
            }
            override fun onServiceConnected(name:ComponentName,binder:IBinder){connected.complete(Unit)}
            override fun onServiceDisconnected(name:ComponentName)=lost("CarWith host lease disconnected")
            override fun onBindingDied(name:ComponentName)=lost("CarWith host lease died")
            override fun onNullBinding(name:ComponentName)=lost("CarWith host lease rejected")
        }
        val brand=delegate.brand
        val intent=Intent().setClassName(brand.hostPackage,brand.hostServiceClasses.single())
        check(bindService(intent,connection,Context.BIND_AUTO_CREATE)){"CarWith host lease unavailable"}
        hostLease=connection
        check(withTimeoutOrNull(10_000){connected.await();true}==true){"CarWith host lease timed out"}
        delegate.log("entry","CarWith host lease connected; starting transport without media callbacks")
    }
    private fun releaseNativeHost(){
        hostLease?.let{hostLease=null;unbindService(it)}
    }
    private fun notification(text:String):Notification {
        val stop=PendingIntent.getService(this,1,Intent(this,CarlifeConnectService::class.java).setAction(STOP).putExtra("internal_token",token(this)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return delegate.notification(text,stop)
    }
    override fun onDestroy(){
        if(activeInstance===this)activeInstance=null
        scope.cancel()
        try{if(::delegate.isInitialized)controller.close()}finally{
            releaseNativeHost()
            super.onDestroy()
        }
    }
    companion object {
        const val CONNECT="io.github.iamr0s.carvex.CONNECT";const val STOP="io.github.iamr0s.carvex.STOP"
        private fun prefs(c:Context)=c.getSharedPreferences("entry",Context.MODE_PRIVATE)
        fun markManualStop(c:Context){prefs(c).edit().putBoolean("manual_stop",true).apply()}
        fun clearManualStop(c:Context){prefs(c).edit().putBoolean("manual_stop",false).apply()}
        fun manualStopped(c:Context):Boolean=prefs(c).getBoolean("manual_stop",false)
        @Synchronized private fun token(c:Context):String {
            val p=c.getSharedPreferences("entry",Context.MODE_PRIVATE)
            return p.getString("token",null)?:UUID.randomUUID().toString().also{p.edit().putString("token",it).apply()}
        }
        fun connect(c:Context){c.startForegroundService(Intent(c,CarlifeConnectService::class.java).setAction(CONNECT).putExtra("internal_token",token(c)))}
        fun disconnect(c:Context,fromUi:Boolean=false){
            c.startService(Intent(c,CarlifeConnectService::class.java).setAction(STOP)
                .putExtra("internal_token",token(c)).putExtra("from_ui",fromUi))
        }
        @Volatile private var activeInstance:CarlifeConnectService?=null
        fun setVideoBitrate(value:Int){activeInstance?.controller?.setVideoBitrate(value)}
        /** 手动模拟触发一个 CarWith 键码（按键调节区的“模拟”按钮）。 */
        fun triggerCarWithKey(code:Int){activeInstance?.controller?.sendHostKey(code)}
        fun openRemote(sessionId:String)=activeInstance?.controller?.openRemote(sessionId)
        fun startCarWithAudioProbe(){
            activeInstance?.let{it.controller.startHostAudioProbe()}
        }
        fun toggleCarPlayAudioTest(){
            activeInstance?.let{it.controller.toggleProtocolAudioTest()}
        }
    }
}
