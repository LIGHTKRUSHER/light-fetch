package com.lightkrusher.fetch

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class HistoryItem(
    val title: String,
    val path: String,
    val url: String,
    val type: String,
    val time: Long
)

class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext
        .getSharedPreferences("light_fetch_prefs", Context.MODE_PRIVATE)

    var firstLaunch: Boolean
        get() = sp.getBoolean("first_launch", true)
        set(value) {
            sp.edit().putBoolean("first_launch", value).apply()
        }

    var engineBundleCode: Int
        get() = sp.getInt("engine_bundle_code", 0)
        set(value) {
            sp.edit().putInt("engine_bundle_code", value).apply()
        }

    fun history(): List<HistoryItem> {
        val raw = sp.getString("history", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<HistoryItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val path = o.optString("path")
                if (path.isEmpty()) continue
                list.add(
                    HistoryItem(
                        title = o.optString("title"),
                        path = path,
                        url = o.optString("url"),
                        type = o.optString("type", Engine.MODE_VIDEO),
                        time = o.optLong("time")
                    )
                )
            }
            list
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun save(list: List<HistoryItem>) {
        val arr = JSONArray()
        for (item in list.take(30)) {
            arr.put(
                JSONObject().apply {
                    put("title", item.title)
                    put("path", item.path)
                    put("url", item.url)
                    put("type", item.type)
                    put("time", item.time)
                }
            )
        }
        sp.edit().putString("history", arr.toString()).apply()
    }

    fun addHistory(item: HistoryItem) {
        val list = history().filter { it.path != item.path }.toMutableList()
        list.add(0, item)
        save(list)
    }

    fun removeHistory(path: String) {
        save(history().filter { it.path != path })
    }

    fun clearHistory() {
        sp.edit().remove("history").apply()
    }
}
