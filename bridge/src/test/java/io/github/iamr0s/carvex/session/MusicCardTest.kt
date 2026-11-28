package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.*

class MusicCardTest {
    private fun <S:Any> MusicCard<S>.update(delta:Track,input:S?,reportsImage:Boolean,
        presentation:Boolean=false,imageKey:String?=null,fallback:S?=null){
        update(delta,presentation,if(reportsImage) ({ input?.let{MusicCard.Artwork(it,imageKey,fallback)} }) else null)
    }
    @Test(timeout=6000) fun automaticAdvanceRefreshesEarlierBitmapAndLateAlbumDoesNotClearAgain(){
        val images=LinkedBlockingQueue<Int>()
        val changes=mutableListOf<Boolean>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{byteArrayOf(it.toByte())},
            {_,replace->changes+=replace},{images.add(it?.single()?.toInt()?:-1)},
            {}).use{card->
            fun report(duration:Long,album:String,cover:Int)=card.update(
                Track(title="display",artist="credit",album=album,durationMs=duration),cover,true,presentation=true)
            report(1000,"old",1);assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            report(1000,"old",2);assertTrue(images.isEmpty())
            report(2000,"old",1)
            assertEquals(-1,images.poll())
            assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            report(2000,"new",3)
            assertEquals(3,images.poll(2,TimeUnit.SECONDS))
            report(2000,"new",4)
            assertEquals(listOf(false,true,false),changes)
            assertTrue(images.isEmpty())
        }
    }
    @Test(timeout=6000) fun durationBeforeArtistClearsAndResendsEvenAnIdenticalBitmap() {
        val images=LinkedBlockingQueue<Int>()
        val changes=mutableListOf<Boolean>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{byteArrayOf(it.toByte())},
            {_,replace->changes+=replace},{images.add(it?.single()?.toInt()?:-1)},
            {}).use{card->
            fun report(artist:String,duration:Long,bitmap:Int) =
                card.update(Track(title="display line",artist=artist,durationMs=duration),bitmap,true,presentation=true)
            report("A",85081,1)
            assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            report("A",262866,1)
            assertEquals(-1,images.poll())
            assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            report("B",262866,1)
            report("B",262866,2)
            assertEquals(2,images.poll(2,TimeUnit.SECONDS))
            assertEquals(listOf(false,true,false),changes)
            assertTrue(images.isEmpty())
        }
    }

    @Test(timeout=6000) fun repeatedAddressWithOldBytesAcceptsChangedEmbeddedThenLocks() {
        val images=LinkedBlockingQueue<Int>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{byteArrayOf(it.toByte())},
            {_,_->},{images.add(it?.single()?.toInt()?:-1)},
            {}).use{card->
            fun song(name:String,bitmap:Int)=card.update(Track(title=name),1,true,imageKey="current",fallback=bitmap)
            song("A",1)
            assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            song("B",1)
            assertEquals(-1,images.poll())
            assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            song("B",2)
            assertEquals(2,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="line"),presentation=true){error("cover already selected")}
            assertTrue(images.isEmpty())
        }
    }
    @Test(timeout=6000) fun lyricHeadersBindArtworkToSongNotEachDisplayLine(){
        val images=LinkedBlockingQueue<Int>();val text=mutableListOf<Pair<String?,Boolean>>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{byteArrayOf(it.toByte())},
            {t,r->text.add(t.title to r)},{images.add(it?.single()?.toInt()?:-1)},{}).use{card->
            card.update(Track(title="Song A - Singer",artist="Song A-Singer",durationMs=12000),1,true,presentation=true)
            assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="line one",artist="Song A-Singer",durationMs=12000),null,true,presentation=true)
            card.update(Track(title="line two",artist="Song A-Singer"),null,false,presentation=true)
            assertEquals("line two" to false,text.last());assertTrue(images.isEmpty())
            card.update(Track(title="line two",artist="Song B-Singer",durationMs=12000),null,true,presentation=true)
            assertEquals("line two" to true,text.last());assertEquals(-1,images.poll())
            card.update(Track(title="Song B - Singer",artist="Song B-Singer"),2,true,presentation=true)
            assertEquals(2,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="another line",artist="Song B-Singer"),3,true,presentation=true)
            assertEquals("another line" to false,text.last());assertTrue(images.isEmpty())
        }
    }
    @Test(timeout=6000) fun joiningMidLyricsReadsCoverOnceAndForwardsEveryNewLine(){
        val images=LinkedBlockingQueue<Int>();val text=mutableListOf<Pair<String?,Boolean>>()
        var reads=0
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{byteArrayOf(if(it==99) 2 else 1)},
            {t,r->text.add(t.title to r)},{images.add(it?.single()?.toInt()?:-1)},{}).use{card->
            fun line(n:Int,art:Int?)=card.update(Track(title="line$n",artist="credit",durationMs=238520),presentation=true){
                reads++;art?.let{MusicCard.Artwork(it)}
            }
            line(0,1);assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            repeat(17){line(it+1,it+2)};line(18,null);line(19,99)
            assertEquals(1,reads);assertTrue(images.isEmpty())
            assertEquals((0..19).map{"line$it" to false},text)
        }
    }
    @Test(timeout=6000) fun unreadableNewAddressDoesNotSuppressSharedEmbeddedArt(){
        val images=LinkedBlockingQueue<Int>();val decoded=LinkedBlockingQueue<Int>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{decoded.add(it);if(it<0)null else byteArrayOf(it.toByte())},
            {_,_->},{images.add(it?.single()?.toInt()?:-1)},{}).use{card->
            card.update(Track(title="A",album="one"),1,true,presentation=true)
            assertEquals(1,images.poll(2,TimeUnit.SECONDS));assertEquals(1,decoded.poll())
            card.update(Track(title="B",album="two"),-1,true,presentation=true,imageKey="b",fallback=1)
            assertEquals(-1,images.poll());assertEquals(-1,decoded.poll(2,TimeUnit.SECONDS));assertEquals(1,decoded.poll(2,TimeUnit.SECONDS))
            assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="B",album="two"),1,true,presentation=true,imageKey="b")
            assertEquals(1,decoded.poll(2,TimeUnit.SECONDS));assertTrue(images.isEmpty())
        }
    }
    @Test(timeout=6000) fun aHyphenInOrdinaryArtistIsNotALyricIdentity(){
        val images=LinkedBlockingQueue<Int>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{byteArrayOf(it.toByte())},
            {_,_->},{images.add(it?.single()?.toInt()?:-1)},{}).use{card->
            card.update(Track(title="A",artist="A-Band"),1,true);assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="B",artist="A-Band"));assertEquals(-1,images.poll())
        }
    }
    @Test fun partialArtistAndSpacedLyricsCreditKeepOneItem(){
        val updates=mutableListOf<Pair<Track,Boolean>>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{byteArrayOf(it.toByte())},
            {t,changed->updates+=t to changed},{error("unexpected artwork reset")},{}).use{card->
            card.update(Track(title="Song"))
            card.update(Track(artist="Artist"))
            assertEquals(Track(artist="Artist") to false,updates.last())
            card.update(Track(title="first line"),presentation=true)
            card.update(Track(title="second line",artist="Song - Artist"),presentation=true)
            val count=updates.size
            card.update(Track(title="Song",artist="Artist"))
            assertEquals(count,updates.size)
            card.update(Track(title="third line",artist="Song - Artist"),presentation=true)
            assertEquals(Track(title="third line") to false,updates.last())
            assertTrue(updates.none{it.second})
        }
    }
    @Test(timeout=6000) fun lateAAfterBandCAndProgressNeverBecomesCsArtwork(){
        val decoding=CountDownLatch(1);val release=CountDownLatch(1)
        val images=LinkedBlockingQueue<Int>();val titles=mutableListOf<String>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{n->
            if(n==1){decoding.countDown();release.await(3,TimeUnit.SECONDS)}
            byteArrayOf(n.toByte())
        },{t,_->t.title?.let(titles::add)},{it?.let{b->images.add(b.single().toInt())}},{}).use{card->
            card.update(Track(title="A"),1,true);assertTrue(decoding.await(2,TimeUnit.SECONDS))
            card.update(Track(title="B"),2,true);card.update(Track(title="C"),null,true)
            card.update(Track(elapsedMs=1400));release.countDown()
            card.update(Track(title="C"),3,true);assertEquals(3,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="C"),3,true);card.replay();assertEquals(3,images.poll())
            assertTrue(images.isEmpty());assertEquals("C",titles.last())
        }
    }
    @Test(timeout=6000) fun rapidReturnToAUsesAFreshTicket(){
        val started=CountDownLatch(1);val release=CountDownLatch(1)
        val images=LinkedBlockingQueue<Int>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{
            if(it==2){started.countDown();release.await(2,TimeUnit.SECONDS)}
            byteArrayOf(it.toByte())
        },{_,_->},{it?.let{b->images.add(b.single().toInt())}},{}).use{card->
            card.update(Track(title="A"),1,true,imageKey="a");assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="B"),2,true,imageKey="b");assertTrue(started.await(2,TimeUnit.SECONDS))
            card.update(Track(title="A"),1,true,imageKey="a");release.countDown()
            assertEquals(1,images.poll(2,TimeUnit.SECONDS));assertTrue(images.isEmpty())
        }
    }
    @Test(timeout=6000) fun skipWithNoImageClearsImmediatelyAndAcceptsArtworkOnlyCallback(){
        val images=LinkedBlockingQueue<Int>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{byteArrayOf(it.toByte())},{_,_->},
            {images.add(it?.single()?.toInt()?:-1)},{}).use{card->
            card.update(Track(title="A",queueIndex=3),7,true)
            assertEquals(7,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="B",queueIndex=4))
            assertEquals(-1,images.poll())
            card.update(Track(elapsedMs=200));assertTrue(images.isEmpty())
            card.update(Track(),7,true);assertEquals(7,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="lyric"),8,true,presentation=true,imageKey="art2")
            assertEquals(8,images.poll(2,TimeUnit.SECONDS))
            assertTrue(images.isEmpty())
        }
    }
    @Test(timeout=6000) fun lyricsContinueWhileAddressResolvesAndPreviousBitmapIsNeverOffered(){
        val reading=CountDownLatch(1);val release=CountDownLatch(1);val images=LinkedBlockingQueue<Int>()
        val updates=mutableListOf<Track>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{
            if(it==9){reading.countDown();release.await(2,TimeUnit.SECONDS)}
            byteArrayOf(it.toByte())
        },{t,_->updates+=t},{images.add(it?.single()?.toInt()?:-1)},{}).use{card->
            card.update(Track(title="A"),3,true)
            assertEquals(3,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="B"),9,true,imageKey="b",fallback=3)
            assertEquals(-1,images.poll());assertTrue(reading.await(2,TimeUnit.SECONDS))
            card.update(Track(title="lyric",artist="B-Singer"),9,true,presentation=true,imageKey="b",fallback=4)
            assertEquals("lyric",updates.last().title);assertTrue(images.isEmpty());release.countDown()
            assertEquals(9,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="next lyric",artist="B-Singer"),presentation=true){error("cover already selected")}
            assertEquals(Track(title="next lyric"),updates.last())
            val count=updates.size
            card.update(Track(title="B",artist="Singer"))
            assertEquals(count,updates.size)
            card.replay()
            assertEquals("next lyric",updates.last().title);assertEquals(9,images.poll())
        }
    }
    @Test fun boundedSourcesAndRestrictedNetworkFallback(){
        assertArrayEquals(byteArrayOf(5),CarWithCover.limited(ByteArrayInputStream(byteArrayOf(5))))
        assertNull(CarWithCover.limited(ByteArrayInputStream(ByteArray(2*1024*1024+1))))
        assertNotNull(CarWithCover.allowedHttps("https://p1.music.126.net/a.jpg"))
        assertEquals("https://p1.music.126.net/a.jpg",CarWithCover.secureCoverAddress("http://p1.music.126.net/a.jpg").toString())
        for(url in listOf("http://192.168.0.1/a","http://music.126.net.example.org/a","http://p1.music.126.net:80/a"))
            assertNull(url,CarWithCover.secureCoverAddress(url))
        for(url in listOf("http://p1.music.126.net/a","https://127.0.0.1/a","https://music.126.net.attacker.test/",
            "https://user@p1.music.126.net/a","https://y.gtimg.cn:8080/a","file:///cache/photo"))
            assertNull(url,CarWithCover.allowedHttps(url))
    }
    @Test(timeout=6000) fun identicalAddressCanReferToDifferentArtAfterASkip(){
        val images=LinkedBlockingQueue<Int>()
        var revision=0
        MusicCard<String>(CoroutineScope(Dispatchers.IO),{byteArrayOf((++revision).toByte())},
            {_,_->},{it?.let{b->images.add(b.single().toInt())}},{}).use{card->
            card.update(Track(title="A"),"current_cover",true)
            assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="B"),"current_cover",true)
            assertEquals(2,images.poll(2,TimeUnit.SECONDS))
        }
    }
}
