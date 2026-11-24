package io.github.iamr0s.carvex.carplay

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.SystemClock
import io.github.iamr0s.carvex.carplay.core.*
import io.github.iamr0s.carvex.sessioncore.Options
import io.github.iamr0s.carvex.sessioncore.Resources
import kotlinx.coroutines.*
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

internal suspend fun <S,L> modes3Rounds(
    listenOnly:Boolean,outbound:suspend()->S,inbound:suspend(Boolean)->S,
    close:(S)->Unit,sync:suspend(S,Modes3Round)->L,log:(String)->Unit
):Pair<S,L>{
    var listen=listenOnly
    for(round in Modes3Round.entries){
        currentCoroutineContext().ensureActive()
        val socket=if(listen)inbound(round==Modes3Round.PHONE) else try{outbound()}catch(e:IOException){
            currentCoroutineContext().ensureActive()
            if(round!=Modes3Round.ACCESSORY)throw e
            log("modes3-B outbound failed before iAP: ${e.javaClass.simpleName}; waiting for selected peer")
            listen=true;inbound(false)
        }
        log("modes3-B RFCOMM=${if(listen)"inbound" else "outbound"} fresh=true round=$round")
        try{return socket to sync(socket,round)}
        catch(t:Throwable){
            close(socket)
            if(t !is Modes3Silence||round!=Modes3Round.ACCESSORY)throw t
            log("${t.message}; old socket closed before phone-initiated sync")
        }
    }
    error("No Bluetooth synchronization round")
}

@SuppressLint("MissingPermission")
internal suspend fun modes3Bluetooth(
    context:Context,options:Options,r:Resources,log:(String)->Unit,onFailure:(Throwable)->Unit,
    open:suspend(suspend()->BluetoothSocket)->BluetoothSocket,detect:suspend(()->Unit)->Unit
):Pair<BluetoothSocket,IapLink>{
    val adapter=context.getSystemService(BluetoothManager::class.java).adapter?:error("Bluetooth unavailable")
    check(adapter.isEnabled){"请先开启蓝牙"}
    val peer=adapter.bondedDevices.singleOrNull{it.address==options.target}?:error("目标车机尚未配对")
    val service=WiapBluetoothPolicy.Service.LEGACY
    var listener:BluetoothServerSocket?=null
    suspend fun connect():BluetoothSocket=coroutineScope {
        val socket=r.own(peer.createRfcommSocketToServiceRecord(service.remoteUuid))
        val pending=AtomicBoolean(true)
        val deadline=launch(Dispatchers.IO){delay(20_000);if(pending.compareAndSet(true,false))runCatching{socket.close()}}
        try{
            socket.connect()
            if(!pending.compareAndSet(true,false))throw SocketTimeoutException("RFCOMM connect deadline")
            currentCoroutineContext().ensureActive();socket
        }catch(t:Throwable){r.release(socket);throw t}
        finally{pending.set(false);deadline.cancel()}
    }
    suspend fun accept(fresh:Boolean):BluetoothSocket{
        val server=listener?:r.own(adapter.listenUsingRfcommWithServiceRecord("CarPlay Probe",service.localUuid)).also{listener=it}
        val until=SystemClock.elapsedRealtime()+if(fresh)120_000 else 60_000
        while(true){
            currentCoroutineContext().ensureActive()
            val left=until-SystemClock.elapsedRealtime()
            if(left<=0)throw SocketTimeoutException("Selected peer RFCOMM listen deadline")
            val socket=server.accept(left.toInt())
            if(socket.remoteDevice.address==peer.address)return r.own(socket)
            socket.close();log("modes3-B rejected unsolicited inbound peer")
        }
    }
    try{
        return modes3Rounds(options.listen,{open{connect()}},{fresh->open{accept(fresh)}},{r.release(it)},{socket,round->
            val link=r.own(IapLink(socket.inputStream,socket.outputStream,log,onFailure))
            try{detect{link.startModes3(round){socket.close()}};link}
            catch(t:Throwable){r.release(link);throw t}
        },log)
    }finally{listener?.let{r.release(it)}}
}
