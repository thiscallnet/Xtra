package com.github.andreyasadchy.xtra.util.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Device-only preferences, separate from exported app settings. No outcome or channel names. */
internal object PredictionHistory {
    private fun preferences(context: Context) =
        context.getSharedPreferences("prediction_shortcuts", Context.MODE_PRIVATE)

    fun load(context: Context, userId: String?, channelId: String?): List<PredictionSample> {
        if (userId.isNullOrBlank() || channelId.isNullOrBlank()) return emptyList()
        val raw = preferences(context).getString("$userId:$channelId", null) ?: return emptyList()
        return runCatching {
            val rows = JSONArray(raw)
            List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                PredictionSample(row.getString("id"), row.getInt("total"), row.optInt("balance").takeIf { it > 0 })
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun record(context: Context, userId: String, channelId: String, sample: PredictionSample) {
        val updated = PredictionShortcuts.record(load(context, userId, channelId), sample)
        val rows = JSONArray()
        updated.forEach {
            rows.put(JSONObject().put("id", it.id).put("total", it.total).put("balance", it.openingBalance))
        }
        preferences(context).edit().putString("$userId:$channelId", rows.toString()).apply()
    }
}
