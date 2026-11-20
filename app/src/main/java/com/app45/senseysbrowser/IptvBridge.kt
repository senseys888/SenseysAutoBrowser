package com.app45.senseysbrowser

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Canlı TV & IPTV (Xtream Codes + M3U + TS/HLS) Android Native Köprüsü ve Yerel Akış Proxy Sunucusu.
 *
 * Neden Gerekli?
 * 1. Özel IPTV sunucuları `http://` kullanır, CORS başlığı
 *    göndermez ve tarayıcı User-Agent'larını engelleyip VLC / IPTV Smarters User-Agent bekler.
 * 2. Bu sınıf:
 *    - M3U listesini ve Xtream Codes API (`player_api.php` / `get.php`) kanallarını doğrudan Kotlin
 *      arka plan iş parçacığında (`VLC/3.0.20 LibVLC/3.0.20` kimliğiyle) indirip ayrıştırır.
 *    - `127.0.0.1:4548` üzerinde yerel bir HTTP akış proxy'si çalıştırarak `.ts` ve `.m3u8`
 *      yayınlarındaki 302 yönlendirmelerini (token'lı edge sunucularını) takip eder ve CORS
 *      başlıklarıyla (`Access-Control-Allow-Origin: *`) WebView içindeki `mpegts.js` / `hls.js`
 *      oynatıcısına kesintisiz aktarır.
 */
class IptvBridge(private val webView: WebView) {

    companion object {
        const val PROXY_PORT = 4548
        const val DEFAULT_USER_IPTV_URL = ""
        private const val IPTV_USER_AGENT = "okhttp/4.10.0"
        private val CANDIDATE_USER_AGENTS = listOf(
            "okhttp/4.10.0",
            "VLC/3.0.20 LibVLC/3.0.20",
            "IPTVSmartersPlayer",
            "TiviMate/4.7.0 (Linux; Android 13)",
            "Lavf/60.3.100"
        )

        private val isProxyRunning = AtomicBoolean(false)
        private var proxyServerSocket: ServerSocket? = null
        @Volatile
        private var activeStreamUpstreamConn: HttpURLConnection? = null
        private val executor = Executors.newCachedThreadPool()
        private val mainHandler = Handler(Looper.getMainLooper())

        /**
         * Yerel `http://127.0.0.1:4548/stream?url=...` proxy sunucusunu başlatır.
         * Hem `.ts` (MPEG-TS) hem de `.m3u8` (HLS) akışlarını CORS engeli olmadan ve
         * 302 token yönlendirmelerini koruyarak WebView'e aktarır.
         */
        fun ensureLocalStreamProxyRunning() {
            if (isProxyRunning.getAndSet(true)) return
            executor.execute {
                try {
                    val server = ServerSocket()
                    server.reuseAddress = true
                    server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PROXY_PORT))
                    proxyServerSocket = server
                    while (isProxyRunning.get() && !server.isClosed) {
                        val client = server.accept()
                        executor.execute { handleProxyClient(client) }
                    }
                } catch (_: Exception) {
                    isProxyRunning.set(false)
                }
            }
        }

        fun buildProxyStreamUrl(rawStreamUrl: String): String {
            return "http://127.0.0.1:$PROXY_PORT/stream?url=" + Uri.encode(rawStreamUrl)
        }

        private fun handleProxyClient(client: Socket) {
            var upstreamConn: HttpURLConnection? = null
            try {
                client.soTimeout = 15000
                client.tcpNoDelay = true
                val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val pathAndQuery = parts[1]

                // İstek başlıklarını tüket
                while (true) {
                    val headerLine = reader.readLine() ?: break
                    if (headerLine.isEmpty()) break
                }

                val out = client.getOutputStream()

                if (method == "OPTIONS") {
                    writeCorsPreflight(out)
                    return
                }

                val uri = Uri.parse("http://127.0.0.1$pathAndQuery")
                val targetUrl = uri.getQueryParameter("url")
                if (targetUrl.isNullOrBlank()) {
                    writeHttpError(out, 400, "Missing url parameter")
                    return
                }

                val lowerTarget = targetUrl.substringBefore("?").lowercase()
                val isHlsRequest = lowerTarget.endsWith(".m3u8") ||
                    lowerTarget.endsWith(".aac") ||
                    lowerTarget.contains("/hls/") ||
                    lowerTarget.contains("playlist") ||
                    lowerTarget.contains("chunklist")

                // Tek bağlantı (max_connections=1) sınırı olan sürekli (raw MPEG-TS) IPTV sunucularında
                // önceki kanalın açık kalmış akış bağlantısını yeni kanala geçmeden hemen önce kapat;
                // ancak HLS (.m3u8) paralel segment indirmelerini kesme!
                if (!isHlsRequest) {
                    val prevConn = activeStreamUpstreamConn
                    if (prevConn != null) {
                        activeStreamUpstreamConn = null
                        try { prevConn.disconnect() } catch (_: Exception) {}
                    }
                }

                val resolvedConn = openConnectionFollowingRedirects(targetUrl)
                upstreamConn = resolvedConn
                if (!isHlsRequest) {
                    activeStreamUpstreamConn = resolvedConn
                }
                val responseCode = resolvedConn.responseCode
                val finalUrl = resolvedConn.url.toString()
                val contentType = (resolvedConn.contentType ?: "").lowercase()

                if (responseCode !in 200..299) {
                    writeHttpError(out, responseCode, "Upstream returned $responseCode")
                    return
                }

                val isM3u8 = finalUrl.substringBefore("?").lowercase().endsWith(".m3u8") ||
                    targetUrl.substringBefore("?").lowercase().endsWith(".m3u8") ||
                    contentType.contains("mpegurl")

                if (isM3u8) {
                    // HLS (.m3u8) manifest dosyasındaki göreli (relative) segment adreslerini
                    // gerçek sunucu adresine tamamla ve proxy üzerinden geçir
                    val manifestText = resolvedConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val rewrittenManifest = rewriteM3u8Manifest(manifestText, finalUrl)
                    val bytes = rewrittenManifest.toByteArray(Charsets.UTF_8)
                    val header = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: application/vnd.apple.mpegurl\r\n")
                        append("Content-Length: ${bytes.size}\r\n")
                        append("Access-Control-Allow-Origin: *\r\n")
                        append("Access-Control-Allow-Methods: GET, OPTIONS\r\n")
                        append("Access-Control-Allow-Headers: *\r\n")
                        append("Cache-Control: no-cache\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    out.write(header.toByteArray(Charsets.UTF_8))
                    out.write(bytes)
                    out.flush()
                } else {
                    // Canlı .ts (MPEG-TS) veya .mp4 video akışını doğrudan aktar
                    val mime = if (contentType.isNotBlank()) contentType else "video/mp2t"
                    val header = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: $mime\r\n")
                        append("Access-Control-Allow-Origin: *\r\n")
                        append("Access-Control-Allow-Methods: GET, OPTIONS\r\n")
                        append("Access-Control-Allow-Headers: *\r\n")
                        append("Cache-Control: no-cache\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    out.write(header.toByteArray(Charsets.UTF_8))
                    out.flush()

                    val input = BufferedInputStream(resolvedConn.inputStream, 65536)
                    val buffer = ByteArray(32768)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        out.flush()
                    }
                }
            } catch (_: Exception) {
            } finally {
                if (activeStreamUpstreamConn === upstreamConn) {
                    activeStreamUpstreamConn = null
                }
                try { upstreamConn?.disconnect() } catch (_: Exception) {}
                try { client.close() } catch (_: Exception) {}
            }
        }

        private fun rewriteM3u8Manifest(manifest: String, baseUrl: String): String {
            val baseUri = try { URL(baseUrl) } catch (_: Exception) { return manifest }
            val lines = manifest.lines()
            val sb = StringBuilder(manifest.length + 512)
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) {
                    sb.append("\n")
                    continue
                }
                if (trimmed.startsWith("#")) {
                    sb.append(trimmed).append("\n")
                } else {
                    val resolvedUrl = try {
                        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                            trimmed
                        } else {
                            URL(baseUri, trimmed).toString()
                        }
                    } catch (_: Exception) {
                        trimmed
                    }
                    sb.append(buildProxyStreamUrl(resolvedUrl)).append("\n")
                }
            }
            return sb.toString()
        }

        private fun openConnectionFollowingRedirects(
            rawUrl: String,
            maxRedirects: Int = 6,
            userAgent: String = IPTV_USER_AGENT
        ): HttpURLConnection {
            var currentUrl = rawUrl
            var redirects = 0
            while (redirects < maxRedirects) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 12000
                    readTimeout = 25000
                    setRequestProperty("User-Agent", userAgent)
                    setRequestProperty("Accept", "*/*")
                    setRequestProperty("Connection", "keep-alive")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank()) return conn
                    currentUrl = try {
                        URL(URL(currentUrl), location).toString()
                    } catch (_: Exception) {
                        location
                    }
                    redirects++
                } else {
                    return conn
                }
            }
            return (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12000
                readTimeout = 25000
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", "*/*")
            }
        }

        private fun writeCorsPreflight(out: OutputStream) {
            val resp = "HTTP/1.1 204 No Content\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Access-Control-Allow-Methods: GET, OPTIONS\r\n" +
                "Access-Control-Allow-Headers: *\r\n" +
                "Connection: close\r\n\r\n"
            out.write(resp.toByteArray(Charsets.UTF_8))
            out.flush()
        }

        private fun writeHttpError(out: OutputStream, code: Int, msg: String) {
            val body = msg.toByteArray(Charsets.UTF_8)
            val resp = "HTTP/1.1 $code Error\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Connection: close\r\n\r\n"
            out.write(resp.toByteArray(Charsets.UTF_8))
            out.write(body)
            out.flush()
        }
    }

    @Volatile
    private var lastPlaylistPayloadJson: String = ""
    private val isFetchingPlaylist = AtomicBoolean(false)

    init {
        ensureLocalStreamProxyRunning()
    }

    @JavascriptInterface
    fun getDefaultIptvUrl(): String {
        return DEFAULT_USER_IPTV_URL
    }

    @JavascriptInterface
    fun getProxyStreamUrl(rawUrl: String): String {
        ensureLocalStreamProxyRunning()
        return buildProxyStreamUrl(rawUrl)
    }

    @JavascriptInterface
    fun consumeLoadedPlaylistJson(): String {
        val data = lastPlaylistPayloadJson
        lastPlaylistPayloadJson = ""
        return data
    }

    /**
     * WebView içinden `window.SenseysIptvBridge.fetchIptvPlaylist(url)` çağrıldığında
     * arka planda M3U (`get.php` / `std_m3u` / `m3u_plus`) listesini tek ve temiz bir bağlantıyla
     * indirip ayrıştırılmış kanalları WebView'e gönderir.
     */
    @JavascriptInterface
    fun fetchIptvPlaylist(rawUrl: String) {
        val trimmedUrl = rawUrl.trim()
        if (trimmedUrl.isEmpty()) return
        ensureLocalStreamProxyRunning()

        // Eşzamanlı ikinci bir istek atılıp IPTV sunucusunun fail2ban / flood korumasına takılmasını önle
        if (!isFetchingPlaylist.compareAndSet(false, true)) {
            return
        }

        executor.execute {
            val diagnostics = mutableListOf<String>()
            try {
                // Açık bir canlı yayın akışı varsa, liste indirirken max_connections=1 sınırına takılmamak için kapat
                val prevStream = activeStreamUpstreamConn
                if (prevStream != null) {
                    activeStreamUpstreamConn = null
                    try { prevStream.disconnect() } catch (_: Exception) {}
                }

                // 1. Doğrudan tek bağlantı ile M3U akışını indir (std_m3u ise kategorili m3u_plus formatına yükselt)
                val preferredM3uUrl = trimmedUrl.replace("type=std_m3u", "type=m3u_plus", ignoreCase = true)
                val m3uChannels = fetchAndParseM3uSingleClean(preferredM3uUrl, maxChannels = 3000, diagnostics = diagnostics)
                if (m3uChannels.length() > 0) {
                    deliverSuccessToWebView(m3uChannels)
                    return@execute
                }

                // 2. Xtream Codes sunucuları için yedek olarak player_api.php dene
                if (diagnostics.none { it.contains("ConnectException") }) {
                    val xtreamChannels = tryFetchXtreamLiveChannels(trimmedUrl, diagnostics)
                    if (xtreamChannels != null && xtreamChannels.length() > 0) {
                        deliverSuccessToWebView(xtreamChannels)
                        return@execute
                    }
                }

                val detail = if (diagnostics.isNotEmpty()) " (${diagnostics.take(2).joinToString(" | ")})" else ""
                deliverErrorToWebView("Listede geçerli canlı yayın kanalı bulunamadı veya sunucu yanıt vermedi.$detail")
            } catch (e: Exception) {
                deliverErrorToWebView("IPTV sunucusuna bağlanılamadı: ${e.message ?: "Bağlantı hatası"}")
            } finally {
                isFetchingPlaylist.set(false)
            }
        }
    }

    private fun tryFetchXtreamLiveChannels(url: String, diagnostics: MutableList<String>): JSONArray? {
        return try {
            val uri = Uri.parse(url)
            val scheme = uri.scheme ?: "http"
            val authority = uri.authority ?: return null
            val username = uri.getQueryParameter("username") ?: return null
            val password = uri.getQueryParameter("password") ?: return null
            val baseServer = "$scheme://$authority"

            // A) Canlı TV kategorilerini çek (opsiyonel: hata verirse bile kanal listesini çekmeye devam et)
            val catMap = HashMap<String, String>()
            try {
                val catsUrl = "$baseServer/player_api.php?username=${Uri.encode(username)}&password=${Uri.encode(password)}&action=get_live_categories"
                val catsJsonText = downloadSmallTextWithRetry(catsUrl, diagnostics)
                if (!catsJsonText.isNullOrBlank() && catsJsonText.trim().startsWith("[")) {
                    val catsArray = JSONArray(catsJsonText.trim())
                    for (i in 0 until catsArray.length()) {
                        val obj = catsArray.optJSONObject(i) ?: continue
                        val id = obj.optString("category_id")
                        val name = obj.optString("category_name")
                        if (id.isNotBlank() && name.isNotBlank()) {
                            catMap[id] = name
                        }
                    }
                }
            } catch (_: Exception) {
            }

            // B) Canlı TV kanallarını çek
            val streamsUrl = "$baseServer/player_api.php?username=${Uri.encode(username)}&password=${Uri.encode(password)}&action=get_live_streams"
            val streamsJsonText = downloadSmallTextWithRetry(streamsUrl, diagnostics) ?: return null
            val trimmedStreams = streamsJsonText.trim()
            if (!trimmedStreams.startsWith("[")) {
                diagnostics.add("API yanıtı dizi değil")
                return null
            }
            val streamsArray = JSONArray(trimmedStreams)
            if (streamsArray.length() == 0) return null

            val result = JSONArray()
            val limit = minOf(streamsArray.length(), 3000)
            for (i in 0 until limit) {
                val item = streamsArray.optJSONObject(i) ?: continue
                val streamIdStr = item.optString("stream_id", "").trim()
                val streamId = streamIdStr.toIntOrNull() ?: item.optInt("stream_id", -1)
                if (streamId <= 0) continue
                val name = item.optString("name", "Kanal $streamId").trim()
                val logo = item.optString("stream_icon", "")
                val catId = item.optString("category_id", "")
                val rawGroup = catMap[catId] ?: "IPTV Genel"

                // Hem HLS (.m3u8) hem de MPEG-TS (.ts) kaynaklarını proxy üzerinden hazırla
                val hlsUrl = "$baseServer/live/$username/$password/$streamId.m3u8"
                val tsUrl = "$baseServer/live/$username/$password/$streamId.ts"
                val directTsUrl = "$baseServer/$username/$password/$streamId"

                val streamsList = JSONArray().apply {
                    put(buildProxyStreamUrl(tsUrl))
                    put(buildProxyStreamUrl(hlsUrl))
                    put(buildProxyStreamUrl(directTsUrl))
                    put(hlsUrl)
                    put(tsUrl)
                }

                val chObj = JSONObject().apply {
                    put("id", "xt_$streamId")
                    put("name", name)
                    put("rawGroup", rawGroup)
                    put("logo", logo)
                    put("streams", streamsList)
                }
                result.put(chObj)
            }
            result
        } catch (e: Exception) {
            diagnostics.add("Xtream API: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun fetchAndParseM3uSingleClean(
        url: String,
        maxChannels: Int,
        diagnostics: MutableList<String>
    ): JSONArray {
        var conn: HttpURLConnection? = null
        try {
            conn = openConnectionFollowingRedirects(url, maxRedirects = 6, userAgent = IPTV_USER_AGENT)
            val code = conn.responseCode
            if (code !in 200..299) {
                diagnostics.add("HTTP $code")
                return JSONArray()
            }
            val baseUrl = try { conn.url.toString() } catch (_: Exception) { "" }
            val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8), 65536)
            val parsed = parseM3uFromReader(reader, baseUrl, maxChannels)
            if (parsed.length() > 0) {
                return parsed
            } else {
                diagnostics.add("Boş M3U yanıtı")
            }
        } catch (e: Exception) {
            diagnostics.add("${e.javaClass.simpleName}: ${e.message?.take(45) ?: ""}")
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
        return JSONArray()
    }

    private fun parseM3uFromReader(reader: BufferedReader, baseUrl: String, maxChannels: Int): JSONArray {
        val result = JSONArray()
        var pendingName = ""
        var pendingGroup = ""
        var pendingLogo = ""
        val groupRegex = Regex("""group-title="([^"]*)"""", RegexOption.IGNORE_CASE)
        val logoRegex = Regex("""tvg-logo="([^"]*)"""", RegexOption.IGNORE_CASE)
        val tvgNameRegex = Regex("""tvg-name="([^"]*)"""", RegexOption.IGNORE_CASE)
        val prefixGroupRegex = Regex("""^([A-Za-z0-9ÇĞİÖŞÜçğıöşü\s]{2,10}):\s+.+$""")

        while (result.length() < maxChannels) {
            val rawLine = reader.readLine() ?: break
            val line = rawLine.removePrefix("\uFEFF").trim()
            if (line.isEmpty()) continue

            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingGroup = groupRegex.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                pendingLogo = logoRegex.find(line)?.groupValues?.getOrNull(1) ?: ""
                val commaIdx = line.lastIndexOf(',')
                val afterComma = if (commaIdx != -1) line.substring(commaIdx + 1).trim() else ""
                val fromTvgName = tvgNameRegex.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                pendingName = afterComma.ifBlank { fromTvgName.ifBlank { "IPTV Kanal" } }
                if (pendingGroup.isBlank()) {
                    val prefixMatch = prefixGroupRegex.find(pendingName)?.groupValues?.getOrNull(1)?.trim()
                    pendingGroup = if (!prefixMatch.isNullOrBlank()) prefixMatch else "IPTV Genel"
                }
            } else if (line.startsWith("#EXTGRP:", ignoreCase = true)) {
                val grp = line.substringAfter(":").trim()
                if (grp.isNotBlank()) pendingGroup = grp
            } else if (!line.startsWith("#")) {
                val resolvedStreamUrl = when {
                    line.startsWith("http://", ignoreCase = true) ||
                        line.startsWith("https://", ignoreCase = true) -> line
                    baseUrl.isNotBlank() && (line.startsWith("/") || line.contains(".ts") || line.contains(".m3u8")) -> {
                        try { URL(URL(baseUrl), line).toString() } catch (_: Exception) { "" }
                    }
                    else -> ""
                }

                if (resolvedStreamUrl.isNotBlank()) {
                    val lowerUrl = resolvedStreamUrl.substringBefore("?").lowercase()
                    val isVodArchive = lowerUrl.endsWith(".mkv") || lowerUrl.endsWith(".avi")
                    if (!isVodArchive) {
                        val fallbackTitle = resolvedStreamUrl.substringBefore("?").substringAfterLast("/").ifBlank {
                            "Kanal ${result.length() + 1}"
                        }
                        val title = pendingName.ifBlank { fallbackTitle }
                        val groupOut = pendingGroup.ifBlank { "IPTV Genel" }
                        val streamsList = JSONArray()
                        streamsList.put(buildProxyStreamUrl(resolvedStreamUrl))
                        if (resolvedStreamUrl.endsWith(".ts", ignoreCase = true)) {
                            val m3u8Variant = resolvedStreamUrl.substring(0, resolvedStreamUrl.length - 3) + ".m3u8"
                            streamsList.put(buildProxyStreamUrl(m3u8Variant))
                        } else if (!lowerUrl.endsWith(".m3u8")) {
                            val m3u8Variant = "$resolvedStreamUrl.m3u8"
                            streamsList.put(buildProxyStreamUrl(m3u8Variant))
                        }
                        streamsList.put(resolvedStreamUrl)

                        val chObj = JSONObject().apply {
                            put("id", "m3u_${result.length()}_${title.hashCode()}")
                            put("name", title)
                            put("rawGroup", groupOut)
                            put("logo", pendingLogo)
                            put("streams", streamsList)
                        }
                        result.put(chObj)
                    }
                }
                pendingName = ""
                pendingGroup = ""
                pendingLogo = ""
            }
        }
        return result
    }

    private fun downloadSmallTextWithRetry(url: String, diagnostics: MutableList<String>): String? {
        for (ua in CANDIDATE_USER_AGENTS) {
            var conn: HttpURLConnection? = null
            try {
                conn = openConnectionFollowingRedirects(url, maxRedirects = 6, userAgent = ua)
                val code = conn.responseCode
                if (code !in 200..299) {
                    diagnostics.add("API HTTP $code")
                    continue
                }
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                if (text.isNotBlank()) return text
            } catch (e: Exception) {
                diagnostics.add("API ${e.javaClass.simpleName}")
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }
        return null
    }

    private fun deliverSuccessToWebView(channelsArray: JSONArray) {
        val payload = JSONObject().apply {
            put("ok", true)
            put("channels", channelsArray)
        }.toString()
        lastPlaylistPayloadJson = payload
        mainHandler.post {
            try {
                webView.evaluateJavascript(
                    "if(window.__onNativeIptvLoaded) window.__onNativeIptvLoaded(window.SenseysIptvBridge ? window.SenseysIptvBridge.consumeLoadedPlaylistJson() : '');",
                    null
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun deliverErrorToWebView(errorMsg: String) {
        val payload = JSONObject().apply {
            put("ok", false)
            put("error", errorMsg)
        }.toString()
        val quoted = JSONObject.quote(payload)
        mainHandler.post {
            try {
                webView.evaluateJavascript("if(window.__onNativeIptvLoaded) window.__onNativeIptvLoaded($quoted);", null)
            } catch (_: Exception) {
            }
        }
    }
}
