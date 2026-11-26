package io.github.iamr0s.carvex.ui

import io.github.iamr0s.carvex.sessioncore.Stage
import io.github.iamr0s.carvex.ui.model.ConnectionProgress
import io.github.iamr0s.carvex.ui.screen.Dest
import org.junit.Assert.*
import org.junit.Test

class RemoteAvailabilityTest {
    @Test fun onlyAStreamingProjectionCanOpenTheRemote() {
        for (stage in Stage.entries) {
            val id = ConnectionProgress(sessionId = "cast", stage = stage).remoteSession
            assertEquals(stage.name, if (stage == Stage.STREAMING) "cast" else null, id)
        }
        assertNull(ConnectionProgress(stage = Stage.STREAMING).remoteSession)
    }

    @Test fun backReturnsToTheDeviceTab() {
        assertTrue(Dest.Remote.isDetail)
        assertEquals(Dest.Devices, Dest.Remote.tab)
    }
}
