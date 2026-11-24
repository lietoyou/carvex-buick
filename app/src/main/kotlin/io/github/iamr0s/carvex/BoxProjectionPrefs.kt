package io.github.iamr0s.carvex

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import io.github.iamr0s.carvex.session.CastViewport

internal class BoxProjectionPrefs(private val context: Context) {
    private val prefs=context.getSharedPreferences("box_projection",Context.MODE_PRIVATE)
    var enabled:Boolean
        get()=prefs.getBoolean("enabled",true)
        set(value){prefs.edit().putBoolean("enabled",value).apply()}
    var phoneMic:Boolean
        get()=prefs.getBoolean("phoneMic",false)
        set(value){prefs.edit().putBoolean("phoneMic",value).apply()}
    private val keys=listOf("width","height","inputWidth","inputHeight","left","top")
    fun geometry():CastViewport {
        val defaults=CastViewport()
        val values=keys.zip(numbers(defaults)).map{(key,fallback)->prefs.getInt(key,fallback)}
        return parse(values.map{it.toString()})?:defaults
    }
    fun read():CastViewport?=if(enabled)geometry() else null
    fun wallpaper(uri:Uri?):Boolean {
        val old=prefs.getString("wallpaper",null)
        if(uri!=null && runCatching{context.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)}.isFailure)return false
        prefs.edit().putString("wallpaper",uri?.toString()).apply()
        if(old!=null && old!=uri?.toString())runCatching{context.contentResolver.releasePersistableUriPermission(Uri.parse(old),Intent.FLAG_GRANT_READ_URI_PERMISSION)}
        return true
    }
    fun background(limit:Int):Bitmap? {
        if(limit<1)return null
        fun decode(uri:String?):Bitmap? {
            fun open()=if(uri==null)context.assets.open("geom-backdrop.jpg") else context.contentResolver.openInputStream(Uri.parse(uri))
            val opt=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            open()?.use{BitmapFactory.decodeStream(it,null,opt)}
            if(opt.outWidth<1 || opt.outHeight<1)return null
            opt.inJustDecodeBounds=false
            var sample=1
            while(maxOf(opt.outWidth,opt.outHeight).toLong()>limit.toLong()*sample || opt.outWidth.toLong()*opt.outHeight/sample/sample>4_000_000L)sample*=2
            opt.inSampleSize=sample
            return open()?.use{BitmapFactory.decodeStream(it,null,opt)}
        }
        return prefs.getString("wallpaper",null)?.let{runCatching{decode(it)}.getOrNull()}?:decode(null)
    }
    fun save(layout:CastViewport) {
        prefs.edit().also{e->keys.zip(numbers(layout)).forEach{(key,value)->e.putInt(key,value)}}.apply()
    }
    companion object {
        fun numbers(v:CastViewport)=listOf(v.width,v.height,v.inputWidth,v.inputHeight,v.left,v.top)
        fun parse(text:List<String>):CastViewport? {
            if(text.size!=6)return null
            val n=text.map{it.toIntOrNull()?:return null}
            return runCatching{CastViewport(n[0],n[1],n[2],n[3],n[4],n[5])}.getOrNull()
        }
    }
}
