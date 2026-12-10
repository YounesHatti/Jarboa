package com.youneshatti.jarboa.data.channel

import android.content.Context
import com.youneshatti.jarboa.domain.model.ChannelAddress
import com.youneshatti.jarboa.domain.model.SavedChannel
import com.youneshatti.jarboa.domain.model.channelProfilePattern
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Follow settings are private app data. Creating a bookmark needs no XMPP subscription. */
internal class ChannelStore(context: Context) {
    private val preferences = context.getSharedPreferences("channels", Context.MODE_PRIVATE)

    fun load(): List<SavedChannel> {
        val encoded = preferences.getString("channels", null) ?: return emptyList()
        val rows = runCatching { JSONArray(encoded) }.getOrNull() ?: return emptyList()
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val address = ChannelAddress.parse(row.optString("link")) ?: return@mapNotNull null
            val profile = row.optString("profile").takeIf(channelProfilePattern::matches)
            SavedChannel(
                address = address,
                title = row.optString("title").takeIf(String::isNotBlank) ?: address.node,
                created = row.optBoolean("created"),
                profileNode = profile,
                displayName = profile?.let { row.optString("name").takeIf(String::isNotBlank) },
                visibilityPending = profile != null && row.optBoolean("pending"),
            )
        }
    }

    suspend fun save(channels: List<SavedChannel>) = withContext(Dispatchers.IO) {
        val rows = JSONArray()
        channels.forEach { channel ->
            rows.put(JSONObject().apply {
                put("link", channel.address.link)
                put("title", channel.title)
                put("created", channel.created)
                put("profile", channel.profileNode.orEmpty())
                put("name", channel.displayName.orEmpty())
                put("pending", channel.visibilityPending)
            })
        }
        check(preferences.edit().putString("channels", rows.toString()).commit()) {
            "Jarboa could not save the channel on this device."
        }
    }

    fun clear() {
        preferences.edit().clear().apply()
    }
}
