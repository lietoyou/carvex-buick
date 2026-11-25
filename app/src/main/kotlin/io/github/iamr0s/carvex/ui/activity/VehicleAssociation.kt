package io.github.iamr0s.carvex.ui.activity

import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.github.iamr0s.carvex.bluetooth.VehicleConsent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

internal suspend fun requestVehicleAssociation(activity: ComponentActivity?, address: String): VehicleConsent =
    withContext(Dispatchers.Main.immediate) {
        if (Build.VERSION.SDK_INT < 37 || activity == null ||
            !activity.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)
        ) return@withContext VehicleConsent.UNAVAILABLE
        if (activity.isFinishing || activity.isDestroyed) return@withContext VehicleConsent.CANCELED
        val manager = activity.getSystemService(CompanionDeviceManager::class.java)
            ?: return@withContext VehicleConsent.UNAVAILABLE
        val answer = CompletableDeferred<VehicleConsent>()
        fun grant(info: AssociationInfo?) {
            answer.complete(if (info?.deviceMacAddress?.toString().equals(address, true))
                VehicleConsent.GRANTED else VehicleConsent.UNAVAILABLE)
        }
        fun refused(code: Int) = when (code) {
            CompanionDeviceManager.RESULT_CANCELED, CompanionDeviceManager.RESULT_USER_REJECTED -> VehicleConsent.CANCELED
            else -> VehicleConsent.UNAVAILABLE
        }
        val launcher = activity.activityResultRegistry.register("vehicle-bt-${UUID.randomUUID()}",
            ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == CompanionDeviceManager.RESULT_OK) {
                grant(result.data?.getParcelableExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java))
            } else answer.complete(refused(result.resultCode))
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) answer.complete(VehicleConsent.CANCELED)
        }
        activity.lifecycle.addObserver(observer)
        try {
            val request = AssociationRequest.Builder().setSingleDevice(true)
                .addDeviceFilter(BluetoothDeviceFilter.Builder().setAddress(address).build()).build()
            manager.associate(request, activity.mainExecutor, object : CompanionDeviceManager.Callback() {
                override fun onAssociationPending(sender: IntentSender) {
                    if (answer.isActive) try {
                        launcher.launch(IntentSenderRequest.Builder(sender).build())
                    } catch (_: RuntimeException) {
                        answer.complete(VehicleConsent.UNAVAILABLE)
                    }
                }
                override fun onAssociationCreated(info: AssociationInfo) = grant(info)
                override fun onFailure(error: CharSequence?) { answer.complete(VehicleConsent.UNAVAILABLE) }
                override fun onFailure(errorCode: Int, error: CharSequence?) { answer.complete(refused(errorCode)) }
            })
            answer.await()
        } finally {
            answer.cancel()
            launcher.unregister()
            activity.lifecycle.removeObserver(observer)
        }
    }
