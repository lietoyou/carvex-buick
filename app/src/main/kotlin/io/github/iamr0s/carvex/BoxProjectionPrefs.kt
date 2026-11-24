package io.github.iamr0s.carvex

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.edit
import io.github.iamr0s.carvex.session.CanvasLayout
import io.github.iamr0s.carvex.session.CanvasSize

internal class BoxProjectionPrefs(private val context: Context) {
    private val prefs=context.getSharedPreferences("box_projection",Context.MODE_PRIVATE)
    var phoneMic:Boolean
        get()=prefs.getBoolean("phoneMic",false)
        set(value){prefs.edit().putBoolean("phoneMic",value).apply()}
    fun read():CanvasLayout=storedLayout(prefs.all)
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
    fun save(layout:CanvasLayout) {
        prefs.edit {
            keys.zip(numbers(layout)).forEach{(key,value)->if(value==null)remove(key) else putInt(key,value)}
            remove("top")
            remove("enabled")
        }
    }
    companion object {
        private val keys=listOf("width","height","inputWidth","inputHeight","left","bottom")
        fun numbers(v:CanvasLayout)=listOf(v.canvas?.width,v.canvas?.height,v.content?.width,v.content?.height,v.left,v.bottom)
        fun parse(text:List<String>):CanvasLayout? {
            if(text.size!=6)return null
            return runCatching {
                fun size(i:Int):CanvasSize? {
                    if(text[i].isEmpty() && text[i+1].isEmpty())return null
                    val w=text[i].toInt();val h=text[i+1].toInt()
                    require(w in 128..8192 && h in 128..8192)
                    if(i==0)require(w%2==0 && h%2==0)
                    return CanvasSize(w,h)
                }
                CanvasLayout(size(0),size(2),text[4].ifEmpty{"0"}.toInt(),text[5].ifEmpty{"0"}.toInt())
            }.getOrNull()
        }
        fun storedLayout(values:Map<String,*>):CanvasLayout {
            fun field(key:String)=(values[key] as? Int)?.toString().orEmpty()
            if("bottom" in values)return parse(keys.map(::field))?:CanvasLayout()
            // Old builds wrote all six numbers only on explicit save. Their implicit template is not a user choice.
            val legacy=keys.dropLast(1)+"top"
            if(values["enabled"]==false || !legacy.all{values[it] is Int})return CanvasLayout()
            val top=values["top"] as Int
            if(top<0)return CanvasLayout()
            val bottom=(values["height"] as Int).toLong()-(values["inputHeight"] as Int)-top
            return parse(keys.dropLast(1).map(::field)+bottom.toString())?:CanvasLayout()
        }
    }
}
