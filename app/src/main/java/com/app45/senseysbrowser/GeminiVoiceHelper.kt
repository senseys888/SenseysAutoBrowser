package com.app45.senseysbrowser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Araç içi eller serbest Gemini Yapay Zeka Sesli Sohbet modülü.
 *
 * İki farklı çalışma modunu destekler:
 * 1) Doğrudan Gemini Sesli Sohbet Ekranı (API Anahtarı ile ultra hızlı, çok turlu hafızalı,
 *    büyük araç arayüzlü sesli sohbet)
 * 2) Web Gemini Sesli Köprüsü (API anahtarı gerektirmeden https://gemini.google.com/app üzerinde
 *    tek tuşla sesli soru gönderme ve Gemini'ın cevabını araç hoparlöründen otomatik sesli okuma)
 */
object GeminiVoiceHelper {

    const val GEMINI_WEB_APP_URL = "https://gemini.google.com/app?hl=tr"
    const val GEMINI_API_KEY_PORTAL_URL = "https://aistudio.google.com/apikey"

    private const val PREFS_NAME = "senseys_gemini_voice_prefs"
    private const val KEY_API_KEY = "gemini_api_key"
    private const val KEY_AUTO_LISTEN_LOOP = "gemini_auto_listen_loop"
    private const val KEY_WEB_AUTO_SPEAK = "gemini_web_auto_speak"

    private val MODELS_FALLBACK_ORDER = listOf(
        "gemini-3.8-flash",
        "gemini-flash-latest",
        "gemini-2.5-flash"
    )

    @Volatile
    private var cachedDiscoveredModel: String? = null

    private const val CAR_SYSTEM_PROMPT =
        "Sen Sensey's Auto Browser içindeki araç içi sesli yapay zeka asistanı Gemini'sın. " +
            "Kullanıcı şu anda araç kullanıyor olabilir. Yanıtlarını her zaman doğal, samimi, akıcı ve net Türkçe ile ver. " +
            "Metin doğrudan sesli okunacağı (TTS) için yıldız (*), diyez (#), madde işareti, tablo veya kod bloğu kullanma; " +
            "doğrudan konuşma diliyle 2-4 cümlede öz ve yardımcı şekilde cevapla (kullanıcı özellikle uzun anlatım istemedikçe)."

    data class ChatTurn(
        val role: String, // "user" veya "model"
        val text: String
    )

    data class GeminiReplyResult(
        val success: Boolean,
        val replyText: String,
        val errorMessage: String? = null
    )

    private val conversationHistory = CopyOnWriteArrayList<ChatTurn>()
    private val bgExecutor = Executors.newSingleThreadExecutor()

    fun getApiKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sanitizeApiKey(prefs.getString(KEY_API_KEY, "") ?: "")
    }

    fun setApiKey(context: Context, apiKey: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_API_KEY, sanitizeApiKey(apiKey))
            .apply()
    }

    private fun sanitizeApiKey(raw: String): String {
        return raw
            .trim()
            .removePrefix("Bearer ")
            .removePrefix("bearer ")
            .replace(Regex("\\s+"), "")
            .trim('"', '\'')
    }

    fun hasApiKey(context: Context): Boolean {
        return getApiKey(context).isNotEmpty()
    }

    fun isAutoListenLoopEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTO_LISTEN_LOOP, false)
    }

    fun setAutoListenLoopEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_LISTEN_LOOP, enabled)
            .apply()
    }

    fun isWebAutoSpeakEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_WEB_AUTO_SPEAK, true)
    }

    fun setWebAutoSpeakEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WEB_AUTO_SPEAK, enabled)
            .apply()
    }

    fun clearHistory() {
        conversationHistory.clear()
    }

    fun getHistoryJsonArray(): JSONArray {
        val arr = JSONArray()
        for (turn in conversationHistory) {
            arr.put(
                JSONObject().apply {
                    put("role", turn.role)
                    put("text", turn.text)
                }
            )
        }
        return arr
    }

    fun cleanTextForSpeech(raw: String): String {
        return raw
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("[*_#`~>|]"), " ")
            .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Kullanıcının söylediği mesajı çok turlu geçmişle birlikte Gemini API'ye gönderir.
     */
    fun askGeminiAsync(
        context: Context,
        userMessage: String,
        onResult: (GeminiReplyResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        val cleanPrompt = userMessage.trim()
        if (cleanPrompt.isEmpty()) {
            onResult(GeminiReplyResult(false, "", "Boş mesaj gönderilemez."))
            return
        }

        val apiKey = getApiKey(appCtx)
        if (apiKey.isEmpty()) {
            onResult(
                GeminiReplyResult(
                    false,
                    "",
                    "Gemini API anahtarı henüz girilmemiş. Ücretsiz API anahtarı girebilir veya 'Web Gemini Sesli Modu'nu kullanabilirsiniz."
                )
            )
            return
        }

        bgExecutor.execute {
            try {
                conversationHistory.add(ChatTurn("user", cleanPrompt))
                // Son 12 mesajı tut
                while (conversationHistory.size > 12) {
                    conversationHistory.removeAt(0)
                }

                val candidateModels = linkedSetOf<String>()
                cachedDiscoveredModel?.takeIf { it.isNotBlank() }?.let { candidateModels.add(it) }
                candidateModels.addAll(MODELS_FALLBACK_ORDER)

                var lastError = "Bağlantı kurulamadı."
                var shouldTryModelDiscovery = false

                for (modelName in candidateModels) {
                    val res = callGenerateContent(modelName, apiKey, conversationHistory)
                    if (res.success && res.replyText.isNotBlank()) {
                        val spokenClean = cleanTextForSpeech(res.replyText)
                        conversationHistory.add(ChatTurn("model", spokenClean))
                        onResult(GeminiReplyResult(true, spokenClean, null))
                        return@execute
                    } else if (!res.errorMessage.isNullOrBlank()) {
                        lastError = res.errorMessage
                        // API anahtarı veya yetki geçersizse diğer modelleri denemeye gerek yok
                        if (lastError.contains("API key", ignoreCase = true) ||
                            lastError.contains("API_KEY", ignoreCase = true) ||
                            lastError.contains("401") ||
                            lastError.contains("403") ||
                            lastError.contains("permission", ignoreCase = true)
                        ) {
                            shouldTryModelDiscovery = false
                            break
                        }
                        if (lastError.contains("no longer available", ignoreCase = true) ||
                            lastError.contains("not found", ignoreCase = true) ||
                            lastError.contains("404")
                        ) {
                            shouldTryModelDiscovery = true
                        }
                    }
                }

                // Tüm sabit modeller emekli olduysa aktif Flash modelini API'den otomatik keşfet
                if (shouldTryModelDiscovery) {
                    val discovered = discoverAvailableFlashModel(apiKey)
                    if (!discovered.isNullOrBlank() && discovered !in candidateModels) {
                        cachedDiscoveredModel = discovered
                        val res = callGenerateContent(discovered, apiKey, conversationHistory)
                        if (res.success && res.replyText.isNotBlank()) {
                            val spokenClean = cleanTextForSpeech(res.replyText)
                            conversationHistory.add(ChatTurn("model", spokenClean))
                            onResult(GeminiReplyResult(true, spokenClean, null))
                            return@execute
                        } else if (!res.errorMessage.isNullOrBlank()) {
                            lastError = res.errorMessage
                        }
                    }
                }

                // Başarısız olduysa son eklenen user mesajını geri al
                if (conversationHistory.isNotEmpty() && conversationHistory.last().role == "user") {
                    conversationHistory.removeAt(conversationHistory.size - 1)
                }
                onResult(GeminiReplyResult(false, "", lastError))
            } catch (t: Throwable) {
                if (conversationHistory.isNotEmpty() && conversationHistory.last().role == "user") {
                    conversationHistory.removeAt(conversationHistory.size - 1)
                }
                onResult(GeminiReplyResult(false, "", "Beklenmeyen hata: ${t.message ?: "İşlem tamamlanamadı"}"))
            }
        }
    }

    private fun discoverAvailableFlashModel(apiKey: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("https://generativelanguage.googleapis.com/v1beta/models").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 8000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("x-goog-api-key", apiKey)
            }
            if (conn.responseCode !in 200..299) return null
            val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val models = JSONObject(raw).optJSONArray("models") ?: return null

            val flashCandidates = mutableListOf<String>()
            for (i in 0 until models.length()) {
                val m = models.optJSONObject(i) ?: continue
                val name = m.optString("name", "").removePrefix("models/").trim()
                if (name.isEmpty()) continue
                val low = name.lowercase()
                if (!low.contains("flash")) continue
                if (low.contains("tts") || low.contains("image") || low.contains("embedding") || low.contains("2.0") || low.contains("1.5")) {
                    continue
                }
                val methods = m.optJSONArray("supportedGenerationMethods")
                var supportsGenerate = false
                if (methods != null) {
                    for (j in 0 until methods.length()) {
                        if (methods.optString(j) == "generateContent") {
                            supportsGenerate = true
                            break
                        }
                    }
                }
                if (supportsGenerate) {
                    flashCandidates.add(name)
                }
            }
            flashCandidates.sortDescending()
            flashCandidates.firstOrNull()
        } catch (_: Exception) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun callGenerateContent(
        modelName: String,
        apiKey: String,
        history: List<ChatTurn>
    ): GeminiReplyResult {
        val cleanModel = modelName.removePrefix("models/").trim()
        val firstAttempt = callGenerateContentOnce(cleanModel, apiKey, history, includeThinkingConfig = true)
        if (!firstAttempt.success &&
            firstAttempt.errorMessage != null &&
            (firstAttempt.errorMessage.contains("thinking", ignoreCase = true) ||
                firstAttempt.errorMessage.contains("Unknown name", ignoreCase = true))
        ) {
            return callGenerateContentOnce(cleanModel, apiKey, history, includeThinkingConfig = false)
        }
        return firstAttempt
    }

    private fun callGenerateContentOnce(
        cleanModel: String,
        apiKey: String,
        history: List<ChatTurn>,
        includeThinkingConfig: Boolean
    ): GeminiReplyResult {
        var conn: HttpURLConnection? = null
        return try {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent"
            val contentsArr = JSONArray()
            for (turn in history) {
                contentsArr.put(
                    JSONObject().apply {
                        put("role", if (turn.role == "model") "model" else "user")
                        put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", turn.text))
                        )
                    }
                )
            }

            val genConfig = JSONObject().apply {
                put("temperature", 0.7)
                put("maxOutputTokens", 2048)
                if (includeThinkingConfig) {
                    when {
                        cleanModel.startsWith("gemini-3") -> {
                            put("thinkingConfig", JSONObject().put("thinkingLevel", "LOW"))
                        }
                        cleanModel.startsWith("gemini-2.5") -> {
                            put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                        }
                    }
                }
            }

            val payload = JSONObject().apply {
                put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", CAR_SYSTEM_PROMPT))
                    )
                )
                put("contents", contentsArr)
                put("generationConfig", genConfig)
            }

            val bodyBytes = payload.toString().toByteArray(Charsets.UTF_8)
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 7000
                readTimeout = 14000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("x-goog-api-key", apiKey)
            }
            conn.outputStream.use { it.write(bodyBytes) }

            val code = conn.responseCode
            val responseText = if (code in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            }

            if (code in 200..299) {
                val root = JSONObject(responseText)
                val candidates = root.optJSONArray("candidates")
                val first = candidates?.optJSONObject(0)
                val parts = first?.optJSONObject("content")?.optJSONArray("parts")
                val sb = StringBuilder()
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val partObj = parts.optJSONObject(i) ?: continue
                        if (partObj.optBoolean("thought", false)) continue
                        val t = partObj.optString("text").orEmpty()
                        if (t.isNotEmpty()) sb.append(t)
                    }
                }
                val finalReply = sb.toString().trim()
                if (finalReply.isNotEmpty()) {
                    GeminiReplyResult(true, finalReply, null)
                } else {
                    GeminiReplyResult(false, "", "Gemini boş yanıt döndürdü.")
                }
            } else {
                val apiErr = try {
                    JSONObject(responseText).optJSONObject("error")?.optString("message")
                } catch (_: Exception) {
                    null
                }
                GeminiReplyResult(false, "", apiErr ?: "HTTP $code hatası")
            }
        } catch (e: Exception) {
            GeminiReplyResult(false, "", "Ağ hatası: ${e.message ?: "Bağlantı kurulamadı"}")
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    /**
     * https://gemini.google.com sayfasına enjekte edilen araç içi yüzer "🎙️ Konuş" ve
     * "🔊 Yanıtı Sesli Oku" kontrol çubuğu betiği. API anahtarı olmadan doğrudan Google hesabıyla
     * sesli Gemini deneyimi sunar.
     */
    fun buildWebGeminiOverlayScript(autoSpeakInitial: Boolean): String {
        return """
            (function() {
                if (window.__senseysGeminiWebOverlayInstalled) return;
                window.__senseysGeminiWebOverlayInstalled = true;
                window.__senseysGeminiWebAutoSpeak = $autoSpeakInitial;
                window.__senseysLastSpokenResponseText = '';
                window.__senseysBaselineCount = document.querySelectorAll('model-response, .model-response-text, message-content').length;

                var style = document.createElement('style');
                style.textContent =
                    '#__senseys_gemini_bar { ' +
                    '  position: fixed; bottom: 84px; right: 16px; z-index: 2147483640; ' +
                    '  display: flex; align-items: center; gap: 8px; ' +
                    '  background: linear-gradient(135deg, rgba(26,35,126,0.95), rgba(74,20,140,0.95)); ' +
                    '  border: 1.5px solid rgba(128,216,255,0.6); border-radius: 999px; ' +
                    '  padding: 7px 10px; box-shadow: 0 10px 28px rgba(0,0,0,0.55); ' +
                    '  font-family: -apple-system, BlinkMacSystemFont, Roboto, sans-serif; ' +
                    '} ' +
                    '#__senseys_gemini_bar button { ' +
                    '  border: none; border-radius: 999px; padding: 10px 15px; ' +
                    '  font-size: 13.5px; font-weight: 800; color: #fff; cursor: pointer; ' +
                    '  display: inline-flex; align-items: center; gap: 6px; ' +
                    '} ' +
                    '#__senseys_gem_talk_btn { background: linear-gradient(135deg, #00b0ff, #651fff); } ' +
                    '#__senseys_gem_talk_btn.listening { background: linear-gradient(135deg, #ff1744, #b71c1c); } ' +
                    '#__senseys_gem_tts_btn { background: rgba(255,255,255,0.14); font-size: 12px !important; padding: 9px 12px !important; }';
                (document.head || document.documentElement).appendChild(style);

                var bar = document.createElement('div');
                bar.id = '__senseys_gemini_bar';
                bar.innerHTML =
                    '<button type="button" id="__senseys_gem_talk_btn">✨ 🎙️ Konuş</button>' +
                    '<button type="button" id="__senseys_gem_tts_btn">' + (window.__senseysGeminiWebAutoSpeak ? '🔊 Sesli: AÇIK' : '🔇 Sesli: KAPALI') + '</button>';
                (document.body || document.documentElement).appendChild(bar);

                document.getElementById('__senseys_gem_talk_btn').addEventListener('click', function(e) {
                    e.preventDefault();
                    e.stopPropagation();
                    if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.stopSpeaking === 'function') {
                        window.SenseysGeminiBridge.stopSpeaking();
                    }
                    if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.startVoiceSearch === 'function') {
                        window.SenseysMediaBridge.startVoiceSearch('gemini_web');
                    }
                });

                document.getElementById('__senseys_gem_tts_btn').addEventListener('click', function(e) {
                    e.preventDefault();
                    e.stopPropagation();
                    window.__senseysGeminiWebAutoSpeak = !window.__senseysGeminiWebAutoSpeak;
                    this.textContent = window.__senseysGeminiWebAutoSpeak ? '🔊 Sesli: AÇIK' : '🔇 Sesli: KAPALI';
                    if (window.SenseysGeminiBridge) {
                        window.SenseysGeminiBridge.setWebAutoSpeak(window.__senseysGeminiWebAutoSpeak);
                        if (!window.__senseysGeminiWebAutoSpeak) {
                            window.SenseysGeminiBridge.stopSpeaking();
                        }
                    }
                });

                window.__updateWebGeminiMicState = function(listening) {
                    var btn = document.getElementById('__senseys_gem_talk_btn');
                    if (!btn) return;
                    btn.classList.toggle('listening', !!listening);
                    btn.textContent = listening ? '🔴 Dinleniyor...' : '✨ 🎙️ Konuş';
                };

                window.__onWebGeminiVoicePrompt = function(spokenText) {
                    if (!spokenText) return;
                    window.__senseysAwaitingNewReply = true;
                    var editor = document.querySelector('rich-textarea .ql-editor, div.ql-editor[contenteditable="true"], div[role="textbox"][contenteditable="true"], textarea');
                    if (editor) {
                        try { editor.focus(); } catch (e) {}
                        if (editor.tagName === 'TEXTAREA' || editor.tagName === 'INPUT') {
                            editor.value = spokenText;
                            editor.dispatchEvent(new InputEvent('input', { bubbles: true, data: spokenText, inputType: 'insertText' }));
                        } else {
                            try {
                                document.execCommand('selectAll', false, null);
                                document.execCommand('insertText', false, spokenText);
                            } catch (e) {
                                editor.textContent = spokenText;
                            }
                            editor.dispatchEvent(new InputEvent('input', { bubbles: true, data: spokenText, inputType: 'insertText' }));
                        }
                        setTimeout(function() {
                            var sendBtn = document.querySelector(
                                'button.send-button, .send-button-container button, ' +
                                'button[aria-label*="Gönder"], button[aria-label*="gönder"], ' +
                                'button[aria-label*="Send"], button[aria-label*="send"]'
                            );
                            if (sendBtn && !sendBtn.disabled) {
                                sendBtn.click();
                            } else {
                                var ev = new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true });
                                editor.dispatchEvent(ev);
                            }
                        }, 220);
                    }
                };

                // Gemini'ın ürettiği son yanıt tamamlandığında yakala ve sesli oku
                var stableSnapshot = '';
                var stableTicks = 0;
                setInterval(function() {
                    if (!window.__senseysGeminiWebAutoSpeak || !window.__senseysAwaitingNewReply) return;
                    var nodes = document.querySelectorAll('model-response message-content, model-response .markdown, .model-response-text');
                    if (!nodes || nodes.length === 0) return;
                    var lastNode = nodes[nodes.length - 1];
                    var txt = (lastNode.innerText || lastNode.textContent || '').trim();
                    if (!txt || txt.length < 2) return;

                    var stopGeneratingBtn = document.querySelector('button[aria-label*="Stop"], button[aria-label*="Durdur"], .stop-icon');
                    var isStillGenerating = !!(stopGeneratingBtn && stopGeneratingBtn.offsetParent !== null);

                    if (txt === stableSnapshot && !isStillGenerating) {
                        stableTicks++;
                        if (stableTicks >= 2 && txt !== window.__senseysLastSpokenResponseText) {
                            window.__senseysLastSpokenResponseText = txt;
                            window.__senseysAwaitingNewReply = false;
                            stableTicks = 0;
                            if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.speakWebReply === 'function') {
                                window.SenseysGeminiBridge.speakWebReply(txt);
                            }
                        }
                    } else {
                        stableSnapshot = txt;
                        stableTicks = 0;
                    }
                }, 650);
            })();
        """.trimIndent()
    }

    /**
     * Araç ekranı için özel tasarlanmış büyük dokunmatik "✨ Gemini Sesli Yapay Zeka" arayüzü.
     */
    fun buildGeminiHubHtml(context: Context): String {
        val stateJson = JSONObject().apply {
            put("hasApiKey", hasApiKey(context))
            put("maskedKey", maskApiKey(getApiKey(context)))
            put("autoLoop", isAutoListenLoopEnabled(context))
            put("history", getHistoryJsonArray())
        }.toString().replace("</", "<\\/")

        return """
            <!DOCTYPE html>
            <html lang="tr">
            <head>
                <meta charset="UTF-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                <title>Gemini Sesli Yapay Zeka</title>
                <style>
                    * {
                        box-sizing: border-box;
                        margin: 0;
                        padding: 0;
                        user-select: none;
                        -webkit-user-select: none;
                        -webkit-tap-highlight-color: transparent;
                    }
                    input, textarea {
                        user-select: text !important;
                        -webkit-user-select: text !important;
                    }
                    html {
                        width: 100%;
                        min-height: 100%;
                        overflow-x: hidden;
                        overflow-y: auto;
                        -webkit-overflow-scrolling: touch;
                    }
                    body {
                        width: 100%;
                        min-height: 100%;
                        background: radial-gradient(circle at top, #1a1b4b 0%, #0b0e17 75%);
                        color: #f8fafc;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                        overflow-x: hidden;
                        touch-action: pan-y;
                    }
                    ::-webkit-scrollbar {
                        width: 8px;
                    }
                    ::-webkit-scrollbar-thumb {
                        background: rgba(128, 216, 255, 0.38);
                        border-radius: 999px;
                    }
                    .shell {
                        width: 100%;
                        min-height: 100vh;
                        height: auto;
                        max-width: 1020px;
                        margin: 0 auto;
                        padding: 12px 46px 28px 14px;
                        display: flex;
                        flex-direction: column;
                        gap: 10px;
                    }
                    .side-scroll-controls {
                        position: fixed;
                        right: 6px;
                        top: 50%;
                        transform: translateY(-50%);
                        z-index: 9999;
                        display: flex;
                        flex-direction: column;
                        gap: 8px;
                    }
                    .side-scroll-btn {
                        width: 34px;
                        height: 44px;
                        border-radius: 10px;
                        border: 1px solid rgba(128, 216, 255, 0.45);
                        background: rgba(15, 23, 42, 0.88);
                        color: #80d8ff;
                        font-size: 16px;
                        font-weight: 800;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        cursor: pointer;
                        box-shadow: 0 4px 12px rgba(0, 0, 0, 0.45);
                    }
                    .side-scroll-btn:active {
                        transform: scale(0.93);
                        background: rgba(0, 176, 255, 0.32);
                    }
                    .header {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 10px;
                        flex-wrap: wrap;
                        background: rgba(255, 255, 255, 0.05);
                        border: 1px solid rgba(129, 140, 248, 0.28);
                        border-radius: 16px;
                        padding: 10px 14px;
                        flex-shrink: 0;
                    }
                    .brand {
                        display: flex;
                        align-items: center;
                        gap: 10px;
                    }
                    .brand-icon {
                        width: 38px;
                        height: 38px;
                        border-radius: 12px;
                        background: linear-gradient(135deg, #00e5ff 0%, #7c4dff 55%, #f50057 100%);
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-size: 20px;
                    }
                    .brand-title {
                        font-size: 17px;
                        font-weight: 800;
                        color: #ffffff;
                    }
                    .brand-sub {
                        font-size: 11.5px;
                        color: #a5b4fc;
                    }
                    .hdr-btns {
                        display: flex;
                        align-items: center;
                        gap: 7px;
                        flex-wrap: wrap;
                    }
                    .pill-btn {
                        padding: 8px 12px;
                        border-radius: 11px;
                        background: rgba(255, 255, 255, 0.08);
                        border: 1px solid rgba(255, 255, 255, 0.15);
                        color: #ffffff;
                        font-size: 12px;
                        font-weight: 700;
                        cursor: pointer;
                        text-decoration: none;
                        display: inline-flex;
                        align-items: center;
                        gap: 5px;
                    }
                    .pill-btn.active {
                        background: rgba(0, 200, 83, 0.22);
                        border-color: #69f0ae;
                        color: #69f0ae;
                    }
                    .pill-web {
                        background: linear-gradient(135deg, #1e40af, #4c1d95);
                        border-color: rgba(147, 197, 253, 0.45);
                    }
                    .main-stage {
                        flex: 1;
                        min-height: 0;
                        display: grid;
                        grid-template-columns: 270px 1fr;
                        gap: 12px;
                    }
                    .orb-panel {
                        background: rgba(17, 24, 39, 0.85);
                        border: 1px solid rgba(255, 255, 255, 0.1);
                        border-radius: 18px;
                        padding: 16px 12px;
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        justify-content: center;
                        gap: 14px;
                        text-align: center;
                    }
                    .orb-btn {
                        width: 128px;
                        height: 128px;
                        border-radius: 50%;
                        border: 3px solid rgba(128, 216, 255, 0.65);
                        background: radial-gradient(circle at 30% 30%, #00e5ff 0%, #5e35b1 60%, #311b92 100%);
                        box-shadow: 0 0 34px rgba(0, 229, 255, 0.35);
                        color: #ffffff;
                        font-size: 42px;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        cursor: pointer;
                        transition: transform 0.15s ease, box-shadow 0.2s ease;
                    }
                    .orb-btn:active {
                        transform: scale(0.94);
                    }
                    .orb-btn.listening {
                        background: radial-gradient(circle at 30% 30%, #ff5252 0%, #d50000 70%, #7f0000 100%);
                        border-color: #ff8a80;
                        box-shadow: 0 0 42px rgba(255, 23, 68, 0.65);
                        animation: pulseOrb 1.1s infinite alternate;
                    }
                    .orb-btn.thinking {
                        background: radial-gradient(circle at 30% 30%, #ffd54f 0%, #ff6f00 75%);
                        border-color: #ffe082;
                    }
                    @keyframes pulseOrb {
                        from { transform: scale(1.0); }
                        to { transform: scale(1.07); }
                    }
                    .orb-status {
                        font-size: 14.5px;
                        font-weight: 800;
                        color: #e0f2fe;
                    }
                    .orb-hint {
                        font-size: 11.5px;
                        color: #94a3b8;
                        line-height: 1.35;
                    }
                    .chat-panel {
                        background: rgba(17, 24, 39, 0.85);
                        border: 1px solid rgba(255, 255, 255, 0.1);
                        border-radius: 18px;
                        padding: 12px;
                        display: flex;
                        flex-direction: column;
                        gap: 10px;
                        min-height: 0;
                    }
                    .messages-scroll {
                        flex: 1;
                        min-height: 190px;
                        max-height: 54vh;
                        overflow-y: auto;
                        -webkit-overflow-scrolling: touch;
                        touch-action: pan-y;
                        display: flex;
                        flex-direction: column;
                        gap: 10px;
                        padding-right: 4px;
                    }
                    .msg-bubble {
                        max-width: 90%;
                        padding: 12px 15px;
                        border-radius: 15px;
                        font-size: 15px;
                        line-height: 1.45;
                        font-weight: 600;
                    }
                    .msg-user {
                        align-self: flex-end;
                        background: linear-gradient(135deg, #2563eb, #1d4ed8);
                        color: #ffffff;
                        border-bottom-right-radius: 4px;
                    }
                    .msg-model {
                        align-self: flex-start;
                        background: rgba(255, 255, 255, 0.08);
                        border: 1px solid rgba(129, 140, 248, 0.3);
                        color: #f1f5f9;
                        border-bottom-left-radius: 4px;
                    }
                    .empty-guide {
                        margin: auto;
                        text-align: center;
                        max-width: 460px;
                        display: flex;
                        flex-direction: column;
                        gap: 10px;
                        color: #cbd5e1;
                    }
                    .ask-bar {
                        display: flex;
                        gap: 8px;
                        align-items: center;
                        flex-shrink: 0;
                    }
                    .ask-input {
                        flex: 1;
                        padding: 11px 14px;
                        border-radius: 12px;
                        border: 1px solid rgba(255, 255, 255, 0.18);
                        background: #0f1422;
                        color: #ffffff;
                        font-size: 14.5px;
                        outline: none;
                    }
                    .key-modal {
                        display: none;
                        background: rgba(15, 23, 42, 0.97);
                        border: 1px solid rgba(0, 229, 255, 0.45);
                        border-radius: 16px;
                        padding: 14px;
                        flex-direction: column;
                        gap: 10px;
                        flex-shrink: 0;
                    }
                    .key-modal.open {
                        display: flex;
                    }
                    @media (max-width: 760px), (max-height: 540px) {
                        .main-stage { grid-template-columns: 1fr; }
                        .orb-panel { padding: 12px 10px; gap: 10px; }
                        .orb-btn { width: 96px; height: 96px; font-size: 32px; }
                        .messages-scroll { max-height: none; min-height: 160px; overflow-y: visible; }
                    }
                </style>
            </head>
            <body>
                <div class="shell">
                    <div class="header">
                        <div class="brand">
                            <div class="brand-icon">✨</div>
                            <div>
                                <div class="brand-title">Gemini Sesli Yapay Zeka</div>
                                <div id="keyStatusSub" class="brand-sub">Dokunun, sorunuzu sorun, araç hoparlöründen dinleyin</div>
                            </div>
                        </div>
                        <div class="hdr-btns">
                            <button type="button" id="btnAutoLoop" class="pill-btn" onclick="toggleAutoLoop()">🔄 Otomatik Dinle</button>
                            <a class="pill-btn pill-web" href="$GEMINI_WEB_APP_URL">🌐 Web Gemini</a>
                            <button type="button" class="pill-btn" onclick="toggleKeyPanel()">🔑 API Anahtarı</button>
                            <button type="button" class="pill-btn" onclick="clearChat()">🗑️ Temizle</button>
                            <a class="pill-btn" href="senseys://home">🏠 Ana Ekran</a>
                        </div>
                    </div>

                    <!-- API ANAHTARI KURULUM PANELİ -->
                    <div id="keyPanel" class="key-modal">
                        <div style="font-size:13px; font-weight:800; color:#80d8ff;">
                            🔑 Ücretsiz Google Gemini API Anahtarı (Ultra Hızlı Doğrudan Sesli Sohbet İçin)
                        </div>
                        <div style="font-size:12px; color:#cbd5e1; line-height:1.4;">
                            API anahtarınız varsa yapıştırıp kaydedin. Anahtarınız yoksa üstteki <strong>"🌐 Web Gemini"</strong> butonuyla anahtarsız olarak Google hesabınız üzerinden de sesli konuşabilirsiniz!
                        </div>
                        <div style="display:flex; gap:8px; flex-wrap:wrap;">
                            <input id="apiKeyInput" type="password" class="ask-input" placeholder="AQ.... veya AIzaSy... ile başlayan Gemini API anahtarınız" />
                            <button type="button" class="pill-btn" style="background:#00c853; border-color:#69f0ae;" onclick="saveKey()">💾 Kaydet</button>
                            <a class="pill-btn" href="$GEMINI_API_KEY_PORTAL_URL">🔗 Ücretsiz Anahtar Al</a>
                        </div>
                    </div>

                    <div class="main-stage">
                        <div class="orb-panel">
                            <button type="button" id="orbButton" class="orb-btn" onclick="onOrbPressed()">🎙️</button>
                            <div id="orbStatusText" class="orb-status">Konuşmak için dokunun</div>
                            <div class="orb-hint">
                                Örn: "Bana kısa bir fıkra anlat", "Yorgunluğu ne açar?", "Kapadokya hakkında bilgi ver"
                            </div>
                            <button type="button" class="pill-btn" onclick="stopTtsNow()">⏹ Sesi Durdur</button>
                        </div>

                        <div class="chat-panel">
                            <div id="messagesList" class="messages-scroll"></div>
                            <div class="ask-bar">
                                <input id="manualPromptInput" type="text" class="ask-input" placeholder="Yazarak da sorabilirsiniz..." />
                                <button type="button" class="pill-btn" onclick="openKb()">⌨️</button>
                                <button type="button" class="pill-btn" style="background:#651fff; border-color:#b388ff; padding:11px 16px;" onclick="sendTypedPrompt()">Gönder ➤</button>
                            </div>
                        </div>
                    </div>
                </div>

                <!-- Yan Ekran / Araç Ekranı İçin Hızlı Kaydırma Butonları -->
                <div class="side-scroll-controls">
                    <button type="button" class="side-scroll-btn" onclick="scrollAiPage(-220)" title="Yukarı Kaydır">▲</button>
                    <button type="button" class="side-scroll-btn" onclick="scrollAiPage(220)" title="Aşağı Kaydır">▼</button>
                </div>

                <script>
                    var state = $stateJson;
                    var uiMode = 'idle'; // idle | listening | thinking
                    var thinkingWatchdog = null;

                    function scrollAiPage(delta) {
                        var msgList = document.getElementById('messagesList');
                        if (msgList && msgList.scrollHeight > msgList.clientHeight + 8 && window.innerWidth > 760 && window.innerHeight > 540) {
                            msgList.scrollBy({ top: delta, behavior: 'smooth' });
                        }
                        window.scrollBy({ top: delta, behavior: 'smooth' });
                    }

                    function renderAll() {
                        var sub = document.getElementById('keyStatusSub');
                        if (state.hasApiKey) {
                            sub.textContent = '✅ Doğrudan Gemini Sesli Sohbet Hazır (' + state.maskedKey + ')';
                        } else {
                            sub.textContent = '💡 API anahtarı girerek burada veya "🌐 Web Gemini" ile anahtarsız konuşabilirsiniz';
                        }

                        var loopBtn = document.getElementById('btnAutoLoop');
                        loopBtn.classList.toggle('active', !!state.autoLoop);
                        loopBtn.textContent = state.autoLoop ? '🔄 Otomatik Dinle: AÇIK' : '🔄 Otomatik Dinle: KAPALI';

                        var listEl = document.getElementById('messagesList');
                        if (!state.history || state.history.length === 0) {
                            var extraBtn = !state.hasApiKey
                                ? '<div style="margin-top:8px; display:flex; gap:8px; justify-content:center; flex-wrap:wrap;">' +
                                  '<a class="pill-btn pill-web" style="padding:11px 16px; font-size:13px;" href="$GEMINI_WEB_APP_URL">🌐 Anahtarsız Web Gemini Sesli Modunu Aç</a>' +
                                  '<button type="button" class="pill-btn" style="padding:11px 16px; font-size:13px;" onclick="toggleKeyPanel()">🔑 API Anahtarı Gir</button>' +
                                  '</div>'
                                : '';
                            listEl.innerHTML =
                                '<div class="empty-guide">' +
                                '<div style="font-size:28px;">✨</div>' +
                                '<div style="font-size:15px; font-weight:800; color:#fff;">Merhaba! Ben Araç İçi Gemini Sesli Asistanınız.</div>' +
                                '<div style="font-size:12.5px;">Soldaki mikrofon küresine dokunup istediğiniz her konuda benimle sesli sohbet edebilirsiniz.</div>' +
                                extraBtn +
                                '</div>';
                        } else {
                            var html = '';
                            for (var i = 0; i < state.history.length; i++) {
                                var item = state.history[i];
                                var cls = item.role === 'user' ? 'msg-bubble msg-user' : 'msg-bubble msg-model';
                                var prefix = item.role === 'user' ? '🗣️ Siz: ' : '✨ Gemini: ';
                                html += '<div class="' + cls + '">' + escapeHtml(prefix + item.text) + '</div>';
                            }
                            listEl.innerHTML = html;
                            listEl.scrollTop = listEl.scrollHeight;
                        }
                    }

                    function escapeHtml(s) {
                        return String(s || '')
                            .replace(/&/g, '&amp;')
                            .replace(/</g, '&lt;')
                            .replace(/>/g, '&gt;');
                    }

                    function setOrbUi(mode, statusMsg) {
                        uiMode = mode;
                        var orb = document.getElementById('orbButton');
                        var st = document.getElementById('orbStatusText');
                        orb.className = 'orb-btn' + (mode === 'listening' ? ' listening' : (mode === 'thinking' ? ' thinking' : ''));
                        orb.textContent = mode === 'listening' ? '🔴' : (mode === 'thinking' ? '⏳' : '🎙️');
                        if (statusMsg) st.textContent = statusMsg;
                    }

                    function onOrbPressed() {
                        if (!state.hasApiKey) {
                            document.getElementById('keyPanel').classList.add('open');
                            setOrbUi('idle', 'Önce API anahtarı girin veya üstten Web Gemini açın');
                            return;
                        }
                        if (window.SenseysGeminiBridge) {
                            window.SenseysGeminiBridge.stopSpeaking();
                        }
                        if (window.SenseysMediaBridge) {
                            window.SenseysMediaBridge.startVoiceSearch('gemini_native');
                        }
                    }

                    window.__updateGeminiNativeMicState = function(listening) {
                        if (listening) {
                            setOrbUi('listening', 'Dinleniyor... Lütfen konuşun');
                        } else if (uiMode === 'listening') {
                            setOrbUi('idle', 'Konuşmak için dokunun');
                        }
                    };

                    window.__onGeminiVoiceSpoken = function(spokenText) {
                        if (!spokenText) return;
                        submitQuestion(spokenText);
                    };

                    function sendTypedPrompt() {
                        var inp = document.getElementById('manualPromptInput');
                        var val = (inp.value || '').trim();
                        if (!val) return;
                        if (!state.hasApiKey) {
                            document.getElementById('keyPanel').classList.add('open');
                            return;
                        }
                        inp.value = '';
                        submitQuestion(val);
                    }

                    function submitQuestion(text) {
                        state.history = state.history || [];
                        state.history.push({ role: 'user', text: text });
                        renderAll();
                        setOrbUi('thinking', 'Gemini düşünüyor...');
                        if (thinkingWatchdog) clearTimeout(thinkingWatchdog);
                        thinkingWatchdog = setTimeout(function() {
                            if (uiMode === 'thinking') {
                                setOrbUi('idle', 'Yanıt gecikti — tekrar dokunabilirsiniz');
                            }
                        }, 26000);
                        if (window.SenseysGeminiBridge) {
                            window.SenseysGeminiBridge.askQuestion(text);
                        }
                    }

                    window.__onGeminiAnswerReady = function(payloadJson) {
                        if (thinkingWatchdog) {
                            clearTimeout(thinkingWatchdog);
                            thinkingWatchdog = null;
                        }
                        try {
                            var res = typeof payloadJson === 'string' ? JSON.parse(payloadJson) : payloadJson;
                            if (res.history) state.history = res.history;
                            if (!res.success && res.error) {
                                state.history.push({ role: 'model', text: '⚠️ ' + res.error });
                            }
                            renderAll();
                            setOrbUi('idle', res.success ? '🔊 Gemini yanıtlıyor...' : 'Tekrar denemek için dokunun');
                            setTimeout(function() {
                                window.scrollTo({ top: document.body.scrollHeight, behavior: 'smooth' });
                            }, 80);
                        } catch (e) {
                            setOrbUi('idle', 'Konuşmak için dokunun');
                        }
                    };

                    function toggleAutoLoop() {
                        state.autoLoop = !state.autoLoop;
                        if (window.SenseysGeminiBridge) {
                            window.SenseysGeminiBridge.setAutoListenLoop(state.autoLoop);
                        }
                        renderAll();
                    }

                    function toggleKeyPanel() {
                        document.getElementById('keyPanel').classList.toggle('open');
                    }

                    function saveKey() {
                        var k = (document.getElementById('apiKeyInput').value || '').trim();
                        if (window.SenseysGeminiBridge) {
                            var updated = JSON.parse(window.SenseysGeminiBridge.saveApiKey(k));
                            state.hasApiKey = updated.hasApiKey;
                            state.maskedKey = updated.maskedKey;
                        }
                        document.getElementById('keyPanel').classList.remove('open');
                        renderAll();
                        try { window.scrollTo({ top: 0, behavior: 'smooth' }); } catch (e) { window.scrollTo(0, 0); }
                    }

                    function clearChat() {
                        state.history = [];
                        if (window.SenseysGeminiBridge) {
                            window.SenseysGeminiBridge.clearConversation();
                        }
                        renderAll();
                        setOrbUi('idle', 'Sohbet temizlendi');
                    }

                    function stopTtsNow() {
                        if (window.SenseysGeminiBridge) {
                            window.SenseysGeminiBridge.stopSpeaking();
                        }
                        setOrbUi('idle', 'Konuşmak için dokunun');
                    }

                    function openKb() {
                        var inp = document.getElementById('manualPromptInput');
                        try { inp.focus(); } catch (e) {}
                        window.__senseysLastInput = inp;
                        if (window.SenseysGeminiBridge) {
                            window.SenseysGeminiBridge.openInAppKeyboard();
                        }
                    }

                    document.getElementById('manualPromptInput').addEventListener('keydown', function(e) {
                        if (e.key === 'Enter') {
                            e.preventDefault();
                            sendTypedPrompt();
                        }
                    });

                    renderAll();
                </script>
            </body>
            </html>
        """.trimIndent()
    }

    fun maskApiKey(key: String): String {
        val clean = key.trim()
        if (clean.length <= 8) return if (clean.isEmpty()) "" else "••••••••"
        return clean.take(6) + "•••" + clean.takeLast(4)
    }
}
