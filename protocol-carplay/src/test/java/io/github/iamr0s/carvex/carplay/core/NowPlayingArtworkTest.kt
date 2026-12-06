package io.github.iamr0s.carvex.carplay.core

import org.junit.Assert.*
import org.junit.Test

class NowPlayingArtworkTest {
    private class Peer {
        val ids=mutableListOf<Int>()
        val file=mutableListOf<ByteArray>()
        val done=mutableListOf<(Throwable?)->Unit>()
        var now=0L
        var room=10
        private var nextId=128
        val art=NowPlayingArtwork({room},{ids.add(it)},{b,ack->file.add(b);done.add(ack);true},{},{now},
            {nextId.also{nextId=if(it==255)128 else it+1}})
        fun commands()=file.map{it[1].toInt() and 255}
    }
    @Test fun waitsForStartAndPacesChunksByAck(){
        val p=Peer();val art=ByteArray(30){(it+1).toByte()}
        p.art.update(art);assertTrue(p.file.isEmpty());p.art.subscription(true)
        assertArrayEquals(byteArrayOf(128.toByte(),4,0,0,0,0,0,0,0,30,0,2),p.file.single())
        p.art.reply(129,1);assertEquals(listOf(4),p.commands())
        p.art.reply(128,1);p.art.reply(128,1);assertEquals(listOf(4,128),p.commands())
        p.art.reply(128,3);p.done[1](null);assertEquals(2,p.file.size)
        p.art.reply(128,1);p.done[2](null)
        assertEquals(listOf(4,128,0,64),p.commands())
        assertArrayEquals(art,p.file.drop(1).fold(byteArrayOf()){all,b->all+b.copyOfRange(2,b.size)})
        p.art.reply(128,5);p.done[3](null);p.art.update(art.copyOf())
        assertFalse(p.art.pending());assertEquals(1,p.ids.size)
    }
    @Test fun stopReplacementAndLateRepliesCannotSendTheOldPicture(){
        val p=Peer();p.art.subscription(true);p.art.update(ByteArray(32){1})
        p.art.reply(128,1)
        p.art.update(byteArrayOf(2));p.done[1](null);p.art.reply(128,1)
        assertEquals(listOf(4,128,2,4),p.commands())
        p.art.reply(129,1);assertArrayEquals(byteArrayOf(129.toByte(),192.toByte(),2),p.file.last())
        p.art.subscription(false);p.art.reply(129,5);assertFalse(p.art.pending())
        p.art.subscription(true);assertEquals(listOf(128,129,130),p.ids)
        p.art.reply(130,6);assertFalse(p.art.pending())
        p.art.close();p.art.reply(130,1);assertFalse(p.art.pending())
    }
    @Test fun identicalCoverOnNewItemGetsFreshFileNotJustPreviousId(){
        val p=Peer();val cover=byteArrayOf(7)
        p.art.subscription(true);p.art.update(cover);p.art.reply(128,1);p.art.reply(128,5)
        p.art.update(cover.copyOf());assertEquals(listOf(128),p.ids)
        p.art.update(null);p.art.update(cover.copyOf())
        assertEquals(listOf(128,129),p.ids)
        assertEquals(listOf(4,192,4),p.commands())
        assertArrayEquals(byteArrayOf(129.toByte(),4,0,0,0,0,0,0,0,0,0,2),p.file.last())
        p.art.reply(129,1);assertArrayEquals(byteArrayOf(129.toByte(),192.toByte()),p.file.last())
        p.art.reply(129,5);assertEquals(listOf(128,129,130),p.ids)
        p.art.reply(130,1);assertArrayEquals(byteArrayOf(130.toByte(),192.toByte(),7),p.file.last())
    }
    @Test fun skipDropsQueuedOldArtAndLateRepliesNeverResurrectIt(){
        val p=Peer();p.art.subscription(true);p.art.update(null);p.art.update(byteArrayOf(1))
        p.art.update(null);p.art.reply(128,5);p.art.update(byteArrayOf(2));p.art.update(byteArrayOf(3))
        assertEquals(listOf(4,2,4),p.commands());p.art.reply(129,1);p.art.reply(129,5)
        p.art.reply(130,1);assertArrayEquals(byteArrayOf(130.toByte(),192.toByte(),3),p.file.last())
    }
    @Test fun preparedCoverGetsTheFirstReferenceOnEachTrackEvenWithIdenticalJpegs(){
        val p=Peer();p.art.subscription(true)
        repeat(2){i->
            val id=128+i
            p.art.replaceItem(byteArrayOf(7))
            assertEquals(id,p.ids.last())
            assertEquals(1L,java.nio.ByteBuffer.wrap(p.file.last(),2,8).long)
            p.art.reply(id,1)
            assertArrayEquals(byteArrayOf(id.toByte(),192.toByte(),7),p.file.last())
            p.art.reply(id,5)
        }
        assertEquals(listOf(128,129),p.ids)
    }
    @Test fun revisedCoverSupersedesProvisionalImageWhileTheTitledClearIsInFlight(){
        for(started in listOf(false,true)){
            val p=Peer();p.art.subscription(true);p.art.replaceItem(null)
            p.art.update(byteArrayOf(3))
            if(started)p.art.reply(128,1)
            p.art.update(byteArrayOf(7))
            assertEquals(listOf(128),p.ids)
            if(!started)p.art.reply(128,1)
            p.art.reply(128,5)
            p.done[1](null)
            assertEquals(listOf(128,129),p.ids)
            p.art.reply(129,1)
            assertArrayEquals(byteArrayOf(129.toByte(),192.toByte(),7),p.file.last())
        }
    }
    @Test fun emptyArtworkStaysEmptyUntilARealImageAndRejectionOrTimeoutDoesNotBlockIt(){
        for(mode in listOf("accepted","rejected","timeout")){
            val p=Peer();p.art.subscription(true);p.art.update(null)
            if(mode=="accepted"){
                p.art.reply(128,1);p.art.reply(128,5);assertFalse(p.art.pending())
                p.art.update(byteArrayOf(9))
            }else{
                p.art.update(byteArrayOf(9))
                if(mode=="rejected")p.art.reply(128,6) else {p.now=20_000_000_000L;p.art.tick()}
            }
            assertEquals(listOf(128,129),p.ids)
            p.art.reply(129,1);assertArrayEquals(byteArrayOf(129.toByte(),192.toByte(),9),p.file.last())
        }
    }
    @Test fun noSessionOrNoStartDoesNotRetryOnProgress(){
        val p=Peer();p.room=0;p.art.subscription(true);p.art.update(byteArrayOf(1));assertTrue(p.file.isEmpty())
        p.room=100;p.art.subscription(true);p.now=20_000_000_000L
        p.art.reply(128,1);assertEquals(listOf(4,2),p.commands())
        p.art.update(byteArrayOf(2));assertEquals(2,p.file.size)
        p.art.subscription(true);p.art.reply(129,5)
        assertFalse(p.art.pending());assertEquals(listOf(4,2,4),p.commands())
    }
}
