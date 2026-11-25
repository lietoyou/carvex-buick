package io.github.iamr0s.carvex.carplay.core

import io.github.iamr0s.carvex.sessioncore.Options
import org.junit.Assert.*
import org.junit.Test

class VehicleBluetoothHandoffTest {
    private val phone="02:11:22:33:44:55"
    private val expected=mapOf("type" to "disableBluetooth","params" to mapOf("deviceID" to phone))

    @Test fun existingInstallsKeepBluetoothWithoutACommand(){
        val policy=VehicleBluetoothHandoff(Options().keepVehicleBluetooth)
        policy.projectionReady()
        policy.runtime(RuntimeIapState.CONTROL_READY)
        assertNull(policy.claim(phone))
    }
    @Test fun releaseRequiresBothEventsInEitherOrderAndOnlySendsOnce(){
        for(controlFirst in listOf(true,false)){
            val p=VehicleBluetoothHandoff(false)
            if(controlFirst)p.runtime(RuntimeIapState.CONTROL_READY) else p.projectionReady()
            assertNull(p.claim(phone))
            if(controlFirst)p.projectionReady() else p.runtime(RuntimeIapState.CONTROL_READY)
            assertEquals(expected,p.claim(phone))
            p.projectionReady()
            p.runtime(RuntimeIapState.CONTROL_READY)
            assertNull(p.claim(phone))
        }
    }
    @Test fun prematureOrInvalidatedControlIsNeverUsed(){
        for(state in RuntimeIapState.entries.filterNot{it==RuntimeIapState.CONTROL_READY}){
            val p=VehicleBluetoothHandoff(false)
            p.runtime(RuntimeIapState.CONTROL_READY)
            p.runtime(state)
            p.projectionReady()
            assertNull(p.claim(phone))
        }
    }
}
