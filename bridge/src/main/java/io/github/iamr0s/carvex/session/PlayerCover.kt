package io.github.iamr0s.carvex.session

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Process
import android.util.Size
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal data class PlayerCover(val bitmap:Bitmap?,val generation:Int,val uri:Uri?,val owner:String,
    /** Which metadata field produced this cover: art / album_art / art_uri / album_art_uri / icon. */
    val source:String="art") {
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
        fun embedded()=bitmap?.takeIf{!it.isRecycled && it.generationId==generation}?.let(::encodeBitmap)
        // A copy already published in the same metadata is usable before a CDN responds.
        if(uri?.scheme=="https")embedded()?.let{return it}
        val fromAddress=runCatching{encodeAddress(context)}.getOrNull()
        return fromAddress ?: embedded()
    }
    private fun encodeAddress(context:Context):ByteArray?{
        val raw=uri?.let{
            if(it.scheme=="https")return@let download(it.toString())
            if(it.scheme!="content")return null
            val granted=context.checkUriPermission(it,Process.myPid(),Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)==PackageManager.PERMISSION_GRANTED
            val provider=it.authority?.let{a->context.packageManager.resolveContentProvider(a,0)}
            if(!granted && provider?.packageName!=owner && it.authority!="media")return null
            val thumb=runCatching{context.contentResolver.loadThumbnail(it,Size(320,320),null)}.getOrNull()
            if(thumb!=null)try{encodeBitmap(thumb)?.let{return it}}finally{thumb.recycle()}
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
    }
}
