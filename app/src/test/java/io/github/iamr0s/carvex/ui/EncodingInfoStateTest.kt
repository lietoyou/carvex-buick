package io.github.iamr0s.carvex.ui

import io.github.iamr0s.carvex.R
import io.github.iamr0s.carvex.sessioncore.Stage
import io.github.iamr0s.carvex.ui.page.encodingPlaceholder
import org.junit.Assert.*
import org.junit.Test

class EncodingInfoStateTest {
    @Test fun showLiveFieldsOnlyDuringAnEstablishedAttempt() {
        for(stage in listOf(Stage.IDLE,Stage.RETRY,Stage.STOPPING,Stage.FAILED))
            assertEquals(R.string.enc_inactive,stage.encodingPlaceholder())
        for(stage in listOf(Stage.HOST,Stage.BLUETOOTH,Stage.PAIR))
            assertEquals(R.string.enc_waiting,stage.encodingPlaceholder())
        for(stage in listOf(Stage.SETUP,Stage.WAIT_FRAME,Stage.STREAMING))
            assertNull(stage.encodingPlaceholder())
    }
}
