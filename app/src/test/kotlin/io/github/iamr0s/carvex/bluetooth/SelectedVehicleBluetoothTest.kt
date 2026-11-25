package io.github.iamr0s.carvex.bluetooth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SelectedVehicleBluetoothTest {
    private val a = "00:00:00:00:00:0A"
    private val b = "00:00:00:00:00:0B"

    @Test fun alreadyConnectedDoesNotAskOrDial() = runBlocking {
        assertTrue(prepareSelectedBluetooth(a, { it == a }, { error("unneeded lookup") },
            { error("unexpected prompt") }, { error("duplicate request") }, {}))
    }

    @Test fun otherConnectedAndAssociatedDeviceCannotSatisfyTarget() = runBlocking {
        val actions = mutableListOf<String>()
        assertTrue(prepareSelectedBluetooth(a, { it == b }, { it == b },
            { actions.add("consent:$it"); VehicleConsent.GRANTED },
            { actions.add("connect:$it"); 0 }, {}))
        assertEquals(listOf("consent:$a", "connect:$a"), actions)
    }

    @Test fun existingAssociationRequestsOnceAndContinuesOnSystemRejection() = runBlocking {
        val requests = mutableListOf<String>()
        val log = mutableListOf<String>()
        assertTrue(prepareSelectedBluetooth(a, { false }, { it == a }, { error("unexpected prompt") },
            { requests.add(it); 1 }, { log.add(it) }))
        assertEquals(listOf(a), requests)
        assertTrue(log.last().contains("request-rejected"))
    }

    @Test fun connectingWhileDialogIsOpenDoesNotIssueSecondRequest() = runBlocking {
        var connected = false
        assertTrue(prepareSelectedBluetooth(a, { connected }, { false },
            { connected = true; VehicleConsent.GRANTED }, { error("duplicate request") }, {}))
    }

    @Test fun declinedStopsButUnavailableLeavesOriginalEntryUsable() = runBlocking {
        for (result in listOf(VehicleConsent.CANCELED, VehicleConsent.UNAVAILABLE)) {
            val proceed = prepareSelectedBluetooth(a, { false }, { false }, { result },
                { error("no consent") }, {})
            assertEquals(result == VehicleConsent.UNAVAILABLE, proceed)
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
