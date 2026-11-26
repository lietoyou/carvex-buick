package io.github.iamr0s.carvex.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class VehicleConsent { GRANTED, CANCELED, UNAVAILABLE }
enum class VehicleConnection { ALREADY_CONNECTED, REQUESTED, CANCELED, UNAVAILABLE, REJECTED }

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
