package io.github.iamr0s.carvex.session

import io.github.iamr0s.carvex.carplay.core.NowPlayingUpdate.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.*

class MusicCardTest {
    @Test(timeout=6000) fun lyricHeadersBindArtworkToSongNotEachDisplayLine(){
        val images=LinkedBlockingQueue<Int>();val text=mutableListOf<Pair<String?,Boolean>>()
        MusicCard<Int>(CoroutineScope(Dispatchers.IO),{byteArrayOf(it.toByte())},
            {t,r->text.add(t.title to r)},{images.add(it?.single()?.toInt()?:-1)},{}).use{card->
            card.update(Track(title="Song A - Singer",artist="Song A-Singer",durationMs=12000),1,true)
            assertEquals(1,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="line one",artist="Song A-Singer",durationMs=12000),null,true)
            card.update(Track(title="line two",artist="Song A-Singer"),null,false)
            assertEquals("line two" to false,text.last());assertTrue(images.isEmpty())
            card.update(Track(title="line two",artist="Song B-Singer",durationMs=12000),null,true)
            assertEquals("line two" to true,text.last());assertEquals(-1,images.poll())
            card.update(Track(title="Song B - Singer",artist="Song B-Singer"),2,true)
            assertEquals(2,images.poll(2,TimeUnit.SECONDS))
            card.update(Track(title="another line",artist="Song B-Singer"),3,true)
            assertEquals(3,images.poll(2,TimeUnit.SECONDS))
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
    @Test fun boundedSourcesAndRestrictedNetworkFallback(){
        assertArrayEquals(byteArrayOf(5),CarWithCover.limited(ByteArrayInputStream(byteArrayOf(5))))
        assertNull(CarWithCover.limited(ByteArrayInputStream(ByteArray(2*1024*1024+1))))
        assertNotNull(CarWithCover.allowedHttps("https://p1.music.126.net/a.jpg"))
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
