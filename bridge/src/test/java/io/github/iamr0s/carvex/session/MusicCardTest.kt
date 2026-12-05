package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class MusicCardTest {
    private class Fixture(wait:Long=2000,switch:Long=wait,transition:(String,ByteArray)->Boolean={_,_->false},
                          encode:(Int)->ByteArray?={byteArrayOf(it.toByte())}):AutoCloseable {
        val events=LinkedBlockingQueue<String>()
        val items=LinkedBlockingQueue<Track>()
        val card=MusicCard(CoroutineScope(Dispatchers.IO),encode,
            {t,_->events.add("text:${t.title}")},{events.add("art:${it.single()}")},
            {t,b,_->items.add(t);events.add("item:${t.title}:${b?.single()}")},{},
            firstFrameBudgetMs=wait,transitionCover=transition,switchWaitMs=switch)
        fun player(title:String,art:Int?,ms:Long=1000,owner:String="music")=
            PlayerSong(owner,title,"artist",ms,"album",title,art)
        fun frame(title:String,ms:Long=1000,artist:String="artist")=
            card.update(Track(title=title,artist=artist,durationMs=ms,album="album"),presentation=true)
        fun next(expected:String)=assertEquals(expected,events.poll(3,TimeUnit.SECONDS))
        override fun close()=card.close()
    }
    @Test fun sameAlbumArtIsPairedOnEachSkipEvenWhenDurationAndArtistAreIdentical(){
        Fixture().use{f->
            f.card.players(listOf(f.player("A",7)));f.frame("A");f.next("item:A:7")
            // A switch waits for the new item's own cover, so title and image ship together even
            // when the two tracks share the same album art.
            f.card.players(listOf(f.player("B",7)));f.frame("B");f.next("item:B:7")
            val a=requireNotNull(f.items.remove().persistentId)
            val b=requireNotNull(f.items.remove().persistentId)
            assertNotEquals(a,b)
            f.frame("line one",artist="B-artist");f.next("text:line one")
            f.frame("line two",artist="B-artist");f.next("text:line two")
            assertTrue(f.events.isEmpty())
            f.card.replay();f.next("item:line two:7")
            assertEquals(b,f.items.remove().persistentId)
            // 回到听过的曲目：缓存命中，首帧就是歌名＋封面，不再经过空白帧。
            f.card.players(listOf(f.player("A",7)));f.frame("A");f.next("item:A:7")
            assertEquals(a,f.items.remove().persistentId)
        }
    }
    /** A track we already encoded must come back from the cache, not from another decode. */
    @Test fun aKnownTrackReusesItsEncodedCoverWithoutDecodingAgain(){
        var encodes=0
        Fixture(2000){n->encodes++;byteArrayOf(n.toByte())}.use{f->
            f.card.players(listOf(f.player("A",1)));f.frame("A");f.next("item:A:1")
            f.card.players(listOf(f.player("B",2)));f.frame("B");f.next("item:B:null");f.next("art:2")
            val decoded=encodes
            f.card.players(listOf(f.player("A",1)));f.frame("A");f.next("item:A:1")
            assertEquals("a known track must not be decoded twice",decoded,encodes)
        }
    }
    @Test fun timedOutFrameGetsBlankThenPlayerAloneSuppliesTheImage(){
        Fixture(20).use{f->
            f.card.players(listOf(f.player("A",1)));f.frame("B",2000);f.next("item:B:null")
            val id=requireNotNull(f.items.remove().persistentId)
            f.card.players(listOf(f.player("B",2,2000)));f.next("art:2")
            f.frame("line",2000,"B-artist");f.next("text:line")
            f.card.players(listOf(f.player("B",2,2000)));assertTrue(f.events.isEmpty())
            f.card.replay();f.next("item:line:2")
            assertEquals(id,f.items.remove().persistentId)
        }
    }
    @Test fun distinctTitleBeforePlayerConfirmationMovesToNewItemInsteadOfStayingOnA(){
        Fixture().use{f->
            f.card.players(listOf(f.player("A",1)));f.frame("A");f.next("item:A:1")
            f.frame("B");assertTrue("a switch holds the card until its own cover arrives",f.events.isEmpty())
            f.card.players(listOf(f.player("B",2)));f.next("item:B:2")
            f.card.players(listOf(f.player("B",3)));f.next("art:3")
        }
    }
    @Test fun disabledAccessDoesNotHoldTextOrRestoreCarWithArt(){
        Fixture().use{f->
            f.frame("B");assertEquals("item:B:null",f.events.poll())
            f.frame("verse",artist="B - artist");assertEquals("text:verse",f.events.poll())
            f.card.players(listOf(f.player("B",2)));f.next("art:2")
            f.card.noItem();f.next("item::null");f.card.players(listOf(f.player("B",9)))
            assertTrue(f.events.isEmpty())
        }
    }
    @Test fun droppedPermissionReleasesPendingFrameImmediately(){
        Fixture().use{f->
            f.card.players(emptyList());f.frame("B");assertTrue(f.events.isEmpty())
            f.card.players(null);assertEquals("item:B:null",f.events.poll())
        }
    }
    @Test fun matchingUsesCreditsWhileLyricsScrollAndRejectsAmbiguousSessions(){
        Fixture(25).use{f->
            f.card.players(listOf(f.player("B",2),f.player("B",3,owner="other")))
            f.frame("line one",artist="B-artist");f.next("item:line one:null")
            f.card.players(listOf(f.player("another song",1)));assertTrue(f.events.isEmpty())
            f.card.players(listOf(f.player("B",2)));f.next("art:2")
        }
    }
    @Test fun aSwitchWithoutAnyCoverPublishesBlankOnlyWhenTheWaitExpires(){
        Fixture(2000,60).use{f->
            f.card.players(listOf(f.player("A",1)));f.frame("A");f.next("item:A:1")
            f.frame("B",2000);assertTrue("the card must not open the new item empty",f.events.isEmpty())
            f.next("item:B:null")
        }
    }
    @Test fun theTransitionCoverDoesNotCountAsTheRealCover(){
        Fixture(2000,60,{_,_->true}).use{f->
            f.card.players(listOf(f.player("A",1)));f.frame("A");f.next("item:A:null")
            f.card.players(listOf(f.player("B",2)));f.frame("B",2000)
            f.next("item:B:null");assertTrue(f.events.isEmpty())
        }
    }
    @Test fun lateDecodeCannotPatchNextSongAndLyricsFollowTheFirstFrame(){
        val decoding=CountDownLatch(1);val release=CountDownLatch(1)
        Fixture(2000){n->
            if(n==1){decoding.countDown();release.await(3,TimeUnit.SECONDS)}
            byteArrayOf(n.toByte())
        }.use{f->
            f.card.players(listOf(f.player("A",1)));f.frame("A")
            assertTrue(decoding.await(2,TimeUnit.SECONDS))
            // The new title and its lyric lines are held with the card: the first frame carries the
            // image, then the newest line follows. A stale decode for A can never patch B.
            f.frame("B",2000);f.frame("line one",2000,"B-artist");f.frame("line two",2000,"B-artist")
            assertTrue(f.events.isEmpty())
            f.card.players(listOf(f.player("B",2,2000)))
            f.next("item:B:2");f.next("text:line two")
            release.countDown();f.card.replay();f.next("item:line two:2");assertTrue(f.events.isEmpty())
        }
    }
    @Test fun newDurationBeforeTitleWaitsForTheTitledClearEvenWithPlayerCoverReady(){
        Fixture().use{f->
            f.card.players(listOf(f.player("A",1)));f.frame("A");f.next("item:A:1")
            f.card.update(Track(durationMs=2000))
            f.card.players(listOf(f.player("B",2,2000)))
            f.card.replay();assertTrue(f.events.isEmpty())
            f.frame("B",2000);f.next("item:B:null");f.next("art:2")
            assertTrue(f.events.isEmpty())
        }
    }
    @Test fun aLateAlbumOrArtistInTheDurationTransitionIsNotAnotherTrackChange(){
        Fixture().use{f->
            f.frame("A");f.next("item:A:null");f.frame("B",2000);f.next("item:B:null")
            f.card.update(Track(title="B",artist="new artist",durationMs=2000,album="new album"),true)
            f.next("text:null");assertTrue(f.events.isEmpty())
        }
    }
    @Test fun partialHostReportsDoNotReplaceTheCurrentLyric(){
        Fixture().use{f->
            f.card.update(Track(title="Song"));f.next("item:Song:null")
            f.card.update(Track(artist="Artist"));f.next("text:null")
            f.card.update(Track(title="first line"),true);f.next("text:first line")
            f.card.update(Track(title="second line",artist="Song - Artist"),true);f.next("text:second line")
            f.card.update(Track(title="Song",artist="Artist"));assertTrue(f.events.isEmpty())
        }
    }
    @Test fun unreadablePlayerArtTimesOutAndANewSourceCanRecover(){
        Fixture(25){if(it<0)null else byteArrayOf(it.toByte())}.use{f->
            f.card.players(listOf(f.player("B",-1)));f.frame("B");f.next("item:B:null")
            f.card.players(listOf(f.player("B",2)));f.next("art:2")
        }
    }
    @Test fun boundedSourcesAndRestrictedNetworkFallback(){
        assertArrayEquals(byteArrayOf(5),PlayerCover.limited(ByteArrayInputStream(byteArrayOf(5))))
        assertNull(PlayerCover.limited(ByteArrayInputStream(ByteArray(2*1024*1024+1))))
        assertEquals("https://p1.music.126.net/a.jpg",PlayerCover.secureCoverAddress("http://p1.music.126.net/a.jpg").toString())
        for(url in listOf("http://192.168.0.1/a","http://music.126.net.example.org/a","http://p1.music.126.net:80/a",
            "https://127.0.0.1/a","https://user@p1.music.126.net/a","file:///cache/photo"))
            assertNull(PlayerCover.secureCoverAddress(url))
    }
}
