package com.app45.senseysbrowser

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Konum (GPS/Ağ veya seçili şehir) üzerinden Open-Meteo servisinden API anahtarı gerektirmeden
 * anlık sıcaklık, hava durumu, ilerleyen saatlerdeki yağış ihtimali ve günün en yüksek/en düşük
 * sıcaklık özetini çeken, önbelleğe alan ve akıcı Türkçe karşılama metni üreten yardımcı modül.
 */
object SmartWeatherHelper {

    private const val PREFS_NAME = "senseys_smart_weather_prefs"
    private const val KEY_CACHED_WEATHER_JSON = "cached_weather_raw_json"
    private const val KEY_CACHED_FETCH_TIME_MS = "cached_weather_fetch_ms"
    private const val KEY_LAST_LAT = "last_known_lat"
    private const val KEY_LAST_LON = "last_known_lon"
    private const val KEY_LAST_CITY_LABEL = "last_known_city_label"
    private const val KEY_LOCATION_MODE = "weather_location_mode" // "auto" veya "manual"
    private const val KEY_MANUAL_LAT = "manual_city_lat"
    private const val KEY_MANUAL_LON = "manual_city_lon"
    private const val KEY_MANUAL_CITY_NAME = "manual_city_name"

    const val LOC_MODE_AUTO = "auto"
    const val LOC_MODE_MANUAL = "manual"

    // Varsayılan yedek koordinat (Alaşehir, Manisa) - henüz GPS veya manuel şehir yoksa kullanılır
    private const val DEFAULT_FALLBACK_LAT = 38.3508
    private const val DEFAULT_FALLBACK_LON = 28.5172
    private const val DEFAULT_FALLBACK_CITY = "Alaşehir, Manisa"

    private const val FRESH_CACHE_TTL_MS = 25 * 60 * 1000L // 25 dakika taze önbellek
    private const val USABLE_OFFLINE_CACHE_TTL_MS = 6 * 60 * 60 * 1000L // 6 saate kadar çevrimdışı önbellek

    private val bgExecutor = Executors.newCachedThreadPool()

    data class CitySearchResult(
        val success: Boolean,
        val displayName: String,
        val latitude: Double,
        val longitude: Double,
        val errorMessage: String? = null
    )

    data class WeatherStatusSummary(
        val hasData: Boolean,
        val locationLabel: String,
        val locationMode: String,
        val hasLocationPermission: Boolean,
        val currentTempC: Int?,
        val currentDesc: String?,
        val maxTempC: Int?,
        val minTempC: Int?,
        val rainWarningText: String?,
        val updatedMinutesAgo: Int?
    )

    fun hasLocationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun requestLocationPermission(activity: Activity?) {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            activity.requestPermissions(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                4519
            )
        } catch (_: Exception) {
        }
    }

    fun getLocationMode(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val mode = prefs.getString(KEY_LOCATION_MODE, LOC_MODE_AUTO) ?: LOC_MODE_AUTO
        return if (mode == LOC_MODE_MANUAL) LOC_MODE_MANUAL else LOC_MODE_AUTO
    }

    fun setLocationMode(context: Context, mode: String) {
        val clean = if (mode == LOC_MODE_MANUAL) LOC_MODE_MANUAL else LOC_MODE_AUTO
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LOCATION_MODE, clean)
            .apply()
    }

    fun getManualCityName(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_MANUAL_CITY_NAME, "") ?: ""
        return if (raw.isBlank()) "" else cleanDisplayLocationLabel(raw)
    }

    /**
     * Şehir veya ilçe adına göre (Örn: "Alaşehir", "Manisa Alaşehir", "Manisa, Alaşehir", "Alasehir")
     * çok katmanlı arama (Open-Meteo Geocoding + ASCII yedek + OpenStreetMap Nominatim + Android Geocoder)
     * yaparak koordinat bulup kaydeder ve hemen hava durumunu yeniler.
     */
    fun searchAndSaveManualCity(
        context: Context,
        cityQuery: String,
        provinceHint: String = "",
        onResult: (CitySearchResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        val trimmed = cityQuery.trim()
        if (trimmed.isEmpty() && provinceHint.isBlank()) {
            onResult(CitySearchResult(false, "", 0.0, 0.0, "Lütfen bir il veya ilçe seçin."))
            return
        }

        bgExecutor.execute {
            try {
                val parsedQuery = parseCityAndProvinceQuery(trimmed, provinceHint)
                val resolved = resolvePlaceCoordinatesMultiSource(appCtx, parsedQuery)
                if (resolved == null) {
                    val errTarget = trimmed.ifEmpty { provinceHint.trim() }
                    onResult(CitySearchResult(false, "", 0.0, 0.0, "\"$errTarget\" için konum bulunamadı."))
                    return@execute
                }

                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LOCATION_MODE, LOC_MODE_MANUAL)
                    .putString(KEY_MANUAL_CITY_NAME, resolved.displayName)
                    .putFloat(KEY_MANUAL_LAT, resolved.latitude.toFloat())
                    .putFloat(KEY_MANUAL_LON, resolved.longitude.toFloat())
                    .remove(KEY_CACHED_FETCH_TIME_MS)
                    .apply()

                fetchWeatherBlocking(appCtx, forceNetwork = true)
                onResult(resolved)
            } catch (e: Exception) {
                onResult(CitySearchResult(false, "", 0.0, 0.0, "Konum araması başarısız: ${e.message}"))
            }
        }
    }

    private data class ParsedLocationQuery(
        val rawInput: String,
        val placeName: String,
        val provinceName: String?,
        val isProvinceCenter: Boolean
    )

    private fun parseCityAndProvinceQuery(rawQuery: String, rawProvinceHint: String): ParsedLocationQuery {
        val explicitProv = TurkeyLocationsData.findProvince(rawProvinceHint)?.name
            ?: rawProvinceHint.trim().takeIf { it.isNotEmpty() }

        // "Manisa, Türkiye" gibi önceden kaydedilmiş metinlerin sonundaki ülke ekini temizle
        val cleanedRaw = rawQuery
            .replace(Regex("(?i)\\b(türkiye|turkiye|turkey)\\b"), " ")
            .replace(Regex("[,;/\\-|]+"), ",")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim(',')
            .trim()

        if (explicitProv != null) {
            val placeClean = cleanedRaw
                .replace(Regex("(?i)\\b(il merkezi|merkez)\\b"), "")
                .trim()
                .trim(',')
                .trim()
            if (placeClean.isEmpty() || TurkeyLocationsData.normalizeSearchKey(placeClean) == TurkeyLocationsData.normalizeSearchKey(explicitProv)) {
                return ParsedLocationQuery(rawQuery, explicitProv, explicitProv, isProvinceCenter = true)
            }
            val matchedDist = TurkeyLocationsData.findUniqueOrMatchingDistrict(placeClean, explicitProv)
            val canonicalPlace = matchedDist?.district ?: placeClean
            return ParsedLocationQuery(rawQuery, canonicalPlace, explicitProv, isProvinceCenter = false)
        }

        if (cleanedRaw.isEmpty()) {
            return ParsedLocationQuery(rawQuery, rawQuery.trim(), null, isProvinceCenter = false)
        }

        // 1) Tek başına bir il adı mı? (Örn: "Manisa")
        TurkeyLocationsData.findProvince(cleanedRaw)?.let { prov ->
            return ParsedLocationQuery(rawQuery, prov.name, prov.name, isProvinceCenter = true)
        }

        // 2) Virgülle ayrılmış "Manisa, Alaşehir" veya "Alaşehir, Manisa"
        if (cleanedRaw.contains(",")) {
            val parts = cleanedRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size >= 2) {
                val firstProv = TurkeyLocationsData.findProvince(parts.first())
                val lastProv = TurkeyLocationsData.findProvince(parts.last())
                if (firstProv != null && lastProv == null) {
                    val distRaw = parts.drop(1).joinToString(" ").trim()
                    val isCenter = TurkeyLocationsData.normalizeSearchKey(distRaw) in setOf("", "merkez", "il merkezi")
                    if (isCenter) {
                        return ParsedLocationQuery(rawQuery, firstProv.name, firstProv.name, true)
                    }
                    val canonical = TurkeyLocationsData.findUniqueOrMatchingDistrict(distRaw, firstProv.name)?.district ?: distRaw
                    return ParsedLocationQuery(rawQuery, canonical, firstProv.name, false)
                }
                if (lastProv != null) {
                    val distRaw = parts.dropLast(1).joinToString(" ").trim()
                    val isCenter = TurkeyLocationsData.normalizeSearchKey(distRaw) in setOf("", "merkez", "il merkezi")
                    if (isCenter) {
                        return ParsedLocationQuery(rawQuery, lastProv.name, lastProv.name, true)
                    }
                    val canonical = TurkeyLocationsData.findUniqueOrMatchingDistrict(distRaw, lastProv.name)?.district ?: distRaw
                    return ParsedLocationQuery(rawQuery, canonical, lastProv.name, false)
                }
            }
        }

        // 3) Boşlukla ayrılmış "Manisa Alaşehir" veya "Alaşehir Manisa"
        val words = cleanedRaw.split(" ").filter { it.isNotEmpty() }
        if (words.size >= 2) {
            val firstProv = TurkeyLocationsData.findProvince(words.first())
            val lastProv = TurkeyLocationsData.findProvince(words.last())
            if (firstProv != null && lastProv == null) {
                val distRaw = words.drop(1).joinToString(" ")
                val isCenter = TurkeyLocationsData.normalizeSearchKey(distRaw) in setOf("merkez", "il merkezi")
                if (isCenter) {
                    return ParsedLocationQuery(rawQuery, firstProv.name, firstProv.name, true)
                }
                val canonical = TurkeyLocationsData.findUniqueOrMatchingDistrict(distRaw, firstProv.name)?.district ?: distRaw
                return ParsedLocationQuery(rawQuery, canonical, firstProv.name, false)
            }
            if (lastProv != null && firstProv == null) {
                val distRaw = words.dropLast(1).joinToString(" ")
                val isCenter = TurkeyLocationsData.normalizeSearchKey(distRaw) in setOf("merkez", "il merkezi")
                if (isCenter) {
                    return ParsedLocationQuery(rawQuery, lastProv.name, lastProv.name, true)
                }
                val canonical = TurkeyLocationsData.findUniqueOrMatchingDistrict(distRaw, lastProv.name)?.district ?: distRaw
                return ParsedLocationQuery(rawQuery, canonical, lastProv.name, false)
            }
        }

        // 4) Tek başına yazılmış ilçe adı mı? (Örn: "Alaşehir" veya "alasehir")
        TurkeyLocationsData.findUniqueOrMatchingDistrict(cleanedRaw, null)?.let { match ->
            return ParsedLocationQuery(rawQuery, match.district, match.province.name, isProvinceCenter = false)
        }

        return ParsedLocationQuery(rawQuery, cleanedRaw, null, isProvinceCenter = false)
    }

    private fun formatTurkishDisplayLabel(placeName: String, provinceName: String?, fallbackRegion: String = ""): String {
        val cleanPlace = placeName.trim()
        val cleanProv = provinceName?.trim().orEmpty()
        if (cleanProv.isNotEmpty()) {
            return if (TurkeyLocationsData.normalizeSearchKey(cleanPlace) == TurkeyLocationsData.normalizeSearchKey(cleanProv)) {
                cleanProv
            } else {
                "$cleanPlace, $cleanProv"
            }
        }
        if (fallbackRegion.isNotBlank() &&
            !fallbackRegion.equals(cleanPlace, ignoreCase = true) &&
            !fallbackRegion.equals("Türkiye", ignoreCase = true) &&
            !fallbackRegion.equals("Turkey", ignoreCase = true)
        ) {
            return "$cleanPlace, $fallbackRegion"
        }
        return cleanPlace
    }

    private fun cleanDisplayLocationLabel(rawLabel: String): String {
        return rawLabel
            .replace(Regex("(?i),\\s*(türkiye|turkiye|turkey)\\s*$"), "")
            .trim()
            .ifBlank { DEFAULT_FALLBACK_CITY }
    }

    private fun resolvePlaceCoordinatesMultiSource(
        appCtx: Context,
        query: ParsedLocationQuery
    ): CitySearchResult? {
        // 1. Katman: Open-Meteo Geocoding (Türkçe + ASCII yedek sorgu, TR ve İl eşleşme öncelikli)
        searchOpenMeteoGeocoding(query)?.let { return it }

        // 2. Katman: OpenStreetMap Nominatim (Türkiye'deki tüm 973 ilçe, belde ve mahalleleri destekler)
        searchNominatimGeocoding(query)?.let { return it }

        // 3. Katman: Android Yerleşik Geocoder (Cihaz servisleri yedeği)
        searchAndroidGeocoder(appCtx, query)?.let { return it }

        return null
    }

    private fun searchOpenMeteoGeocoding(query: ParsedLocationQuery): CitySearchResult? {
        val candidates = linkedSetOf<String>()
        candidates.add(query.placeName)
        val asciiVariant = TurkeyLocationsData.toAsciiQuery(query.placeName)
        if (asciiVariant.isNotBlank()) {
            candidates.add(asciiVariant)
        }
        if (!query.isProvinceCenter && !query.provinceName.isNullOrBlank()) {
            candidates.add("${query.placeName}, ${query.provinceName}")
            candidates.add("$asciiVariant, ${TurkeyLocationsData.toAsciiQuery(query.provinceName)}")
        }

        val targetPlaceNorm = TurkeyLocationsData.normalizeSearchKey(query.placeName)
        val targetProvNorm = query.provinceName?.let { TurkeyLocationsData.normalizeSearchKey(it) }

        for (candidate in candidates) {
            val encoded = Uri.encode(candidate)
            val urlStr = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=20&language=tr&format=json"
            val jsonText = httpGet(urlStr, timeoutMs = 4200) ?: continue
            val results = try {
                JSONObject(jsonText).optJSONArray("results")
            } catch (_: Exception) {
                null
            } ?: continue
            if (results.length() == 0) continue

            var bestItem: JSONObject? = null
            var bestScore = Int.MIN_VALUE

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val countryCode = item.optString("country_code", "").uppercase(Locale.US)
                val name = item.optString("name", "")
                val admin1 = item.optString("admin1", "")
                val admin2 = item.optString("admin2", "")
                val featureCode = item.optString("feature_code", "")

                val nameNorm = TurkeyLocationsData.normalizeSearchKey(name)
                val admin1Norm = TurkeyLocationsData.normalizeSearchKey(admin1)
                val admin2Norm = TurkeyLocationsData.normalizeSearchKey(admin2)

                // Eğer belirli bir Türkiye ili isteniyorsa başka ülkeleri veya başka illeri ele
                if (targetProvNorm != null) {
                    if (countryCode.isNotEmpty() && countryCode != "TR") continue
                    if (admin1Norm.isNotEmpty() &&
                        !admin1Norm.contains(targetProvNorm) &&
                        !targetProvNorm.contains(admin1Norm)
                    ) {
                        continue
                    }
                }

                var score = 0
                if (countryCode == "TR") score += 500
                if (nameNorm == targetPlaceNorm) score += 300
                else if (nameNorm.startsWith(targetPlaceNorm) || targetPlaceNorm.startsWith(nameNorm)) score += 140

                if (targetProvNorm != null) {
                    if (admin1Norm == targetProvNorm || admin1Norm.contains(targetProvNorm)) score += 400
                    if (!query.isProvinceCenter && (admin2Norm == targetPlaceNorm || nameNorm == targetPlaceNorm)) {
                        score += 200
                    }
                    if (query.isProvinceCenter && (featureCode == "PPLA" || featureCode == "PPLC")) {
                        score += 180
                    }
                }

                if (score > bestScore) {
                    bestScore = score
                    bestItem = item
                }
            }

            if (bestItem != null) {
                val lat = bestItem.optDouble("latitude", Double.NaN)
                val lon = bestItem.optDouble("longitude", Double.NaN)
                if (!lat.isNaN() && !lon.isNaN()) {
                    val apiName = bestItem.optString("name", query.placeName)
                    val apiAdmin1 = bestItem.optString("admin1", "")
                    val apiCountry = bestItem.optString("country", "")
                    val label = if (query.provinceName != null) {
                        formatTurkishDisplayLabel(query.placeName, query.provinceName)
                    } else {
                        val region = apiAdmin1.ifBlank { apiCountry }
                        formatTurkishDisplayLabel(apiName.ifBlank { query.placeName }, null, region)
                    }
                    return CitySearchResult(true, label, lat, lon, null)
                }
            }
        }
        return null
    }

    private fun searchNominatimGeocoding(query: ParsedLocationQuery): CitySearchResult? {
        return try {
            val fullQuery = when {
                query.provinceName != null && !query.isProvinceCenter ->
                    "${query.placeName}, ${query.provinceName}, Türkiye"
                query.provinceName != null ->
                    "${query.provinceName}, Türkiye"
                else -> query.rawInput
            }
            val countryParam = if (query.provinceName != null) "&countrycodes=tr" else ""
            val urlStr = "https://nominatim.openstreetmap.org/search?q=${Uri.encode(fullQuery)}$countryParam&format=json&limit=5&accept-language=tr"
            val jsonText = httpGet(urlStr, timeoutMs = 4500) ?: return null
            val arr = org.json.JSONArray(jsonText)
            if (arr.length() == 0) return null

            val targetProvNorm = query.provinceName?.let { TurkeyLocationsData.normalizeSearchKey(it) }
            var chosen: JSONObject? = null
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val disp = obj.optString("display_name", "")
                if (targetProvNorm != null) {
                    if (TurkeyLocationsData.normalizeSearchKey(disp).contains(targetProvNorm)) {
                        chosen = obj
                        break
                    }
                } else {
                    chosen = obj
                    break
                }
            }
            if (chosen == null && targetProvNorm == null) {
                chosen = arr.optJSONObject(0)
            }
            val item = chosen ?: return null
            val lat = item.optString("lat", "").toDoubleOrNull() ?: return null
            val lon = item.optString("lon", "").toDoubleOrNull() ?: return null
            val dispParts = item.optString("display_name", "").split(",").map { it.trim() }
            val fallbackName = dispParts.firstOrNull().orEmpty().ifBlank { query.placeName }
            val fallbackRegion = dispParts.drop(1).firstOrNull().orEmpty()
            val label = if (query.provinceName != null) {
                formatTurkishDisplayLabel(query.placeName, query.provinceName)
            } else {
                formatTurkishDisplayLabel(fallbackName, null, fallbackRegion)
            }
            CitySearchResult(true, label, lat, lon, null)
        } catch (_: Exception) {
            null
        }
    }

    private fun searchAndroidGeocoder(appCtx: Context, query: ParsedLocationQuery): CitySearchResult? {
        return try {
            if (!Geocoder.isPresent()) return null
            val geocoder = Geocoder(appCtx, Locale.forLanguageTag("tr-TR"))
            val searchText = when {
                query.provinceName != null && !query.isProvinceCenter ->
                    "${query.placeName}, ${query.provinceName}, Türkiye"
                query.provinceName != null ->
                    "${query.provinceName}, Türkiye"
                else -> query.rawInput
            }
            @Suppress("DEPRECATION")
            val list = geocoder.getFromLocationName(searchText, 5) ?: return null
            val targetProvNorm = query.provinceName?.let { TurkeyLocationsData.normalizeSearchKey(it) }
            val addr = if (targetProvNorm != null) {
                list.firstOrNull { a ->
                    val adminNorm = TurkeyLocationsData.normalizeSearchKey(a.adminArea ?: "")
                    adminNorm.isEmpty() || adminNorm.contains(targetProvNorm) || targetProvNorm.contains(adminNorm)
                }
            } else {
                list.firstOrNull()
            } ?: return null

            val lat = addr.latitude
            val lon = addr.longitude
            val label = if (query.provinceName != null) {
                formatTurkishDisplayLabel(query.placeName, query.provinceName)
            } else {
                val pName = addr.subAdminArea ?: addr.locality ?: query.placeName
                val rName = addr.adminArea ?: addr.countryName ?: ""
                formatTurkishDisplayLabel(pName, null, rName)
            }
            CitySearchResult(true, label, lat, lon, null)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Arka planda konumu ve hava durumunu günceller.
     */
    fun refreshWeatherAsync(context: Context, force: Boolean = false, onDone: (() -> Unit)? = null) {
        val appCtx = context.applicationContext
        bgExecutor.execute {
            try {
                fetchWeatherBlocking(appCtx, forceNetwork = force)
            } catch (_: Exception) {
            } finally {
                onDone?.invoke()
            }
        }
    }

    /**
     * Konuşma başlamadan hemen önce önbellek çok eskiyse en fazla [maxWaitMs] kadar bekleyip taze veriyi hazırlar.
     */
    fun ensureWeatherReadyQuick(context: Context, maxWaitMs: Long = 1400L) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastFetch = prefs.getLong(KEY_CACHED_FETCH_TIME_MS, 0L)
        val hasJson = !prefs.getString(KEY_CACHED_WEATHER_JSON, null).isNullOrBlank()
        val age = System.currentTimeMillis() - lastFetch

        if (hasJson && age in 0..FRESH_CACHE_TTL_MS) {
            return
        }

        val latch = CountDownLatch(1)
        bgExecutor.execute {
            try {
                fetchWeatherBlocking(appCtx, forceNetwork = true)
            } catch (_: Exception) {
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(maxWaitMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        }
    }

    /**
     * Ana ekrandaki "Güncel Hava & Gün Özeti" butonuna basıldığında önbellek süresine bakmaksızın
     * internetten en güncel veriyi tazeleyip hazırlar (internet yoksa mevcut önbelleği korur).
     */
    fun fetchFreshWeatherQuick(context: Context, maxWaitMs: Long = 2600L) {
        val appCtx = context.applicationContext
        val latch = CountDownLatch(1)
        bgExecutor.execute {
            try {
                fetchWeatherBlocking(appCtx, forceNetwork = true)
            } catch (_: Exception) {
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(maxWaitMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolveTargetCoordinates(appCtx: Context): Triple<Double, Double, String> {
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val mode = getLocationMode(appCtx)

        if (mode == LOC_MODE_MANUAL) {
            val mLat = prefs.getFloat(KEY_MANUAL_LAT, Float.NaN)
            val mLon = prefs.getFloat(KEY_MANUAL_LON, Float.NaN)
            val mCity = prefs.getString(KEY_MANUAL_CITY_NAME, null)
            if (!mLat.isNaN() && !mLon.isNaN() && !mCity.isNullOrBlank()) {
                return Triple(mLat.toDouble(), mLon.toDouble(), mCity)
            }
        }

        // Otomatik GPS / Ağ konumu
        if (hasLocationPermission(appCtx)) {
            try {
                val lm = appCtx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                if (lm != null) {
                    val providers = listOf(
                        LocationManager.GPS_PROVIDER,
                        LocationManager.NETWORK_PROVIDER,
                        LocationManager.PASSIVE_PROVIDER
                    )
                    var bestLoc: Location? = null
                    for (p in providers) {
                        val loc = try { lm.getLastKnownLocation(p) } catch (_: Exception) { null }
                        if (loc != null) {
                            if (bestLoc == null || loc.time > bestLoc.time) {
                                bestLoc = loc
                            }
                        }
                    }

                    // Eğer son konum 20 dakikadan eskiyse arka planda tek seferlik güncel konum iste
                    val isStale = bestLoc == null || (System.currentTimeMillis() - bestLoc.time) > 20 * 60 * 1000L
                    if (isStale) {
                        triggerSingleBackgroundLocationUpdate(lm)
                    }

                    if (bestLoc != null) {
                        val lat = bestLoc.latitude
                        val lon = bestLoc.longitude
                        val cityLabel = resolveCityNameFromGeocoder(appCtx, lat, lon)
                            ?: prefs.getString(KEY_LAST_CITY_LABEL, null)
                            ?: "Mevcut Konum"

                        prefs.edit()
                            .putFloat(KEY_LAST_LAT, lat.toFloat())
                            .putFloat(KEY_LAST_LON, lon.toFloat())
                            .putString(KEY_LAST_CITY_LABEL, cityLabel)
                            .apply()

                        return Triple(lat, lon, cityLabel)
                    }
                }
            } catch (_: Exception) {
            }
        }

        // Daha önce kaydedilmiş son GPS konumu varsa onu kullan
        val savedLat = prefs.getFloat(KEY_LAST_LAT, Float.NaN)
        val savedLon = prefs.getFloat(KEY_LAST_LON, Float.NaN)
        if (!savedLat.isNaN() && !savedLon.isNaN()) {
            val savedCity = prefs.getString(KEY_LAST_CITY_LABEL, "Son Konum") ?: "Son Konum"
            return Triple(savedLat.toDouble(), savedLon.toDouble(), savedCity)
        }

        // Manuel şehir kayıtlıysa yedek olarak kullan
        val mLat = prefs.getFloat(KEY_MANUAL_LAT, Float.NaN)
        val mLon = prefs.getFloat(KEY_MANUAL_LON, Float.NaN)
        val mCity = prefs.getString(KEY_MANUAL_CITY_NAME, null)
        if (!mLat.isNaN() && !mLon.isNaN() && !mCity.isNullOrBlank()) {
            return Triple(mLat.toDouble(), mLon.toDouble(), mCity)
        }

        return Triple(DEFAULT_FALLBACK_LAT, DEFAULT_FALLBACK_LON, "$DEFAULT_FALLBACK_CITY (Varsayılan)")
    }

    @SuppressLint("MissingPermission")
    private fun triggerSingleBackgroundLocationUpdate(lm: LocationManager) {
        try {
            val provider = when {
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
                else -> return
            }
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    try { lm.removeUpdates(this) } catch (_: Exception) {}
                }
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }
            @Suppress("DEPRECATION")
            lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
        } catch (_: Throwable) {
        }
    }

    private fun resolveCityNameFromGeocoder(context: Context, lat: Double, lon: Double): String? {
        return try {
            if (!Geocoder.isPresent()) return null
            val geocoder = Geocoder(context, Locale.forLanguageTag("tr-TR"))
            @Suppress("DEPRECATION")
            val list = geocoder.getFromLocation(lat, lon, 1)
            val addr = list?.firstOrNull() ?: return null
            val subAdmin = addr.subAdminArea ?: addr.locality
            val admin = addr.adminArea
            when {
                !subAdmin.isNullOrBlank() && !admin.isNullOrBlank() && !subAdmin.equals(admin, ignoreCase = true) ->
                    "$subAdmin, $admin"
                !admin.isNullOrBlank() -> admin
                !subAdmin.isNullOrBlank() -> subAdmin
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchWeatherBlocking(appCtx: Context, forceNetwork: Boolean) {
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastFetch = prefs.getLong(KEY_CACHED_FETCH_TIME_MS, 0L)
        val cachedJson = prefs.getString(KEY_CACHED_WEATHER_JSON, null)

        if (!forceNetwork && !cachedJson.isNullOrBlank() && (now - lastFetch) in 0..FRESH_CACHE_TTL_MS) {
            return
        }

        val (lat, lon, cityLabel) = resolveTargetCoordinates(appCtx)
        val url = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,weather_code,wind_speed_10m" +
            "&hourly=temperature_2m,precipitation_probability,weather_code" +
            "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code" +
            "&timezone=auto&forecast_days=2"

        val response = httpGet(url, timeoutMs = 3500)
        if (!response.isNullOrBlank()) {
            // Geçerli JSON olduğundan emin ol
            val parsed = JSONObject(response)
            if (parsed.has("current") || parsed.has("hourly")) {
                prefs.edit()
                    .putString(KEY_CACHED_WEATHER_JSON, response)
                    .putLong(KEY_CACHED_FETCH_TIME_MS, now)
                    .putString(KEY_LAST_CITY_LABEL, cityLabel)
                    .apply()
            }
        }
    }

    private fun httpGet(urlString: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "SenseysAutoBrowser/1.2")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    /**
     * Menü ekranında anlık hava durumu kartını ve canlı önizlemeyi göstermek için özet döndürür.
     */
    fun getWeatherStatusSummary(context: Context): WeatherStatusSummary {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val (_, _, rawLocLabel) = resolveTargetCoordinates(appCtx)
        val locLabel = cleanDisplayLocationLabel(rawLocLabel)
        val locMode = getLocationMode(appCtx)
        val hasPerm = hasLocationPermission(appCtx)

        val rawJson = prefs.getString(KEY_CACHED_WEATHER_JSON, null)
        val fetchTime = prefs.getLong(KEY_CACHED_FETCH_TIME_MS, 0L)
        val ageMs = System.currentTimeMillis() - fetchTime

        if (rawJson.isNullOrBlank() || fetchTime <= 0L || ageMs > USABLE_OFFLINE_CACHE_TTL_MS) {
            return WeatherStatusSummary(
                hasData = false,
                locationLabel = locLabel,
                locationMode = locMode,
                hasLocationPermission = hasPerm,
                currentTempC = null,
                currentDesc = null,
                maxTempC = null,
                minTempC = null,
                rainWarningText = null,
                updatedMinutesAgo = null
            )
        }

        return try {
            val root = JSONObject(rawJson)
            val parsed = extractForecastInsights(root)
            val minsAgo = (ageMs / 60_000L).toInt().coerceAtLeast(0)
            WeatherStatusSummary(
                hasData = true,
                locationLabel = locLabel,
                locationMode = locMode,
                hasLocationPermission = hasPerm,
                currentTempC = parsed.currentTempC,
                currentDesc = parsed.currentConditionDesc,
                maxTempC = parsed.todayMaxTempC,
                minTempC = parsed.todayMinTempC,
                rainWarningText = parsed.upcomingPrecipSentence,
                updatedMinutesAgo = minsAgo
            )
        } catch (_: Exception) {
            WeatherStatusSummary(
                hasData = false,
                locationLabel = locLabel,
                locationMode = locMode,
                hasLocationPermission = hasPerm,
                currentTempC = null,
                currentDesc = null,
                maxTempC = null,
                minTempC = null,
                rainWarningText = null,
                updatedMinutesAgo = null
            )
        }
    }

    private data class ForecastInsights(
        val currentTempC: Int?,
        val currentCode: Int,
        val currentConditionDesc: String,
        val isCurrentlyPrecipitating: Boolean,
        val currentDriverCaution: String?,
        val todayMaxTempC: Int?,
        val todayMinTempC: Int?,
        val upcomingPrecipSentence: String?,
        val hasUpcomingPrecip: Boolean
    )

    private fun extractForecastInsights(root: JSONObject): ForecastInsights {
        val nowCal = Calendar.getInstance()
        val hourKeyFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:00", Locale.US)
        val currentHourPrefix = hourKeyFormat.format(nowCal.time)

        // 1. Anlık Sıcaklık ve Hava Kodu
        var curTemp: Int? = null
        var curCode = 0
        val currentObj = root.optJSONObject("current")
        if (currentObj != null) {
            if (!currentObj.isNull("temperature_2m")) {
                curTemp = currentObj.optDouble("temperature_2m", Double.NaN)
                    .takeIf { !it.isNaN() }?.roundToInt()
            }
            curCode = currentObj.optInt("weather_code", 0)
        }

        // 2. Saatlik verilerden şu anki saati ve önümüzdeki 12 saati analiz et
        val hourlyObj = root.optJSONObject("hourly")
        var upcomingSentence: String? = null
        var hasUpcomingRain = false

        if (hourlyObj != null) {
            val times = hourlyObj.optJSONArray("time")
            val probs = hourlyObj.optJSONArray("precipitation_probability")
            val codes = hourlyObj.optJSONArray("weather_code")
            val temps = hourlyObj.optJSONArray("temperature_2m")

            if (times != null && times.length() > 0) {
                var currentIdx = -1
                for (i in 0 until times.length()) {
                    if (times.optString(i).startsWith(currentHourPrefix.substring(0, 13))) {
                        currentIdx = i
                        break
                    }
                }

                // Eğer önbellek birkaç saat önce alındıysa o anki saatin sıcaklığını ve kodunu saatlik diziden güncelle
                if (currentIdx >= 0) {
                    if (curTemp == null && temps != null && !temps.isNull(currentIdx)) {
                        curTemp = temps.optDouble(currentIdx).roundToInt()
                    }
                    if (currentObj == null && codes != null) {
                        curCode = codes.optInt(currentIdx, 0)
                    }

                    val maxLookahead = minOf(times.length() - 1, currentIdx + 12)
                    var foundUpcomingRain = false

                    for (idx in (currentIdx + 1)..maxLookahead) {
                        val prob = probs?.optInt(idx, 0) ?: 0
                        val hCode = codes?.optInt(idx, 0) ?: 0
                        val codeIndicatesRain = isPrecipitationWeatherCode(hCode)

                        if (prob >= 40 || (codeIndicatesRain && prob >= 30)) {
                            foundUpcomingRain = true
                            break
                        }
                    }

                    val currentlyRaining = isPrecipitationWeatherCode(curCode)
                    if (!currentlyRaining && foundUpcomingRain) {
                        hasUpcomingRain = true
                        upcomingSentence = "İlerleyen saatlerde yağış ihtimali var."
                    } else if (currentlyRaining) {
                        // Şu an yağış varsa ne zaman dineceğine bak
                        var stopHoursAhead: Int? = null
                        for (idx in (currentIdx + 1)..maxLookahead) {
                            val prob = probs?.optInt(idx, 0) ?: 0
                            val hCode = codes?.optInt(idx, 0) ?: 0
                            if (prob < 25 && !isPrecipitationWeatherCode(hCode)) {
                                stopHoursAhead = idx - currentIdx
                                break
                            }
                        }
                        upcomingSentence = if (stopHoursAhead != null && stopHoursAhead in 1..6) {
                            "Yağışın yaklaşık $stopHoursAhead saat sonra hafiflemesi bekleniyor."
                        } else {
                            "İlerleyen saatlerde yağış ihtimali var."
                        }
                    }
                }
            }
        }

        // 3. Günlük En Yüksek / En Düşük Sıcaklık
        var maxT: Int? = null
        var minT: Int? = null
        val dailyObj = root.optJSONObject("daily")
        if (dailyObj != null) {
            val maxArr = dailyObj.optJSONArray("temperature_2m_max")
            val minArr = dailyObj.optJSONArray("temperature_2m_min")
            if (maxArr != null && maxArr.length() > 0 && !maxArr.isNull(0)) {
                maxT = maxArr.optDouble(0).roundToInt()
            }
            if (minArr != null && minArr.length() > 0 && !minArr.isNull(0)) {
                minT = minArr.optDouble(0).roundToInt()
            }
        }

        val condDesc = describeWeatherCodeTurkish(curCode)
        val currentlyPrecip = isPrecipitationWeatherCode(curCode)
        val caution = when {
            curCode in listOf(56, 57, 66, 67) || (curTemp != null && curTemp <= 1 && currentlyPrecip) ->
                "Buzlanma riskine karşı dikkatli olun."
            isSnowWeatherCode(curCode) -> "Kar yağışı nedeniyle yollar kaygan olabilir."
            curCode in listOf(45, 48) -> "Sis nedeniyle görüş mesafesine dikkat edin."
            currentlyPrecip -> "Yağış nedeniyle yollar kaygan olabilir."
            else -> null
        }

        return ForecastInsights(
            currentTempC = curTemp,
            currentCode = curCode,
            currentConditionDesc = condDesc,
            isCurrentlyPrecipitating = currentlyPrecip,
            currentDriverCaution = caution,
            todayMaxTempC = maxT,
            todayMinTempC = minT,
            upcomingPrecipSentence = upcomingSentence,
            hasUpcomingPrecip = hasUpcomingRain
        )
    }

    /**
     * Kullanıcının seçtiği karşılama şablonuna ve akıllı hava durumu ayarlarına göre tam konuşma metnini oluşturur.
     * Şablon değişkenleri:
     * {hitap} -> Günaydın / İyi Günler / İyi Akşamlar
     * {isim} -> Hitap ismi (Örn: Şevki Abi)
     * {tarih} -> Bugünün tarihi ve günü (Örn: 27 Kasım Cuma)
     * {konum} -> Bulunma ekli ilçe/il (Örn: Alaşehir'de)
     * {sehir} -> Yalın ilçe/il (Örn: Alaşehir)
     * {derece} -> Anlık sıcaklık (Örn: 1)
     * {durum} -> Hava durumu açıklaması (Örn: parçalı bulutlu)
     * {min} -> Günün en düşük sıcaklığı (Örn: -3)
     * {max} -> Günün en yüksek sıcaklığı (Örn: 7)
     * {yagis} -> Yağış uyarısı cümlesi (Örn: İlerleyen saatlerde yağış ihtimali var.)
     * {kapanis} -> Kapanış dileği (Örn: İyi ve dikkatli sürüşler)
     */
    fun composeGreetingSpeech(context: Context, forPreview: Boolean = false): String {
        val appCtx = context.applicationContext
        val useTimeGreeting = WelcomeVoiceManager.isSmartTimeGreetingEnabled(appCtx)
        val userName = WelcomeVoiceManager.getUserTitle(appCtx).trim()
        val customBaseMessage = WelcomeVoiceManager.getMessage(appCtx).trim()
        val templateRaw = WelcomeVoiceManager.getGreetingTemplate(appCtx).trim()
            .ifEmpty { WelcomeVoiceManager.DEFAULT_GREETING_TEMPLATE }

        val masterWeatherOn = WelcomeVoiceManager.isWeatherMasterEnabled(appCtx)
        val includeCurrentWeather = masterWeatherOn && WelcomeVoiceManager.isCurrentWeatherEnabled(appCtx)
        val includeRainAlert = masterWeatherOn && WelcomeVoiceManager.isRainForecastEnabled(appCtx)
        val includeDailySummary = masterWeatherOn && WelcomeVoiceManager.isDailySummaryEnabled(appCtx)
        val anySmartAddon = includeCurrentWeather || includeRainAlert || includeDailySummary

        // Sabit Özel Cümle modunda şablon etiketi yoksa ve hava eklentisi kapalıysa aynen döndür
        if (!useTimeGreeting && !containsTemplateTags(customBaseMessage) && !anySmartAddon) {
            return customBaseMessage.ifEmpty { WelcomeVoiceManager.DEFAULT_WELCOME_MESSAGE }
        }

        // Hava durumu önbelleğini oku
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawJson = prefs.getString(KEY_CACHED_WEATHER_JSON, null)
        val fetchTime = prefs.getLong(KEY_CACHED_FETCH_TIME_MS, 0L)
        val cacheUsable = !rawJson.isNullOrBlank() &&
            fetchTime > 0L &&
            (System.currentTimeMillis() - fetchTime) <= USABLE_OFFLINE_CACHE_TTL_MS

        val insights = if (cacheUsable) {
            try { extractForecastInsights(JSONObject(rawJson!!)) } catch (_: Exception) { null }
        } else {
            null
        }

        val (_, _, rawLocLabel) = resolveTargetCoordinates(appCtx)
        val locInLocative = formatSpokenLocationInLocative(rawLocLabel)
        val plainCity = extractPlainLocationBase(rawLocLabel)
        val salutation = getTimeOfDaySalutationTurkish()
        val dateText = buildDayDatePhraseTurkish()

        // Sabit Özel Cümle modunda (etiketsiz) ama hava durumu açıkken: özel girişin sonuna hava özeti ekle
        if (!useTimeGreeting && !containsTemplateTags(customBaseMessage)) {
            val rawOpening = customBaseMessage.ifEmpty { WelcomeVoiceManager.DEFAULT_WELCOME_MESSAGE }
            val opening = if (rawOpening.endsWith(".") || rawOpening.endsWith("!") || rawOpening.endsWith("?")) {
                rawOpening
            } else {
                "$rawOpening."
            }
            val dynamicTail = renderGreetingTemplate(
                rawTemplate = "Bugün {tarih}, Hava {konum} şu an {derece} derece, gün içerisinde en düşük sıcaklık {min}, en yüksek sıcaklık {max} derece olacak. {yagis} İyi ve dikkatli sürüşler",
                salutation = salutation,
                userName = userName,
                dateText = dateText,
                locInLocative = locInLocative,
                plainCity = plainCity,
                insights = insights,
                anySmartAddon = anySmartAddon,
                includeCurrentWeather = includeCurrentWeather,
                includeRainAlert = includeRainAlert,
                includeDailySummary = includeDailySummary,
                forPreview = forPreview
            )
            return "$opening $dynamicTail".replace(Regex("\\s+"), " ").trim()
        }

        val activeSource = if (useTimeGreeting) templateRaw else customBaseMessage
        return renderGreetingTemplate(
            rawTemplate = activeSource,
            salutation = salutation,
            userName = userName,
            dateText = dateText,
            locInLocative = locInLocative,
            plainCity = plainCity,
            insights = insights,
            anySmartAddon = anySmartAddon,
            includeCurrentWeather = includeCurrentWeather,
            includeRainAlert = includeRainAlert,
            includeDailySummary = includeDailySummary,
            forPreview = forPreview
        )
    }

    /**
     * Açılıştaki karşılama hitabını ("Günaydın / İyi Akşamlar / Hoş geldin Şevki Abi") çıkararak,
     * yalnızca ondan sonra gelen güncel tarih, hava durumu, en düşük/en yüksek sıcaklık, yağış tahmini
     * ve sürüş dileği bölümünü üretir.
     */
    fun composeLiveBriefingWithoutWelcome(context: Context): String {
        val appCtx = context.applicationContext
        val useTimeGreeting = WelcomeVoiceManager.isSmartTimeGreetingEnabled(appCtx)
        val userName = WelcomeVoiceManager.getUserTitle(appCtx).trim()
        val templateRaw = WelcomeVoiceManager.getGreetingTemplate(appCtx).trim()
            .ifEmpty { WelcomeVoiceManager.DEFAULT_GREETING_TEMPLATE }
        val customBaseMessage = WelcomeVoiceManager.getMessage(appCtx).trim()

        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawJson = prefs.getString(KEY_CACHED_WEATHER_JSON, null)
        val fetchTime = prefs.getLong(KEY_CACHED_FETCH_TIME_MS, 0L)
        val cacheUsable = !rawJson.isNullOrBlank() &&
            fetchTime > 0L &&
            (System.currentTimeMillis() - fetchTime) <= USABLE_OFFLINE_CACHE_TTL_MS

        val insights = if (cacheUsable) {
            try { extractForecastInsights(JSONObject(rawJson!!)) } catch (_: Exception) { null }
        } else {
            null
        }

        val (_, _, rawLocLabel) = resolveTargetCoordinates(appCtx)
        val locInLocative = formatSpokenLocationInLocative(rawLocLabel)
        val plainCity = extractPlainLocationBase(rawLocLabel)
        val salutation = getTimeOfDaySalutationTurkish()
        val dateText = buildDayDatePhraseTurkish()

        if (insights?.currentTempC == null) {
            return if (dateText.isNotEmpty()) {
                "Bugün $dateText. Güncel hava durumu verisine şu an ulaşılamadı. İyi ve dikkatli sürüşler"
            } else {
                "Güncel hava durumu verisine şu an ulaşılamadı. İyi ve dikkatli sürüşler"
            }
        }

        val masterWeatherOn = WelcomeVoiceManager.isWeatherMasterEnabled(appCtx)
        val includeCurrentWeather = if (masterWeatherOn) WelcomeVoiceManager.isCurrentWeatherEnabled(appCtx) else true
        val includeRainAlert = if (masterWeatherOn) WelcomeVoiceManager.isRainForecastEnabled(appCtx) else true
        val includeDailySummary = if (masterWeatherOn) WelcomeVoiceManager.isDailySummaryEnabled(appCtx) else true

        val defaultTailTemplate =
            "Bugün {tarih}, Hava {konum} şu an {derece} derece, gün içerisinde en düşük sıcaklık {min}, en yüksek sıcaklık {max} derece olacak. {yagis} İyi ve dikkatli sürüşler"

        val baseCandidate = if (!useTimeGreeting && !containsTemplateTags(customBaseMessage)) {
            defaultTailTemplate
        } else {
            stripLeadingWelcomeClause(if (useTimeGreeting) templateRaw else customBaseMessage, userName)
                .ifBlank { defaultTailTemplate }
        }

        return renderGreetingTemplate(
            rawTemplate = baseCandidate,
            salutation = salutation,
            userName = userName,
            dateText = dateText,
            locInLocative = locInLocative,
            plainCity = plainCity,
            insights = insights,
            anySmartAddon = true,
            includeCurrentWeather = includeCurrentWeather,
            includeRainAlert = includeRainAlert,
            includeDailySummary = includeDailySummary,
            forPreview = false
        )
    }

    private fun stripLeadingWelcomeClause(template: String, userName: String): String {
        val trimmed = template.trim()
        // Şablonda "Bugün" veya "Hava" ile başlayan ana bilgi cümlesinden önceki hitap/karşılama kısmını ayıkla
        val bodyStartMatch = Regex("(?i)\\b(bugün|hava)\\b").find(trimmed)
        if (bodyStartMatch != null && bodyStartMatch.range.first in 1..95) {
            val prefix = trimmed.substring(0, bodyStartMatch.range.first)
            val prefixLower = prefix.lowercase(Locale.forLanguageTag("tr-TR"))
            val userLower = userName.lowercase(Locale.forLanguageTag("tr-TR"))
            val looksLikeGreetingPrefix = prefixLower.contains("{hitap}") ||
                prefixLower.contains("{isim}") ||
                prefixLower.contains("hoş geldin") ||
                prefixLower.contains("hoşgeldin") ||
                prefixLower.contains("günaydın") ||
                prefixLower.contains("iyi akşamlar") ||
                prefixLower.contains("iyi günler") ||
                prefixLower.contains("merhaba") ||
                prefixLower.contains("selam") ||
                (userLower.isNotEmpty() && prefixLower.contains(userLower))
            if (looksLikeGreetingPrefix) {
                return trimmed.substring(bodyStartMatch.range.first).trim()
            }
        }

        return trimmed
            .replace(
                Regex("(?i)^\\s*(?:ooo\\s+)?(?:\\{hitap\\}|günaydın\\s*/\\s*iyi\\s*akşamlar|günaydın|iyi\\s+günler|iyi\\s+akşamlar|iyi\\s+geceler|merhaba|selam)?\\s*(?:\\{isim\\})?\\s*(?:,?\\s*hoş\\s*geldin(?:iz)?)?\\s*[,:\\-!.]+\\s*"),
                ""
            )
            .trim()
    }

    private fun containsTemplateTags(text: String): Boolean {
        if (text.contains("{") && text.contains("}")) return true
        return Regex("(?i)günaydın\\s*/\\s*iyi\\s*akşamlar").containsMatchIn(text)
    }

    private fun renderGreetingTemplate(
        rawTemplate: String,
        salutation: String,
        userName: String,
        dateText: String,
        locInLocative: String,
        plainCity: String,
        insights: ForecastInsights?,
        anySmartAddon: Boolean,
        includeCurrentWeather: Boolean,
        includeRainAlert: Boolean,
        includeDailySummary: Boolean,
        forPreview: Boolean
    ): String {
        val weatherTagsRegex = Regex("(?i)\\{(derece|durum|min|max|yagis|yağış)\\}")
        val hasWeatherTags = weatherTagsRegex.containsMatchIn(rawTemplate)

        // Hava durumu tamamen kapalıysa veya (seslendirme anında internet/önbellek hiç yoksa) eksik rakam okuma
        if (hasWeatherTags && (!anySmartAddon || (insights?.currentTempC == null && !forPreview))) {
            val cleanGreeting = if (userName.isNotEmpty()) "$salutation $userName" else salutation
            return if (dateText.isNotEmpty()) {
                "$cleanGreeting, Bugün $dateText. İyi ve dikkatli sürüşler"
            } else {
                "$cleanGreeting. İyi ve dikkatli sürüşler"
            }
        }

        var working = rawTemplate
        if (!includeCurrentWeather) {
            working = working.replace(
                Regex("(?i),?\\s*hava\\s+\\{konum\\}\\s+şu\\s+an\\s+\\{derece\\}\\s*derece"),
                ""
            )
        }
        if (!includeDailySummary) {
            working = working.replace(
                Regex("(?i),?\\s*gün\\s+içerisinde\\s+en\\s+düşük\\s+sıcak(?:lık)?\\s+\\{min\\},?\\s+en\\s+yüksek\\s+sıcak(?:lık)?\\s+\\{max\\}\\s*derece\\s+olacak\\.?"),
                "."
            )
        }

        val curTempStr = insights?.currentTempC?.toString() ?: "1"
        val minTempStr = (insights?.todayMinTempC ?: insights?.currentTempC)?.toString() ?: "-3"
        val maxTempStr = (insights?.todayMaxTempC ?: insights?.currentTempC)?.toString() ?: "7"
        val condStr = insights?.currentConditionDesc?.removePrefix("hava ")?.trim() ?: "açık"

        val rainPhrase = when {
            !includeRainAlert -> ""
            insights == null -> "İlerleyen saatlerde yağış ihtimali var."
            insights.isCurrentlyPrecipitating -> "Şu an bölgede yağış etkili, dikkatli olun."
            insights.hasUpcomingPrecip -> "İlerleyen saatlerde yağış ihtimali var."
            else -> "İlerleyen saatlerde yağış beklenmiyor."
        }

        var result = working
            .replace(Regex("(?i)günaydın\\s*/\\s*iyi\\s*akşamlar"), salutation)
            .replace(Regex("(?i)\\{hitap\\}"), salutation)
            .replace(Regex("(?i)\\{isim\\}"), userName)
            .replace(Regex("(?i)\\{tarih\\}"), dateText)
            .replace(Regex("(?i)\\{konum\\}"), locInLocative)
            .replace(Regex("(?i)\\{(sehir|şehir)\\}"), plainCity)
            .replace(Regex("(?i)\\{derece\\}"), curTempStr)
            .replace(Regex("(?i)\\{durum\\}"), condStr)
            .replace(Regex("(?i)\\{min\\}"), minTempStr)
            .replace(Regex("(?i)\\{max\\}"), maxTempStr)
            .replace(Regex("(?i)\\{(yagis|yağış)\\}"), rainPhrase)
            .replace(Regex("(?i)\\{(kapanis|kapanış)\\}"), "İyi ve dikkatli sürüşler")

        // Boş kalan değişkenlerden kaynaklı fazla boşluk ve noktalama pürüzlerini temizle
        result = result
            .replace(Regex("\\s+,"), ",")
            .replace(Regex(",\\s*,"), ",")
            .replace(Regex("\\.\\s*\\."), ".")
            .replace(Regex("\\s{2,}"), " ")
            .trim()

        return result
    }

    private fun extractPlainLocationBase(rawLocationLabel: String): String {
        val cleaned = rawLocationLabel
            .replace(Regex("\\(.*?\\)"), "")
            .replace(Regex("(?i)\\b(türkiye|turkiye|turkey)\\b"), "")
            .trim()
            .trim(',')
            .trim()
        if (cleaned.isEmpty()) return "Alaşehir"
        val parts = cleaned.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        return if (parts.size >= 2) {
            val firstNorm = TurkeyLocationsData.normalizeSearchKey(parts[0])
            if (firstNorm == "merkez" || firstNorm == "il merkezi") parts[1] else parts[0]
        } else {
            parts.firstOrNull().orEmpty().ifEmpty { "Alaşehir" }
        }
    }

    private fun getTimeOfDaySalutationTurkish(): String {
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 5..11 -> "Günaydın"
            in 12..16 -> "İyi Günler"
            else -> "İyi Akşamlar"
        }
    }

    private fun buildDayDatePhraseTurkish(): String {
        val cal = Calendar.getInstance()
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
        val dayName = when (dayOfWeek) {
            Calendar.MONDAY -> "Pazartesi"
            Calendar.TUESDAY -> "Salı"
            Calendar.WEDNESDAY -> "Çarşamba"
            Calendar.THURSDAY -> "Perşembe"
            Calendar.FRIDAY -> "Cuma"
            Calendar.SATURDAY -> "Cumartesi"
            Calendar.SUNDAY -> "Pazar"
            else -> ""
        }
        val dayOfMonth = cal.get(Calendar.DAY_OF_MONTH)
        val monthName = when (cal.get(Calendar.MONTH)) {
            Calendar.JANUARY -> "Ocak"
            Calendar.FEBRUARY -> "Şubat"
            Calendar.MARCH -> "Mart"
            Calendar.APRIL -> "Nisan"
            Calendar.MAY -> "Mayıs"
            Calendar.JUNE -> "Haziran"
            Calendar.JULY -> "Temmuz"
            Calendar.AUGUST -> "Ağustos"
            Calendar.SEPTEMBER -> "Eylül"
            Calendar.OCTOBER -> "Ekim"
            Calendar.NOVEMBER -> "Kasım"
            Calendar.DECEMBER -> "Aralık"
            else -> ""
        }
        return if (dayName.isNotEmpty()) {
            "$dayOfMonth $monthName $dayName"
        } else {
            ""
        }
    }

    /**
     * Kayıtlı konum etiketinden (Örn: "Alaşehir, Manisa", "Manisa", "Uşak") konuşma diline uygun
     * Türkçe bulunma hâli ekli yer adını üretir (Örn: "Alaşehir'de", "Manisa'da", "Uşak'ta", "Gördes'te").
     */
    fun formatSpokenLocationInLocative(rawLocationLabel: String): String {
        val cleaned = rawLocationLabel
            .replace(Regex("\\(.*?\\)"), "")
            .replace(Regex("(?i)\\b(türkiye|turkiye|turkey)\\b"), "")
            .trim()
            .trim(',')
            .trim()

        if (cleaned.isEmpty() ||
            cleaned.equals("Mevcut Konum", ignoreCase = true) ||
            cleaned.equals("Son Konum", ignoreCase = true) ||
            cleaned.equals("Konum", ignoreCase = true)
        ) {
            return "bulunduğunuz konumda"
        }

        val parts = cleaned.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val spokenBase = if (parts.size >= 2) {
            val firstNorm = TurkeyLocationsData.normalizeSearchKey(parts[0])
            if (firstNorm == "merkez" || firstNorm == "il merkezi") parts[1] else parts[0]
        } else {
            parts.firstOrNull().orEmpty()
        }

        if (spokenBase.isEmpty()) return "bulunduğunuz konumda"
        return appendTurkishLocativeSuffix(spokenBase)
    }

    private fun appendTurkishLocativeSuffix(placeName: String): String {
        val trimmed = placeName.trim()
        if (trimmed.isEmpty()) return trimmed

        val frontVowels = setOf('e', 'i', 'ö', 'ü', 'î', 'E', 'İ', 'Ö', 'Ü', 'Î')
        val backVowels = setOf('a', 'ı', 'o', 'u', 'â', 'û', 'A', 'I', 'O', 'U', 'Â', 'Û')
        val voicelessConsonants = setOf('f', 's', 't', 'k', 'ç', 'ş', 'h', 'p', 'F', 'S', 'T', 'K', 'Ç', 'Ş', 'H', 'P')

        var isFrontVowel = true
        for (i in trimmed.length - 1 downTo 0) {
            val ch = trimmed[i]
            if (ch in frontVowels) {
                isFrontVowel = true
                break
            }
            if (ch in backVowels) {
                isFrontVowel = false
                break
            }
        }

        val lastLetter = trimmed.lastOrNull { it.isLetter() } ?: trimmed.last()
        val consonant = if (lastLetter in voicelessConsonants) 't' else 'd'
        val vowel = if (isFrontVowel) 'e' else 'a'
        return "$trimmed'$consonant$vowel"
    }

    private fun isPrecipitationWeatherCode(code: Int): Boolean {
        return code in 51..67 || code in 71..77 || code in 80..99
    }

    private fun isSnowWeatherCode(code: Int): Boolean {
        return code in 71..77 || code in 85..86
    }

    private fun describeWeatherCodeTurkish(code: Int): String {
        return when (code) {
            0 -> "hava açık"
            1 -> "hava az bulutlu"
            2 -> "parçalı bulutlu"
            3 -> "hava kapalı ve bulutlu"
            45, 48 -> "hava sisli"
            51, 53, 55 -> "hafif çisenti yağışlı"
            56, 57 -> "dondurucu çisenti yağışlı"
            61 -> "hafif yağmurlu"
            63 -> "yağmurlu"
            65 -> "kuvvetli yağmurlu"
            66, 67 -> "dondurucu yağmurlu"
            71 -> "hafif kar yağışlı"
            73 -> "kar yağışlı"
            75, 77 -> "yoğun kar yağışlı"
            80, 81 -> "sağanak yağışlı"
            82 -> "kuvvetli sağanak yağışlı"
            85, 86 -> "kar sağanaklı"
            95, 96, 99 -> "gök gürültülü sağanak yağışlı"
            else -> "parçalı bulutlu"
        }
    }
}
