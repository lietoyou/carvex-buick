package io.github.iamr0s.carvex.sessioncore

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.time.Instant

class DiagnosticLogTextTest {
    private fun line(index: Int) = "${Instant.EPOCH.plusMillis(index.toLong())} [session] line=$index"

    @Test fun vehicleAppearanceReplaysAfterBindingAndNeverEchoesHostOrCrossesSessions() = runBlocking {
        val id=BridgeStore.begin(1)
        val received=mutableListOf<Boolean?>()
        try {
            BridgeStore.recordReceiverNightMode(id,ReceiverNightModeSource.INFO,0)
            BridgeStore.recordReceiverNightMode(id,ReceiverNightModeSource.COMMAND,1)
            val job=launch(Dispatchers.Unconfined) { BridgeStore.vehicleNightFor(id).toList(received) }
            assertEquals(listOf(true),received)
            BridgeStore.recordReceiverNightMode(id,ReceiverNightModeSource.COMMAND,1)
            BridgeStore.recordReceiverNightMode(id,ReceiverNightModeSource.COMMAND,22)
            assertEquals(22,BridgeStore.state.value.receiverNightMode?.value)
            BridgeStore.update(id){it.copy(hostNightMode=0)}
            assertEquals(listOf(true),received)
            BridgeStore.recordReceiverNightMode(id,ReceiverNightModeSource.COMMAND,0)
            val next=BridgeStore.begin(2)
            assertTrue(job.isCompleted)
            BridgeStore.recordReceiverNightMode(next,ReceiverNightModeSource.COMMAND,22)
            assertNull(BridgeStore.state.value.vehicleNight)
            BridgeStore.recordReceiverNightMode(next,ReceiverNightModeSource.INFO,1)
            assertEquals(listOf(true,false),received)
            assertEquals(true,BridgeStore.state.value.vehicleNight)
        } finally { BridgeStore.idle(); BridgeStore.clearLogs() }
    }

    @Test fun receiverReportsKeepRepeatsAndSurviveLogTrafficButNotClear() {
        BridgeStore.clearLogs()
        val id=BridgeStore.begin(1)
        try {
            repeat(30){BridgeStore.log(id,"initial traffic $it")}
            assertTrue(BridgeStore.recordReceiverNightMode(id,ReceiverNightModeSource.INFO,0))
            repeat(2){assertTrue(BridgeStore.recordReceiverNightMode(id,ReceiverNightModeSource.COMMAND,1))}
            BridgeStore.update(id){it.copy(hostNightMode=0)}
            val last=requireNotNull(BridgeStore.state.value.receiverNightMode)
            assertEquals(3L,last.sequence);assertEquals(1,last.value)
            assertEquals(ReceiverNightModeSource.COMMAND,last.source)
            val next=BridgeStore.begin(2)
            assertNull(BridgeStore.state.value.receiverNightMode)
            assertFalse(BridgeStore.recordReceiverNightMode(id,ReceiverNightModeSource.COMMAND,0))
            repeat(2050){BridgeStore.log(next,"new traffic $it")}
            val samples=BridgeStore.export().lineSequence().filter{"Receiver nightMode source=" in it}.toList()
            assertEquals(3,samples.size)
            assertTrue(samples.any{it.endsWith("source=/info value=0 sample=1")})
            assertTrue(samples.any{it=="${last.at} [$id] Receiver nightMode source=setNightMode value=1 sample=3"})
            assertTrue(BridgeStore.recordReceiverNightMode(next,ReceiverNightModeSource.COMMAND,0))
            assertEquals(1L,BridgeStore.state.value.receiverNightMode?.sequence)
            BridgeStore.clearLogs()
            assertFalse("Receiver nightMode source=" in BridgeStore.export())
        } finally { BridgeStore.clearLogs(); BridgeStore.idle() }
    }

    @Test fun retentionKeepsStartupAndNewestTwoThousandRatherThanUiFourHundred() {
        val all = (0 until 2500).map(::line)
        val retained = DiagnosticLogText.retain(all)
        assertEquals(2000, retained.size)
        assertEquals(all.take(24), retained.take(24))
        assertEquals(all.takeLast(1976), retained.drop(24))
    }

    @Test fun smallLogIsNotTruncated() {
        val all = (0 until 600).map(::line)
        assertEquals(all, DiagnosticLogText.retain(all))
    }

    @Test fun interruptedMediaEvidenceSurvivesTrafficInOrderIncludingRepeatedStarts() {
        BridgeStore.clearLogs()
        val id=BridgeStore.begin(1)
        val start="Audio host state observed category=1 state=1"
        val events=listOf("Vehicle HFP source=profile state=connected",start,"Audio SETUP accepted category=1 type=100",
            "Audio host state observed category=1 state=0","Vehicle HFP audio=connected; audio link only",
            "MainAudio host media STOP; preserving negotiated owner=ours","Audio TEARDOWN accepted category=1 type=100/media",
            "Vehicle HFP audio=disconnected; audio link only",start,"Music host PCM first nonzero block for activation",
            "MainAudio SETUP deferred: receiver holds main audio; take=500","Audio first RTP category=1 type=100",
            "Compressed RTP category=1 type=100 codec=AAC_LC packets=1; audible acceptance pending")
        try{
            repeat(225){BridgeStore.log(id,"startup $it")}
            events.forEachIndexed{i,event->BridgeStore.log(id,"$event marker=$i")}
            repeat(2050){BridgeStore.log(id,"Media window hostBlocks=$it")}
            fun markers()=BridgeStore.export().lineSequence().filter{"[$id]" in it && " marker=" in it}
                .map{it.substringAfter("[$id] ")}.toList()
            assertEquals(events.mapIndexed{i,event->"$event marker=$i"},markers())
            BridgeStore.clearLogs()
            assertTrue(markers().isEmpty())
        }finally{BridgeStore.clearLogs();BridgeStore.idle()}
    }

    @Test fun exportIncludesDiskHistoryAndPendingMemoryWithoutDuplicateRows() {
        val disk = (0 until 2700).map(::line)
        val recent = (1000 until 3000).map(::line)
        val exported = DiagnosticLogText.merge(1, 1, disk, listOf(line(15)), recent)
        assertEquals((0 until 3000).map(::line), exported)
        assertTrue(exported.first().startsWith("1970-01-01T00:00:00Z [session]"))
    }

    @Test fun pendingClearExcludesOldDiskEvenBeforeWriterTruncatesIt() {
        val exported = DiagnosticLogText.merge(2, 1, listOf(line(1)), emptyList(), listOf(line(2)))
        assertEquals(listOf(line(2)), exported)
    }

    @Test fun completedClearAllowsNewGenerationDisk() {
        val exported = DiagnosticLogText.merge(2, 2, listOf(line(2)), emptyList(), listOf(line(3)))
        assertEquals(listOf(line(2), line(3)), exported)
    }

    @Test fun timestampsSortChronologicallyAcrossZeroAndFractionalSeconds() {
        assertEquals(listOf(line(0), line(1), line(1000)),
            DiagnosticLogText.merge(0, 0, listOf(line(1)), listOf(line(1000)), listOf(line(0))))
    }

    @Test fun diskReadRetainsMoreThanFourHundredLinesAndUtf8() {
        val file = Files.createTempFile("carvex-log-test", ".txt").toFile()
        try {
            val lines = (0 until 3000).map { line(it) + " 导航" }
            file.writeText(lines.joinToString("\n", postfix = "\n"))
            assertEquals(lines, DiagnosticLogText.readDisk(file))
        } finally { file.delete() }
    }

    @Test fun oversizedDiskReadIsBoundedAndDiscardsPartialLeadingLine() {
        val file = Files.createTempFile("carvex-log-test", ".txt").toFile()
        try {
            val lines = (0 until 4000).map { line(it) + " 导航".repeat(100) }
            file.writeText(lines.joinToString("\n", postfix = "\n"))
            val exported = DiagnosticLogText.readDisk(file)
            assertTrue(exported.size < lines.size)
            assertEquals(lines.takeLast(exported.size), exported)
            assertTrue(exported.joinToString("\n").toByteArray(Charsets.UTF_8).size <= DiagnosticLogText.DISK_BYTES)
        } finally { file.delete() }
    }

    @Test fun liveLoggerActuallyUpdatesMemoryAndRawExport() {
        BridgeStore.clearLogs()
        val session = BridgeStore.begin(1)
        try {
            repeat(2100) { BridgeStore.log(session, "retention-regression-$it") }
            assertEquals(2000, BridgeStore.logs.value.size)
            assertTrue(BridgeStore.logs.value.first().endsWith("retention-regression-0"))
            assertTrue(BridgeStore.logs.value.last().endsWith("retention-regression-2099"))
            val exported = BridgeStore.export()
            assertTrue(exported.contains("[$session] retention-regression-0"))
            assertTrue(exported.contains("[$session] retention-regression-2099"))
            assertTrue(exported.lineSequence().count() > 400)
            BridgeStore.clearLogs()
            assertFalse(BridgeStore.export().contains("retention-regression-"))
        } finally { BridgeStore.clearLogs(); BridgeStore.idle() }
    }
}
