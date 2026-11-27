package io.github.iamr0s.carvex.session

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Process
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal data class CarWithCover(val bitmap:Bitmap?,val generation:Int,val data:ByteArray?,val uri:Uri?) {
    private fun encodeBitmap(src:Bitmap):ByteArray? {
        if(src.isRecycled||!validSize(src.width,src.height))return null
        val scale=minOf(1.0,320.0/maxOf(src.width,src.height))
        val scaled=if(scale<1) Bitmap.createScaledBitmap(src,(src.width*scale).toInt().coerceAtLeast(1),
            (src.height*scale).toInt().coerceAtLeast(1),true) else src
        return try{
            val bytes=ByteArrayOutputStream()
            if(scaled.compress(Bitmap.CompressFormat.JPEG,80,bytes)&&bytes.size() in 1..256*1024)bytes.toByteArray() else null
        }finally{if(scaled!==src)scaled.recycle()}
    }
    fun encode(context:Context):ByteArray?{
        bitmap?.let{if(!it.isRecycled&&it.generationId==generation)encodeBitmap(it)?.let{return it}}
        val raw=data?:uri?.let{
            if(it.scheme=="https")return@let download(it.toString())
            if(context.checkUriPermission(it,Process.myPid(),Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)!=PackageManager.PERMISSION_GRANTED)return null
            context.contentResolver.openInputStream(it)?.use(::limited)
        }?:return null
        val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(raw,0,raw.size,options)
        if(!validSize(options.outWidth,options.outHeight))return null
        var sample=1
        while(maxOf(options.outWidth,options.outHeight)/sample>640)sample*=2
        options.inSampleSize=sample;options.inJustDecodeBounds=false
        val decoded=BitmapFactory.decodeByteArray(raw,0,raw.size,options)?:return null
        return try{encodeBitmap(decoded)}finally{decoded.recycle()}
    }
    companion object {
        private const val INPUT_LIMIT=2*1024*1024
        private fun validSize(w:Int,h:Int)=w in 1..8192 && h in 1..8192 && w.toLong()*h<=16_777_216L
        internal fun limited(input:InputStream):ByteArray?{
            val output=ByteArrayOutputStream()
            val buf=ByteArray(8192)
            val start=System.nanoTime()
            while(true){if(System.nanoTime()-start>5_000_000_000L)return null
                val n=input.read(buf);if(n<0)break
                if(n==0||output.size()+n>INPUT_LIMIT)return null
                output.write(buf,0,n)
            }
            return output.toByteArray().takeIf{it.isNotEmpty()}
        }
        // URL-only covers are optional. Never follow arbitrary provider URLs onto the car LAN.
        internal fun allowedHttps(url:String):URI?=runCatching{URI(url)}.getOrNull()?.takeIf{u->
            val host=u.host?.lowercase().orEmpty()
            u.scheme=="https"&&u.port in setOf(-1,443)&&u.rawUserInfo==null&&u.rawFragment==null&&
                listOf("music.126.net","y.gtimg.cn","kugouimg.com").any{host==it||host.endsWith(".$it")}
        }
        internal fun secureCoverAddress(url:String):URI?{
            allowedHttps(url)?.let{return it}
            if(!url.startsWith("http://"))return null
            return allowedHttps("https:"+url.substringAfter(':'))
        }
        private fun download(url:String):ByteArray?{
            val connection=allowedHttps(url)?.toURL()?.openConnection() as? HttpsURLConnection?:return null
            return try{
                connection.instanceFollowRedirects=false;connection.connectTimeout=3000;connection.readTimeout=3000
                connection.useCaches=false;connection.setRequestProperty("Accept","image/*")
                if(connection.responseCode!=200||connection.contentLengthLong>INPUT_LIMIT)return null
                connection.inputStream.use(::limited)
            }finally{connection.disconnect()}
        }
        fun from(intent:Intent):CarWithCover?{
            val cover=intent.extras?.get("cover")
            val bitmap=(cover as? Bitmap)?.takeUnless{it.isRecycled}
            val data=(cover as? ByteArray)?.takeIf{it.size in 1..INPUT_LIMIT}
            val uri=sequenceOf(cover as? Uri,intent.getStringExtra("coverUrl")?.takeIf{it.length in 1..4096}?.let(Uri::parse))
                .filterNotNull().firstNotNullOfOrNull{
                    if(it.scheme=="content"&&!it.authority.isNullOrEmpty()&&it.userInfo==null)it
                    else secureCoverAddress(it.toString())?.let{secure->Uri.parse(secure.toString())}
                }
            return if(bitmap==null&&data==null&&uri==null)null else CarWithCover(bitmap,bitmap?.generationId?:0,data,uri)
        }
    }
}
