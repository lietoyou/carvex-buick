package io.github.iamr0s.carvex.bluetooth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SelectedVehicleBluetoothTest {
    private val a = "00:00:00:00:00:0A"
    private val b = "00:00:00:00:00:0B"

    @Test fun missingOrEarlyAclBroadcastCannotStrandAConfirmedLink()=runBlocking {
        var checks=0;var hints=0
        assertTrue(awaitClassicLink({++checks==3},1000,5){
            if(++hints>1)awaitCancellation()
        })
        assertEquals(3,checks)
        assertFalse(awaitClassicLink({false},30,5){awaitCancellation()})
        assertTrue(awaitClassicLink({true}){error("already connected")})
    }
    @Test fun connectedButtonStartsSessionWithoutWaitingForAnAclBroadcast() = runBlocking {
        var starts=0
        val bt=prepareSelectedBluetooth(a,{it==a},{error("lookup")},{error("consent")},{error("dial")},{})
        assertNull(startAfterVehicle(bt,{error("already connected")}){starts++})
        assertEquals(1,starts)
    }

    @Test fun acceptedRequestStartsOnlyOnConfirmationAndOtherResultsNeverStart() = runBlocking {
        val events=mutableListOf<String>()
        assertNull(startAfterVehicle(VehicleConnection.REQUESTED,{events.add("confirmed");true}){events.add("start")})
        assertEquals(listOf("confirmed","start"),events)
        assertEquals(VehicleConnection.TIMED_OUT,startAfterVehicle(VehicleConnection.REQUESTED,{false}){error("not connected")})
        for(stop in listOf(VehicleConnection.CANCELED,VehicleConnection.REJECTED,VehicleConnection.UNAVAILABLE)){
            assertEquals(stop,startAfterVehicle(stop,{error("wait")}){error("start")})
        }
        assertThrows(CancellationException::class.java){runBlocking{
            startAfterVehicle(VehicleConnection.REQUESTED,{throw CancellationException()}){error("canceled")}
        }}
        Unit
    }

    @Test fun alreadyConnectedDoesNotAskOrDial() = runBlocking {
        assertEquals(VehicleConnection.ALREADY_CONNECTED, prepareSelectedBluetooth(a, { it == a }, { error("unneeded lookup") },
            { error("unexpected prompt") }, { error("duplicate request") }, {}))
    }

    @Test fun otherConnectedAndAssociatedDeviceCannotSatisfyTarget() = runBlocking {
        val actions = mutableListOf<String>()
        assertEquals(VehicleConnection.REQUESTED, prepareSelectedBluetooth(a, { it == b }, { it == b },
            { actions.add("consent:$it"); VehicleConsent.GRANTED },
            { actions.add("connect:$it"); 0 }, {}))
        assertEquals(listOf("consent:$a", "connect:$a"), actions)
    }

    @Test fun existingAssociationRequestsOnceAndReportsSystemRejection() = runBlocking {
        val requests = mutableListOf<String>()
        val log = mutableListOf<String>()
        assertEquals(VehicleConnection.REJECTED, prepareSelectedBluetooth(a, { false }, { it == a }, { error("unexpected prompt") },
            { requests.add(it); 1 }, { log.add(it) }))
        assertEquals(listOf(a), requests)
        assertTrue(log.last().contains("request-rejected"))
    }

    @Test fun connectingWhileDialogIsOpenDoesNotIssueSecondRequest() = runBlocking {
        var connected = false
        assertEquals(VehicleConnection.ALREADY_CONNECTED, prepareSelectedBluetooth(a, { connected }, { false },
            { connected = true; VehicleConsent.GRANTED }, { error("duplicate request") }, {}))
    }

    @Test fun canceledAndUnavailableBothStopWithoutDialing() = runBlocking {
        for (result in listOf(VehicleConsent.CANCELED, VehicleConsent.UNAVAILABLE)) {
            val proceed = prepareSelectedBluetooth(a, { false }, { false }, { result },
                { error("no consent") }, {})
            assertEquals(if (result == VehicleConsent.UNAVAILABLE) VehicleConnection.UNAVAILABLE else VehicleConnection.CANCELED, proceed)
        }
    }

    @Test fun cancellationNeverDials() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                prepareSelectedBluetooth(a, { false }, { false }, { throw CancellationException() },
                    { error("late request") }, {})
            }
        }
    }
}
