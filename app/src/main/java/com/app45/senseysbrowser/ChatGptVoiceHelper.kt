package com.app45.senseysbrowser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Araç içi eller serbest ChatGPT Sesli Sohbet modülü.
 *
 * İki farklı çalışma modunu destekler:
 * 1) Doğrudan ChatGPT Sesli Sohbet Ekranı (OpenAI API Anahtarı ile gpt-4o-mini üzerinden
 *    hızlı, çok turlu hafızalı, büyük dokunmatik araç arayüzlü sesli sohbet)
 * 2) Anahtarsız Web ChatGPT Sesli Köprüsü (https://chatgpt.com üzerinde tek tuşla sesli soru
 *    gönderme ve ChatGPT yanıtını araç hoparlöründen otomatik sesli okuma + yerleşik mikrofon desteği)
 */
object ChatGptVoiceHelper {

    const val CHATGPT_WEB_URL = "https://chatgpt.com/"
    const val OPENAI_API_KEYS_URL = "https://platform.openai.com/api-keys"

    private const val PREFS_NAME = "senseys_chatgpt_voice_prefs"
    private const val KEY_API_KEY = "openai_api_key"
    private const val KEY_AUTO_LISTEN_LOOP = "chatgpt_auto_listen_loop"
    private const val KEY_WEB_AUTO_SPEAK = "chatgpt_web_auto_speak"

    private val MODELS_FALLBACK_ORDER = listOf(
        "gpt-4o-mini",
        "gpt-3.5-turbo"
    )

    private const val CAR_SYSTEM_PROMPT =
        "Sen Sensey's Auto Browser içindeki araç içi sesli yapay zeka asistanı ChatGPT'sin. " +
            "Kullanıcı şu anda araç kullanıyor olabilir. Yanıtlarını her zaman doğal, samimi, akıcı ve net Türkçe ile ver. " +
            "Metin doğrudan sesli okunacağı (TTS) için yıldız (*), diyez (#), madde işareti, tablo veya kod bloğu kullanma; " +
            "doğrudan konuşma diliyle 2-4 cümlede öz ve yardımcı şekilde cevapla (kullanıcı özellikle uzun anlatım istemedikçe)."

    data class ChatTurn(
        val role: String, // "user" veya "assistant"
        val text: String
    )

    data class ChatGptReplyResult(
        val success: Boolean,
        val replyText: String,
        val errorMessage: String? = null
    )

    private val conversationHistory = CopyOnWriteArrayList<ChatTurn>()
    private val bgExecutor = Executors.newSingleThreadExecutor()

    fun getApiKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return (prefs.getString(KEY_API_KEY, "") ?: "").trim()
    }

    fun setApiKey(context: Context, apiKey: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_API_KEY, apiKey.trim())
            .apply()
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

    fun askChatGptAsync(
        context: Context,
        userMessage: String,
        onResult: (ChatGptReplyResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        val cleanPrompt = userMessage.trim()
        if (cleanPrompt.isEmpty()) {
            onResult(ChatGptReplyResult(false, "", "Boş mesaj gönderilemez."))
            return
        }

        val apiKey = getApiKey(appCtx)
        if (apiKey.isEmpty()) {
            onResult(
                ChatGptReplyResult(
                    false,
                    "",
                    "OpenAI API anahtarı henüz girilmemiş. API anahtarı girebilir veya 'Web ChatGPT Sesli Modu'nu doğrudan anahtarsız kullanabilirsiniz."
                )
            )
            return
        }

        bgExecutor.execute {
            try {
                conversationHistory.add(ChatTurn("user", cleanPrompt))
                while (conversationHistory.size > 12) {
                    conversationHistory.removeAt(0)
                }

                var lastError = "Bağlantı kurulamadı."
                for (modelName in MODELS_FALLBACK_ORDER) {
                    val res = callChatCompletions(modelName, apiKey, conversationHistory)
                    if (res.success && res.replyText.isNotBlank()) {
                        val spokenClean = cleanTextForSpeech(res.replyText)
                        conversationHistory.add(ChatTurn("assistant", spokenClean))
                        onResult(ChatGptReplyResult(true, spokenClean, null))
                        return@execute
                    } else if (!res.errorMessage.isNullOrBlank()) {
                        lastError = res.errorMessage
                        if (lastError.contains("Incorrect API key", ignoreCase = true) ||
                            lastError.contains("401") ||
                            lastError.contains("quota", ignoreCase = true)
                        ) {
                            break
                        }
                    }
                }

                if (conversationHistory.isNotEmpty() && conversationHistory.last().role == "user") {
                    conversationHistory.removeAt(conversationHistory.size - 1)
                }
                onResult(ChatGptReplyResult(false, "", lastError))
            } catch (t: Throwable) {
                if (conversationHistory.isNotEmpty() && conversationHistory.last().role == "user") {
                    conversationHistory.removeAt(conversationHistory.size - 1)
                }
                onResult(ChatGptReplyResult(false, "", "Beklenmeyen hata: ${t.message ?: "İşlem tamamlanamadı"}"))
            }
        }
    }

    private fun callChatCompletions(
        modelName: String,
        apiKey: String,
        history: List<ChatTurn>
    ): ChatGptReplyResult {
        var conn: HttpURLConnection? = null
        return try {
            val endpoint = "https://api.openai.com/v1/chat/completions"
            val messagesArr = JSONArray()
            messagesArr.put(
                JSONObject().apply {
                    put("role", "system")
                    put("content", CAR_SYSTEM_PROMPT)
                }
            )
            for (turn in history) {
                messagesArr.put(
                    JSONObject().apply {
                        put("role", if (turn.role == "assistant") "assistant" else "user")
                        put("content", turn.text)
                    }
                )
            }

            val payload = JSONObject().apply {
                put("model", modelName)
                put("messages", messagesArr)
                put("temperature", 0.7)
                put("max_tokens", 450)
            }

            val bodyBytes = payload.toString().toByteArray(Charsets.UTF_8)
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8000
                readTimeout = 15000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Authorization", "Bearer $apiKey")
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
                val content = root.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
                    .trim()
                if (content.isNotEmpty()) {
                    ChatGptReplyResult(true, content, null)
                } else {
                    ChatGptReplyResult(false, "", "ChatGPT boş yanıt döndürdü.")
                }
            } else {
                val apiErr = try {
                    JSONObject(responseText).optJSONObject("error")?.optString("message")
                } catch (_: Exception) {
                    null
                }
                ChatGptReplyResult(false, "", apiErr ?: "HTTP $code hatası")
            }
        } catch (e: Exception) {
            ChatGptReplyResult(false, "", "Ağ hatası: ${e.message ?: "Bağlantı kurulamadı"}")
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    /**
     * https://chatgpt.com sayfasına enjekte edilen araç içi yüzer "🤖 🎙️ Konuş" ve
     * "🔊 Yanıtı Sesli Oku" kontrol çubuğu betiği.
     */
    fun buildWebChatGptOverlayScript(autoSpeakInitial: Boolean): String {
        return """
            (function() {
                if (window.__senseysChatGptWebOverlayInstalled) return;
                window.__senseysChatGptWebOverlayInstalled = true;
                window.__senseysChatGptWebAutoSpeak = $autoSpeakInitial;
                window.__senseysLastChatGptSpokenText = '';

                var style = document.createElement('style');
                style.textContent =
                    '#__senseys_chatgpt_bar { ' +
                    '  position: fixed; bottom: 86px; right: 16px; z-index: 2147483640; ' +
                    '  display: flex; align-items: center; gap: 8px; ' +
                    '  background: linear-gradient(135deg, rgba(6,78,59,0.96), rgba(15,118,110,0.96)); ' +
                    '  border: 1.5px solid rgba(110,231,183,0.6); border-radius: 999px; ' +
                    '  padding: 7px 10px; box-shadow: 0 10px 28px rgba(0,0,0,0.55); ' +
                    '  font-family: -apple-system, BlinkMacSystemFont, Roboto, sans-serif; ' +
                    '} ' +
                    '#__senseys_chatgpt_bar button { ' +
                    '  border: none; border-radius: 999px; padding: 10px 15px; ' +
                    '  font-size: 13.5px; font-weight: 800; color: #fff; cursor: pointer; ' +
                    '  display: inline-flex; align-items: center; gap: 6px; ' +
                    '} ' +
                    '#__senseys_gpt_talk_btn { background: linear-gradient(135deg, #10a37f, #059669); } ' +
                    '#__senseys_gpt_talk_btn.listening { background: linear-gradient(135deg, #ff1744, #b71c1c); } ' +
                    '#__senseys_gpt_tts_btn { background: rgba(255,255,255,0.15); font-size: 12px !important; padding: 9px 12px !important; }';
                (document.head || document.documentElement).appendChild(style);

                var bar = document.createElement('div');
                bar.id = '__senseys_chatgpt_bar';
                bar.innerHTML =
                    '<button type="button" id="__senseys_gpt_talk_btn">🤖 🎙️ Konuş</button>' +
                    '<button type="button" id="__senseys_gpt_tts_btn">' + (window.__senseysChatGptWebAutoSpeak ? '🔊 Sesli: AÇIK' : '🔇 Sesli: KAPALI') + '</button>';
                (document.body || document.documentElement).appendChild(bar);

                document.getElementById('__senseys_gpt_talk_btn').addEventListener('click', function(e) {
                    e.preventDefault();
                    e.stopPropagation();
                    if (window.SenseysChatGptBridge && typeof window.SenseysChatGptBridge.stopSpeaking === 'function') {
                        window.SenseysChatGptBridge.stopSpeaking();
                    }
                    if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.startVoiceSearch === 'function') {
                        window.SenseysMediaBridge.startVoiceSearch('chatgpt_web');
                    }
                });

                document.getElementById('__senseys_gpt_tts_btn').addEventListener('click', function(e) {
                    e.preventDefault();
                    e.stopPropagation();
                    window.__senseysChatGptWebAutoSpeak = !window.__senseysChatGptWebAutoSpeak;
                    this.textContent = window.__senseysChatGptWebAutoSpeak ? '🔊 Sesli: AÇIK' : '🔇 Sesli: KAPALI';
                    if (window.SenseysChatGptBridge) {
                        window.SenseysChatGptBridge.setWebAutoSpeak(window.__senseysChatGptWebAutoSpeak);
                        if (!window.__senseysChatGptWebAutoSpeak) {
                            window.SenseysChatGptBridge.stopSpeaking();
                        }
                    }
                });

                window.__updateWebChatGptMicState = function(listening) {
                    var btn = document.getElementById('__senseys_gpt_talk_btn');
                    if (!btn) return;
                    btn.classList.toggle('listening', !!listening);
                    btn.textContent = listening ? '🔴 Dinleniyor...' : '🤖 🎙️ Konuş';
                };

                window.__onWebChatGptVoicePrompt = function(spokenText) {
                    if (!spokenText) return;
                    window.__senseysChatGptAwaitingReply = true;
                    var editor = document.querySelector('#prompt-textarea, div.ProseMirror[contenteditable="true"], textarea[data-id], textarea');
                    if (editor) {
                        try { editor.focus(); } catch (e) {}
                        if (editor.tagName === 'TEXTAREA' || editor.tagName === 'INPUT') {
                            var proto = editor.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                            var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                            if (desc && desc.set) desc.set.call(editor, spokenText);
                            else editor.value = spokenText;
                            editor.dispatchEvent(new InputEvent('input', { bubbles: true, data: spokenText, inputType: 'insertText' }));
                        } else {
                            try {
                                document.execCommand('selectAll', false, null);
                                document.execCommand('insertText', false, spokenText);
                            } catch (e) {
                                editor.innerHTML = '<p>' + spokenText.replace(/</g, '&lt;') + '</p>';
                            }
                            editor.dispatchEvent(new InputEvent('input', { bubbles: true, data: spokenText, inputType: 'insertText' }));
                        }
                        setTimeout(function() {
                            var sendBtn = document.querySelector(
                                'button[data-testid="send-button"], ' +
                                'button[aria-label*="Send"], button[aria-label*="send"], ' +
                                'button[aria-label*="Gönder"], button[aria-label*="gönder"]'
                            );
                            if (sendBtn && !sendBtn.disabled) {
                                sendBtn.click();
                            } else {
                                var ev = new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true });
                                editor.dispatchEvent(ev);
                            }
                        }, 240);
                    }
                };

                // ChatGPT yanıtı tamamlandığında yakala ve sesli oku
                var stableSnapshot = '';
                var stableTicks = 0;
                setInterval(function() {
                    if (!window.__senseysChatGptWebAutoSpeak || !window.__senseysChatGptAwaitingReply) return;
                    var nodes = document.querySelectorAll('[data-message-author-role="assistant"] .markdown, [data-message-author-role="assistant"]');
                    if (!nodes || nodes.length === 0) return;
                    var lastNode = nodes[nodes.length - 1];
                    var txt = (lastNode.innerText || lastNode.textContent || '').trim();
                    if (!txt || txt.length < 2) return;

                    var stopBtn = document.querySelector('button[data-testid="stop-button"], button[aria-label*="Stop"], button[aria-label*="Durdur"]');
                    var isStillStreaming = !!(stopBtn && stopBtn.offsetParent !== null);

                    if (txt === stableSnapshot && !isStillStreaming) {
                        stableTicks++;
                        if (stableTicks >= 2 && txt !== window.__senseysLastChatGptSpokenText) {
                            window.__senseysLastChatGptSpokenText = txt;
                            window.__senseysChatGptAwaitingReply = false;
                            stableTicks = 0;
                            if (window.SenseysChatGptBridge && typeof window.SenseysChatGptBridge.speakWebReply === 'function') {
                                window.SenseysChatGptBridge.speakWebReply(txt);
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
     * Araç ekranı için özel tasarlanmış büyük dokunmatik "🤖 ChatGPT Sesli Yapay Zeka" arayüzü.
     */
    fun buildChatGptHubHtml(context: Context): String {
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
                <title>ChatGPT Sesli Yapay Zeka</title>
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
                        background: radial-gradient(circle at top, #0c2e28 0%, #0b0e14 76%);
                        color: #f8fafc;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                        overflow-x: hidden;
                        touch-action: pan-y;
                    }
                    ::-webkit-scrollbar {
                        width: 8px;
                    }
                    ::-webkit-scrollbar-thumb {
                        background: rgba(52, 211, 153, 0.4);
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
                        border: 1px solid rgba(52, 211, 153, 0.45);
                        background: rgba(13, 23, 33, 0.88);
                        color: #6ee7b7;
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
                        background: rgba(16, 163, 127, 0.35);
                    }
                    .header {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 10px;
                        flex-wrap: wrap;
                        background: rgba(255, 255, 255, 0.05);
                        border: 1px solid rgba(52, 211, 153, 0.3);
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
                        background: linear-gradient(135deg, #10a37f 0%, #047857 100%);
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
                        color: #6ee7b7;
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
                        background: rgba(16, 163, 127, 0.3);
                        border-color: #34d399;
                        color: #6ee7b7;
                    }
                    .pill-web {
                        background: linear-gradient(135deg, #10a37f, #065f46);
                        border-color: rgba(110, 231, 183, 0.5);
                    }
                    .main-stage {
                        flex: 1;
                        min-height: 0;
                        display: grid;
                        grid-template-columns: 270px 1fr;
                        gap: 12px;
                    }
                    .orb-panel {
                        background: rgba(15, 23, 34, 0.88);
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
                        border: 3px solid rgba(110, 231, 183, 0.65);
                        background: radial-gradient(circle at 30% 30%, #34d399 0%, #10a37f 55%, #064e3b 100%);
                        box-shadow: 0 0 34px rgba(16, 163, 127, 0.42);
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
                        color: #d1fae5;
                    }
                    .orb-hint {
                        font-size: 11.5px;
                        color: #94a3b8;
                        line-height: 1.35;
                    }
                    .chat-panel {
                        background: rgba(15, 23, 34, 0.88);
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
                        background: linear-gradient(135deg, #10a37f, #047857);
                        color: #ffffff;
                        border-bottom-right-radius: 4px;
                    }
                    .msg-assistant {
                        align-self: flex-start;
                        background: rgba(255, 255, 255, 0.08);
                        border: 1px solid rgba(52, 211, 153, 0.28);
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
                        background: #0d131f;
                        color: #ffffff;
                        font-size: 14.5px;
                        outline: none;
                    }
                    .key-modal {
                        display: none;
                        background: rgba(13, 23, 33, 0.97);
                        border: 1px solid rgba(52, 211, 153, 0.45);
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
                            <div class="brand-icon">🤖</div>
                            <div>
                                <div class="brand-title">ChatGPT Sesli Yapay Zeka</div>
                                <div id="keyStatusSub" class="brand-sub">Dokunun, sorunuzu sorun, araç hoparlöründen dinleyin</div>
                            </div>
                        </div>
                        <div class="hdr-btns">
                            <button type="button" id="btnAutoLoop" class="pill-btn" onclick="toggleAutoLoop()">🔄 Otomatik Dinle</button>
                            <a class="pill-btn pill-web" href="$CHATGPT_WEB_URL">🌐 Web ChatGPT</a>
                            <button type="button" class="pill-btn" onclick="toggleKeyPanel()">🔑 API Anahtarı</button>
                            <button type="button" class="pill-btn" onclick="clearChat()">🗑️ Temizle</button>
                            <a class="pill-btn" href="senseys://home">🏠 Ana Ekran</a>
                        </div>
                    </div>

                    <div id="keyPanel" class="key-modal">
                        <div style="font-size:13px; font-weight:800; color:#6ee7b7;">
                            🔑 OpenAI API Anahtarı (Doğrudan Araç İçi Sesli Sohbet İçin)
                        </div>
                        <div style="font-size:12px; color:#cbd5e1; line-height:1.4;">
                            OpenAI API anahtarınız (<code>sk-...</code>) varsa kaydedebilirsiniz. Anahtarınız yoksa üstteki <strong>"🌐 Web ChatGPT"</strong> butonuyla hiçbir anahtar girmeden doğrudan sesli konuşabilirsiniz!
                        </div>
                        <div style="display:flex; gap:8px; flex-wrap:wrap;">
                            <input id="apiKeyInput" type="password" class="ask-input" placeholder="sk-... şeklinde başlayan OpenAI API anahtarınız" />
                            <button type="button" class="pill-btn" style="background:#10a37f; border-color:#6ee7b7;" onclick="saveKey()">💾 Kaydet</button>
                            <a class="pill-btn" href="$OPENAI_API_KEYS_URL">🔗 API Anahtarı Sayfası</a>
                        </div>
                    </div>

                    <div class="main-stage">
                        <div class="orb-panel">
                            <button type="button" id="orbButton" class="orb-btn" onclick="onOrbPressed()">🎙️</button>
                            <div id="orbStatusText" class="orb-status">Konuşmak için dokunun</div>
                            <div class="orb-hint">
                                Örn: "Uzun yolda uykuyu ne açar?", "Bana ilginç bir bilgi söyle", "İngilizce pratik yapalım"
                            </div>
                            <button type="button" class="pill-btn" onclick="stopTtsNow()">⏹ Sesi Durdur</button>
                        </div>

                        <div class="chat-panel">
                            <div id="messagesList" class="messages-scroll"></div>
                            <div class="ask-bar">
                                <input id="manualPromptInput" type="text" class="ask-input" placeholder="Yazarak da sorabilirsiniz..." />
                                <button type="button" class="pill-btn" onclick="openKb()">⌨️</button>
                                <button type="button" class="pill-btn" style="background:#10a37f; border-color:#6ee7b7; padding:11px 16px;" onclick="sendTypedPrompt()">Gönder ➤</button>
                            </div>
                        </div>
                    </div>
                </div>

                <script>
                    var state = $stateJson;
                    var uiMode = 'idle';

                    function renderAll() {
                        var sub = document.getElementById('keyStatusSub');
                        if (state.hasApiKey) {
                            sub.textContent = '✅ Doğrudan ChatGPT Sesli Sohbet Hazır (' + state.maskedKey + ')';
                        } else {
                            sub.textContent = '💡 "🌐 Web ChatGPT" ile anahtarsız veya API anahtarı girerek doğrudan konuşabilirsiniz';
                        }

                        var loopBtn = document.getElementById('btnAutoLoop');
                        loopBtn.classList.toggle('active', !!state.autoLoop);
                        loopBtn.textContent = state.autoLoop ? '🔄 Otomatik Dinle: AÇIK' : '🔄 Otomatik Dinle: KAPALI';

                        var listEl = document.getElementById('messagesList');
                        if (!state.history || state.history.length === 0) {
                            var extraBtn = !state.hasApiKey
                                ? '<div style="margin-top:8px; display:flex; gap:8px; justify-content:center; flex-wrap:wrap;">' +
                                  '<a class="pill-btn pill-web" style="padding:11px 16px; font-size:13px;" href="$CHATGPT_WEB_URL">🌐 Anahtarsız Web ChatGPT Sesli Modunu Aç</a>' +
                                  '<button type="button" class="pill-btn" style="padding:11px 16px; font-size:13px;" onclick="toggleKeyPanel()">🔑 API Anahtarı Gir</button>' +
                                  '</div>'
                                : '';
                            listEl.innerHTML =
                                '<div class="empty-guide">' +
                                '<div style="font-size:28px;">🤖</div>' +
                                '<div style="font-size:15px; font-weight:800; color:#fff;">Merhaba! Ben Araç İçi ChatGPT Sesli Asistanınız.</div>' +
                                '<div style="font-size:12.5px;">Soldaki mikrofon küresine dokunarak veya Web ChatGPT üzerinden benimle sesli sohbet edebilirsiniz.</div>' +
                                extraBtn +
                                '</div>';
                        } else {
                            var html = '';
                            for (var i = 0; i < state.history.length; i++) {
                                var item = state.history[i];
                                var cls = item.role === 'user' ? 'msg-bubble msg-user' : 'msg-bubble msg-assistant';
                                var prefix = item.role === 'user' ? '🗣️ Siz: ' : '🤖 ChatGPT: ';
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
                            setOrbUi('idle', 'API anahtarı girin veya üstten Web ChatGPT açın');
                            return;
                        }
                        if (window.SenseysChatGptBridge) {
                            window.SenseysChatGptBridge.stopSpeaking();
                        }
                        if (window.SenseysMediaBridge) {
                            window.SenseysMediaBridge.startVoiceSearch('chatgpt_native');
                        }
                    }

                    window.__updateChatGptNativeMicState = function(listening) {
                        if (listening) {
                            setOrbUi('listening', 'Dinleniyor... Lütfen konuşun');
                        } else if (uiMode === 'listening') {
                            setOrbUi('idle', 'Konuşmak için dokunun');
                        }
                    };

                    window.__onChatGptVoiceSpoken = function(spokenText) {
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
                        setOrbUi('thinking', 'ChatGPT düşünüyor...');
                        if (window.SenseysChatGptBridge) {
                            window.SenseysChatGptBridge.askQuestion(text);
                        }
                    }

                    window.__onChatGptAnswerReady = function(payloadJson) {
                        try {
                            var res = typeof payloadJson === 'string' ? JSON.parse(payloadJson) : payloadJson;
                            if (res.history) state.history = res.history;
                            if (!res.success && res.error) {
                                state.history.push({ role: 'assistant', text: '⚠️ ' + res.error });
                            }
                            renderAll();
                            setOrbUi('idle', res.success ? '🔊 ChatGPT yanıtlıyor...' : 'Tekrar denemek için dokunun');
                        } catch (e) {
                            setOrbUi('idle', 'Konuşmak için dokunun');
                        }
                    };

                    function toggleAutoLoop() {
                        state.autoLoop = !state.autoLoop;
                        if (window.SenseysChatGptBridge) {
                            window.SenseysChatGptBridge.setAutoListenLoop(state.autoLoop);
                        }
                        renderAll();
                    }

                    function toggleKeyPanel() {
                        document.getElementById('keyPanel').classList.toggle('open');
                    }

                    function saveKey() {
                        var k = (document.getElementById('apiKeyInput').value || '').trim();
                        if (window.SenseysChatGptBridge) {
                            var updated = JSON.parse(window.SenseysChatGptBridge.saveApiKey(k));
                            state.hasApiKey = updated.hasApiKey;
                            state.maskedKey = updated.maskedKey;
                        }
                        document.getElementById('keyPanel').classList.remove('open');
                        renderAll();
                        try { window.scrollTo({ top: 0, behavior: 'smooth' }); } catch (e) { window.scrollTo(0, 0); }
                    }

                    function scrollAiPage(delta) {
                        var msgList = document.getElementById('messagesList');
                        if (msgList && msgList.scrollHeight > msgList.clientHeight + 8 && window.innerWidth > 760 && window.innerHeight > 540) {
                            msgList.scrollBy({ top: delta, behavior: 'smooth' });
                        }
                        window.scrollBy({ top: delta, behavior: 'smooth' });
                    }

                    function clearChat() {
                        state.history = [];
                        if (window.SenseysChatGptBridge) {
                            window.SenseysChatGptBridge.clearConversation();
                        }
                        renderAll();
                        setOrbUi('idle', 'Sohbet temizlendi');
                    }

                    function stopTtsNow() {
                        if (window.SenseysChatGptBridge) {
                            window.SenseysChatGptBridge.stopSpeaking();
                        }
                        setOrbUi('idle', 'Konuşmak için dokunun');
                    }

                    function openKb() {
                        var inp = document.getElementById('manualPromptInput');
                        try { inp.focus(); } catch (e) {}
                        window.__senseysLastInput = inp;
                        if (window.SenseysChatGptBridge) {
                            window.SenseysChatGptBridge.openInAppKeyboard();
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
                <div class="side-scroll-controls">
                    <button type="button" class="side-scroll-btn" onclick="scrollAiPage(-220)" title="Yukarı Kaydır">▲</button>
                    <button type="button" class="side-scroll-btn" onclick="scrollAiPage(220)" title="Aşağı Kaydır">▼</button>
                </div>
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
