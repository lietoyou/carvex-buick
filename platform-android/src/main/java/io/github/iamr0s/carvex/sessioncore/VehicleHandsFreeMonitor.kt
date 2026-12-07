package io.github.iamr0s.carvex.sessioncore

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean

/** Read-only; the WiAP socket and the phone's hands-free profile have separate lifetimes. */
@SuppressLint("MissingPermission")
class VehicleHandsFreeMonitor(private val context:Context,private val target:String,private val log:(String)->Unit,
    private val audioChanged:(Boolean)->Unit={}):AutoCloseable {
    private val closed=AtomicBoolean()
    private var registered=false
    private val adapter=context.getSystemService(BluetoothManager::class.java)?.adapter
    private var profile:BluetoothProfile?=null
    private var audioBusy:Boolean?=null
    /** HFP profile 是否还连着：车机断电/走远时它会先变 false，是判断"车机没了"的硬信号。 */
    @Volatile var linkPresent:Boolean=true
        private set
    @Synchronized private fun audioState(busy:Boolean){
        if(closed.get() || busy==audioBusy)return
        audioBusy=busy
        audioChanged(busy)
    }
    private val changes=object:BroadcastReceiver(){
        @Suppress("DEPRECATION")
        override fun onReceive(context:Context,intent:Intent){
            if(closed.get())return
            val peer=intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)?:return
            if(!runCatching{peer.address.equals(target,true)}.getOrDefault(false))return
            val state=intent.getIntExtra(BluetoothProfile.EXTRA_STATE,-1)
            when(intent.action){
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED->{
                    if(state==BluetoothProfile.STATE_CONNECTED)linkPresent=true
                    if(state==BluetoothProfile.STATE_DISCONNECTED)linkPresent=false
                    report("change",state)
                    if(state==BluetoothProfile.STATE_DISCONNECTED)audioState(false)
                }
                BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED->{
                    val label=when(state){
                        BluetoothHeadset.STATE_AUDIO_CONNECTED->"connected"
                        BluetoothHeadset.STATE_AUDIO_CONNECTING->"connecting"
                        BluetoothHeadset.STATE_AUDIO_DISCONNECTED->"disconnected"
                        else->"unknown"
                    }
                    log("Vehicle HFP audio=$label; audio link only")
                    when(state){
                        BluetoothHeadset.STATE_AUDIO_CONNECTING,BluetoothHeadset.STATE_AUDIO_CONNECTED->audioState(true)
                        BluetoothHeadset.STATE_AUDIO_DISCONNECTED->audioState(false)
                    }
                }
            }
        }
    }
    private fun report(source:String,state:Int?){
        val label=when(state){
            BluetoothProfile.STATE_CONNECTED->"connected"
            BluetoothProfile.STATE_DISCONNECTED->"disconnected"
            BluetoothProfile.STATE_CONNECTING->"connecting"
            BluetoothProfile.STATE_DISCONNECTING->"disconnecting"
            else->"unknown"
        }
        if(!closed.get())log("Vehicle HFP source=$source state=$label")
    }
    @Synchronized fun snapshot(source:String){
        val state=runCatching{profile?.getConnectionState(adapter?.getRemoteDevice(target)?:return@runCatching null)}.getOrNull()
        report(source,state)
    }
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Synchronized fun start(){
        if(closed.get())return
        if(!BondedDevices.permissionGranted(context)){report("permission",null);return}
        val filter=IntentFilter(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED).apply{
            addAction(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED)
        }
        registered=runCatching{
            if(Build.VERSION.SDK_INT>=33)context.registerReceiver(changes,filter,Context.RECEIVER_EXPORTED)
            else context.registerReceiver(changes,filter)
        }.isSuccess
        val listener=object:BluetoothProfile.ServiceListener{
            override fun onServiceConnected(kind:Int,proxy:BluetoothProfile){
                synchronized(this@VehicleHandsFreeMonitor){
                    if(closed.get())runCatching{adapter?.closeProfileProxy(kind,proxy)}
                    else {
                        profile=proxy;snapshot("profile")
                        if(audioBusy==null && proxy is BluetoothHeadset)
                            runCatching{proxy.isAudioConnected(adapter?.getRemoteDevice(target)?:return@runCatching null)}
                                .getOrNull()?.let(::audioState)
                    }
                }
            }
            override fun onServiceDisconnected(kind:Int){
                synchronized(this@VehicleHandsFreeMonitor){profile=null;report("profile-unavailable",null)}
            }
        }
        if(!runCatching{adapter?.getProfileProxy(context,listener,BluetoothProfile.HEADSET)==true}.getOrDefault(false))
            report("profile-unavailable",null)
    }
    @Synchronized override fun close(){
        if(!closed.compareAndSet(false,true))return
        if(registered)runCatching{context.unregisterReceiver(changes)}
        profile?.let{runCatching{adapter?.closeProfileProxy(BluetoothProfile.HEADSET,it)}}
        profile=null
    }
}
