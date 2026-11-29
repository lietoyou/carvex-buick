package io.github.iamr0s.carvex.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import androidx.annotation.RequiresApi

enum class VehicleConsent { GRANTED, CANCELED, UNAVAILABLE }
enum class VehicleConnection { ALREADY_CONNECTED, REQUESTED, CANCELED, UNAVAILABLE, REJECTED, TIMED_OUT }

/** A platform admission is not a connected link. Only a confirmed selected peer can start the service. */
internal suspend fun startAfterVehicle(result: VehicleConnection, awaitLink: suspend () -> Boolean,
    start: () -> Unit): VehicleConnection? {
    when(result) {
        VehicleConnection.ALREADY_CONNECTED -> Unit
        VehicleConnection.REQUESTED -> if(!awaitLink())return VehicleConnection.TIMED_OUT
        else -> return result
    }
    currentCoroutineContext().ensureActive()
    start()
    return null
}

internal suspend fun awaitClassicLink(connected:()->Boolean,timeoutMs:Long=30_000,pollMs:Long=500,
    awaitHint:suspend ()->Unit):Boolean = withTimeoutOrNull(timeoutMs){
    while(!connected())withTimeoutOrNull(pollMs){awaitHint()}
    true
}==true

@RequiresApi(37)
@SuppressLint("MissingPermission")
internal suspend fun awaitSelectedClassic(context:Context,address:String):Boolean {
    val device=context.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(address)?:return false
    val hints=Channel<Unit>(Channel.CONFLATED)
    val receiver=object:BroadcastReceiver(){
        override fun onReceive(ctx:Context,intent:Intent){
            val peer=intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE,BluetoothDevice::class.java)
            if(intent.action==BluetoothDevice.ACTION_ACL_CONNECTED && device==peer) {
                hints.trySend(Unit)
            }
        }
    }
    context.registerReceiver(receiver,IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED),Context.RECEIVER_EXPORTED)
    return try {
        // A broadcast can precede the platform state change, or the link can predate registration.
        awaitClassicLink({device.isConnected(BluetoothDevice.TRANSPORT_BREDR)}){hints.receive()}
    }finally{context.unregisterReceiver(receiver);hints.cancel()}
}

internal suspend fun prepareSelectedBluetooth(
    address: String,
    connected: (String) -> Boolean,
    associated: (String) -> Boolean,
    consent: suspend (String) -> VehicleConsent,
    connect: (String) -> Int,
    log: (String) -> Unit,
): VehicleConnection {
    if (connected(address)) {
        log("state=connected action=skip")
        return VehicleConnection.ALREADY_CONNECTED
    }
    log("state=disconnected")
    if (!associated(address)) {
        when (consent(address)) {
            VehicleConsent.CANCELED -> { log("association=canceled"); return VehicleConnection.CANCELED }
            VehicleConsent.UNAVAILABLE -> { log("association=unavailable"); return VehicleConnection.UNAVAILABLE }
            VehicleConsent.GRANTED -> Unit
        }
        currentCoroutineContext().ensureActive()
        if (connected(address)) {
            log("state=connected-after-consent action=skip")
            return VehicleConnection.ALREADY_CONNECTED
        }
    }
    currentCoroutineContext().ensureActive()
    val status = connect(address)
    log(if (status == BluetoothStatusCodes.SUCCESS) "action=connect-requested" else "action=request-rejected status=$status")
    return if (status == BluetoothStatusCodes.SUCCESS) VehicleConnection.REQUESTED else VehicleConnection.REJECTED
}

@SuppressLint("MissingPermission") // The transport checks nearby-device permissions; connect() also needs the association.
internal suspend fun prepareManualVehicle(
    context: Context, address: String, consent: suspend (String) -> VehicleConsent, log: (String) -> Unit,
): VehicleConnection {
    if (Build.VERSION.SDK_INT < 37) {
        log("action=unavailable reason=platform-api")
        return VehicleConnection.UNAVAILABLE
    }
    return try {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            log("action=unavailable reason=bluetooth-unavailable")
            return VehicleConnection.UNAVAILABLE
        }
        prepareSelectedBluetooth(address,
            connected = { adapter.getRemoteDevice(it).isConnected(BluetoothDevice.TRANSPORT_BREDR) },
            associated = { target ->
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP) &&
                    context.getSystemService(CompanionDeviceManager::class.java)?.myAssociations.orEmpty()
                        .any { it.deviceMacAddress?.toString().equals(target, ignoreCase = true) }
            },
            consent = consent,
            connect = { adapter.getRemoteDevice(it).connect() },
            log = log,
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: RuntimeException) {
        log("action=unavailable reason=${error.javaClass.simpleName}")
        VehicleConnection.UNAVAILABLE
    }
}
