package io.github.iamr0s.carvex.sessioncore

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class SessionJournalTest {
    @get:Rule val temp=TemporaryFolder()
    private val first="1000-abcdef01"
    private val next="2000-abcdef02"
    private suspend fun SessionJournal.text(k:String)=ByteArrayOutputStream().also{export(k,it)}.toString("UTF-8")

    @Test fun archiveExceedsRollingLimitsAndKeepsEveryLineInOrder()=runBlocking {
        SessionJournal(temp.newFolder()).use{j->
            val payload="x".repeat(480)
            val lines=(1..3400).map{"$it $payload"}
            j.begin(first){"header"};lines.forEach{j.line(first,it)}
            j.finish(first,false,"end");j.awaitWrites()
            val saved=j.history.value.single()
            assertTrue(saved.bytes>1024*1024);assertEquals("complete",saved.status)
            assertEquals(listOf("header")+lines+"end",j.text(first).trimEnd().lines())
        }
    }
    @Test fun liveSnapshotDoesNotCloseRecordingAndRetryDoesNotMixIds()=runBlocking {
        SessionJournal(temp.newFolder()).use{j->
            j.begin(first){"first"};j.line(first,"start");assertEquals("first\nstart\n",j.text(first))
            j.line(first,"cleanup");j.finish(first,true,"failure")
            j.begin(next){"next"};j.line(first,"late");j.finish(first,false,"stale end")
            j.line(next,"resume");j.finish(next,false,"end")
            assertEquals("first\nstart\ncleanup\nfailure\n",j.text(first))
            assertEquals("next\nresume\nend\n",j.text(next))
            assertEquals(listOf("complete","failed"),j.history.value.map{it.status})
            j.delete(first);assertEquals(listOf(next),j.history.value.map{it.key})
        }
    }
    @Test fun interruptedFileIsRecoveredAndActiveFileCannotBeDeleted()=runBlocking {
        val dir=temp.newFolder()
        SessionJournal(dir).use{j->
            j.begin(first){"start"};j.line(first,"last event")
            try{j.delete(first);fail("deleted active journal")}catch(_:IllegalArgumentException){}
        }
        SessionJournal(dir).use{j->
            j.awaitWrites();assertEquals("interrupted",j.history.value.single().status)
            assertEquals("start\nlast event\n",j.text(first))
        }
    }
    @Test fun nextAttemptContainsRecentFailureAndInterruptedStagesEvenAcrossProcessDeath()=runBlocking {
        val dir=temp.newFolder()
        SessionJournal(dir).use{j->
            j.begin(first){"header"};j.line(first,"t [abcdef01] stage DETECT")
            j.line(first,"t [abcdef01] failure: IOException peer closed");j.finish(first,true,"end")
            j.begin(next){"header"};j.line(next,"t [abcdef02] stage PAIR")
        }
        SessionJournal(dir).use{j->
            val third="3000-abcdef03";j.begin(third,true){"header"}
            val text=j.text(third)
            assertTrue(text.contains("archive=failed: lastObservedStage=DETECT videoRECORD=not observed error=IOException peer closed"))
            assertTrue(text.contains("archive=interrupted: lastObservedStage=PAIR"))
            val later="999000-abcdef04";j.begin(later,true){"header"}
            assertFalse(j.text(later).contains("Previous connection"))
        }
    }
    @Test fun slowManualExportDoesNotBlockRecordingOrIncludeLaterLines()=runBlocking {
        SessionJournal(temp.newFolder()).use{j->
            val started=CompletableDeferred<Unit>()
            val release=CompletableDeferred<Unit>()
            val output=object:ByteArrayOutputStream(){
                override fun write(b:ByteArray,off:Int,len:Int){
                    started.complete(Unit);runBlocking{release.await()};super.write(b,off,len)
                }
            }
            j.begin(first){"start"}
            val copy=async(Dispatchers.IO){j.export(first,output)}
            try{
                withTimeout(5000){
                    started.await();j.line(first,"during copy");j.awaitWrites()
                }
            }finally{release.complete(Unit)}
            copy.await()
            assertEquals("start\n",output.toString("UTF-8"))
            j.finish(first,false,"end")
            assertEquals("start\nduring copy\nend\n",j.text(first))
        }
    }
    @Test fun diskFailureNeverReportsASavedSession()=runBlocking {
        val invalid=File(temp.root,"not-a-directory").apply{writeText("x")}
        SessionJournal(invalid).use{j->
            j.begin(first){"header"};j.line(first,"body");j.finish(first,false,"end");j.awaitWrites()
            assertNull(j.recording.value);assertNotNull(j.error.value);assertTrue(j.history.value.isEmpty())
        }
    }
}
