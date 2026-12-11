package com.app45.senseysbrowser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Ana ekranda gösterilen 6, 8 veya 10 ana butonu (2 satır: 3x2, 4x2, 5x2),
 * alt favoriler alanı görünürlüğünü ve kişisel hızlı favori kısayollarını yöneten modül.
 */
object HomeFavoritesManager {

    private const val PREFS_NAME = "senseys_home_favorites_prefs"
    private const val KEY_FAVORITES_JSON = "home_favorites_list_v1"
    private const val KEY_HOME_SLOTS_JSON = "home_main_slots_v1"
    private const val KEY_HOME_SLOT_COUNT = "home_main_slot_count_v1"
    private const val KEY_SHOW_FAVORITES_BAR = "home_show_favorites_bar_v1"

    const val DEFAULT_SLOT_COUNT = 6
    const val MAX_SLOT_COUNT = 10
    private val VALID_SLOT_COUNTS = setOf(6, 8, 10)

    data class FavoriteItem(
        val id: String,
        val title: String,
        val url: String,
        val icon: String
    )

    data class HomeSlotConfig(
        val type: String,
        val customTitle: String = "",
        val customDesc: String = "",
        val customUrl: String = "",
        val customIcon: String = ""
    )

    private val REMOVED_LEGACY_SLOT_TYPES = setOf("apps", "gemini", "chatgpt")

    private val DEFAULT_SLOT_TYPES = listOf(
        "youtube",
        "ytmusic",
        "assistant",
        "livetv",
        "radio",
        "senseys",
        "music",
        "weather_brief",
        "ram_boost",
        "settings"
    )

    fun getSlotCount(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getInt(KEY_HOME_SLOT_COUNT, DEFAULT_SLOT_COUNT)
        return if (saved in VALID_SLOT_COUNTS) saved else DEFAULT_SLOT_COUNT
    }

    fun setSlotCount(context: Context, count: Int): String {
        val normalized = when (count) {
            8 -> 8
            10 -> 10
            else -> DEFAULT_SLOT_COUNT
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_HOME_SLOT_COUNT, normalized)
            .apply()
        return buildHomeLayoutJson(context)
    }

    fun getDefaultHomeSlots(): List<HomeSlotConfig> {
        return DEFAULT_SLOT_TYPES.map { HomeSlotConfig(type = it) }
    }

    fun getHomeSlots(context: Context): List<HomeSlotConfig> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_HOME_SLOTS_JSON, null)
        if (raw.isNullOrBlank()) {
            return getDefaultHomeSlots()
        }
        return try {
            val arr = JSONArray(raw)
            val result = mutableListOf<HomeSlotConfig>()
            for (i in 0 until MAX_SLOT_COUNT) {
                val obj = arr.optJSONObject(i)
                if (obj == null) {
                    result.add(HomeSlotConfig(type = DEFAULT_SLOT_TYPES.getOrElse(i) { "empty" }))
                } else {
                    val rawType = obj.optString("type", "").trim().let { savedType ->
                        when {
                            savedType.isEmpty() -> DEFAULT_SLOT_TYPES.getOrElse(i) { "empty" }
                            savedType in REMOVED_LEGACY_SLOT_TYPES -> "empty"
                            else -> savedType
                        }
                    }
                    result.add(
                        HomeSlotConfig(
                            type = rawType,
                            customTitle = obj.optString("customTitle", "").trim(),
                            customDesc = obj.optString("customDesc", "").trim(),
                            customUrl = obj.optString("customUrl", "").trim(),
                            customIcon = obj.optString("customIcon", "").trim()
                        )
                    )
                }
            }
            result
        } catch (_: Exception) {
            getDefaultHomeSlots()
        }
    }

    private fun saveHomeSlots(context: Context, slots: List<HomeSlotConfig>) {
        val arr = JSONArray()
        for (i in 0 until MAX_SLOT_COUNT) {
            val s = slots.getOrElse(i) { HomeSlotConfig(type = "empty") }
            arr.put(
                JSONObject().apply {
                    put("type", s.type)
                    put("customTitle", s.customTitle)
                    put("customDesc", s.customDesc)
                    put("customUrl", s.customUrl)
                    put("customIcon", s.customIcon)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HOME_SLOTS_JSON, arr.toString())
            .apply()
    }

    fun updateHomeSlot(
        context: Context,
        slotIndex: Int,
        type: String,
        customTitle: String = "",
        customDesc: String = "",
        customUrl: String = ""
    ): String {
        if (slotIndex !in 0 until MAX_SLOT_COUNT) {
            return buildHomeLayoutJson(context)
        }
        val current = getHomeSlots(context).toMutableList()
        val normalizedType = type.trim().lowercase().ifEmpty { "empty" }
        if (normalizedType == "custom") {
            var cleanUrl = customUrl.trim()
            if (cleanUrl.isNotEmpty() &&
                !cleanUrl.startsWith("http://", ignoreCase = true) &&
                !cleanUrl.startsWith("https://", ignoreCase = true) &&
                !cleanUrl.startsWith("senseys://", ignoreCase = true)
            ) {
                cleanUrl = "https://$cleanUrl"
            }
            val cleanTitle = customTitle.trim().ifEmpty {
                cleanUrl
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .removePrefix("www.")
                    .removePrefix("m.")
                    .substringBefore("/")
                    .replaceFirstChar { it.uppercase() }
                    .ifEmpty { "Özel Kısayol" }
            }
            val cleanDesc = customDesc.trim().ifEmpty {
                cleanUrl
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .removePrefix("www.")
                    .substringBefore("/")
                    .ifEmpty { "Özel bağlantı" }
            }
            current[slotIndex] = HomeSlotConfig(
                type = if (cleanUrl.isEmpty()) "empty" else "custom",
                customTitle = cleanTitle,
                customDesc = cleanDesc,
                customUrl = cleanUrl,
                customIcon = guessIconForUrl(cleanUrl)
            )
        } else {
            current[slotIndex] = HomeSlotConfig(type = normalizedType)
        }
        saveHomeSlots(context, current)
        return buildHomeLayoutJson(context)
    }

    fun isFavoritesBarVisible(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_SHOW_FAVORITES_BAR, true)
    }

    fun setFavoritesBarVisible(context: Context, visible: Boolean): String {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SHOW_FAVORITES_BAR, visible)
            .apply()
        return buildHomeLayoutJson(context)
    }

    fun resetHomeLayoutToDefault(context: Context): String {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_HOME_SLOTS_JSON)
            .putInt(KEY_HOME_SLOT_COUNT, DEFAULT_SLOT_COUNT)
            .putBoolean(KEY_SHOW_FAVORITES_BAR, true)
            .apply()
        return buildHomeLayoutJson(context)
    }

    fun isDefaultHomeLayout(context: Context): Boolean {
        if (!isFavoritesBarVisible(context)) return false
        if (getSlotCount(context) != DEFAULT_SLOT_COUNT) return false
        val slots = getHomeSlots(context)
        for (i in 0 until DEFAULT_SLOT_COUNT) {
            if (slots.getOrNull(i)?.type != DEFAULT_SLOT_TYPES[i]) return false
        }
        return true
    }

    fun buildHomeLayoutJson(context: Context): String {
        val slots = getHomeSlots(context)
        val slotsArr = JSONArray()
        for (s in slots) {
            slotsArr.put(
                JSONObject().apply {
                    put("type", s.type)
                    put("customTitle", s.customTitle)
                    put("customDesc", s.customDesc)
                    put("customUrl", s.customUrl)
                    put("customIcon", s.customIcon)
                }
            )
        }
        return JSONObject().apply {
            put("slotCount", getSlotCount(context))
            put("showFavoritesBar", isFavoritesBarVisible(context))
            put("isDefault", isDefaultHomeLayout(context))
            put("slots", slotsArr)
        }.toString()
    }

    fun getFavorites(context: Context): List<FavoriteItem> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_FAVORITES_JSON, null)
        if (raw.isNullOrBlank()) {
            return getDefaultFavorites()
        }
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<FavoriteItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank { UUID.randomUUID().toString() }
                val title = obj.optString("title").trim()
                val url = obj.optString("url").trim()
                val icon = obj.optString("icon").ifBlank { guessIconForUrl(url) }
                if (title.isNotEmpty() && url.isNotEmpty()) {
                    list.add(FavoriteItem(id, title, url, icon))
                }
            }
            list
        } catch (_: Exception) {
            getDefaultFavorites()
        }
    }

    private fun getDefaultFavorites(): List<FavoriteItem> {
        return listOf(
            FavoriteItem(
                id = "fav_google",
                title = "Google",
                url = "https://www.google.com",
                icon = "🌐"
            )
        )
    }

    private fun saveFavorites(context: Context, list: List<FavoriteItem>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("url", item.url)
                    put("icon", item.icon)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_FAVORITES_JSON, arr.toString())
            .apply()
    }

    fun addFavorite(context: Context, rawTitle: String, rawUrl: String): FavoriteItem? {
        var cleanUrl = rawUrl.trim()
        if (cleanUrl.isEmpty()) return null
        if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
            !cleanUrl.startsWith("https://", ignoreCase = true) &&
            !cleanUrl.startsWith("senseys://", ignoreCase = true)
        ) {
            cleanUrl = "https://$cleanUrl"
        }

        val cleanTitle = rawTitle.trim().ifEmpty {
            cleanUrl
                .removePrefix("https://")
                .removePrefix("http://")
                .removePrefix("www.")
                .removePrefix("m.")
                .substringBefore("/")
                .replaceFirstChar { it.uppercase() }
        }

        val current = getFavorites(context).toMutableList()
        val existingIdx = current.indexOfFirst { it.url.equals(cleanUrl, ignoreCase = true) }
        val newItem = FavoriteItem(
            id = if (existingIdx >= 0) current[existingIdx].id else "fav_${System.currentTimeMillis()}",
            title = cleanTitle,
            url = cleanUrl,
            icon = guessIconForUrl(cleanUrl)
        )
        if (existingIdx >= 0) {
            current[existingIdx] = newItem
        } else {
            current.add(newItem)
        }
        saveFavorites(context, current)
        return newItem
    }

    fun removeFavorite(context: Context, id: String) {
        val current = getFavorites(context).filterNot { it.id == id }
        saveFavorites(context, current)
    }

    fun toJsonArrayString(context: Context): String {
        val list = getFavorites(context)
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("url", item.url)
                    put("icon", item.icon)
                }
            )
        }
        return arr.toString()
    }

    fun guessIconForUrl(url: String): String {
        val u = url.lowercase()
        return when {
            u.contains("senseys://music") -> "🎶"
            u.contains("senseys://apps") -> "📱"
            u.contains("senseys://livetv") -> "📺"
            u.contains("senseys://radio") -> "📻"
            u.contains("gemini") -> "✨"
            u.contains("chatgpt") || u.contains("openai") -> "🤖"
            u.contains("youtube") -> "▶️"
            u.contains("spotify") -> "🎧"
            u.contains("whatsapp") -> "💬"
            u.contains("instagram") -> "📸"
            u.contains("twitter") || u.contains("x.com") -> "🐦"
            u.contains("mackolik") || u.contains("spor") || u.contains("fanatik") -> "⚽"
            u.contains("haber") || u.contains("ntv") || u.contains("sozcu") || u.contains("hurriyet") -> "📰"
            u.contains("hava") || u.contains("mgm") || u.contains("weather") -> "🌤️"
            u.contains("maps") || u.contains("harita") -> "🗺️"
            u.contains("google") -> "🌐"
            else -> "⭐"
        }
    }
}
