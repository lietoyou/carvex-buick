package io.github.iamr0s.carvex.ui.model

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/** 常用设备的三个固定栏位。空栏位用 null 表示，顺序即界面顺序。 */
object FavoriteDevices {
    data class Slot(val name: String, val address: String)

    const val COUNT = 3
    private const val PREFS = "favorite-devices"
    private const val KEY = "slots"

    private val state = MutableStateFlow<List<Slot?>>(List(COUNT) { null })
    val slots: StateFlow<List<Slot?>> = state.asStateFlow()

    private var prefs: SharedPreferences? = null

    @Synchronized fun init(context: Context) {
        if (prefs != null) return
        val store = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = store
        state.value = decode(store.getString(KEY, null))
    }

    @Synchronized fun put(index: Int, slot: Slot?) {
        state.value = state.value.toMutableList().also { list ->
            if (index in list.indices) list[index] = slot
        }
        save()
    }

    fun full(): Boolean = state.value.all { it != null }

    private fun save() {
        val array = JSONArray()
        state.value.forEach { slot ->
            array.put(
                if (slot == null) org.json.JSONObject.NULL
                else org.json.JSONObject().put("name", slot.name).put("address", slot.address),
            )
        }
        prefs?.edit()?.putString(KEY, array.toString())?.apply()
    }

    private fun decode(raw: String?): List<Slot?> {
        val list = mutableListOf<Slot?>()
        if (!raw.isNullOrBlank()) {
            runCatching {
                val array = JSONArray(raw)
                for (i in 0 until array.length().coerceAtMost(COUNT)) {
                    val item = array.optJSONObject(i)
                    list += item?.let { Slot(it.optString("name"), it.optString("address")) }
                }
            }
        }
        while (list.size < COUNT) list += null
        return list.take(COUNT)
    }
}
