package io.github.iamr0s.carvex.carplay.core

/** Both events can arrive first. The command belongs to this AirSession, never a retry or a new peer. */
internal class VehicleBluetoothHandoff(private val keep:Boolean) {
    private var projectionReady=false
    private var runtimeReady=false
    private var claimed=false

    @Synchronized fun projectionReady(){projectionReady=true}
    @Synchronized fun runtime(state:RuntimeIapState){runtimeReady=state==RuntimeIapState.CONTROL_READY}
    @Synchronized fun claim(phoneMac:String):Map<String,Any?>? {
        if(keep||!projectionReady||!runtimeReady||claimed)return null
        claimed=true
        return mapOf("type" to "disableBluetooth","params" to mapOf("deviceID" to phoneMac))
    }
}
