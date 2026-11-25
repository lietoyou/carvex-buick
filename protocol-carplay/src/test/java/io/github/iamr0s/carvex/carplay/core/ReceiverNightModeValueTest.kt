package io.github.iamr0s.carvex.carplay.core

import org.junit.Assert.*
import org.junit.Test

class ReceiverNightModeValueTest {
    @Test fun readsBinaryPlistBooleansAndNumbersWithoutGuessingDay() {
        fun decode(value:Any)=Plist.decode(Plist.encode(value))
        assertEquals(0,ReceiverNightModeValue.read(decode(false)))
        assertEquals(1,ReceiverNightModeValue.read(decode(true)))
        assertEquals(1,ReceiverNightModeValue.read(decode(1L)))
        assertEquals(2,ReceiverNightModeValue.read(decode(2.0)))
        for(value in listOf(null,"false",1.5,Double.NaN,Long.MAX_VALUE))
            assertNull(ReceiverNightModeValue.read(value))
    }
    @Test fun acceptsBothCommandLocationsAndNeverInfersFromUnrelatedFields() {
        assertEquals(0,ReceiverNightModeValue.command(mapOf("nightMode" to false)))
        assertEquals(1,ReceiverNightModeValue.command(mapOf("params" to mapOf("nightMode" to true))))
        assertEquals(0,ReceiverNightModeValue.command(mapOf("params" to mapOf("nightMode" to 0L))))
        assertNull(ReceiverNightModeValue.command(mapOf("params" to emptyMap<String,Any>())))
        assertNull(ReceiverNightModeValue.command(mapOf("uiAppearanceMode" to 1)))
    }
}
