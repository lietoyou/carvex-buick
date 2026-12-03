package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate.PlaybackStatus
import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PlayerCardSourceTest {
    @Test fun unkeyedAndKeyedTransitionsKeepTheSameFirstAndImmediateLyricSequence(){
        val tags=LinkedBlockingQueue<io.github.iamr0s.carvex.carplay.core.MusicFrameTrace>()
        val logs=java.util.concurrent.CopyOnWriteArrayList<String>()
        val card=MusicCard<Int>(CoroutineScope(Dispatchers.IO),{null},{_,tag->tags.add(tag)},
            {},{_,_,tag->tags.add(tag)},logs::add,20,100){1000}
        card.use{
            card.setMode(MusicCardMode.PLAYER)
            fun play(name:String,lyricAction:String="display-update"):Long? {
                card.sessions(listOf(song(name,art=null,line="private line")))
                val first=requireNotNull(tags.poll(2,TimeUnit.SECONDS))
                val lyric=requireNotNull(tags.poll(2,TimeUnit.SECONDS))
                assertEquals("first",first.action);assertEquals("song",first.titleRole)
                assertEquals(lyricAction,lyric.action);assertEquals("lyric",lyric.titleRole)
                assertEquals(first.item,lyric.item)
                assertNotEquals(first.titleRef,lyric.titleRef)
                return first.titleRef
            }
            val a=play("private A","immediate-after-first");val b=play("private B")
            assertNotNull(a);assertNotEquals(a,b)
            assertTrue(logs.last{"reason=player-session" in it}.contains("lastVehicleKey=none"))
            card.trackKey(0xb5);assertEquals(a,play("private A"))
            assertTrue(logs.last{"reason=player-session" in it}.contains("lastVehicleKey=b5"))
            assertTrue(logs.none{"private" in it})
        }
    }
    private val paused=PlayerClock(PlaybackStatus.PAUSED,0,1000,0f)
    private fun song(name:String="A",art:Int?=1,line:String?=null,session:Long=1)=
        PlayerReport(session,PlayerSong("music",name,"Singer",120000,"Album",name,art),paused,line)
    @Test fun transitionCoverClearsOnSkipButNeverOverwritesArtworkWithinTheSong(){
        val events=LinkedBlockingQueue<String>()
        val kept=CountDownLatch(1)
        val card=MusicCard<Int>(CoroutineScope(Dispatchers.IO),{byteArrayOf(it.toByte())},
            {_,_->},{events.add("art:${it.single()}")},
            {t,b,_->events.add("${t.title}:${b?.single()}")},
            {if("action=keep-current" in it)kept.countDown()},
            firstFrameBudgetMs=10000,transitionCover={_,b->b.single()==0.toByte()},playerTime={1000})
        card.use{
            card.setMode(MusicCardMode.PLAYER)
            card.sessions(listOf(song("A",1)))
            assertEquals("A:1",events.poll(2,TimeUnit.SECONDS))
            card.sessions(listOf(song("B",0)))
            assertEquals("B:null",events.poll(2,TimeUnit.SECONDS))
            card.sessions(listOf(song("B",2)))
            assertEquals("art:2",events.poll(2,TimeUnit.SECONDS))
            card.sessions(listOf(song("B",0)))
            assertTrue(kept.await(2,TimeUnit.SECONDS))
            card.replay()
            assertEquals("B:2",events.poll(2,TimeUnit.SECONDS))
            card.sessions(listOf(song("C",2)))
            assertEquals("C:null",events.poll(2,TimeUnit.SECONDS))
            assertEquals("art:2",events.poll(2,TimeUnit.SECONDS))
        }
    }
    @Test fun unrelatedQqImageOfTheSameSizeIsKept(){
        assertFalse(qqTransitionCover("com.tencent.qqmusic",ByteArray(3073)))
    }
    private class Card(gapMs:Long=1200,encode:(Int)->ByteArray?={byteArrayOf(it.toByte())}):AutoCloseable {
        val events=LinkedBlockingQueue<String>()
        val card=MusicCard(CoroutineScope(Dispatchers.IO),encode,{t,_->t.title?.let{events.add("text:$it")}},
            {events.add("art:${it.single()}")},{t,b,_->events.add("item:${t.title}:${b?.single()}")},{},50,gapMs){1000}
        fun expect(s:String)=assertEquals(s,events.poll(2,TimeUnit.SECONDS))
        override fun close()=card.close()
    }

    @Test fun playerOnlyIgnoresHostFramesAndUsesRecipientTrackForLateAndRevisedArt(){
        Card().use{f->
            f.card.setMode(MusicCardMode.PLAYER)
            f.card.sessions(listOf(song(art=null)));f.expect("item:A:null")
            f.card.update(Track(title="wrong lyric"),true);f.card.noItem()
            assertTrue(f.events.isEmpty())
            f.card.sessions(listOf(song(line="one")));f.expect("text:one");f.expect("art:1")
            f.card.sessions(listOf(song(art=2,line="one")));f.expect("art:2")
            f.card.sessions(listOf(song("B",2)));f.expect("item:B:null");f.expect("art:2")
            f.card.sessions(null);f.expect("item::null")
            f.card.update(Track(title="still not allowed"));assertTrue(f.events.isEmpty())
            f.card.setMode(MusicCardMode.MIXED);f.card.update(Track(title="host"));f.expect("item:host:null")
        }
    }

    @Test fun aLyricUpdateDoesNotReencodeCoverOrCreateAnItem(){
        val decodes=AtomicInteger()
        Card{decodes.incrementAndGet();byteArrayOf(it.toByte())}.use{f->
            f.card.sessions(listOf(song(line="first")));assertTrue(f.events.isEmpty())
            f.card.setMode(MusicCardMode.PLAYER);f.expect("item:A:1");f.expect("text:first")
            f.card.sessions(listOf(song(line="second")));f.expect("text:second")
            f.card.sessions(listOf(song()));f.expect("text:A")
            assertEquals(1,decodes.get());assertTrue(f.events.isEmpty())
        }
    }

    @Test fun pauseAndSeekRecomputeTimedLineAndChangingMediaIdStartsANewItem(){
        val r=song().copy(lyrics="[00:01.00]one\n[00:02.50]two")
        Card().use{f->
            f.card.setMode(MusicCardMode.PLAYER);f.card.sessions(listOf(r));f.expect("item:A:1")
            f.card.sessions(listOf(r.copy(clock=paused.copy(position=2500))));f.expect("text:two")
            f.card.sessions(listOf(r.copy(clock=paused.copy(position=1000))));f.expect("text:one")
            f.card.sessions(listOf(r.copy(song=r.song.copy(mediaId="other"),lyrics=null)));f.expect("item:A:null");f.expect("art:1")
        }
    }
    @Test fun choosePlayingSessionInSystemPriorityOrder(){
        val a=song(session=1)
        val b=song("B",session=2).copy(clock=paused.copy(status=PlaybackStatus.PLAYING))
        val c=song("C",session=3).copy(clock=b.clock)
        assertSame(b,activePlayer(listOf(a,b,c)))
        assertSame(c,activePlayer(listOf(c,b,a)))
        assertSame(a,activePlayer(listOf(a)))
        assertNull(activePlayer(listOf(a.copy(clock=paused.copy(status=PlaybackStatus.STOPPED)))))
    }
    @Test fun placeholderAloneIsNotASongButARealStandardTitleIsUsable(){
        assertNull(playerTrackTitle("未知歌曲",null,"stale lyric",false))
        assertNull(playerTrackTitle(null,null,"Unknown Track",false))
        assertEquals("B",playerTrackTitle("未知歌曲","B","lyric",false))
        assertEquals("未知歌曲",playerTrackTitle(null,"未知歌曲",null,true))
        assertEquals("B",playerTrackTitle(null,null,"B",false))
    }
    @Test fun skipAcrossMissingMetadataAndStoppedStateNeverEmitsAnEmptyTitle(){
        Card().use{f->
            f.card.setMode(MusicCardMode.PLAYER);f.card.sessions(listOf(song()));f.expect("item:A:1")
            f.card.sessions(emptyList())
            val b=song("B",2)
            f.card.sessions(listOf(b.copy(clock=paused.copy(status=PlaybackStatus.STOPPED))))
            f.card.replay();assertTrue(f.events.isEmpty())
            f.card.sessions(listOf(b));f.expect("item:B:null");f.expect("art:2")
            f.card.sessions(emptyList());f.card.sessions(listOf(b));assertTrue(f.events.isEmpty())
            f.card.sessions(listOf(b.copy(line="verse")));f.expect("text:verse")
        }
    }
    @Test fun noCoverAfterGapSendsNewTitleThenPatchesWithoutAnotherLyric(){
        Card().use{f->
            f.card.setMode(MusicCardMode.PLAYER);f.card.sessions(listOf(song()));f.expect("item:A:1")
            f.card.sessions(emptyList())
            f.card.sessions(listOf(song("B",null)));f.expect("item:B:null")
            f.card.sessions(listOf(song("B",2)));f.expect("art:2")
            assertTrue(f.events.isEmpty())
        }
    }
    @Test fun sustainedStopClearsOnceAndPauseDoesNotClear(){
        Card(gapMs=40).use{f->
            f.card.setMode(MusicCardMode.PLAYER);f.card.sessions(listOf(song()));f.expect("item:A:1")
            f.card.sessions(listOf(song().copy(clock=paused.copy(status=PlaybackStatus.STOPPED))))
            f.card.sessions(emptyList());f.expect("item::null")
            f.card.sessions(emptyList());assertTrue(f.events.isEmpty())
            f.card.sessions(listOf(song("B",2)));f.expect("item:B:2")
            assertNull(f.events.poll(100,TimeUnit.MILLISECONDS))
        }
    }
    @Test fun lateDecodeFromMissingSessionCannotPublishInTheGapOrOverwriteTheNextSong(){
        val started=CountDownLatch(1);val finish=CountDownLatch(1)
        Card{n->if(n==9){started.countDown();finish.await(3,TimeUnit.SECONDS)};byteArrayOf(n.toByte())}.use{f->
            f.card.setMode(MusicCardMode.PLAYER)
            f.card.sessions(listOf(song(art=9)));assertTrue(started.await(1,TimeUnit.SECONDS))
            f.card.sessions(emptyList());finish.countDown()
            assertNull(f.events.poll(100,TimeUnit.MILLISECONDS))
            f.card.sessions(listOf(song("B",2)));f.expect("item:B:null");f.expect("art:2");assertTrue(f.events.isEmpty())
        }
    }
    @Test fun switchCancelsUnfinishedOldCoverAndMixedModeStillUsesHostText(){
        val started=CountDownLatch(1);val finish=CountDownLatch(1);val done=CountDownLatch(1)
        Card{n->if(n==9){started.countDown();finish.await(2,TimeUnit.SECONDS);done.countDown()};byteArrayOf(n.toByte())}.use{f->
            f.card.setMode(MusicCardMode.PLAYER);f.card.sessions(listOf(song(art=9)))
            assertTrue(started.await(2,TimeUnit.SECONDS))
            f.card.setMode(MusicCardMode.MIXED);f.expect("item::null")
            f.card.update(Track(title="host"));f.expect("item:host:null")
            finish.countDown();assertTrue(done.await(2,TimeUnit.SECONDS));f.card.replay();f.expect("item:host:null")
            assertTrue(f.events.isEmpty())
        }
    }
    @Test fun lrcSupportsMultipleTimestampsOffsetSeekPauseAndPlaybackSpeed(){
        val lyrics=TimedLyrics.parse("[ar:artist]\n[offset:+500]\n[00:01.00][00:03.000]one\n[00:04.5]two")
        val clock=PlayerClock(PlaybackStatus.PLAYING,0,1000,2f)
        assertEquals(TimedLyrics.Display(null,250),lyrics.display(clock,1000))
        assertEquals(TimedLyrics.Display("one",1000),lyrics.display(clock,1250))
        assertEquals(TimedLyrics.Display("one",null),lyrics.display(paused.copy(position=2500),9000))
        assertEquals(TimedLyrics.Display("two",null),lyrics.display(clock,3000))
        assertNull(TimedLyrics.parse("An album description").display(clock,9000).line)
    }
}
