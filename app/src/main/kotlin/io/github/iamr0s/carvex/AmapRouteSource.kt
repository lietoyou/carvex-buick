package io.github.iamr0s.carvex

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import io.github.iamr0s.carvex.session.RouteTotals
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class AmapRouteSource(context:Context,private val receive:(RouteTotals)->Unit,
                               private val log:(String)->Unit):AutoCloseable {
    private val app=context.applicationContext
    private val uid=runCatching{app.packageManager.getApplicationInfo(PACKAGE,0).uid}.getOrDefault(-1)
    private val closed=AtomicBoolean()
    private val worker=ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,ArrayBlockingQueue(32))
    private val pipes=ConcurrentHashMap.newKeySet<ParcelFileDescriptor>()
    @Volatile private var listener:Listener?=null
    private var first=true

    private fun enqueue(block:()->Unit):Boolean=try{worker.execute(block);true}catch(_:RejectedExecutionException){false}
    private inner class Listener(val service:IBinder):Binder(){
        @Volatile var accepted=false
        private val payload=AmapRoutePayload()
        fun current()=!closed.get() && listener===this
        private fun deliver(raw:String,at:Long,elapsed:Long){
            if(!current() || !accepted)return
            val value=runCatching{payload.read(raw,at,elapsed)}.getOrNull()?:return
            if(current()){
                receive(value)
                if(first){first=false;log("Navigation Link first route totals: meters=${value.meters} seconds=${value.seconds}")}
            }
        }
        override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean{
            if(code==INTERFACE_TRANSACTION){reply?.writeString(CALLBACK);return true}
            if(code !in 1..2 || getCallingUid()!=uid)return false
            data.enforceInterface(CALLBACK)
            val at=System.currentTimeMillis()/1000
            val elapsed=SystemClock.elapsedRealtime()
            val text=data.readString()
            val fd=if(code==2 && data.readInt()!=0)ParcelFileDescriptor.CREATOR.createFromParcel(data) else null
            if(fd!=null){
                pipes.add(fd)
                if(!current() || !enqueue{
                    try{
                        if(current() && accepted)ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
                            val out=ByteArrayOutputStream()
                            val buffer=ByteArray(8192)
                            while(true){
                                val n=input.read(buffer)
                                if(n<0)break
                                if(n>AmapRoutePayload.MAX-out.size())return@use
                                out.write(buffer,0,n)
                            }
                            deliver(out.toString("UTF-8"),at,elapsed)
                        }
                    }catch(_:java.io.IOException){}finally{pipes.remove(fd);runCatching{fd.close()}}
                }){pipes.remove(fd);runCatching{fd.close()}}
            }else if(current() && text!=null && text.length<=131072){
                enqueue{deliver(text,at,elapsed)}
            }
            reply?.writeNoException()
            return true
        }
    }

    private val connection=object:ServiceConnection{
        override fun onServiceConnected(name:ComponentName,service:IBinder){
            if(closed.get())return
            val l=Listener(service)
            listener=l
            enqueue{
                if(!l.current())return@enqueue
                try{
                    require(service.interfaceDescriptor==CONTROL)
                    val auth=call(service,1){it.readString()}
                    if(auth==null || JSONObject(auth).optString("status")!="success"){
                        log("Navigation Link authentication not accepted");return@enqueue
                    }
                    if(!l.current())return@enqueue
                    l.accepted=call(service,3,{it.writeStrongBinder(l)}){it.readInt()!=0}
                    if(!l.current() && l.accepted){unregister(l);return@enqueue}
                    log("Navigation Link registered=${l.accepted}")
                }catch(e:Exception){log("Navigation Link unavailable: ${e.javaClass.simpleName}")}
            }
        }
        override fun onServiceDisconnected(name:ComponentName){listener=null}
        override fun onBindingDied(name:ComponentName){listener=null;log("Navigation Link binding ended")}
    }
    private val bound=try{
        uid>=0 && app.bindService(Intent("com.autonavi.minimap.service.NAVIGATION_SERVICE")
            .setComponent(ComponentName(PACKAGE,SERVICE)),connection,Context.BIND_AUTO_CREATE)
    }catch(_:SecurityException){false}
    init { if(!bound)log("Navigation Link unavailable: map service not bound") }
    private fun <T> call(service:IBinder,code:Int,write:(Parcel)->Unit={},read:(Parcel)->T):T{
        val req=Parcel.obtain();val reply=Parcel.obtain()
        try{
            req.writeInterfaceToken(CONTROL);write(req)
            check(service.transact(code,req,reply,0));reply.readException()
            return read(reply)
        }finally{reply.recycle();req.recycle()}
    }
    private fun unregister(l:Listener){if(l.accepted){l.accepted=false
        runCatching{call(l.service,4,{it.writeStrongBinder(l)}){Unit}}
    }}
    override fun close(){
        if(!closed.compareAndSet(false,true))return
        val old=listener;listener=null
        pipes.forEach{runCatching{it.close()}}
        worker.queue.clear()
        if(old!=null)enqueue{unregister(old)}
        if(bound)runCatching{app.unbindService(connection)}
        worker.shutdown()
    }
    companion object{
        private const val PACKAGE="com.autonavi.minimap"
        private const val SERVICE="com.amap.bundle.wearable.connect.glass.AmapLinkService"
        private const val CONTROL="com.amap.linksdk.aidldefine.ILinkSdkControl"
        private const val CALLBACK="com.amap.linksdk.aidldefine.ILinkSdkCallback"
    }
}
