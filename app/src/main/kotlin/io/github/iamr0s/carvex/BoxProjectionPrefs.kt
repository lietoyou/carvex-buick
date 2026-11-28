package io.github.iamr0s.carvex

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.iamr0s.carvex.session.CanvasLayout
import io.github.iamr0s.carvex.session.CanvasSize
import io.github.iamr0s.carvex.session.MusicCardMode

internal class BoxProjectionPrefs(private val context: Context) {
    private val prefs=context.getSharedPreferences("box_projection",Context.MODE_PRIVATE)
    var musicCardMode:MusicCardMode
        get()=if(prefs.getString("musicCardMode",null)==MusicCardMode.PLAYER.name)MusicCardMode.PLAYER else MusicCardMode.MIXED
        set(value){prefs.edit{putString("musicCardMode",value.name)}}
    fun observeMusicMode(change:(MusicCardMode)->Unit):AutoCloseable{
        val listener=SharedPreferences.OnSharedPreferenceChangeListener{_,key->if(key=="musicCardMode" || key==null)change(musicCardMode)}
        prefs.registerOnSharedPreferenceChangeListener(listener)
        change(musicCardMode)
        return AutoCloseable{prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    var navigationCard:Boolean
        get()=prefs.getBoolean("navigationCard",true)
        set(value){prefs.edit().putBoolean("navigationCard",value).apply()}
    var phoneMic:Boolean
        get()=prefs.getBoolean("phoneMic",false)
        set(value){prefs.edit().putBoolean("phoneMic",value).apply()}
    fun read():CanvasLayout=storedLayout(prefs.all)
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
