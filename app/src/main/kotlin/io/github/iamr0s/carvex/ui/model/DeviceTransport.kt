package io.github.iamr0s.carvex.ui.model

import android.content.Context
import android.os.Build
import com.baidu.carlife.service.CarlifeConnectService
import io.github.iamr0s.carvex.BuildConfig
import io.github.iamr0s.carvex.bluetooth.VehicleConsent
import io.github.iamr0s.carvex.bluetooth.VehicleConnection
import io.github.iamr0s.carvex.bluetooth.prepareManualVehicle
import io.github.iamr0s.carvex.bluetooth.startAfterVehicle
import io.github.iamr0s.carvex.bluetooth.awaitSelectedClassic
import io.github.iamr0s.carvex.host.mixing.service.MixingBrand
import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.Permissions
import io.github.iamr0s.carvex.sessioncore.BridgeStore
import io.github.iamr0s.carvex.sessioncore.BondedDevices
import io.github.iamr0s.carvex.sessioncore.ConnectionMode
import io.github.iamr0s.carvex.sessioncore.ProjectionRemote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Boundary between the DeviceApp-style UI and the real bridge implementation.
 *
 * The old implementation used a delay and random numbers here. The bridge has one real
 * connection entry point today (the Bluetooth/iAP2 session in [CarlifeConnectService]), so the
 * transport deliberately exposes the protocol/carrier mode rather than a raw radio name. Session progress and diagnostics are read
 * from [BridgeStore] by [DeviceViewModel].
 */
interface DeviceTransport {
    fun openRemote(sessionId: String): ProjectionRemote?
    suspend fun scan(): List<Device>
    suspend fun connect(device: Device, mode: ConnectionMode, consent: suspend (String) -> VehicleConsent): ConnectionEntry
    suspend fun disconnect(device: Device)
    /** The current bridge does not expose a synthetic ping operation. */
    suspend fun ping(device: Device): Int = error("Session ping is not available")
}

sealed interface ConnectionEntry {
    data object ServiceStarted : ConnectionEntry
    data class Bluetooth(val result: VehicleConnection) : ConnectionEntry
}

class RealDeviceTransport(private val context: Context) : DeviceTransport {
    override fun openRemote(sessionId: String) = CarlifeConnectService.openRemote(sessionId)
    companion object {
        /** Modes backed by the current CarPlay bootstrap adapter. */
        val supportedModes: Set<ConnectionMode> = setOf(ConnectionMode.CARPLAY_BLUETOOTH)

        /** Compatibility view used by the existing settings UI. */
        val supportedMethods: Set<Method> = Method.entries.filterTo(linkedSetOf()) { it.mode in supportedModes }
    }

    override suspend fun scan(): List<Device> = withContext(Dispatchers.IO) {
        BondedDevices.list(context).map { paired ->
            Device(
                id = paired.address.uppercase().hashCode(),
                name = paired.name,
                signal = Signal.Unknown,
                address = paired.address.uppercase(),
            )
        }
    }

    override suspend fun connect(device: Device, mode: ConnectionMode, consent: suspend (String) -> VehicleConsent): ConnectionEntry {
        check(mode in supportedModes) {
            "${mode.displayName} is not supported by the active bridge session"
        }
        check(Permissions.granted(context)) { context.getString(R.string.required_permission_error) }
        return withContext(Dispatchers.IO) {
            // SessionController reads this target when the service starts. The service itself
            // owns the real Bluetooth/iAP2 handshake and foreground lifecycle.
            val target = device.address.uppercase()
            BridgeStore.configure(BridgeStore.options.value.copy(target = target))
            val brand = MixingBrand.forFlavor(BuildConfig.FLAVOR)
            if (brand.needsHostLease) {
                val result=prepareManualVehicle(context, target, consent) { detail ->
                    BridgeStore.log("ui", "Manual vehicle Bluetooth target=$target $detail")
                }
                val stopped=startAfterVehicle(result, {
                    Build.VERSION.SDK_INT>=37 && awaitSelectedClassic(context,target)
                }) {
                    BridgeStore.log("ui","Manual vehicle Bluetooth target=$target link=confirmed; requesting CarPlay session")
                    CarlifeConnectService.connect(context)
                }
                if(stopped==null)ConnectionEntry.ServiceStarted else ConnectionEntry.Bluetooth(stopped)
            } else {
                CarlifeConnectService.connect(context)
                ConnectionEntry.ServiceStarted
            }
        }
    }

    override suspend fun disconnect(device: Device) = withContext(Dispatchers.IO) {
        CarlifeConnectService.disconnect(context,fromUi=true)
    }
}
