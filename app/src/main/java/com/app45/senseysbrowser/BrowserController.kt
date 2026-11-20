package com.app45.senseysbrowser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * Hem MainActivity (telefon ekranı / Renault OpenR Link AAOS) hem de CarBrowserActivity
 * (Android Auto araç ekranı) tarafından ortak kullanılan tarayıcı, medya, tam ekran,
 * ekran yansıtma (Screen Mirroring), sürüş esnasında kesintisiz oynatma ve dahili klavye kontrolcüsü.
 */
class BrowserController(
    private val rootView: View,
    private val onRequestMirrorPermission: (() -> Unit)? = null
) {

    enum class KeyboardTarget {
        AUTO,
        WEB_VIEW,
        URL_BAR
    }

    companion object {
        const val HOME_BASE_URL = "https://senseys.auto.local/"
        const val LIVETV_BASE_URL = "https://senseys.auto.local/livetv"
        const val RADIO_BASE_URL = "https://senseys.auto.local/radio"
        const val RADIO_WEB_URL = "https://senseys-music.vercel.app/radio"
        const val SETTINGS_BASE_URL = "https://senseys.auto.local/settings"
        const val URL_YOUTUBE = "https://m.youtube.com"
        const val URL_YOUTUBE_MUSIC = "https://music.youtube.com"
        const val URL_GOOGLE = "https://www.google.com"
        const val URL_LIVE_TV = "https://m.youtube.com/results?search_query=canl%C4%B1+tv+izle+hd"

        fun isRadioUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            return url.startsWith(RADIO_BASE_URL) ||
                url.startsWith(RADIO_WEB_URL) ||
                url.contains("senseys-music.vercel.app/radio", ignoreCase = true)
        }

        /**
         * Sürüş esnasında (araç hareket ettiğinde) sayfa görünürlüğü (Page Visibility API)
         * veya ses odağı (AudioFocus) değiştiğinde videonun durmasını engelleyen,
         * ayrıca WebView algılamasını (webdriver) gizleyen ve YouTube videolarını
         * otomatik tam ekran oynatan betik.
         */
        private val DRIVE_AND_STEALTH_SCRIPT = """
            (function() {
                if (window.__senseysDriveGuardInstalled) return;
                window.__senseysDriveGuardInstalled = true;
                window.__senseysLastUserTouch = 0;
                window.__senseysAutoFullscreenDoneForUrl = '';
                window.__senseysCssFullscreenActive = false;

                try {
                    // 1. WebView / Otomasyon izlerini gizle (ancak gerçek Android platformunu bozma!)
                    Object.defineProperty(navigator, 'webdriver', {
                        get: function() { return false; },
                        configurable: true
                    });

                    // 2. Sayfa Görünürlük API'sini (Page Visibility) her zaman 'visible' olarak sabitle
                    // Araç hareket ettiğinde veya sistem bildirimi çıktığında YouTube'un videoyu durdurmasını önler
                    Object.defineProperty(document, 'hidden', {
                        get: function() { return false; },
                        configurable: true
                    });
                    Object.defineProperty(document, 'webkitHidden', {
                        get: function() { return false; },
                        configurable: true
                    });
                    Object.defineProperty(document, 'visibilityState', {
                        get: function() { return 'visible'; },
                        configurable: true
                    });
                    Object.defineProperty(document, 'webkitVisibilityState', {
                        get: function() { return 'visible'; },
                        configurable: true
                    });
                    Object.defineProperty(document, 'hasFocus', {
                        value: function() { return true; },
                        configurable: true
                    });

                    // 3. Sitelerin visibilitychange / pagehide / blur ile videoyu duraklatmasını engelle
                    var blockedEvents = {
                        'visibilitychange': true,
                        'webkitvisibilitychange': true,
                        'pagehide': true,
                        'freeze': true
                    };
                    var origDocAdd = Document.prototype.addEventListener;
                    Document.prototype.addEventListener = function(type, listener, options) {
                        if (blockedEvents[type]) return;
                        return origDocAdd.call(this, type, listener, options);
                    };
                    var origWinAdd = Window.prototype.addEventListener;
                    Window.prototype.addEventListener = function(type, listener, options) {
                        if (blockedEvents[type] || type === 'blur') return;
                        return origWinAdd.call(this, type, listener, options);
                    };
                } catch (e) {}

                // 4. Kullanıcının ekrana gerçek dokunuşlarını kaydet
                function markUserTouch(e) {
                    if (!e || e.isTrusted !== false) {
                        window.__senseysLastUserTouch = Date.now();
                    }
                }
                window.addEventListener('touchstart', markUserTouch, true);
                window.addEventListener('touchend', markUserTouch, true);
                window.addEventListener('pointerdown', markUserTouch, true);
                window.addEventListener('pointerup', markUserTouch, true);
                window.addEventListener('mousedown', markUserTouch, true);
                window.addEventListener('click', markUserTouch, true);

                // 5. YouTube'da videoya tıklandığında (/watch?v=...) oynatıcı kontrollerini (#player-control-overlay)
                // kapatmadan tam ekran görünüm uygula ve sağ üstteki 🏠 + ✕ butonları için güvenli boşluk bırak.
                function ensureNativeFsSafePaddingStyle() {
                    if (document.getElementById('__senseys_native_fs_safe_style')) return;
                    var s = document.createElement('style');
                    s.id = '__senseys_native_fs_safe_style';
                    s.textContent =
                        'html.senseys-native-fs ytm-mobile-topbar-renderer, ' +
                        'html.senseys-native-fs #header-bar, ' +
                        'html.senseys-native-fs ytd-masthead, ' +
                        'html.senseys-native-fs .iptv-header-row, ' +
                        'html.senseys-native-fs .m3u-dialog-header, ' +
                        'html.senseys-native-fs .player-controls-top, ' +
                        'html.senseys-native-fs .ytp-chrome-top { ' +
                        '  padding-right: 112px !important; box-sizing: border-box !important; ' +
                        '}';
                    (document.head || document.documentElement).appendChild(s);
                }
                ensureNativeFsSafePaddingStyle();

                function applyCssVideoFullscreen(enable) {
                    window.__senseysCssFullscreenActive = !!enable;
                    ensureNativeFsSafePaddingStyle();
                    var styleEl = document.getElementById('__senseys_video_fs_style');
                    if (enable) {
                        if (!styleEl) {
                            styleEl = document.createElement('style');
                            styleEl.id = '__senseys_video_fs_style';
                            (document.head || document.documentElement).appendChild(styleEl);
                        }
                        styleEl.textContent =
                            'html, body { overflow: hidden !important; background: #000 !important; } ' +
                            '#player-container-id, #player, ytm-player { ' +
                            '  position: fixed !important; inset: 0 !important; top: 0 !important; left: 0 !important; ' +
                            '  width: 100vw !important; height: 100vh !important; max-width: 100vw !important; max-height: 100vh !important; ' +
                            '  z-index: 99990 !important; background: #000 !important; margin: 0 !important; padding: 0 !important; ' +
                            '} ' +
                            '#movie_player, .html5-video-player, .html5-video-container, video.html5-main-video { ' +
                            '  width: 100% !important; height: 100% !important; max-width: 100vw !important; max-height: 100vh !important; ' +
                            '  left: 0 !important; top: 0 !important; object-fit: contain !important; background: #000 !important; ' +
                            '} ' +
                            '#player-control-overlay, ytm-custom-control, .player-controls-content, .ytp-chrome-bottom { ' +
                            '  z-index: 100010 !important; pointer-events: auto !important; ' +
                            '} ' +
                            '.player-controls-top, .ytp-chrome-top, .reel-player-header-renderer { ' +
                            '  padding-right: 112px !important; box-sizing: border-box !important; ' +
                            '} ' +
                            'ytm-mobile-topbar-renderer, #header-bar, ytd-masthead { display: none !important; }';
                    } else {
                        if (styleEl && styleEl.parentNode) {
                            styleEl.parentNode.removeChild(styleEl);
                        }
                    }
                }
                window.__senseysSetCssVideoFullscreen = applyCssVideoFullscreen;

                function syncYoutubeWatchLayout() {
                    try {
                        var href = window.location.href || '';
                        var isWatchPage = (href.indexOf('youtube.com/watch') !== -1 || href.indexOf('youtube.com/shorts/') !== -1);

                        if (isWatchPage && window.__senseysAutoFullscreenDoneForUrl !== href) {
                            window.__senseysAutoFullscreenDoneForUrl = href;
                            applyCssVideoFullscreen(true);
                        } else if (!isWatchPage && window.__senseysCssFullscreenActive) {
                            window.__senseysAutoFullscreenDoneForUrl = '';
                            applyCssVideoFullscreen(false);
                            if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.onYoutubeWatchEnded === 'function') {
                                window.SenseysMediaBridge.onYoutubeWatchEnded();
                            }
                        }

                        var videos = document.querySelectorAll('video');
                        for (var i = 0; i < videos.length; i++) {
                            var v = videos[i];
                            v.setAttribute('playsinline', 'true');
                            v.setAttribute('webkit-playsinline', 'true');
                        }
                    } catch (e) {}
                }

                // 6. Web / YouTube video oynatıldığında başlığı ve durumu SenseysMediaBridge'e bildir
                function hookMediaEvents(el) {
                    if (!el || el.__senseysHooked) return;
                    el.__senseysHooked = true;
                    function reportState(isPlaying) {
                        try {
                            if (!window.SenseysMediaBridge) return;
                            var href = window.location.href || '';
                            if (href.indexOf('senseys.auto.local') !== -1 || href.indexOf('senseys-music.vercel.app/radio') !== -1) return;
                            var title = document.title || 'Web Medya';
                            title = title.replace(/\s*-\s*YouTube\s*/i, '').trim();
                            var host = window.location.hostname ? window.location.hostname.replace(/^(www\.|m\.)/, '') : 'Web';
                            window.SenseysMediaBridge.updateMediaState(title, host, 'Sensey\'s Browser', isPlaying);
                        } catch(e) {}
                    }
                    el.addEventListener('play', function() { reportState(true); });
                    el.addEventListener('playing', function() { reportState(true); });
                    el.addEventListener('pause', function() { reportState(false); });
                }
                var existingVideos = document.querySelectorAll('video, audio');
                for (var j = 0; j < existingVideos.length; j++) { hookMediaEvents(existingVideos[j]); }
                document.addEventListener('play', function(e) { hookMediaEvents(e.target); }, true);

                setInterval(syncYoutubeWatchLayout, 700);
            })();
        """.trimIndent()
    }

    private val topBar: LinearLayout = rootView.findViewById(R.id.topBar)
    private val btnMenu: Button = rootView.findViewById(R.id.btnMenu)
    private val btnTopHome: Button = rootView.findViewById(R.id.btnTopHome)
    private val btnHome: Button = rootView.findViewById(R.id.btnHome)
    private val btnBack: Button = rootView.findViewById(R.id.btnBack)
    private val btnYoutube: Button = rootView.findViewById(R.id.btnYoutube)
    private val btnYtMusic: Button = rootView.findViewById(R.id.btnYtMusic)
    private val btnChrome: Button = rootView.findViewById(R.id.btnChrome)
    private val btnLiveTv: Button = rootView.findViewById(R.id.btnLiveTv)
    private val btnRadio: Button = rootView.findViewById(R.id.btnRadio)
    private val btnSettings: Button = rootView.findViewById(R.id.btnSettings)
    private val tvMenuAaStatus: TextView = rootView.findViewById(R.id.tvMenuAaStatus)
    private val tvEqActivePreset: TextView = rootView.findViewById(R.id.tvEqActivePreset)
    private val btnEqToggle: Button = rootView.findViewById(R.id.btnEqToggle)
    private val btnEqPresetSuperBass: Button = rootView.findViewById(R.id.btnEqPresetSuperBass)
    private val btnEqPresetPop: Button = rootView.findViewById(R.id.btnEqPresetPop)
    private val btnEqPresetRock: Button = rootView.findViewById(R.id.btnEqPresetRock)
    private val btnEqPresetVocal: Button = rootView.findViewById(R.id.btnEqPresetVocal)
    private val btnEqPresetCinema: Button = rootView.findViewById(R.id.btnEqPresetCinema)
    private val btnEqPresetFlat: Button = rootView.findViewById(R.id.btnEqPresetFlat)
    private val eqSeekBars: List<SeekBar> = listOf(
        rootView.findViewById(R.id.seekEqBand0),
        rootView.findViewById(R.id.seekEqBand1),
        rootView.findViewById(R.id.seekEqBand2),
        rootView.findViewById(R.id.seekEqBand3),
        rootView.findViewById(R.id.seekEqBand4)
    )
    private val eqValueLabels: List<TextView> = listOf(
        rootView.findViewById(R.id.tvEqBand0Val),
        rootView.findViewById(R.id.tvEqBand1Val),
        rootView.findViewById(R.id.tvEqBand2Val),
        rootView.findViewById(R.id.tvEqBand3Val),
        rootView.findViewById(R.id.tvEqBand4Val)
    )
    private var isUpdatingEqUiProgrammatically: Boolean = false
    private val menuDrawer: View = rootView.findViewById(R.id.menuDrawer)
    private val menuScrim: View = rootView.findViewById(R.id.menuScrim)
    private val urlInput: EditText = rootView.findViewById(R.id.urlInput)
    private val btnVoiceSearch: Button = rootView.findViewById(R.id.btnVoiceSearch)
    private val btnKeyboard: Button = rootView.findViewById(R.id.btnKeyboard)
    private val btnGo: Button = rootView.findViewById(R.id.btnGo)
    private val btnFullscreen: Button = rootView.findViewById(R.id.btnFullscreen)
    private val progressBar: ProgressBar = rootView.findViewById(R.id.progressBar)
    val webView: CarWebView = rootView.findViewById(R.id.webView)
    private val mirrorSurfaceView: SurfaceView = rootView.findViewById(R.id.mirrorSurfaceView)
    private val mirrorImageView: ImageView = rootView.findViewById(R.id.mirrorImageView)
    private val fullscreenOverlayControls: View = rootView.findViewById(R.id.fullscreenOverlayControls)
    private val btnFullscreenHome: Button = rootView.findViewById(R.id.btnFullscreenHome)
    private val btnExitFullscreen: Button = rootView.findViewById(R.id.btnExitFullscreen)
    private val inAppKeyboard: LinearLayout = rootView.findViewById(R.id.inAppKeyboard)
    private val btnKbTargetToggle: Button = rootView.findViewById(R.id.btnKbTargetToggle)
    private val btnKbClear: Button = rootView.findViewById(R.id.btnKbClear)
    private val btnKbVoice: Button = rootView.findViewById(R.id.btnKbVoice)
    private val btnKbHide: Button = rootView.findViewById(R.id.btnKbHide)
    private val keyboardRowsContainer: LinearLayout = rootView.findViewById(R.id.keyboardRowsContainer)
    private val fullscreenContainer: FrameLayout = rootView.findViewById(R.id.fullscreenContainer)

    private var customVideoView: View? = null
    private var customVideoCallback: WebChromeClient.CustomViewCallback? = null
    private var isUiFullscreen: Boolean = false
    private var isAutoYoutubeFullscreen: Boolean = false
    private var isShiftEnabled: Boolean = false
    private var isMirrorModeActive: Boolean = false
    private var isWaitingForMirrorPermission: Boolean = false
    private var keyboardTarget: KeyboardTarget = KeyboardTarget.AUTO
    private var lastFocusedTargetIsUrlBar: Boolean = false
    private var lastAutoFullscreenUrl: String = ""
    private var speechRecognizer: SpeechRecognizer? = null
    private var isVoiceListening: Boolean = false
    private var activeVoiceHint: String = ""
    private var ttsEngine: TextToSpeech? = null
    private var isTtsReady: Boolean = false
    private var pendingLiveTvChannelId: String? = null
    private var pendingLiveTvChannelQuery: String? = null
    private val letterButtons = mutableListOf<Button>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val defaultVideoPosterBitmap: Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.BLACK)
    }

    /**
     * Araç hareket halindeyken WebView zamanlayıcılarının ve medya akışının
     * uyku moduna geçmesini önleyen periyodik bekçi (watchdog).
     */
    private val keepAliveRunnable = object : Runnable {
        override fun run() {
            if (!isMirrorModeActive) {
                try {
                    webView.keepMediaAlive = true
                    webView.resumeTimers()
                } catch (_: Exception) {
                }
            }
            mainHandler.postDelayed(this, 1500L)
        }
    }

    private val projectionStateListener: () -> Unit = {
        if (ScreenMirrorService.isPhoneStreamReceiving()) {
            // Telefondan araca canlı görüntü akışı başladı -> doğrudan araç ekranında göster!
            isWaitingForMirrorPermission = false
            isMirrorModeActive = true
            progressBar.visibility = View.GONE
            webView.keepMediaAlive = false
            webView.forcePauseForMirroring()
            webView.visibility = View.GONE
            mirrorSurfaceView.visibility = View.GONE
            mirrorImageView.visibility = View.VISIBLE
            setUiFullscreen(true)
            urlInput.setText("📱 Telefon Ekranı Yansıtılıyor (${ScreenMirrorService.getConnectedPhoneIp() ?: "Bağlı"})")
        } else if (isMirrorModeActive || isWaitingForMirrorPermission) {
            // Telefon bağlantısı kesildiyse veya durum güncellendiyse bilgi ekranını yenile
            if (mirrorImageView.visibility == View.VISIBLE) {
                mirrorImageView.visibility = View.GONE
                webView.visibility = View.VISIBLE
                setUiFullscreen(false)
            }
            refreshMirrorHubPage()
        }
    }

    class MediaSessionBridge(private val controller: BrowserController) {
        @android.webkit.JavascriptInterface
        fun updateMediaState(title: String, artist: String, album: String, isPlaying: Boolean) {
            controller.onWebMediaStateChanged(title, artist, album, isPlaying)
        }

        @android.webkit.JavascriptInterface
        fun onWebInputFocused() {
            controller.onWebViewInputFocusedFromJs()
        }

        @android.webkit.JavascriptInterface
        fun onWebInputBlurred() {
            controller.onWebViewInputBlurredFromJs()
        }

        @android.webkit.JavascriptInterface
        fun startVoiceSearch(hint: String) {
            controller.startNativeVoiceSearch(hint)
        }

        @android.webkit.JavascriptInterface
        fun onYoutubeWatchEnded() {
            controller.onYoutubeWatchEndedFromJs()
        }
    }

    private val mediaSessionCallbackListener = object : AndroidAutoManager.MediaSessionCallbackListener {
        override fun onPlay() {
            webView.evaluateJavascript(
                """
                (function() {
                    try {
                        if (typeof window.__senseysRadioToggle === 'function') {
                            window.__senseysRadioToggle(true);
                        } else if (typeof window.__senseysTvToggle === 'function') {
                            window.__senseysTvToggle(true);
                        } else {
                            var media = document.querySelectorAll('video, audio');
                            for (var i = 0; i < media.length; i++) { media[i].play(); }
                        }
                    } catch(e) {}
                })();
                """.trimIndent(),
                null
            )
        }

        override fun onPause() {
            webView.evaluateJavascript(
                """
                (function() {
                    try {
                        if (typeof window.__senseysRadioToggle === 'function') {
                            window.__senseysRadioToggle(false);
                        } else if (typeof window.__senseysTvToggle === 'function') {
                            window.__senseysTvToggle(false);
                        } else {
                            var media = document.querySelectorAll('video, audio');
                            for (var i = 0; i < media.length; i++) { media[i].pause(); }
                        }
                    } catch(e) {}
                })();
                """.trimIndent(),
                null
            )
        }

        override fun onSkipToNext() {
            webView.evaluateJavascript(
                """
                (function() {
                    try {
                        if (typeof window.nextStation === 'function') {
                            window.nextStation();
                        } else if (typeof window.nextChannel === 'function') {
                            window.nextChannel();
                        }
                    } catch(e) {}
                })();
                """.trimIndent(),
                null
            )
        }

        override fun onSkipToPrevious() {
            webView.evaluateJavascript(
                """
                (function() {
                    try {
                        if (typeof window.prevStation === 'function') {
                            window.prevStation();
                        } else if (typeof window.prevChannel === 'function') {
                            window.prevChannel();
                        }
                    } catch(e) {}
                })();
                """.trimIndent(),
                null
            )
        }
    }

    fun onWebMediaStateChanged(title: String, artist: String, album: String, isPlaying: Boolean) {
        mainHandler.post {
            if (isPlaying && album != "Online Radyo" && RadioPlayerEngine.isRadioSessionActive()) {
                RadioPlayerEngine.stop(rootView.context)
            }
            if (!RadioPlayerEngine.isRadioSessionActive() || album == "Online Radyo") {
                AndroidAutoManager.updateMediaSessionMetadata(rootView.context, title, artist, album, isPlaying)
            }
            if (album != "Online Radyo" && !RadioPlayerEngine.isRadioSessionActive()) {
                // YouTube / web medyası için de mediaPlayback ön plan servisini çalıştır.
                // Aksi halde Android Auto yan ekranına geçildiğinde süreç arka plan önceliğine
                // düşüyor, WebView renderer'ı kısılıyor ve video/ses periyodik olarak takılıyor.
                // (Servis, kullanıcı oynatmayı başlattığı anda - uygulama ön plandayken - başlatılır.)
                RadioPlaybackService.startOrUpdate(rootView.context, title, artist, isPlaying)
            }
        }
    }

    private val androidAutoStateListener: () -> Unit = {
        updateMenuAaStatusBadge()
        val currentUrl = webView.url.orEmpty()
        if (currentUrl.startsWith(SETTINGS_BASE_URL)) {
            refreshAndroidAutoSettingsPage()
        }
    }

    init {
        setupTopBarControls()
        setupEqualizerControls()
        setupMirrorSurfaceView()
        setupWebView()
        setupInAppKeyboard()
        AndroidAutoManager.setMediaSessionCallbackListener(mediaSessionCallbackListener)
        AndroidAutoManager.addStateListener(androidAutoStateListener)
        ScreenMirrorService.setFrameListener { bitmap ->
            mirrorImageView.setImageBitmap(bitmap)
            if (mirrorImageView.visibility != View.VISIBLE) {
                isWaitingForMirrorPermission = false
                isMirrorModeActive = true
                progressBar.visibility = View.GONE
                webView.keepMediaAlive = false
                webView.forcePauseForMirroring()
                webView.visibility = View.GONE
                mirrorSurfaceView.visibility = View.GONE
                mirrorImageView.visibility = View.VISIBLE
                setUiFullscreen(true)
            }
        }
        ScreenMirrorService.addStateListener(projectionStateListener)
        if (ScreenMirrorService.isCarDevice(rootView.context) || rootView.context is CarBrowserActivity) {
            ScreenMirrorService.startCarReceiver()
        }
        mainHandler.postDelayed(keepAliveRunnable, 1500L)
        if (RadioPlayerEngine.isRadioSessionActive()) {
            loadOnlineRadioHub()
        } else {
            loadHomeDashboard()
        }
    }

    private fun setupTopBarControls() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            urlInput.showSoftInputOnFocus = true
        }

        urlInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                closeMenuDrawer()
                inAppKeyboard.visibility = View.GONE
                lastFocusedTargetIsUrlBar = true
                updateTargetIndicatorButton()
            }
        }

        urlInput.setOnClickListener {
            closeMenuDrawer()
            inAppKeyboard.visibility = View.GONE
            lastFocusedTargetIsUrlBar = true
            updateTargetIndicatorButton()
            showSystemSoftKeyboard(urlInput)
        }

        urlInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                navigateFromUrlBar()
                true
            } else {
                false
            }
        }

        btnMenu.setOnClickListener {
            toggleMenuDrawer()
        }

        menuScrim.setOnClickListener {
            closeMenuDrawer()
        }

        btnTopHome.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadHomeDashboard()
        }

        btnHome.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadHomeDashboard()
        }

        btnBack.setOnClickListener {
            closeMenuDrawer()
            handleBackPress()
        }

        btnYoutube.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadUrl(URL_YOUTUBE)
        }

        btnYtMusic.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadUrl(URL_YOUTUBE_MUSIC)
        }

        btnChrome.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            startVoiceAssistant()
        }

        btnLiveTv.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadLiveTvHub()
        }

        btnRadio.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadOnlineRadioHub()
        }


        btnSettings.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadAndroidAutoSettingsHub()
        }

        tvMenuAaStatus.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadAndroidAutoSettingsHub()
        }

        updateMenuAaStatusBadge()

        btnVoiceSearch.setOnClickListener {
            closeMenuDrawer()
            startNativeVoiceSearch("topbar")
        }

        btnKeyboard.setOnClickListener {
            closeMenuDrawer()
            toggleInAppKeyboard()
        }

        btnGo.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            navigateFromUrlBar()
        }

        btnFullscreen.setOnClickListener {
            closeMenuDrawer()
            val nextState = !isUiFullscreen
            setUiFullscreen(nextState)
            webView.evaluateJavascript(
                "if (window.__senseysSetCssVideoFullscreen) window.__senseysSetCssVideoFullscreen($nextState);",
                null
            )
        }

        btnFullscreenHome.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadHomeDashboard()
        }

        btnExitFullscreen.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
        }
    }

    private fun updateMenuAaStatusBadge() {
        try {
            val report = AndroidAutoManager.inspectStatus(rootView.context)
            val driveText = if (report.driveBypassEnabled) "Sürüşte Çalışma: AKTİF" else "Sürüş: Standart"
            if (report.isVisibleInAndroidAuto) {
                tvMenuAaStatus.text = "✅ Android Auto Görünürlüğü Aktif\n🚗 $driveText"
                tvMenuAaStatus.setTextColor(Color.parseColor("#69F0AE"))
            } else {
                tvMenuAaStatus.text = "⚠️ Android Auto Kurulumu Gerekli\n⚙️ Ayarlar için dokunun"
                tvMenuAaStatus.setTextColor(Color.parseColor("#FFD54F"))
            }
        } catch (_: Exception) {
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupEqualizerControls() {
        val ctx = rootView.context
        SoundEqualizerManager.ensureLoaded(ctx)

        btnEqToggle.setOnClickListener {
            SoundEqualizerManager.toggleEnabled(ctx)
            refreshEqualizerUi()
        }

        val presetButtons = mapOf(
            SoundEqualizerManager.PRESET_SUPER_BASS to btnEqPresetSuperBass,
            SoundEqualizerManager.PRESET_POP to btnEqPresetPop,
            SoundEqualizerManager.PRESET_ROCK to btnEqPresetRock,
            SoundEqualizerManager.PRESET_VOCAL to btnEqPresetVocal,
            SoundEqualizerManager.PRESET_CINEMA to btnEqPresetCinema,
            SoundEqualizerManager.PRESET_FLAT to btnEqPresetFlat
        )

        for ((presetId, btn) in presetButtons) {
            btn.setOnClickListener {
                SoundEqualizerManager.selectPreset(ctx, presetId)
                refreshEqualizerUi()
            }
        }

        for (bandIdx in eqSeekBars.indices) {
            val seekBar = eqSeekBars[bandIdx]
            seekBar.setOnTouchListener { v, event ->
                if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser || isUpdatingEqUiProgrammatically) return
                    val db = (progress - 10).coerceIn(SoundEqualizerManager.MIN_DB, SoundEqualizerManager.MAX_DB)
                    SoundEqualizerManager.setBandLevelDb(ctx, bandIdx, db)
                    eqValueLabels[bandIdx].text = formatDbText(db)
                    refreshEqualizerHeaderAndButtonsOnly()
                }

                override fun onStartTrackingTouch(bar: SeekBar?) {
                    bar?.parent?.requestDisallowInterceptTouchEvent(true)
                }

                override fun onStopTrackingTouch(bar: SeekBar?) {
                    refreshEqualizerUi()
                }
            })
        }

        refreshEqualizerUi()
    }

    private fun formatDbText(db: Int): String {
        return if (db > 0) "+$db dB" else "$db dB"
    }

    private fun refreshEqualizerHeaderAndButtonsOnly() {
        val ctx = rootView.context
        val enabled = SoundEqualizerManager.isEnabled(ctx)
        val presetId = SoundEqualizerManager.getCurrentPresetId(ctx)

        if (enabled) {
            btnEqToggle.text = "AÇIK ●"
            btnEqToggle.backgroundTintList =
                android.content.res.ColorStateList.valueOf(Color.parseColor("#00C853"))
        } else {
            btnEqToggle.text = "KAPALI ○"
            btnEqToggle.backgroundTintList =
                android.content.res.ColorStateList.valueOf(Color.parseColor("#37474F"))
        }

        val presetTitle = when (presetId) {
            SoundEqualizerManager.PRESET_SUPER_BASS -> "🔥 Süper Bass"
            SoundEqualizerManager.PRESET_POP -> "🎵 Pop"
            SoundEqualizerManager.PRESET_ROCK -> "🎸 Rock"
            SoundEqualizerManager.PRESET_VOCAL -> "🎙️ Vokal"
            SoundEqualizerManager.PRESET_CINEMA -> "🎬 Sinema"
            SoundEqualizerManager.PRESET_FLAT -> "⚖️ Düz (0 dB)"
            else -> "✍️ Manuel (Özel)"
        }
        tvEqActivePreset.text = if (enabled) "Aktif: $presetTitle" else "Kapalı ($presetTitle)"
        tvEqActivePreset.setTextColor(
            Color.parseColor(if (enabled) "#69F0AE" else "#94A3B8")
        )

        val presetButtons = listOf(
            SoundEqualizerManager.PRESET_SUPER_BASS to btnEqPresetSuperBass,
            SoundEqualizerManager.PRESET_POP to btnEqPresetPop,
            SoundEqualizerManager.PRESET_ROCK to btnEqPresetRock,
            SoundEqualizerManager.PRESET_VOCAL to btnEqPresetVocal,
            SoundEqualizerManager.PRESET_CINEMA to btnEqPresetCinema,
            SoundEqualizerManager.PRESET_FLAT to btnEqPresetFlat
        )

        for ((id, btn) in presetButtons) {
            val isSelected = presetId == id
            val colorHex = when {
                isSelected && id == SoundEqualizerManager.PRESET_SUPER_BASS -> "#FF6D00"
                isSelected -> "#00897B"
                else -> "#252A3A"
            }
            btn.backgroundTintList =
                android.content.res.ColorStateList.valueOf(Color.parseColor(colorHex))
        }
    }

    private fun refreshEqualizerUi() {
        val ctx = rootView.context
        val bands = SoundEqualizerManager.getBandsDb(ctx)
        isUpdatingEqUiProgrammatically = true
        try {
            for (i in eqSeekBars.indices) {
                val db = bands.getOrElse(i) { 0 }
                eqSeekBars[i].progress = (db + 10).coerceIn(0, 20)
                eqValueLabels[i].text = formatDbText(db)
            }
        } finally {
            isUpdatingEqUiProgrammatically = false
        }
        refreshEqualizerHeaderAndButtonsOnly()
    }

    private fun toggleMenuDrawer() {
        if (menuDrawer.visibility == View.VISIBLE) {
            closeMenuDrawer()
        } else {
            updateMenuAaStatusBadge()
            refreshEqualizerUi()
            inAppKeyboard.visibility = View.GONE
            menuScrim.visibility = View.VISIBLE
            menuDrawer.visibility = View.VISIBLE
            menuDrawer.bringToFront()
        }
    }

    private fun closeMenuDrawer() {
        menuDrawer.visibility = View.GONE
        menuScrim.visibility = View.GONE
    }

    private fun exitAllFullscreenModes() {
        isAutoYoutubeFullscreen = false
        if (customVideoView != null) {
            exitCustomVideoFullscreen()
        }
        setUiFullscreen(false)
        webView.evaluateJavascript(
            """
            (function() {
                try {
                    if (document.documentElement) document.documentElement.classList.remove('senseys-native-fs');
                    if (window.__senseysSetCssVideoFullscreen) window.__senseysSetCssVideoFullscreen(false);
                    var shell = document.getElementById('iptvShell');
                    if (shell && shell.classList.contains('video-expanded') && typeof window.toggleExpandedVideo === 'function') {
                        window.toggleExpandedVideo();
                    }
                    if (document.fullscreenElement && document.exitFullscreen) {
                        document.exitFullscreen();
                    } else if (document.webkitFullscreenElement && document.webkitExitFullscreen) {
                        document.webkitExitFullscreen();
                    }
                } catch(e) {}
            })();
            """.trimIndent(),
            null
        )
    }

    private fun setupMirrorSurfaceView() {
        mirrorSurfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (isMirrorModeActive && ScreenMirrorService.hasPermission()) {
                    ScreenMirrorService.attachSurface(
                        rootView.context,
                        holder.surface,
                        mirrorSurfaceView.width,
                        mirrorSurfaceView.height
                    )
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (isMirrorModeActive && ScreenMirrorService.hasPermission()) {
                    ScreenMirrorService.attachSurface(
                        rootView.context,
                        holder.surface,
                        width,
                        height
                    )
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                ScreenMirrorService.detachSurface(holder.surface)
            }
        })
    }

    /**
     * "📱 Ekran Yansıt" butonuna veya ana sayfa kartına basıldığında çağrılır.
     * - Araçta: Aracın kendi ekranını kesinlikle paylaşmaz! Araç Alıcı (Receiver) modunu aktif eder
     *   ve telefondan gelen ekran akışını araç ekranında gösterir.
     * - Telefonda: Telefon ekranını yakalayıp kablosuz olarak araca gönderme panelini açar.
     */
    fun startScreenMirroring() {
        RadioPlayerEngine.stop(rootView.context)
        inAppKeyboard.visibility = View.GONE
        ScreenMirrorService.startCarReceiver()

        if (ScreenMirrorService.isPhoneStreamReceiving()) {
            isWaitingForMirrorPermission = false
            isMirrorModeActive = true
            progressBar.visibility = View.GONE
            webView.keepMediaAlive = false
            webView.forcePauseForMirroring()
            webView.visibility = View.GONE
            mirrorSurfaceView.visibility = View.GONE
            mirrorImageView.visibility = View.VISIBLE
            setUiFullscreen(true)
            urlInput.setText("📱 Telefon Ekranı Yansıtılıyor")
            return
        }

        isWaitingForMirrorPermission = true
        isMirrorModeActive = true
        mirrorSurfaceView.visibility = View.GONE
        mirrorImageView.visibility = View.GONE
        webView.visibility = View.VISIBLE
        urlInput.setText("")
        urlInput.hint = "📱 Telefon Ekran Yansıtma Bekleniyor..."
        refreshMirrorHubPage()
    }

    private fun refreshMirrorHubPage() {
        webView.loadDataWithBaseURL(
            HOME_BASE_URL,
            buildMirrorPermissionHtml(),
            "text/html",
            "UTF-8",
            null
        )
    }

    /**
     * Ekran yansıtma görünümünü kapatıp tekrar WebView moduna döner.
     */
    fun stopScreenMirroringView() {
        isWaitingForMirrorPermission = false
        if (!isMirrorModeActive && mirrorSurfaceView.visibility != View.VISIBLE && mirrorImageView.visibility != View.VISIBLE) return
        isMirrorModeActive = false
        ScreenMirrorService.detachSurface(mirrorSurfaceView.holder.surface)
        mirrorSurfaceView.visibility = View.GONE
        mirrorImageView.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.keepMediaAlive = true
        webView.onResume()
        webView.resumeTimers()
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupWebView() {
        webView.setBackgroundColor(Color.parseColor("#0F1117"))
        webView.keepScreenOn = true
        webView.keepMediaAlive = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Görünmez olduğunda (yan ekran / navigasyon) renderer sürecinin önceliği düşürülmesin
            try {
                webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            } catch (_: Throwable) {
            }
        }

        webView.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                lastFocusedTargetIsUrlBar = false
                if (urlInput.hasFocus()) {
                    urlInput.clearFocus()
                }
                if (!v.hasFocus()) {
                    v.requestFocus()
                }
                updateTargetIndicatorButton()
                webView.evaluateJavascript("window.__senseysLastUserTouch = Date.now();", null)
            }
            false
        }

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.loadsImagesAutomatically = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        // Mobil görünüm için standart Chrome Android viewport ayarları (masaüstüne geçişi önler)
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = false
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.setSupportZoom(true)
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.setSupportMultipleWindows(false)
        settings.cacheMode = WebSettings.LOAD_DEFAULT

        val cleanMobileUa = buildGenuineMobileChromeUserAgent(rootView.context, settings.userAgentString)
        settings.userAgentString = cleanMobileUa

        configureAntiDetectionAndClientHints(settings, cleanMobileUa)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)
        clearYoutubeDesktopModeCookie(cookieManager)

        try {
            webView.addJavascriptInterface(IptvBridge(webView), "SenseysIptvBridge")
            webView.addJavascriptInterface(MediaSessionBridge(this), "SenseysMediaBridge")
            webView.addJavascriptInterface(
                RadioPlayerEngine.RadioBridge(rootView.context, webView),
                "SenseysRadioBridge"
            )
        } catch (_: Exception) {
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val targetUrl = request?.url?.toString() ?: return false
                if (targetUrl.startsWith("senseys://home")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    loadHomeDashboard()
                    return true
                }
                if (targetUrl.startsWith("senseys://menu")) {
                    toggleMenuDrawer()
                    return true
                }
                if (targetUrl.startsWith("senseys://livetv") || targetUrl.startsWith("senseys://tv")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    loadLiveTvHub()
                    return true
                }
                if (targetUrl.startsWith("senseys://radio")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    loadOnlineRadioHub()
                    return true
                }
                if (targetUrl.startsWith("senseys://mirror")) {
                    exitAllFullscreenModes()
                    startScreenMirroring()
                    return true
                }
                if (targetUrl.startsWith("senseys://settings")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    loadAndroidAutoSettingsHub()
                    return true
                }
                if (targetUrl.startsWith("senseys://assistant")) {
                    closeMenuDrawer()
                    startVoiceAssistant()
                    return true
                }
                if (targetUrl.startsWith("senseys://aa-action")) {
                    val cmd = request.url?.getQueryParameter("cmd").orEmpty()
                    handleAndroidAutoAction(cmd)
                    return true
                }
                if (targetUrl.startsWith("senseys://request-mirror-permission")) {
                    val carIp = request.url?.getQueryParameter("carIp")
                    if (!carIp.isNullOrBlank()) {
                        ScreenMirrorService.setTargetCarIp(carIp)
                    }
                    onRequestMirrorPermission?.invoke()
                    return true
                }
                if (targetUrl.startsWith("senseys://stop-phone-sender")) {
                    ScreenMirrorService.stopPhoneSender(rootView.context)
                    refreshMirrorHubPage()
                    return true
                }
                if (targetUrl.startsWith("http://") || targetUrl.startsWith("https://")) {
                    // YouTube masaüstü (www.youtube.com / app=desktop) yönlendirmelerini mobil (m.youtube.com) olarak tut
                    val rewritten = rewriteYoutubeToMobileIfNeeded(targetUrl)
                    if (rewritten != null) {
                        view?.loadUrl(rewritten)
                        return true
                    }
                    // Google girişi (accounts.google.com) dahil tüm standart HTTP/HTTPS geçişlerini
                    // WebView'in kendi doğal akışına bırak (Referer, POST ve OAuth çerez zincirini bozma!)
                    return false
                }
                if (targetUrl.startsWith("intent://")) {
                    // Spotify, Instagram, TikTok vb. siteler intent:// ile uygulamaya yönlendirmeye çalışırsa
                    // içindeki browser_fallback_url adresini yakalayıp tarayıcı içinde aç!
                    val fallbackMatch = Regex("S\\.browser_fallback_url=([^;]+)").find(targetUrl)
                    val fallbackUrl = fallbackMatch?.groupValues?.getOrNull(1)?.let { Uri.decode(it) }
                    if (!fallbackUrl.isNullOrBlank() && (fallbackUrl.startsWith("http://") || fallbackUrl.startsWith("https://"))) {
                        view?.loadUrl(fallbackUrl)
                    }
                    return true
                }
                // market:// veya spotify:// gibi harici uygulama şemalarını araç ekranında engelle
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                inAppKeyboard.visibility = View.GONE
                if (!url.isNullOrBlank() && !isRadioUrl(url) && RadioPlayerEngine.isRadioSessionActive()) {
                    RadioPlayerEngine.stop(rootView.context)
                }
                val isHome = url.isNullOrBlank() || url.startsWith(HOME_BASE_URL)
                progressBar.visibility = if (isHome) View.GONE else View.VISIBLE
                progressBar.progress = 15
                updateUrlBarText(url)
                updateAutoFullscreenOverlayState(url)
                injectDriveAndStealthScript(view)
                AdSkipper.inject(view)
                injectInputTrackerScript(view)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                progressBar.visibility = View.GONE
                updateUrlBarText(url)
                updateAutoFullscreenOverlayState(url)
                CookieManager.getInstance().flush()
                injectDriveAndStealthScript(view)
                AdSkipper.inject(view)
                injectInputTrackerScript(view)
                if (!url.isNullOrBlank() && url.startsWith(LIVETV_BASE_URL)) {
                    val chId = pendingLiveTvChannelId
                    val chQuery = pendingLiveTvChannelQuery
                    if (!chId.isNullOrBlank()) {
                        pendingLiveTvChannelId = null
                        pendingLiveTvChannelQuery = null
                        val qId = JSONObject.quote(chId)
                        view?.evaluateJavascript(
                            "if(typeof playChannelById==='function'){playChannelById($qId);}else{window.__senseysPendingTvChannelId=$qId;}",
                            null
                        )
                    } else if (!chQuery.isNullOrBlank()) {
                        pendingLiveTvChannelQuery = null
                        val qStr = JSONObject.quote(chQuery)
                        view?.evaluateJavascript(
                            """
                            (function(q) {
                                if (typeof channels !== 'undefined' && Array.isArray(channels) && typeof playChannelById === 'function') {
                                    var low = q.toLowerCase();
                                    for (var i = 0; i < channels.length; i++) {
                                        var cname = String(channels[i].name || '').toLowerCase();
                                        if (cname.indexOf(low) !== -1 || low.indexOf(cname.replace(' hd', '')) !== -1) {
                                            playChannelById(channels[i].id);
                                            return;
                                        }
                                    }
                                }
                                window.__senseysPendingTvQuery = q;
                            })($qStr);
                            """.trimIndent(),
                            null
                        )
                    }
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank() && !isRadioUrl(url) && RadioPlayerEngine.isRadioSessionActive()) {
                    RadioPlayerEngine.stop(rootView.context)
                }
                updateUrlBarText(url)
                updateAutoFullscreenOverlayState(url)
                injectDriveAndStealthScript(view)
                AdSkipper.inject(view)
                injectInputTrackerScript(view)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                val failedUrl = request?.url?.toString()
                if (request?.isForMainFrame == true &&
                    !failedUrl.isNullOrBlank() &&
                    failedUrl.startsWith(RADIO_WEB_URL)
                ) {
                    loadOnlineRadioHub(forceOfflineFallback = true)
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: android.webkit.WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                val failedUrl = request?.url?.toString()
                val statusCode = errorResponse?.statusCode ?: 200
                if (request?.isForMainFrame == true &&
                    statusCode >= 400 &&
                    !failedUrl.isNullOrBlank() &&
                    failedUrl.startsWith(RADIO_WEB_URL)
                ) {
                    loadOnlineRadioHub(forceOfflineFallback = true)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                if (newProgress in 1..99) {
                    if (progressBar.visibility != View.VISIBLE) {
                        progressBar.visibility = View.VISIBLE
                    }
                    progressBar.progress = newProgress
                } else {
                    progressBar.visibility = View.GONE
                }
                if (newProgress >= 30) {
                    injectDriveAndStealthScript(view)
                    AdSkipper.inject(view)
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                super.onReceivedTitle(view, title)
                val currentUrl = view?.url.orEmpty()
                if (!RadioPlayerEngine.isRadioSessionActive() &&
                    currentUrl.isNotBlank() &&
                    !currentUrl.startsWith(HOME_BASE_URL) &&
                    !currentUrl.startsWith(LIVETV_BASE_URL) &&
                    !isRadioUrl(currentUrl) &&
                    !currentUrl.startsWith(SETTINGS_BASE_URL) &&
                    !title.isNullOrBlank()
                ) {
                    val uri = try { Uri.parse(currentUrl) } catch (_: Exception) { null }
                    val host = uri?.host?.removePrefix("www.")?.removePrefix("m.") ?: "Web"
                    val cleanTitle = title.replace("- YouTube", "").replace("— YouTube", "").trim()
                    AndroidAutoManager.updateMediaSessionMetadata(
                        rootView.context,
                        cleanTitle,
                        host,
                        "Sensey's Web",
                        true
                    )
                }
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                val resources = request.resources ?: emptyArray()
                val needsAudio = resources.any { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }
                if (needsAudio) {
                    AndroidAutoManager.ensureRecordAudioPermission(rootView.context) {
                        mainHandler.post {
                            try {
                                request.grant(resources)
                            } catch (_: Exception) {
                            }
                        }
                    }
                } else {
                    mainHandler.post {
                        try {
                            request.grant(resources)
                        } catch (_: Exception) {
                        }
                    }
                }
            }

            override fun getDefaultVideoPoster(): Bitmap {
                return defaultVideoPosterBitmap
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customVideoView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                if (view == null) return

                customVideoView = view
                customVideoCallback = callback

                fullscreenContainer.removeAllViews()
                fullscreenContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                fullscreenContainer.visibility = View.VISIBLE
                topBar.visibility = View.GONE
                inAppKeyboard.visibility = View.GONE
                fullscreenOverlayControls.visibility = View.VISIBLE
                fullscreenOverlayControls.bringToFront()
            }

            override fun onHideCustomView() {
                exitCustomVideoFullscreen()
            }
        }
    }

    fun onYoutubeWatchEndedFromJs() {
        mainHandler.post {
            if (isAutoYoutubeFullscreen) {
                isAutoYoutubeFullscreen = false
                lastAutoFullscreenUrl = ""
                if (customVideoView == null) {
                    setUiFullscreen(false)
                }
            }
        }
    }

    /**
     * YouTube'da bir videoya tıklandığında (/watch?v=... veya /shorts/...)
     * cep telefonundaki gibi doğrudan tam ekran moduna geçer ve sağ üstte ✕ çıkış butonunu gösterir.
     * Video sayfasından çıkıldığında ise sağ üstteki ✕ butonunu otomatik gizler (diğer butonlarla çakışmasını önler).
     */
    private fun updateAutoFullscreenOverlayState(url: String?) {
        val current = url.orEmpty()
        val isYoutubeWatch = current.contains("youtube.com/watch") || current.contains("youtube.com/shorts/")
        if (isYoutubeWatch) {
            if (current != lastAutoFullscreenUrl) {
                lastAutoFullscreenUrl = current
                isAutoYoutubeFullscreen = true
                setUiFullscreen(true)
            }
        } else {
            lastAutoFullscreenUrl = ""
            if (isAutoYoutubeFullscreen) {
                isAutoYoutubeFullscreen = false
                if (customVideoView == null) {
                    setUiFullscreen(false)
                }
            }
        }
    }

    /**
     * Cihazın gerçek Android sürümü ve WebView Chromium sürümüyle %100 uyumlu
     * (ancak "; wv" ve "Version/4.0" WebView işaretleri temizlenmiş) mobil Chrome User-Agent üretir.
     * Bu sayede Google BotGuard (Oturum Açma) donanım/GPU/dokunmatik uyuşmazlığı nedeniyle hata vermez
     * ve YouTube masaüstü yerine mobil arayüzde (m.youtube.com) açılır.
     */
    private fun buildGenuineMobileChromeUserAgent(context: Context, fallbackUa: String?): String {
        val rawUa = try {
            WebSettings.getDefaultUserAgent(context)
        } catch (_: Exception) {
            fallbackUa.orEmpty()
        }.ifBlank {
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }

        var cleaned = rawUa
            .replace("; wv)", ")")
            .replace("; wv;", ";")
            .replace(Regex("\\bwv\\b\\s*"), "")
            .replace(Regex("Version/\\d+\\.\\d+\\s*"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (!cleaned.contains("Mobile Safari")) {
            cleaned = cleaned.replace("Safari/537.36", "Mobile Safari/537.36")
        }
        return cleaned
    }

    /**
     * Önceki sürümden kalan ve YouTube'u masaüstü görünümüne (f6=400 / app=desktop) zorlayan
     * PREF çerezini mobil görünümle sıfırlar.
     */
    private fun clearYoutubeDesktopModeCookie(cookieManager: CookieManager) {
        try {
            val existing = cookieManager.getCookie("https://www.youtube.com").orEmpty()
            if (existing.contains("f6=") || existing.contains("app=desktop")) {
                cookieManager.setCookie(
                    "https://.youtube.com",
                    "PREF=hl=tr; Domain=.youtube.com; Path=/; Secure"
                )
                cookieManager.flush()
            }
        } catch (_: Exception) {
        }
    }

    /**
     * www.youtube.com veya ?app=desktop bağlantılarını mobil m.youtube.com adresine dönüştürür.
     */
    private fun rewriteYoutubeToMobileIfNeeded(url: String): String? {
        return try {
            val uri = Uri.parse(url)
            val host = uri.host?.lowercase() ?: return null
            val hasDesktopParam = uri.getQueryParameter("app") == "desktop"
            if (host == "www.youtube.com" || host == "youtube.com" || hasDesktopParam) {
                val builder = uri.buildUpon().authority("m.youtube.com")
                if (hasDesktopParam) {
                    builder.clearQuery()
                    for (name in uri.queryParameterNames) {
                        if (name != "app" && name != "persist_app") {
                            for (valItem in uri.getQueryParameters(name)) {
                                builder.appendQueryParameter(name, valItem)
                            }
                        }
                    }
                }
                builder.build().toString()
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun exitCustomVideoFullscreen() {
        val view = customVideoView ?: return
        fullscreenContainer.removeView(view)
        fullscreenContainer.visibility = View.GONE
        customVideoView = null
        customVideoCallback?.onCustomViewHidden()
        customVideoCallback = null

        if (!isUiFullscreen) {
            topBar.visibility = View.VISIBLE
            fullscreenOverlayControls.visibility = View.GONE
        } else {
            fullscreenOverlayControls.visibility = View.VISIBLE
            fullscreenOverlayControls.bringToFront()
        }
    }

    private fun setUiFullscreen(fullscreen: Boolean) {
        isUiFullscreen = fullscreen
        if (fullscreen) {
            topBar.visibility = View.GONE
            inAppKeyboard.visibility = View.GONE
            fullscreenOverlayControls.visibility = View.VISIBLE
            fullscreenOverlayControls.bringToFront()
        } else {
            val hideOuterTopBar = isRadioUrl(webView.url) || (webView.url?.startsWith(LIVETV_BASE_URL) == true)
            topBar.visibility = if (hideOuterTopBar) View.GONE else View.VISIBLE
            if (customVideoView != null) {
                fullscreenOverlayControls.visibility = View.VISIBLE
                fullscreenOverlayControls.bringToFront()
            } else {
                fullscreenOverlayControls.visibility = View.GONE
            }
        }
        val overlayVisible = (fullscreenOverlayControls.visibility == View.VISIBLE)
        try {
            webView.evaluateJavascript(
                "if (document.documentElement) document.documentElement.classList.toggle('senseys-native-fs', $overlayVisible);",
                null
            )
        } catch (_: Exception) {
        }
    }

    private fun updateUrlBarText(url: String?) {
        if (isMirrorModeActive) {
            urlInput.setText("📱 Telefon Ekranı Yansıtılıyor")
            return
        }
        if (!url.isNullOrBlank() && url.startsWith(LIVETV_BASE_URL)) {
            topBar.visibility = View.GONE
            fullscreenOverlayControls.visibility = View.GONE
            if (!urlInput.hasFocus()) {
                urlInput.setText("")
                urlInput.hint = "📺 Canlı TV & IPTV — Ulusal • Haber • Spor • Belgesel • M3U"
            }
            return
        }
        if (isRadioUrl(url)) {
            topBar.visibility = View.GONE
            fullscreenOverlayControls.visibility = View.GONE
            if (!urlInput.hasFocus()) {
                urlInput.setText("")
                urlInput.hint = "📻 Online Radyo — Canlı Radyo İstasyonları"
            }
            return
        } else if (!isUiFullscreen && customVideoView == null && !isMirrorModeActive) {
            topBar.visibility = View.VISIBLE
        }
        if (!url.isNullOrBlank() && url.startsWith(SETTINGS_BASE_URL)) {
            if (!urlInput.hasFocus()) {
                urlInput.setText("")
                urlInput.hint = "⚙️ Ayarlar — Android Auto & Shizuku Kurulum Merkezi"
            }
            return
        }
        if (url.isNullOrBlank() || url.startsWith(HOME_BASE_URL) || url == "about:blank") {
            if (!urlInput.hasFocus()) {
                urlInput.setText("")
                urlInput.hint = "Ana Ekran — URL veya arama girin..."
            }
        } else if (!urlInput.hasFocus()) {
            urlInput.setText(url)
        }
    }

    fun navigateFromUrlBar() {
        val rawText = urlInput.text?.toString()?.trim().orEmpty()
        if (rawText.isEmpty()) return
        inAppKeyboard.visibility = View.GONE
        urlInput.clearFocus()
        stopScreenMirroringView()
        loadUrl(rawText)
    }

    fun loadUrl(input: String) {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return

        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        stopScreenMirroringView()

        if (trimmed.equals("senseys://home", ignoreCase = true)) {
            exitAllFullscreenModes()
            loadHomeDashboard()
            return
        }
        if (trimmed.equals("senseys://livetv", ignoreCase = true) || trimmed.equals("senseys://tv", ignoreCase = true)) {
            exitAllFullscreenModes()
            loadLiveTvHub()
            return
        }
        if (trimmed.equals("senseys://radio", ignoreCase = true)) {
            exitAllFullscreenModes()
            loadOnlineRadioHub()
            return
        }
        if (trimmed.equals("senseys://mirror", ignoreCase = true)) {
            exitAllFullscreenModes()
            startScreenMirroring()
            return
        }
        if (trimmed.equals("senseys://settings", ignoreCase = true)) {
            exitAllFullscreenModes()
            loadAndroidAutoSettingsHub()
            return
        }
        if (trimmed.equals("senseys://assistant", ignoreCase = true)) {
            closeMenuDrawer()
            startVoiceAssistant()
            return
        }

        val rawUrl = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.contains(" ") || !trimmed.contains(".") -> {
                "https://www.google.com/search?q=" + Uri.encode(trimmed)
            }
            else -> "https://$trimmed"
        }

        val finalUrl = rewriteYoutubeToMobileIfNeeded(rawUrl) ?: rawUrl

        if (!isRadioUrl(finalUrl)) {
            RadioPlayerEngine.stop(rootView.context)
        }

        lastFocusedTargetIsUrlBar = false
        updateTargetIndicatorButton()
        webView.keepMediaAlive = true
        webView.loadUrl(finalUrl)
    }

    @SuppressLint("RequiresFeature")
    private fun configureAntiDetectionAndClientHints(settings: WebSettings, userAgent: String) {
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                val chromeMatch = Regex("Chrome/(\\d+)\\.(\\d+\\.\\d+\\.\\d+)").find(userAgent)
                val majorVer = chromeMatch?.groupValues?.getOrNull(1) ?: "124"
                val fullVer = chromeMatch?.let { "${it.groupValues[1]}.${it.groupValues[2]}" } ?: "124.0.6367.82"

                // "Android WebView" markasını Sec-CH-UA başlığından kaldırıp gerçek Android Chrome olarak tanıt
                val brandList = listOf(
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Chromium")
                        .setMajorVersion(majorVer)
                        .setFullVersion(fullVer)
                        .build(),
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Google Chrome")
                        .setMajorVersion(majorVer)
                        .setFullVersion(fullVer)
                        .build(),
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Not-A.Brand")
                        .setMajorVersion("99")
                        .setFullVersion("99.0.0.0")
                        .build()
                )
                val metadata = UserAgentMetadata.Builder()
                    .setBrandVersionList(brandList)
                    .setPlatform("Android")
                    .setPlatformVersion("${Build.VERSION.RELEASE}.0")
                    .setModel(Build.MODEL ?: "")
                    .setMobile(true)
                    .build()
                WebSettingsCompat.setUserAgentMetadata(settings, metadata)
            }
        } catch (_: Exception) {
        }

        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    DRIVE_AND_STEALTH_SCRIPT,
                    setOf("*")
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun injectDriveAndStealthScript(view: WebView?) {
        val overlayVisible = (fullscreenOverlayControls.visibility == View.VISIBLE)
        view?.evaluateJavascript(DRIVE_AND_STEALTH_SCRIPT, null)
        view?.evaluateJavascript(
            "if (document.documentElement) document.documentElement.classList.toggle('senseys-native-fs', $overlayVisible);",
            null
        )
    }

    fun loadHomeDashboard() {
        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        RadioPlayerEngine.stop(rootView.context)
        exitAllFullscreenModes()
        stopScreenMirroringView()
        lastFocusedTargetIsUrlBar = false
        updateTargetIndicatorButton()
        urlInput.setText("")
        urlInput.hint = "Ana Ekran — URL veya arama girin..."
        webView.loadDataWithBaseURL(
            HOME_BASE_URL,
            buildHomeDashboardHtml(),
            "text/html",
            "UTF-8",
            null
        )
    }

    fun loadLiveTvHub() {
        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        RadioPlayerEngine.stop(rootView.context)
        exitAllFullscreenModes()
        stopScreenMirroringView()
        lastFocusedTargetIsUrlBar = false
        updateTargetIndicatorButton()
        urlInput.setText("")
        urlInput.hint = "📺 Canlı TV & IPTV — Ulusal • Haber • Spor • Belgesel • M3U"
        topBar.visibility = View.GONE
        fullscreenOverlayControls.visibility = View.GONE
        webView.keepMediaAlive = true
        webView.loadDataWithBaseURL(
            LIVETV_BASE_URL,
            LiveTvHub.buildLiveTvHtml(),
            "text/html",
            "UTF-8",
            null
        )
    }

    fun loadOnlineRadioHub(forceOfflineFallback: Boolean = false) {
        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        exitAllFullscreenModes()
        stopScreenMirroringView()
        lastFocusedTargetIsUrlBar = false
        updateTargetIndicatorButton()
        urlInput.setText("")
        urlInput.hint = "📻 Online Radyo — Canlı Radyo İstasyonları"
        topBar.visibility = View.GONE
        fullscreenOverlayControls.visibility = View.GONE
        webView.keepMediaAlive = true
        RadioPlayerEngine.attachWebView(rootView.context, webView)
        if (forceOfflineFallback) {
            webView.loadDataWithBaseURL(
                RADIO_BASE_URL,
                buildOnlineRadioHtml(),
                "text/html",
                "UTF-8",
                null
            )
        } else {
            webView.loadUrl(RADIO_WEB_URL)
        }
    }

    fun loadAndroidAutoSettingsHub() {
        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        RadioPlayerEngine.stop(rootView.context)
        exitAllFullscreenModes()
        stopScreenMirroringView()
        lastFocusedTargetIsUrlBar = false
        updateTargetIndicatorButton()
        urlInput.setText("")
        urlInput.hint = "⚙️ Ayarlar — Android Auto & Shizuku Kurulum Merkezi"
        refreshAndroidAutoSettingsPage()
    }

    private fun refreshAndroidAutoSettingsPage() {
        webView.loadDataWithBaseURL(
            SETTINGS_BASE_URL,
            buildAndroidAutoSettingsHtml(),
            "text/html",
            "UTF-8",
            null
        )
    }

    private fun handleAndroidAutoAction(cmd: String) {
        val ctx = rootView.context
        when (cmd) {
            "shizuku-fix" -> {
                AndroidAutoManager.runShizukuSetupAndFix(ctx) { _, _ ->
                    refreshAndroidAutoSettingsPage()
                }
                refreshAndroidAutoSettingsPage()
            }
            "hybrid-install" -> {
                AndroidAutoManager.launchHybridPlayStoreReinstall(ctx)
                refreshAndroidAutoSettingsPage()
            }
            "request-shizuku" -> {
                AndroidAutoManager.requestShizukuPermission(ctx) { _ ->
                    refreshAndroidAutoSettingsPage()
                }
                refreshAndroidAutoSettingsPage()
            }
            "open-shizuku" -> {
                AndroidAutoManager.openOrInstallShizuku(ctx)
            }
            "open-aa-settings" -> {
                AndroidAutoManager.openAndroidAutoSettings(ctx)
            }
            "open-dev-options" -> {
                AndroidAutoManager.openDeveloperOptions(ctx)
            }
            "ignore-battery" -> {
                AndroidAutoManager.requestIgnoreBatteryOptimizations(ctx)
                mainHandler.postDelayed({ refreshAndroidAutoSettingsPage() }, 1200L)
            }
            "toggle-drive-bypass" -> {
                val next = !AndroidAutoManager.isDriveBypassEnabled(ctx)
                AndroidAutoManager.setDriveBypassEnabled(ctx, next)
                refreshAndroidAutoSettingsPage()
            }
            "toggle-media-session" -> {
                val next = !AndroidAutoManager.isMediaSessionKeepAliveEnabled(ctx)
                AndroidAutoManager.setMediaSessionKeepAliveEnabled(ctx, next)
                refreshAndroidAutoSettingsPage()
            }
            "toggle-unlimited-touch" -> {
                val next = !AndroidAutoManager.isUnlimitedTouchEnabled(ctx)
                AndroidAutoManager.setUnlimitedTouchEnabled(ctx, next)
                refreshAndroidAutoSettingsPage()
            }
            "toggle-fullscreen-projection" -> {
                val next = !AndroidAutoManager.isFullscreenProjectionEnabled(ctx)
                AndroidAutoManager.setFullscreenProjectionEnabled(ctx, next)
                refreshAndroidAutoSettingsPage()
            }
            "toggle-auto-video-resume" -> {
                val next = !AndroidAutoManager.isAutoVideoResumeEnabled(ctx)
                AndroidAutoManager.setAutoVideoResumeEnabled(ctx, next)
                refreshAndroidAutoSettingsPage()
            }
            "dismiss-banner" -> {
                AndroidAutoManager.setSetupBannerDismissed(ctx, true)
                loadHomeDashboard()
            }
            "refresh" -> {
                AndroidAutoManager.tryRequestShizukuBinderFromManager(ctx)
                refreshAndroidAutoSettingsPage()
            }
        }
    }

    /**
     * Geri butonuna basıldığında tam ekrandaysa tam ekrandan çıkar,
     * ekran yansıtma modundaysa WebView'e döner, klavye açıksa kapatır,
     * WebView geçmişi varsa geri döner.
     */
    fun handleBackPress(): Boolean {
        if (menuDrawer.visibility == View.VISIBLE) {
            closeMenuDrawer()
            return true
        }
        if (customVideoView != null) {
            exitCustomVideoFullscreen()
            return true
        }
        if (isUiFullscreen) {
            exitAllFullscreenModes()
            return true
        }
        if (isMirrorModeActive || isWaitingForMirrorPermission) {
            stopScreenMirroringView()
            loadHomeDashboard()
            return true
        }
        if (inAppKeyboard.visibility == View.VISIBLE) {
            inAppKeyboard.visibility = View.GONE
            return true
        }
        val currentUrl = webView.url.orEmpty()
        if (isRadioUrl(currentUrl)) {
            loadHomeDashboard()
            return true
        }
        if (webView.canGoBack()) {
            webView.goBack()
            return true
        }
        if (currentUrl.isNotEmpty() && (
                currentUrl.startsWith(LIVETV_BASE_URL) ||
                    isRadioUrl(currentUrl) ||
                    currentUrl.startsWith(SETTINGS_BASE_URL) ||
                    !currentUrl.startsWith(HOME_BASE_URL)
                )
        ) {
            loadHomeDashboard()
            return true
        }
        return false
    }

    fun toggleInAppKeyboard(forceShow: Boolean? = null) {
        mainHandler.post {
            val shouldShow = forceShow ?: (inAppKeyboard.visibility != View.VISIBLE)
            if (shouldShow) {
                // İki klavyenin aynı anda açılmasını kesin olarak engelle:
                // Dahili klavye açıldığında sistem klavyesini kapat.
                hideSystemSoftKeyboard()
                inAppKeyboard.visibility = View.VISIBLE
            } else {
                inAppKeyboard.visibility = View.GONE
            }
            updateTargetIndicatorButton()
        }
    }

    private fun showSystemSoftKeyboard(targetView: View) {
        try {
            inAppKeyboard.visibility = View.GONE
            if (!targetView.hasFocus()) {
                targetView.requestFocus()
            }
            val imm = rootView.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(targetView, InputMethodManager.SHOW_IMPLICIT)
        } catch (_: Exception) {
        }
    }

    private fun hideSystemSoftKeyboard() {
        try {
            val imm = rootView.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(rootView.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    private fun setupInAppKeyboard() {
        btnKbTargetToggle.isFocusable = false
        btnKbTargetToggle.isFocusableInTouchMode = false
        btnKbClear.isFocusable = false
        btnKbClear.isFocusableInTouchMode = false
        btnKbVoice.isFocusable = false
        btnKbVoice.isFocusableInTouchMode = false
        btnKbHide.isFocusable = false
        btnKbHide.isFocusableInTouchMode = false

        btnKbVoice.setOnClickListener {
            startNativeVoiceSearch("keyboard")
        }

        btnKbTargetToggle.setOnClickListener {
            keyboardTarget = when (keyboardTarget) {
                KeyboardTarget.AUTO -> KeyboardTarget.WEB_VIEW
                KeyboardTarget.WEB_VIEW -> KeyboardTarget.URL_BAR
                KeyboardTarget.URL_BAR -> KeyboardTarget.AUTO
            }
            if (keyboardTarget == KeyboardTarget.URL_BAR) {
                urlInput.requestFocus()
                lastFocusedTargetIsUrlBar = true
            } else if (keyboardTarget == KeyboardTarget.WEB_VIEW) {
                urlInput.clearFocus()
                webView.requestFocus()
                lastFocusedTargetIsUrlBar = false
            }
            updateTargetIndicatorButton()
        }

        btnKbClear.setOnClickListener {
            if (shouldSendToUrlBar()) {
                urlInput.setText("")
            } else {
                clearWebViewInput()
            }
        }

        btnKbHide.setOnClickListener {
            inAppKeyboard.visibility = View.GONE
        }

        keyboardRowsContainer.removeAllViews()
        letterButtons.clear()

        val row1 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "⌫")
        val row2 = listOf("q", "w", "e", "r", "t", "y", "u", "ı", "o", "p", "ğ", "ü")
        val row3 = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ş", "i")
        val row4 = listOf("⇧", "z", "x", "c", "v", "b", "n", "m", "ö", "ç", ".")
        val row5 = listOf(".com", "/", "-", "@", "_", "BOŞLUK", "ARA / GİT ↵")

        keyboardRowsContainer.addView(buildKeyboardRow(row1))
        keyboardRowsContainer.addView(buildKeyboardRow(row2))
        keyboardRowsContainer.addView(buildKeyboardRow(row3))
        keyboardRowsContainer.addView(buildKeyboardRow(row4))
        keyboardRowsContainer.addView(buildKeyboardRow(row5))

        updateTargetIndicatorButton()
    }

    private fun buildKeyboardRow(keys: List<String>): LinearLayout {
        val context = rootView.context
        val rowLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(28)
            ).apply {
                topMargin = dpToPx(1)
                bottomMargin = dpToPx(1)
            }
        }

        for (key in keys) {
            val weight = when (key) {
                "BOŞLUK" -> 3.0f
                "ARA / GİT ↵" -> 2.0f
                "⌫", "⇧", ".com" -> 1.4f
                else -> 1.0f
            }

            val button = Button(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    weight
                ).apply {
                    marginStart = dpToPx(1)
                    marginEnd = dpToPx(1)
                }
                isAllCaps = false
                // Klavye tuşlarına basıldığında WebView içindeki input odağının kaybolmaması için:
                isFocusable = false
                isFocusableInTouchMode = false
                setPadding(0, 0, 0, 0)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (key.length > 2) 10f else 13f)
                text = key

                val bgColor = when (key) {
                    "ARA / GİT ↵" -> "#00897B"
                    "⌫" -> "#C62828"
                    "⇧" -> "#3949AB"
                    "BOŞLUK" -> "#2D3346"
                    else -> "#232837"
                }
                backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor(bgColor))

                setOnClickListener {
                    onVirtualKeyPressed(key)
                }
            }

            if (key.length == 1 && key[0].isLetter()) {
                letterButtons.add(button)
            }

            rowLayout.addView(button)
        }

        return rowLayout
    }

    private fun onVirtualKeyPressed(key: String) {
        when (key) {
            "⇧" -> {
                isShiftEnabled = !isShiftEnabled
                updateShiftKeys()
            }
            "⌫" -> {
                if (shouldSendToUrlBar()) {
                    deleteCharFromUrlBar()
                } else {
                    sendBackspaceToWebView()
                }
            }
            "BOŞLUK" -> {
                sendTextToActiveTarget(" ")
            }
            "ARA / GİT ↵" -> {
                if (shouldSendToUrlBar()) {
                    navigateFromUrlBar()
                } else {
                    sendEnterToWebView()
                }
            }
            else -> {
                val output = if (key.length == 1 && key[0].isLetter()) {
                    if (isShiftEnabled) uppercaseTurkish(key) else key
                } else {
                    key
                }
                sendTextToActiveTarget(output)
                if (isShiftEnabled) {
                    isShiftEnabled = false
                    updateShiftKeys()
                }
            }
        }
    }

    private fun updateShiftKeys() {
        for (btn in letterButtons) {
            val current = btn.text.toString()
            btn.text = if (isShiftEnabled) uppercaseTurkish(current) else lowercaseTurkish(current)
        }
    }

    private fun uppercaseTurkish(value: String): String {
        return when (value) {
            "i" -> "İ"
            "ı" -> "I"
            "ğ" -> "Ğ"
            "ü" -> "Ü"
            "ş" -> "Ş"
            "ö" -> "Ö"
            "ç" -> "Ç"
            else -> value.uppercase()
        }
    }

    private fun lowercaseTurkish(value: String): String {
        return when (value) {
            "İ" -> "i"
            "I" -> "ı"
            "Ğ" -> "ğ"
            "Ü" -> "ü"
            "Ş" -> "ş"
            "Ö" -> "ö"
            "Ç" -> "ç"
            else -> value.lowercase()
        }
    }

    private fun shouldSendToUrlBar(): Boolean {
        return when (keyboardTarget) {
            KeyboardTarget.URL_BAR -> true
            KeyboardTarget.WEB_VIEW -> false
            KeyboardTarget.AUTO -> lastFocusedTargetIsUrlBar || urlInput.hasFocus()
        }
    }

    private fun updateTargetIndicatorButton() {
        val label = when (keyboardTarget) {
            KeyboardTarget.AUTO -> {
                val activeName = if (lastFocusedTargetIsUrlBar || urlInput.hasFocus()) "Adres Çubuğu" else "Web Sayfası"
                "Hedef: Otomatik ($activeName)"
            }
            KeyboardTarget.WEB_VIEW -> "Hedef: Web Sayfası (Arama/Input)"
            KeyboardTarget.URL_BAR -> "Hedef: Üst Adres Çubuğu"
        }
        btnKbTargetToggle.text = label
    }

    private fun sendTextToActiveTarget(text: String) {
        if (shouldSendToUrlBar()) {
            insertTextIntoUrlBar(text)
        } else {
            sendTextToWebView(text)
        }
    }

    private fun insertTextIntoUrlBar(text: String) {
        if (!urlInput.hasFocus()) {
            urlInput.requestFocus()
            urlInput.setSelection(urlInput.text?.length ?: 0)
        }
        val start = urlInput.selectionStart.coerceAtLeast(0)
        val end = urlInput.selectionEnd.coerceAtLeast(0)
        urlInput.text?.replace(minOf(start, end), maxOf(start, end), text)
    }

    private fun deleteCharFromUrlBar() {
        val editable = urlInput.text ?: return
        if (editable.isEmpty()) return
        val start = urlInput.selectionStart.coerceAtLeast(0)
        val end = urlInput.selectionEnd.coerceAtLeast(0)
        if (start != end) {
            editable.delete(minOf(start, end), maxOf(start, end))
        } else if (start > 0) {
            editable.delete(start - 1, start)
        } else {
            editable.delete(editable.length - 1, editable.length)
        }
    }

    /**
     * Web sayfası içindeki bir arama kutusuna veya input alanına tıklandığında / odaklandığında
     * ana thread (UI thread) üzerinde YALNIZCA tek bir klavye (sistem klavyesi) açar;
     * arka planda ikinci bir klavye (inAppKeyboard) açılmasını kesin olarak engeller.
     */
    private fun onWebViewInputFocusedFromJs() {
        mainHandler.post {
            if (isMirrorModeActive || customVideoView != null) return@post
            lastFocusedTargetIsUrlBar = false
            updateTargetIndicatorButton()
            closeMenuDrawer()
            // İkinci klavyenin arka planda açılıp ekranı kilitlemesini önle:
            // Otomatik olarak yalnızca sistem klavyesini tetikle, inAppKeyboard'u kapalı tut.
            inAppKeyboard.visibility = View.GONE
            showSystemSoftKeyboard(webView)
        }
    }

    private fun onWebViewInputBlurredFromJs() {
        mainHandler.post {
            if (inAppKeyboard.visibility == View.VISIBLE) {
                inAppKeyboard.visibility = View.GONE
            }
        }
    }

    /**
     * Android yerleşik SpeechRecognizer ile Türkçe/Çok Dilli sesli arama başlatır.
     * Mikrofon izni yoksa önce izin ister (veya Shizuku ile otomatik tanımlar), ardından
     * konuşulan metni YouTube arama kutusuna / aktif input alanına yazıp aramayı başlatır.
     */
    private fun startNativeVoiceSearch(hint: String) {
        mainHandler.post {
            val ctx = rootView.context
            if (isVoiceListening) {
                stopNativeVoiceSearch()
                return@post
            }

            if (hint == "assistant") {
                initTtsIfNeeded()
                RadioPlayerEngine.setDuckingVolume(true)
            }

            inAppKeyboard.visibility = View.GONE
            hideSystemSoftKeyboard()

            AndroidAutoManager.ensureRecordAudioPermission(ctx) { granted ->
                mainHandler.post {
                    if (!granted) {
                        Toast.makeText(
                            ctx,
                            "🎤 Sesli arama için Mikrofon izni gerekiyor. Lütfen izin verin.",
                            Toast.LENGTH_LONG
                        ).show()
                        return@post
                    }

                    try {
                        stopNativeVoiceSearch()
                        activeVoiceHint = hint

                        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
                            Toast.makeText(
                                ctx,
                                "⚠️ Cihazda Google Ses Tanıma servisi bulunamadı.",
                                Toast.LENGTH_SHORT
                            ).show()
                            return@post
                        }

                        val recognizer = SpeechRecognizer.createSpeechRecognizer(ctx)
                        speechRecognizer = recognizer

                        recognizer.setRecognitionListener(object : RecognitionListener {
                            override fun onReadyForSpeech(params: Bundle?) {
                                isVoiceListening = true
                                updateVoiceUiState(true)
                                Toast.makeText(ctx, "🎤 Dinleniyor... Lütfen konuşun", Toast.LENGTH_SHORT).show()
                            }

                            override fun onBeginningOfSpeech() {}
                            override fun onRmsChanged(rmsdB: Float) {}
                            override fun onBufferReceived(buffer: ByteArray?) {}

                            override fun onEndOfSpeech() {
                                updateVoiceUiState(false)
                            }

                            override fun onError(error: Int) {
                                isVoiceListening = false
                                updateVoiceUiState(false)
                                val msg = when (error) {
                                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "🎤 Mikrofon izni reddedildi. Ayarlardan mikrofon izni verin."
                                    SpeechRecognizer.ERROR_NO_MATCH -> "🎤 Ses algılanamadı, lütfen tekrar deneyin."
                                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "🎤 Konuşma süresi doldu."
                                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "🎤 Ağ hatası: Ses tanıma bağlantısı kurulamadı."
                                    else -> "🎤 Sesli arama tamamlanamadı (Kod: $error)"
                                }
                                if (error != SpeechRecognizer.ERROR_CLIENT) {
                                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                                }
                            }

                            override fun onResults(results: Bundle?) {
                                isVoiceListening = false
                                updateVoiceUiState(false)
                                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                val spokenText = matches?.firstOrNull()?.trim().orEmpty()
                                if (spokenText.isNotEmpty()) {
                                    deliverVoiceResultToWebView(spokenText, activeVoiceHint)
                                }
                            }

                            override fun onPartialResults(partialResults: Bundle?) {}
                            override fun onEvent(eventType: Int, params: Bundle?) {}
                        })

                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR")
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "tr-TR")
                            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
                        }

                        isVoiceListening = true
                        updateVoiceUiState(true)
                        recognizer.startListening(intent)
                    } catch (e: Exception) {
                        isVoiceListening = false
                        updateVoiceUiState(false)
                        Toast.makeText(ctx, "🎤 Sesli arama başlatılamadı: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun stopNativeVoiceSearch() {
        isVoiceListening = false
        updateVoiceUiState(false)
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    private fun updateVoiceUiState(listening: Boolean) {
        mainHandler.post {
            if (!listening) {
                RadioPlayerEngine.setDuckingVolume(false)
            }
            val isAsm = listening && activeVoiceHint == "assistant"
            val isSearch = listening && activeVoiceHint != "assistant"
            btnVoiceSearch.text = if (isSearch) "🔴" else "🎤"
            btnKbVoice.text = if (isSearch) "🔴 Dinleniyor..." else "🎤 Sesli Ara"
            btnChrome.text = if (isAsm) "🔴   Dinleniyor..." else "🎙️   Sesli Asistan"
            webView.evaluateJavascript(
                "if(typeof window.__updateAssistantCardState==='function')window.__updateAssistantCardState($isAsm);",
                null
            )
        }
    }

    fun startVoiceAssistant() {
        startNativeVoiceSearch("assistant")
    }

    private fun initTtsIfNeeded() {
        if (ttsEngine != null) return
        try {
            val ctx = rootView.context.applicationContext
            ttsEngine = TextToSpeech(ctx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val trLocale = java.util.Locale("tr", "TR")
                    val res = ttsEngine?.setLanguage(trLocale)
                    isTtsReady = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun speakAssistantFeedback(message: String) {
        initTtsIfNeeded()
        mainHandler.post {
            try {
                if (isTtsReady) {
                    ttsEngine?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "senseys_assistant_tts")
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun normalizeTurkishVoiceCommand(raw: String): String {
        return raw.lowercase(java.util.Locale("tr", "TR"))
            .replace('ç', 'c')
            .replace('ğ', 'g')
            .replace('ı', 'i')
            .replace('i', 'i')
            .replace('ö', 'o')
            .replace('ş', 's')
            .replace('ü', 'u')
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun handleVoiceAssistantCommand(spokenText: String) {
        val ctx = rootView.context
        val rawTrimmed = spokenText.trim()
        if (rawTrimmed.isEmpty()) return

        val norm = normalizeTurkishVoiceCommand(rawTrimmed)
        val compact = norm.replace(" ", "")

        // 1. Uygulamayı Kapatma Komutları
        if (norm.contains("uygulamayi kapat") ||
            norm.contains("uygulamadan cik") ||
            norm.contains("programi kapat") ||
            norm.contains("cikis yap") ||
            norm == "kapat" ||
            norm == "cikis"
        ) {
            Toast.makeText(ctx, "🎙️ Uygulama kapatılıyor, iyi yolculuklar!", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Uygulama kapatılıyor, iyi yolculuklar")
            RadioPlayerEngine.stop(ctx)
            mainHandler.postDelayed({
                val act = ctx as? android.app.Activity
                if (act != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        act.finishAndRemoveTask()
                    } else {
                        act.finish()
                    }
                }
            }, 600L)
            return
        }

        // 2. Ana Ekrana Dönme Komutları
        if (norm.contains("ana ekran") ||
            norm.contains("ana sayfa") ||
            norm.contains("ana menu") ||
            norm.contains("baslangic") ||
            compact == "anasayfa" ||
            compact == "anaekran"
        ) {
            Toast.makeText(ctx, "🎙️ Ana ekrana dönülüyor", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Ana ekrana dönülüyor")
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadHomeDashboard()
            return
        }

        // 3. Geri Gitme Komutları
        if (norm == "geri" || norm == "geri git" || norm == "geri don" || norm == "onceki sayfa") {
            Toast.makeText(ctx, "🎙️ Geri dönülüyor", Toast.LENGTH_SHORT).show()
            handleBackPress()
            return
        }

        // 4. Medya Durdur / Devam Et / Sonraki / Önceki / Ses Kontrolü
        if (norm == "durdur" || norm == "duraklat" || norm == "sesi kes" || norm == "muzigi durdur" || norm == "radyoyu durdur" || norm == "yayini durdur") {
            Toast.makeText(ctx, "🎙️ Yayın duraklatıldı", Toast.LENGTH_SHORT).show()
            if (RadioPlayerEngine.isRadioSessionActive()) {
                RadioPlayerEngine.pause(ctx)
            } else {
                mediaSessionCallbackListener.onPause()
            }
            return
        }

        if (norm == "devam et" || norm == "oynat" || norm == "cal" || norm == "baslat") {
            Toast.makeText(ctx, "🎙️ Oynatılıyor", Toast.LENGTH_SHORT).show()
            if (RadioPlayerEngine.isRadioSessionActive()) {
                RadioPlayerEngine.resume(ctx)
            } else {
                mediaSessionCallbackListener.onPlay()
            }
            return
        }

        if (norm.contains("sonraki kanal") || norm.contains("sonraki radyo") || norm == "sonraki" || norm == "siradaki") {
            Toast.makeText(ctx, "🎙️ Sonraki kanal", Toast.LENGTH_SHORT).show()
            if (RadioPlayerEngine.isRadioSessionActive()) {
                RadioPlayerEngine.nextStation(ctx)
            } else {
                mediaSessionCallbackListener.onSkipToNext()
            }
            return
        }

        if (norm.contains("onceki kanal") || norm.contains("onceki radyo") || norm == "onceki") {
            Toast.makeText(ctx, "🎙️ Önceki kanal", Toast.LENGTH_SHORT).show()
            if (RadioPlayerEngine.isRadioSessionActive()) {
                RadioPlayerEngine.prevStation(ctx)
            } else {
                mediaSessionCallbackListener.onSkipToPrevious()
            }
            return
        }

        if (norm.contains("tam ekran")) {
            val enableFs = !norm.contains("cik") && !norm.contains("kapat")
            setUiFullscreen(enableFs)
            webView.evaluateJavascript(
                "if (window.__senseysSetCssVideoFullscreen) window.__senseysSetCssVideoFullscreen($enableFs);",
                null
            )
            return
        }

        // 5. Radyo İstasyonları ("Baba Radyo aç", "PowerTürk aç", "Kral FM çal", vb.)
        val matchedStation = RadioPlayerEngine.findAndPlayStationByVoiceQuery(ctx, norm)
        if (matchedStation != null) {
            Toast.makeText(ctx, "📻 ${matchedStation.name} açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("${matchedStation.name} açılıyor")
            loadOnlineRadioHub()
            return
        }

        if (compact == "radyo" || compact == "radyoac" || compact == "onlineradyo" || compact == "onlineradyoac" || norm == "radyolar" || norm == "radyoyu ac") {
            Toast.makeText(ctx, "📻 Online Radyo açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Online Radyo açılıyor")
            loadOnlineRadioHub()
            return
        }

        // 6. TV Kanalları ("TV8 aç", "Kanal 8 aç", "TRT 1 aç", "Show TV aç", "ATV aç", vb.)
        val tvChannelAliases = listOf(
            listOf("tv85", "tv8bucuk", "sekizbucuk", "kanal85") to ("tv85" to "TV8,5 HD"),
            listOf("tv8", "kanal8", "kanalsekiz", "tvsekiz") to ("tv8" to "TV8 HD"),
            listOf("trtbelgesel") to ("trtbelgesel" to "TRT Belgesel HD"),
            listOf("trtsporyildiz") to ("trtsporyildiz" to "TRT Spor Yıldız HD"),
            listOf("trtspor") to ("trtspor" to "TRT Spor HD"),
            listOf("trthaber") to ("trthaber" to "TRT Haber HD"),
            listOf("trtmuzik") to ("trtmuzik" to "TRT Müzik HD"),
            listOf("trtcocuk") to ("trtcocuk" to "TRT Çocuk HD"),
            listOf("trt2", "trtiki") to ("trt2" to "TRT 2 HD"),
            listOf("trt1", "trtbir", "trt") to ("trt1" to "TRT 1 HD"),
            listOf("kanald") to ("kanald" to "Kanal D HD"),
            listOf("kanal7", "kanalyedi") to ("kanal7" to "Kanal 7 HD"),
            listOf("showtv", "show") to ("showtv" to "Show TV HD"),
            listOf("startv", "star") to ("startv" to "Star TV HD"),
            listOf("nowtv", "foxtv", "fox", "now") to ("nowtv" to "NOW TV HD"),
            listOf("a2tv", "a2", "aiki") to ("a2tv" to "a2 TV HD"),
            listOf("atv") to ("atv" to "ATV HD"),
            listOf("beyaztv", "beyaz") to ("beyaztv" to "Beyaz TV HD"),
            listOf("teve2", "teveiki", "tv2") to ("teve2" to "Teve2 HD"),
            listOf("360tv", "tv360", "ucyuzaltmis") to ("360tv" to "360 TV HD"),
            listOf("haberturk") to ("haberturk" to "Habertürk TV HD"),
            listOf("cnnturk", "cnn") to ("cnnturk" to "CNN Türk HD"),
            listOf("sozcutv", "sozcu", "szc") to ("sozcutv" to "Sözcü TV HD"),
            listOf("halktv", "halk") to ("halktv" to "Halk TV HD"),
            listOf("ahaber") to ("ahaber" to "A Haber HD"),
            listOf("haberglobal", "global") to ("haberglobal" to "Haber Global HD"),
            listOf("tgrthaber", "tgrt") to ("tgrthaber" to "TGRT Haber HD"),
            listOf("tv100", "tvyuz", "kanalyuz") to ("tv100" to "TV100 HD"),
            listOf("bloomberght", "bloomberg") to ("bloomberght" to "Bloomberg HT HD"),
            listOf("cnbce", "cnbc") to ("cnbce" to "CNBC-e HD"),
            listOf("ntv") to ("ntv" to "NTV HD"),
            listOf("aspor") to ("aspor" to "A Spor HD"),
            listOf("htspor") to ("htspor" to "HT Spor HD"),
            listOf("beinsports", "bein", "beinhaber") to ("beinsportshaber" to "beIN SPORTS HABER HD"),
            listOf("fbtv", "fenerbahcetv") to ("fbtv" to "FB TV"),
            listOf("sportstv") to ("sportstv" to "Sports TV HD"),
            listOf("dmax") to ("dmax" to "DMAX Türkiye HD"),
            listOf("tlc") to ("tlc" to "TLC Türkiye HD"),
            listOf("kralpoptv") to ("kralpoptv" to "Kral Pop TV HD"),
            listOf("powerturktv") to ("powerturktv" to "PowerTürk TV HD"),
            listOf("minikago", "minika") to ("minikago" to "Minika GO HD")
        )

        for ((keys, targetPair) in tvChannelAliases) {
            if (keys.any { compact.contains(it) }) {
                val (chId, chName) = targetPair
                Toast.makeText(ctx, "📺 $chName açılıyor...", Toast.LENGTH_SHORT).show()
                speakAssistantFeedback("$chName açılıyor")
                openLiveTvAndPlayChannel(chId = chId, chQuery = null)
                return
            }
        }

        if (compact == "canlitv" || compact == "canlitvac" || compact == "tvac" || compact == "televizyonac" || compact == "iptvac" || compact == "iptv" || norm == "televizyon") {
            Toast.makeText(ctx, "📺 Canlı TV & IPTV açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Canlı TV açılıyor")
            loadLiveTvHub()
            return
        }

        // 7. YouTube Music & YouTube & Sensey's & Ayarlar & Ekran Yansıtma
        if (norm.contains("youtube music") || norm.contains("youtube muzik") || compact.contains("youtubemusic") || compact.contains("youtubemuzik")) {
            val searchPart = extractSearchQueryAfterKeyword(rawTrimmed, listOf("youtube music", "youtube müzik", "youtube muzik"))
            if (searchPart.isNotEmpty()) {
                Toast.makeText(ctx, "🎵 YouTube Music'te \"$searchPart\" aranıyor...", Toast.LENGTH_SHORT).show()
                speakAssistantFeedback("YouTube Music'te $searchPart açılıyor")
                loadUrl("https://music.youtube.com/search?q=" + Uri.encode(searchPart))
            } else {
                Toast.makeText(ctx, "🎵 YouTube Music açılıyor...", Toast.LENGTH_SHORT).show()
                speakAssistantFeedback("YouTube Music açılıyor")
                loadUrl(URL_YOUTUBE_MUSIC)
            }
            return
        }

        if (norm.contains("youtube") || compact.contains("youtube")) {
            val searchPart = extractSearchQueryAfterKeyword(rawTrimmed, listOf("youtube'da", "youtubeda", "youtube da", "youtube"))
            if (searchPart.isNotEmpty()) {
                Toast.makeText(ctx, "▶ YouTube'da \"$searchPart\" açılıyor...", Toast.LENGTH_SHORT).show()
                speakAssistantFeedback("YouTube'da $searchPart açılıyor")
                loadUrl("https://m.youtube.com/results?search_query=" + Uri.encode(searchPart))
            } else {
                Toast.makeText(ctx, "▶ YouTube açılıyor...", Toast.LENGTH_SHORT).show()
                speakAssistantFeedback("YouTube açılıyor")
                loadUrl(URL_YOUTUBE)
            }
            return
        }

        if (compact.contains("senseys") || compact.contains("sensey")) {
            Toast.makeText(ctx, "🎧 SENSEYS açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Senseys açılıyor")
            loadUrl("https://senseys-music.vercel.app/")
            return
        }

        if (norm.contains("ayarlar") || norm.contains("android auto") || norm.contains("shizuku")) {
            Toast.makeText(ctx, "⚙️ Ayarlar açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Ayarlar açılıyor")
            loadAndroidAutoSettingsHub()
            return
        }

        if (norm.contains("ekran yansit") || norm.contains("telefonu yansit") || norm.contains("yansitma")) {
            Toast.makeText(ctx, "📱 Ekran Yansıtma açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Ekran yansıtma açılıyor")
            startScreenMirroring()
            return
        }

        if (compact == "google" || compact == "googleac" || norm == "google i ac") {
            Toast.makeText(ctx, "🌐 Google açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Google açılıyor")
            loadUrl(URL_GOOGLE)
            return
        }

        // 8. Bilinen Web Siteleri ("Spotify aç", "Instagram aç", "TikTok aç", vb.)
        val knownSites = mapOf(
            "spotify" to ("https://open.spotify.com" to "Spotify"),
            "instagram" to ("https://www.instagram.com" to "Instagram"),
            "tiktok" to ("https://www.tiktok.com" to "TikTok"),
            "netflix" to ("https://www.netflix.com" to "Netflix"),
            "whatsapp" to ("https://web.whatsapp.com" to "WhatsApp")
        )
        for ((siteKey, sitePair) in knownSites) {
            if (compact.contains(siteKey)) {
                val (siteUrl, siteTitle) = sitePair
                Toast.makeText(ctx, "🌐 $siteTitle açılıyor...", Toast.LENGTH_SHORT).show()
                speakAssistantFeedback("$siteTitle açılıyor")
                loadUrl(siteUrl)
                return
            }
        }

        // 9. Eğer sonu "tv aç" veya "kanalını aç" ile bitiyorsa Canlı TV/IPTV içinde ara
        if (norm.contains("tv") || norm.contains("kanal")) {
            val cleanChQuery = cleanActionVerbs(rawTrimmed)
            if (cleanChQuery.isNotEmpty()) {
                Toast.makeText(ctx, "📺 \"$cleanChQuery\" kanalı aranıyor...", Toast.LENGTH_SHORT).show()
                speakAssistantFeedback("$cleanChQuery açılıyor")
                openLiveTvAndPlayChannel(chId = null, chQuery = cleanChQuery)
                return
            }
        }

        // 10. Genel Komut / Arama: Eğer "X aç" veya "X çal" dediyse YouTube'da veya Google'da aç
        val cleanedQuery = cleanActionVerbs(rawTrimmed).ifBlank { rawTrimmed }
        if (norm.endsWith("cal") || norm.contains("sarki") || norm.contains("muzik") || norm.contains("dinle") || norm.contains("izle")) {
            Toast.makeText(ctx, "▶ YouTube'da \"$cleanedQuery\" açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("$cleanedQuery açılıyor")
            loadUrl("https://m.youtube.com/results?search_query=" + Uri.encode(cleanedQuery))
        } else {
            Toast.makeText(ctx, "🔍 \"$cleanedQuery\" aranıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("$cleanedQuery aranıyor")
            loadUrl("https://www.google.com/search?q=" + Uri.encode(cleanedQuery))
        }
    }

    private fun openLiveTvAndPlayChannel(chId: String?, chQuery: String?) {
        val currentUrl = webView.url.orEmpty()
        if (currentUrl.startsWith(LIVETV_BASE_URL)) {
            if (!chId.isNullOrBlank()) {
                val qId = JSONObject.quote(chId)
                webView.evaluateJavascript("if(typeof playChannelById==='function')playChannelById($qId);", null)
            } else if (!chQuery.isNullOrBlank()) {
                val qStr = JSONObject.quote(chQuery)
                webView.evaluateJavascript(
                    """
                    (function(q) {
                        if (typeof channels !== 'undefined' && Array.isArray(channels) && typeof playChannelById === 'function') {
                            var low = q.toLowerCase();
                            for (var i = 0; i < channels.length; i++) {
                                var cname = String(channels[i].name || '').toLowerCase();
                                if (cname.indexOf(low) !== -1 || low.indexOf(cname.replace(' hd', '')) !== -1) {
                                    playChannelById(channels[i].id);
                                    return;
                                }
                            }
                        }
                    })($qStr);
                    """.trimIndent(),
                    null
                )
            }
        } else {
            pendingLiveTvChannelId = chId
            pendingLiveTvChannelQuery = chQuery
            loadLiveTvHub()
        }
    }

    private fun extractSearchQueryAfterKeyword(raw: String, keywords: List<String>): String {
        var result = raw
        for (kw in keywords) {
            result = result.replace(Regex(Regex.escape(kw), RegexOption.IGNORE_CASE), " ")
        }
        return cleanActionVerbs(result)
    }

    private fun cleanActionVerbs(raw: String): String {
        return raw
            .replace(Regex("\\b(aç|ac|çal|cal|oynat|başlat|baslat|göster|goster|izle|dinle|ara|bul|git|gir|lütfen|lutfen|bana|hemen)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("['’](de|da|te|ta|yi|yı|yu|yü|i|ı|u|ü|e|a)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun deliverVoiceResultToWebView(spokenText: String, hint: String) {
        val ctx = rootView.context
        if (hint == "assistant") {
            handleVoiceAssistantCommand(spokenText)
            return
        }
        Toast.makeText(ctx, "🎤 \"$spokenText\"", Toast.LENGTH_SHORT).show()

        if (shouldSendToUrlBar() && inAppKeyboard.visibility == View.VISIBLE && hint == "keyboard") {
            urlInput.setText(spokenText)
            urlInput.setSelection(spokenText.length)
            navigateFromUrlBar()
            return
        }

        val escapedQuery = JSONObject.quote(spokenText)
        val escapedHint = JSONObject.quote(hint)
        val js = """
            (function(query, hint) {
                // Eğer Web Speech API polyfill aktifse onresult tetikle
                if (window.__senseysActiveSpeechRec && typeof window.__senseysActiveSpeechRec.onresult === 'function') {
                    try {
                        var fakeEvent = {
                            resultIndex: 0,
                            results: [[{ transcript: query, confidence: 0.99 }]]
                        };
                        fakeEvent.results[0].isFinal = true;
                        window.__senseysActiveSpeechRec.onresult(fakeEvent);
                        if (typeof window.__senseysActiveSpeechRec.onend === 'function') {
                            window.__senseysActiveSpeechRec.onend();
                        }
                    } catch (e) {}
                }

                var host = (window.location.hostname || '').toLowerCase();
                if (host.indexOf('music.youtube.com') !== -1) {
                    window.location.href = 'https://music.youtube.com/search?q=' + encodeURIComponent(query);
                    return "YTMUSIC_SEARCH";
                }
                if (host.indexOf('youtube.com') !== -1 || host.indexOf('youtu.be') !== -1) {
                    window.location.href = 'https://m.youtube.com/results?search_query=' + encodeURIComponent(query);
                    return "YT_SEARCH";
                }

                var target = document.activeElement;
                if (!target || (target.tagName !== 'INPUT' && target.tagName !== 'TEXTAREA' && !target.isContentEditable)) {
                    target = window.__senseysLastInput || document.querySelector('input[type="search"], input[name="q"], textarea[name="q"], input[type="text"]');
                }
                if (target) {
                    try { target.focus(); } catch (e) {}
                    var proto = target.tagName === 'TEXTAREA'
                        ? window.HTMLTextAreaElement.prototype
                        : window.HTMLInputElement.prototype;
                    var descriptor = Object.getOwnPropertyDescriptor(proto, 'value');
                    if (descriptor && descriptor.set) {
                        descriptor.set.call(target, query);
                    } else {
                        target.value = query;
                    }
                    target.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: true, data: query, inputType: 'insertText' }));
                    target.dispatchEvent(new Event('change', { bubbles: true }));
                    if (target.form && typeof target.form.submit === 'function') {
                        target.form.submit();
                        return "FORM_SUBMIT";
                    }
                    return "FILLED_INPUT";
                }
                return "NO_TARGET";
            })($escapedQuery, $escapedHint);
        """.trimIndent()

        webView.evaluateJavascript(js) { result ->
            inAppKeyboard.visibility = View.GONE
            if (result != null && result.contains("NO_TARGET")) {
                val currentUrl = webView.url.orEmpty().lowercase()
                val encoded = Uri.encode(spokenText)
                if (currentUrl.contains("youtube.com")) {
                    webView.loadUrl("https://m.youtube.com/results?search_query=$encoded")
                } else {
                    webView.loadUrl("https://www.google.com/search?q=$encoded")
                }
            }
        }
    }

    /**
     * Web sayfası içindeki odaklanmış input/textarea/contenteditable elemanını izler,
     * YouTube büyüteç (🔍) / arama kutusu tıklamalarında yerleşik klavyeyi otomatik açar,
     * YouTube mikrofon (🎤) ve Web Speech API çağrılarını Android yerel sesli aramaya bağlar.
     */
    private fun injectInputTrackerScript(view: WebView?) {
        val script = """
            (function() {
                if (window.__senseysInputTrackerInstalled) return;
                window.__senseysInputTrackerInstalled = true;
                window.__senseysLastInput = null;

                function isEditable(el) {
                    if (!el) return false;
                    var tag = (el.tagName || '').toUpperCase();
                    if (tag === 'INPUT' || tag === 'TEXTAREA') {
                        var type = (el.type || 'text').toLowerCase();
                        return type !== 'hidden' && type !== 'button' && type !== 'submit' && type !== 'checkbox' && type !== 'radio' && type !== 'range' && type !== 'file';
                    }
                    return el.isContentEditable === true;
                }

                function notifyInputFocused(el) {
                    window.__senseysLastInput = el;
                    try {
                        if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.onWebInputFocused === 'function') {
                            window.SenseysMediaBridge.onWebInputFocused();
                        }
                    } catch (err) {}
                }

                function notifyInputBlurred() {
                    try {
                        if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.onWebInputBlurred === 'function') {
                            window.SenseysMediaBridge.onWebInputBlurred();
                        }
                    } catch (err) {}
                }

                document.addEventListener('focusin', function(e) {
                    if (isEditable(e.target)) {
                        window.__senseysLastInput = e.target;
                        if (Date.now() - (window.__senseysLastUserTouch || 0) < 1200) {
                            notifyInputFocused(e.target);
                        }
                    }
                }, true);

                document.addEventListener('click', function(e) {
                    var t = e.target;
                    if (!t) return;
                    if (isEditable(t)) {
                        notifyInputFocused(t);
                        return;
                    }

                    // 1) YouTube veya Web mikrofon / sesli arama butonuna tıklandıysa yerel sesli aramayı başlat
                    var voiceBtn = t.closest ? t.closest(
                        'ytm-voice-search-button-renderer, .voice-search-button, #voice-search-button, ' +
                        'button.searchbox-voice-search-wrapper, ' +
                        'button[aria-label*="Sesli"], button[aria-label*="sesli"], ' +
                        'button[aria-label*="Voice"], button[aria-label*="voice"], ' +
                        'button[aria-label*="mikrofon"], button[aria-label*="Microphone"]'
                    ) : null;
                    if (voiceBtn) {
                        e.preventDefault();
                        e.stopPropagation();
                        try {
                            if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.startVoiceSearch === 'function') {
                                window.SenseysMediaBridge.startVoiceSearch('youtube');
                            }
                        } catch (err) {}
                        return;
                    }

                    // 2) YouTube büyüteç (🔍) veya arama başlığına tıklandığında oluşan input'u yakala ve klavyeyi aç
                    var searchTrigger = t.closest ? t.closest(
                        'ytm-searchbox, ytmusic-search-box, .ytSearchboxComponentInputBox, ' +
                        'button[aria-label*="Search"], button[aria-label*="search"], ' +
                        'button[aria-label*="Ara"], button[aria-label*="ara"], ' +
                        '.icon-button.topbar-menu-button-avatar-button'
                    ) : null;
                    if (searchTrigger) {
                        var checkInput = function() {
                            var inp = document.querySelector(
                                'input#search, input[name="search_query"], .ytSearchboxComponentInput, ' +
                                'ytm-searchbox input, ytmusic-search-box input, input[type="search"], input[type="text"]'
                            );
                            if (inp && inp.offsetParent !== null) {
                                try { inp.focus(); } catch (err) {}
                                notifyInputFocused(inp);
                            }
                        };
                        setTimeout(checkInput, 120);
                        setTimeout(checkInput, 320);
                        return;
                    }

                    // 3) Sayfada input dışındaki herhangi bir yere tıklandığında açık kalmış dahili klavyeyi kapat
                    notifyInputBlurred();
                }, true);

                // 3) Web Speech API (SpeechRecognition / webkitSpeechRecognition) Polyfill
                var NativeSpeechRecognition = function() {
                    this.lang = 'tr-TR';
                    this.continuous = false;
                    this.interimResults = false;
                    this.onstart = null;
                    this.onresult = null;
                    this.onerror = null;
                    this.onend = null;
                };
                NativeSpeechRecognition.prototype.start = function() {
                    window.__senseysActiveSpeechRec = this;
                    if (typeof this.onstart === 'function') {
                        try { this.onstart(); } catch (e) {}
                    }
                    if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.startVoiceSearch === 'function') {
                        window.SenseysMediaBridge.startVoiceSearch('webspeech');
                    }
                };
                NativeSpeechRecognition.prototype.stop = function() {
                    if (typeof this.onend === 'function') {
                        try { this.onend(); } catch (e) {}
                    }
                };
                NativeSpeechRecognition.prototype.abort = function() {
                    if (typeof this.onend === 'function') {
                        try { this.onend(); } catch (e) {}
                    }
                };
                window.SpeechRecognition = NativeSpeechRecognition;
                window.webkitSpeechRecognition = NativeSpeechRecognition;
            })();
        """.trimIndent()
        view?.evaluateJavascript(script, null)
    }

    /**
     * WebView'e gerçek Android donanım/IME girişi (isTrusted = true) gönderir.
     * Bu sayede Google Oturum Açma (BotGuard) yazılan e-posta ve şifreyi gerçek klavye girişi olarak kabul eder.
     */
    private fun commitNativeTextToWebView(text: String): Boolean {
        if (!webView.hasFocus()) {
            webView.requestFocus()
        }
        val ic = webView.onCreateInputConnection(EditorInfo())
        if (ic != null) {
            val committed = ic.commitText(text, 1)
            if (committed) return true
        }
        val keyCharMap = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        val events = keyCharMap.getEvents(text.toCharArray())
        if (events != null) {
            for (ev in events) {
                webView.dispatchKeyEvent(ev)
            }
            return true
        }
        return false
    }

    /**
     * Aktif WebView içindeki input alanına önce odaklanır, ardından metni doğrudan
     * hem DOM/InputEvent (YouTube/React/Polymer uyumlu) hem de Google Oturum Açma için güvenli şekilde yazar.
     */
    private fun sendTextToWebView(text: String) {
        val focusCheckScript = """
            (function() {
                function isEditable(el) {
                    if (!el) return false;
                    var tag = (el.tagName || '').toUpperCase();
                    if (tag === 'INPUT' || tag === 'TEXTAREA') {
                        var type = (el.type || 'text').toLowerCase();
                        return type !== 'hidden' && type !== 'button' && type !== 'submit' && type !== 'checkbox' && type !== 'radio';
                    }
                    return el.isContentEditable === true;
                }

                var host = (window.location.hostname || '').toLowerCase();
                var isGoogleAuth = host.indexOf('accounts.google.') !== -1;

                var active = document.activeElement;
                if (isEditable(active)) {
                    window.__senseysLastInput = active;
                    return isGoogleAuth ? "GOOGLE_AUTH" : "FOCUSED";
                }

                if (window.__senseysLastInput && document.contains(window.__senseysLastInput) && window.__senseysLastInput.offsetParent !== null) {
                    try { window.__senseysLastInput.focus(); } catch (e) {}
                    return isGoogleAuth ? "GOOGLE_AUTH" : "FOCUSED";
                }

                var selectors = [
                    '#identifierId',
                    'input[type="email"]',
                    'input[type="password"]',
                    'input#search',
                    'input[name="search_query"]',
                    '.ytSearchboxComponentInput',
                    'ytm-searchbox input',
                    'ytd-searchbox input',
                    'ytmusic-search-box input',
                    'textarea[name="q"]',
                    'input[name="q"]',
                    'input[type="search"]',
                    'input[type="text"]',
                    'textarea'
                ];
                for (var i = 0; i < selectors.length; i++) {
                    var candidate = document.querySelector(selectors[i]);
                    if (candidate && candidate.offsetParent !== null) {
                        window.__senseysLastInput = candidate;
                        try { candidate.focus(); } catch (e) {}
                        return isGoogleAuth ? "GOOGLE_AUTH" : "FOCUSED";
                    }
                }
                return "NO_INPUT";
            })();
        """.trimIndent()

        webView.evaluateJavascript(focusCheckScript) { result ->
            when {
                result != null && result.contains("NO_INPUT") -> {
                    insertTextIntoUrlBar(text)
                }
                result != null && result.contains("GOOGLE_AUTH") -> {
                    val sentNatively = commitNativeTextToWebView(text)
                    if (!sentNatively) {
                        sendTextToWebViewJsFallback(text)
                    }
                }
                else -> {
                    // YouTube ve modern web sayfalarında Polymer/React state'ini garantili güncelle
                    sendTextToWebViewJsFallback(text)
                }
            }
        }
    }

    private fun sendTextToWebViewJsFallback(text: String) {
        val escapedText = JSONObject.quote(text)
        val script = """
            (function(chars) {
                var target = document.activeElement;
                if (!target || (target.tagName !== 'INPUT' && target.tagName !== 'TEXTAREA' && !target.isContentEditable)) {
                    target = window.__senseysLastInput || document.querySelector('input#search, input[name="search_query"], .ytSearchboxComponentInput, ytm-searchbox input, ytmusic-search-box input, textarea[name="q"], input[name="q"], input[type="search"], input[type="text"]');
                }
                if (!target) return;
                try { target.focus(); } catch (e) {}
                var currentVal = target.value || '';
                var start = (typeof target.selectionStart === 'number') ? target.selectionStart : currentVal.length;
                var end = (typeof target.selectionEnd === 'number') ? target.selectionEnd : currentVal.length;
                var newVal = currentVal.substring(0, start) + chars + currentVal.substring(end);
                var proto = target.tagName === 'TEXTAREA'
                    ? window.HTMLTextAreaElement.prototype
                    : window.HTMLInputElement.prototype;
                var descriptor = Object.getOwnPropertyDescriptor(proto, 'value');
                if (descriptor && descriptor.set) {
                    descriptor.set.call(target, newVal);
                } else {
                    target.value = newVal;
                }
                var newPos = start + chars.length;
                try { target.setSelectionRange(newPos, newPos); } catch (e) {}
                target.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: true, data: chars, inputType: 'insertText' }));
                target.dispatchEvent(new Event('change', { bubbles: true }));
            })($escapedText);
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    private fun sendBackspaceToWebView() {
        val backspaceScript = """
            (function() {
                var target = document.activeElement;
                if (!target || (target.tagName !== 'INPUT' && target.tagName !== 'TEXTAREA' && !target.isContentEditable)) {
                    target = window.__senseysLastInput || document.querySelector('input#search, input[name="search_query"], .ytSearchboxComponentInput, ytm-searchbox input, ytmusic-search-box input, textarea[name="q"], input[name="q"], input[type="search"], input[type="text"]');
                }
                if (!target || target.offsetParent === null) {
                    return "NO_INPUT";
                }
                try { target.focus(); } catch (e) {}
                var currentVal = target.value || '';
                if (currentVal.length === 0) return "EMPTY";
                var start = (typeof target.selectionStart === 'number') ? target.selectionStart : currentVal.length;
                var end = (typeof target.selectionEnd === 'number') ? target.selectionEnd : currentVal.length;
                var newVal = '';
                var newPos = 0;
                if (start !== end) {
                    newVal = currentVal.substring(0, Math.min(start, end)) + currentVal.substring(Math.max(start, end));
                    newPos = Math.min(start, end);
                } else if (start > 0) {
                    newVal = currentVal.substring(0, start - 1) + currentVal.substring(start);
                    newPos = start - 1;
                } else {
                    newVal = currentVal.substring(0, currentVal.length - 1);
                    newPos = newVal.length;
                }
                var proto = target.tagName === 'TEXTAREA'
                    ? window.HTMLTextAreaElement.prototype
                    : window.HTMLInputElement.prototype;
                var descriptor = Object.getOwnPropertyDescriptor(proto, 'value');
                if (descriptor && descriptor.set) {
                    descriptor.set.call(target, newVal);
                } else {
                    target.value = newVal;
                }
                try { target.setSelectionRange(newPos, newPos); } catch (e) {}
                target.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: true, inputType: 'deleteContentBackward' }));
                target.dispatchEvent(new Event('change', { bubbles: true }));
                return "DELETED";
            })();
        """.trimIndent()

        webView.evaluateJavascript(backspaceScript) { result ->
            if (result != null && result.contains("NO_INPUT")) {
                deleteCharFromUrlBar()
            }
        }
    }

    private fun clearWebViewInput() {
        val script = """
            (function() {
                var target = document.activeElement;
                if (!target || (target.tagName !== 'INPUT' && target.tagName !== 'TEXTAREA' && !target.isContentEditable)) {
                    target = window.__senseysLastInput || document.querySelector('#identifierId, input[type="email"], input[type="password"], input#search, input[name="search_query"], .ytSearchboxComponentInput, ytm-searchbox input, ytmusic-search-box input, textarea[name="q"], input[name="q"], input[type="search"], input[type="text"]');
                }
                if (!target) return;
                try { target.focus(); } catch (e) {}
                var proto = target.tagName === 'TEXTAREA'
                    ? window.HTMLTextAreaElement.prototype
                    : window.HTMLInputElement.prototype;
                var descriptor = Object.getOwnPropertyDescriptor(proto, 'value');
                if (descriptor && descriptor.set) {
                    descriptor.set.call(target, '');
                } else {
                    target.value = '';
                }
                target.dispatchEvent(new Event('input', { bubbles: true }));
                target.dispatchEvent(new Event('change', { bubbles: true }));
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    private fun sendEnterToWebView() {
        val script = """
            (function() {
                var host = (window.location.hostname || '').toLowerCase();
                // Google Oturum Açma sayfasındaysa form.submit() yerine gerçek "İleri" butonuna tıkla
                if (host.indexOf('accounts.google.') !== -1) {
                    var googleNextBtn = document.querySelector('#identifierNext button, #passwordNext button, #identifierNext, #passwordNext, button[jsname="LgbsSe"]');
                    if (googleNextBtn && typeof googleNextBtn.click === 'function') {
                        googleNextBtn.click();
                        return "CLICKED_GOOGLE_NEXT";
                    }
                }

                var target = document.activeElement;
                if (!target || (target.tagName !== 'INPUT' && target.tagName !== 'TEXTAREA')) {
                    target = window.__senseysLastInput || document.querySelector('input#search, input[name="search_query"], .ytSearchboxComponentInput, ytm-searchbox input, ytmusic-search-box input, textarea[name="q"], input[name="q"], input[type="search"], input[type="text"]');
                }
                if (target) {
                    try { target.focus(); } catch (e) {}
                    var val = (target.value || '').trim();

                    // YouTube & YouTube Music doğrudan arama sayfasına yönlendirme veya form gönderimi
                    if (val.length > 0 && host.indexOf('music.youtube.com') !== -1) {
                        window.location.href = 'https://music.youtube.com/search?q=' + encodeURIComponent(val);
                        return "YTMUSIC_SEARCH";
                    }
                    if (val.length > 0 && (host.indexOf('youtube.com') !== -1 || host.indexOf('youtu.be') !== -1)) {
                        window.location.href = 'https://m.youtube.com/results?search_query=' + encodeURIComponent(val);
                        return "YT_SEARCH";
                    }

                    var ytSearchBtn = document.querySelector('button.search-bar-submit, button.ytSearchboxComponentSearchButton, #search-icon-legacy');
                    if (ytSearchBtn && typeof ytSearchBtn.click === 'function') {
                        ytSearchBtn.click();
                        return "CLICKED_YT";
                    }

                    if (target.form) {
                        try {
                            if (typeof target.form.requestSubmit === 'function') {
                                target.form.requestSubmit();
                            } else {
                                target.form.submit();
                            }
                            return "FORM_SUBMITTED";
                        } catch (e) {}
                    }
                    return "DISPATCH_NATIVE_ENTER";
                }
                return "NO_INPUT";
            })();
        """.trimIndent()

        webView.evaluateJavascript(script) { result ->
            when {
                result != null && result.contains("NO_INPUT") -> {
                    navigateFromUrlBar()
                }
                result != null && result.contains("DISPATCH_NATIVE_ENTER") -> {
                    if (!webView.hasFocus()) {
                        webView.requestFocus()
                    }
                    val now = SystemClock.uptimeMillis()
                    webView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
                    webView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
                    inAppKeyboard.visibility = View.GONE
                }
                else -> {
                    inAppKeyboard.visibility = View.GONE
                }
            }
        }
    }

    private fun buildMirrorPermissionHtml(): String {
        val isCar = ScreenMirrorService.isCarDevice(rootView.context)
        val localIps = ScreenMirrorService.getLocalIpAddresses()
        val ipDisplay = if (localIps.isNotEmpty()) localIps.joinToString(" • ") else "Wi-Fi / Hotspot Bağlantısı Kontrol Ediliyor..."
        val isSenderActive = ScreenMirrorService.isPhoneSenderActive()
        val isSenderConnected = ScreenMirrorService.isPhoneSenderConnected()
        val connectedCarIp = ScreenMirrorService.getConnectedCarIp()

        val contentHtml = if (isCar) {
            """
            <div class="badge pulse">📡 Araç Ekran Alıcısı Aktif — Telefon Bekleniyor</div>
            <h2>Telefon Ekranını Araca Yansıt</h2>
            <p>
                1. Telefonunuzun ve aracınızın ortak <b>Wi-Fi / Hotspot</b> ağında olduğundan emin olun.<br/>
                2. Telefonunuzdan <b>Sensey's Browser</b> uygulamasını açıp <b>📱 Ekran Yansıt ➔ 📲 Telefon Ekranını Araca Gönder</b> butonuna basın.<br/>
                3. Bağlantı kurulduğu anda telefonunuzun ekranı otomatik olarak bu ekranda tam ekran açılacaktır.
            </p>
            <div class="ip-box">
                <span>🚗 Araç Ağ Adresi (Otomatik Bulunur):</span>
                <strong>$ipDisplay</strong>
            </div>
            """.trimIndent()
        } else {
            val statusBadge = when {
                isSenderConnected -> "<div class=\"badge connected\">✅ Araç Ekranına Canlı Yansıtılıyor ($connectedCarIp)</div>"
                isSenderActive -> "<div class=\"badge pulse\">🔍 Aynı Ağdaki Araç Aranıyor...</div>"
                else -> "<div class=\"badge\">📲 Telefon Verici Modu Hazır</div>"
            }

            val actionButtons = if (isSenderActive) {
                """
                <a class="action-btn danger" href="senseys://stop-phone-sender">
                    ⏹ Ekran Yansıtmayı Durdur
                </a>
                """.trimIndent()
            } else {
                """
                <div class="input-row">
                    <input id="carIpInput" type="text" placeholder="Araç IP (İsteğe bağlı - Otomatik bulunur)" />
                </div>
                <a class="action-btn" href="javascript:void(0)" onclick="startSender()">
                    📲 Bu Telefonun Ekranını Araca Gönder
                </a>
                """.trimIndent()
            }

            """
            $statusBadge
            <h2>Telefon Ekranını Araca Gönder</h2>
            <p>
                Aşağıdaki butona basıp ekran paylaşım iznini onayladığınızda, telefonunuzun ekranı
                aynı Wi-Fi / Hotspot ağındaki aracınızın multimedya ekranında canlı olarak görünecektir.
            </p>
            $actionButtons
            <script>
                function startSender() {
                    var ipEl = document.getElementById('carIpInput');
                    var ip = ipEl ? ipEl.value.trim() : '';
                    window.location.href = 'senseys://request-mirror-permission?carIp=' + encodeURIComponent(ip);
                }
            </script>
            """.trimIndent()
        }

        return """
            <!DOCTYPE html>
            <html lang="tr">
            <head>
                <meta charset="UTF-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                <title>Ekran Yansıtma</title>
                <style>
                    * {
                        box-sizing: border-box;
                        margin: 0;
                        padding: 0;
                        user-select: none;
                        -webkit-user-select: none;
                    }
                    html, body {
                        width: 100%;
                        min-height: 100%;
                        overflow-x: hidden;
                        overflow-y: auto;
                        background: radial-gradient(circle at top, #1f1630 0%, #0f1117 75%);
                        color: #ffffff;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        padding: 16px;
                    }
                    .box {
                        max-width: 640px;
                        width: 100%;
                        background: rgba(255, 255, 255, 0.05);
                        border: 1px solid rgba(255, 255, 255, 0.12);
                        border-radius: 22px;
                        padding: 24px 22px;
                        text-align: center;
                        box-shadow: 0 12px 32px rgba(0, 0, 0, 0.45);
                    }
                    .badge {
                        display: inline-block;
                        padding: 6px 14px;
                        border-radius: 999px;
                        background: rgba(142, 36, 170, 0.28);
                        border: 1px solid rgba(186, 104, 200, 0.45);
                        color: #f3e5f5;
                        font-size: 13px;
                        font-weight: 700;
                        margin-bottom: 12px;
                    }
                    .badge.connected {
                        background: rgba(0, 200, 83, 0.25);
                        border-color: rgba(105, 240, 174, 0.55);
                        color: #b9f6ca;
                    }
                    h2 {
                        font-size: 21px;
                        font-weight: 800;
                        margin-bottom: 10px;
                    }
                    p {
                        font-size: 14px;
                        line-height: 1.5;
                        color: #d5dcf0;
                        margin-bottom: 16px;
                    }
                    .ip-box {
                        background: rgba(0, 0, 0, 0.35);
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        border-radius: 14px;
                        padding: 12px 14px;
                        font-size: 13px;
                        color: #b0bec5;
                        display: flex;
                        flex-wrap: wrap;
                        align-items: center;
                        justify-content: center;
                        gap: 8px;
                    }
                    .ip-box strong {
                        color: #00e5ff;
                        font-size: 16px;
                        letter-spacing: 0.4px;
                    }
                    .input-row {
                        margin-bottom: 12px;
                    }
                    .input-row input {
                        width: 100%;
                        max-width: 360px;
                        padding: 10px 14px;
                        border-radius: 12px;
                        border: 1px solid rgba(255, 255, 255, 0.22);
                        background: rgba(0, 0, 0, 0.4);
                        color: #fff;
                        font-size: 14px;
                        text-align: center;
                    }
                    .action-btn {
                        display: inline-block;
                        padding: 14px 28px;
                        border-radius: 14px;
                        background: linear-gradient(135deg, #8e24aa, #5e35b1);
                        color: #ffffff;
                        font-size: 16px;
                        font-weight: 700;
                        text-decoration: none;
                        box-shadow: 0 6px 18px rgba(142, 36, 170, 0.45);
                    }
                    .action-btn.danger {
                        background: linear-gradient(135deg, #d32f2f, #b71c1c);
                        box-shadow: 0 6px 18px rgba(211, 47, 47, 0.45);
                    }
                    .action-btn:active {
                        transform: scale(0.97);
                    }
                </style>
            </head>
            <body>
                <div class="box">
                    $contentHtml
                </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun buildHomeDashboardHtml(): String {
        val ctx = rootView.context
        val (verName, verCode) = try {
            val pInfo = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            val vName = pInfo.versionName ?: "1.1.0"
            val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pInfo.versionCode.toLong()
            }
            vName to vCode
        } catch (_: Exception) {
            "1.1.0" to 2L
        }
        return """
            <!DOCTYPE html>
            <html lang="tr">
            <head>
                <meta charset="UTF-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                <title>Sensey's Auto Browser</title>
                <style>
                    * {
                        box-sizing: border-box;
                        margin: 0;
                        padding: 0;
                        user-select: none;
                        -webkit-user-select: none;
                        -webkit-tap-highlight-color: transparent;
                    }
                    html, body {
                        width: 100%;
                        min-height: 100%;
                        overflow-x: hidden;
                        overflow-y: auto;
                        background: radial-gradient(circle at top, #182032 0%, #0f1117 75%);
                        color: #ffffff;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                    }
                    body {
                        padding: 16px;
                        display: flex;
                        flex-direction: column;
                        justify-content: center;
                        align-items: center;
                    }
                    .container {
                        width: 100%;
                        max-width: 1040px;
                        display: flex;
                        flex-direction: column;
                        gap: 14px;
                        flex: 1;
                        justify-content: center;
                    }
                    /* Yatay (Araç Ekranı) Düzeni */
                    .grid {
                        display: grid;
                        grid-template-columns: repeat(6, minmax(0, 1fr));
                        gap: 14px;
                        width: 100%;
                    }
                    .card {
                        display: flex;
                        align-items: center;
                        justify-content: flex-start;
                        flex-direction: row;
                        gap: 14px;
                        padding: 20px 18px;
                        border-radius: 18px;
                        text-decoration: none;
                        color: #ffffff;
                        position: relative;
                        overflow: hidden;
                        min-height: 104px;
                        border: 1px solid rgba(255, 255, 255, 0.12);
                        box-shadow: 0 8px 22px rgba(0, 0, 0, 0.32);
                        transition: transform 0.12s ease, border-color 0.12s ease;
                    }
                    .card:active {
                        transform: scale(0.97);
                    }
                    .span-2 {
                        grid-column: span 2;
                    }
                    .card-yt {
                        background: linear-gradient(135deg, #c62828 0%, #680909 100%);
                    }
                    .card-ytm {
                        background: linear-gradient(135deg, #ad1457 0%, #4a148c 100%);
                    }
                    .card-senseys {
                        background: linear-gradient(135deg, #00b0ff 0%, #1a237e 100%);
                        border-color: rgba(0, 229, 255, 0.35);
                    }
                    .card-tv {
                        background: linear-gradient(135deg, #00796b 0%, #004d40 100%);
                    }
                    .card-radio {
                        background: linear-gradient(135deg, #e65100 0%, #872300 100%);
                    }
                    .card-google {
                        background: linear-gradient(135deg, #1565c0 0%, #0d47a1 100%);
                    }
                    .card-icon {
                        width: 48px;
                        height: 48px;
                        border-radius: 14px;
                        background: rgba(255, 255, 255, 0.16);
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-size: 23px;
                        flex-shrink: 0;
                    }
                    .card-info {
                        display: flex;
                        flex-direction: column;
                        gap: 3px;
                        min-width: 0;
                    }
                    .card-title {
                        font-size: 17px;
                        font-weight: 800;
                        letter-spacing: 0.2px;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .card-desc {
                        font-size: 12px;
                        color: rgba(255, 255, 255, 0.75);
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }

                    /* SENSEYS Sosyal Medya ve Müzik Hesapları Açılır Paneli */
                    .senseys-social-bar {
                        display: none;
                        width: 100%;
                        background: rgba(18, 24, 38, 0.94);
                        border: 1px solid rgba(0, 229, 255, 0.35);
                        border-radius: 18px;
                        padding: 14px 16px;
                        box-shadow: 0 12px 28px rgba(0, 0, 0, 0.48);
                        flex-direction: column;
                        align-items: center;
                        gap: 12px;
                    }
                    .senseys-social-bar.active {
                        display: flex;
                    }
                    .senseys-social-title {
                        font-size: 13px;
                        font-weight: 800;
                        color: #00e5ff;
                        letter-spacing: 0.5px;
                    }
                    .senseys-icons-row {
                        display: flex;
                        flex-wrap: wrap;
                        justify-content: center;
                        gap: 12px;
                        width: 100%;
                    }
                    .social-item {
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        justify-content: center;
                        gap: 7px;
                        padding: 12px 16px;
                        min-width: 112px;
                        border-radius: 15px;
                        background: rgba(255, 255, 255, 0.06);
                        border: 1px solid rgba(255, 255, 255, 0.12);
                        text-decoration: none;
                        color: #e2e8f0;
                        font-size: 12px;
                        font-weight: 800;
                        transition: transform 0.12s ease, background 0.15s ease, border-color 0.15s ease;
                    }
                    .social-item:active {
                        transform: scale(0.95);
                    }
                    .social-item svg {
                        width: 28px;
                        height: 28px;
                        fill: currentColor;
                    }
                    .social-web { color: #00E5FF; border-color: rgba(0, 229, 255, 0.45); background: rgba(0, 229, 255, 0.1); }
                    .social-yt { color: #FF0000; border-color: rgba(255, 0, 0, 0.35); }
                    .social-ytm { color: #FF264E; border-color: rgba(255, 38, 78, 0.35); }
                    .social-spotify { color: #1DB954; border-color: rgba(29, 185, 84, 0.35); }
                    .social-apple { color: #FA243C; border-color: rgba(250, 36, 60, 0.35); }
                    .social-tiktok { color: #00F2EA; border-color: rgba(0, 242, 234, 0.35); }
                    .social-ig { color: #E4405F; border-color: rgba(228, 64, 95, 0.35); }
                    .social-label {
                        color: #ffffff;
                        font-size: 11px;
                        font-weight: 700;
                    }
                    .home-version-footer {
                        margin-top: 2px;
                        text-align: center;
                        font-size: 11px;
                        font-weight: 700;
                        color: rgba(148, 163, 184, 0.55);
                        letter-spacing: 0.4px;
                    }

                    /* Telefon Dik Ekran (Portrait) Uyumlu Temiz Düzen */
                    @media (max-width: 680px) {
                        body {
                            justify-content: flex-start;
                            padding: 14px 12px 24px 12px;
                        }
                        .container {
                            justify-content: flex-start;
                        }
                        .grid {
                            grid-template-columns: repeat(2, minmax(0, 1fr));
                            gap: 10px;
                        }
                        .span-2 {
                            grid-column: span 1;
                        }
                        .card {
                            flex-direction: column;
                            align-items: flex-start;
                            justify-content: center;
                            padding: 16px 14px;
                            min-height: 112px;
                            gap: 10px;
                        }
                        .card-title {
                            font-size: 15px;
                        }
                        .social-item {
                            min-width: 92px;
                            padding: 10px 12px;
                        }
                    }
                </style>
            </head>
            <body>
                <div class="container">
                    <div class="grid">
                        <a class="card span-2 card-yt" href="$URL_YOUTUBE">
                            <div class="card-icon">▶</div>
                            <div class="card-info">
                                <div class="card-title">YouTube</div>
                                <div class="card-desc">Tam ekran reklamsız video</div>
                            </div>
                        </a>

                        <a class="card span-2 card-ytm" href="$URL_YOUTUBE_MUSIC">
                            <div class="card-icon">🎵</div>
                            <div class="card-info">
                                <div class="card-title">YouTube Music</div>
                                <div class="card-desc">Kesintisiz müzik keyfi</div>
                            </div>
                        </a>

                        <a id="assistantCard" class="card span-2 card-google" href="senseys://assistant">
                            <div id="assistantCardIcon" class="card-icon">🎙️</div>
                            <div class="card-info">
                                <div id="assistantCardTitle" class="card-title">Sesli Asistan</div>
                                <div id="assistantCardDesc" class="card-desc">Dokun ve istediğini söyle</div>
                            </div>
                        </a>

                        <a class="card span-2 card-tv" href="senseys://livetv">
                            <div class="card-icon">📺</div>
                            <div class="card-info">
                                <div class="card-title">Canlı TV &amp; IPTV</div>
                                <div class="card-desc">Ulusal • Spor • Haber • M3U</div>
                            </div>
                        </a>

                        <a class="card span-2 card-radio" href="senseys://radio">
                            <div class="card-icon">📻</div>
                            <div class="card-info">
                                <div class="card-title">Online Radyo</div>
                                <div class="card-desc">Canlı Türkçe &amp; Dünya radyoları</div>
                            </div>
                        </a>

                        <a class="card span-2 card-senseys" href="javascript:void(0)" onclick="toggleSenseysSocials()">
                            <div class="card-icon">🎧</div>
                            <div class="card-info">
                                <div class="card-title">SENSEYS</div>
                                <div class="card-desc">Web sitem &amp; sosyal medya</div>
                            </div>
                        </a>
                    </div>

                    <!-- SENSEYS Orijinal Sosyal Medya SVG İkonları Paneli -->
                    <div id="senseysSocialBar" class="senseys-social-bar">
                        <div class="senseys-social-title">✨ SENSEYS AI MUSIC — WEB SİTEM &amp; RESMİ HESAPLAR</div>
                        <div class="senseys-icons-row">
                            <a href="https://senseys-music.vercel.app/" class="social-item social-web">
                                <svg viewBox="0 0 24 24"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm-1 17.93c-3.95-.49-7-3.85-7-7.93 0-.62.08-1.21.21-1.79L9 15v1c0 1.1.9 2 2 2v1.93zm6.9-2.54c-.26-.81-1-1.39-1.9-1.39h-1v-3c0-.55-.45-1-1-1H8v-2h2c.55 0 1-.45 1-1V7h2c1.1 0 2-.9 2-2v-.41c2.93 1.19 5 4.06 5 7.41 0 2.08-.8 3.97-2.1 5.39z"/></svg>
                                <span class="social-label">Web Sitem</span>
                            </a>
                            <a href="https://www.youtube.com/@SenseysAiMusic" class="social-item social-yt">
                                <svg viewBox="0 0 24 24"><path d="M23.498 6.186a3.016 3.016 0 0 0-2.122-2.136C19.505 3.545 12 3.545 12 3.545s-7.505 0-9.377.505A3.017 3.017 0 0 0 .502 6.186C0 8.07 0 12 0 12s0 3.93.502 5.814a3.016 3.016 0 0 0 2.122 2.136c1.871.505 9.376.505 9.376.505s7.505 0 9.377-.505a3.015 3.015 0 0 0 2.122-2.136C24 15.93 24 12 24 12s0-3.93-.502-5.814zM9.545 15.568V8.432L15.818 12l-6.273 3.568z"/></svg>
                                <span class="social-label">YouTube</span>
                            </a>
                            <a href="https://music.youtube.com/channel/UC0OO90NAMx4yWZsV1Dd8J3A" class="social-item social-ytm">
                                <svg viewBox="0 0 24 24"><path d="M12 0C5.37 0 0 5.37 0 12s5.37 12 12 12 12-5.37 12-12S18.63 0 12 0zm0 17.25c-2.9 0-5.25-2.35-5.25-5.25S9.1 6.75 12 6.75s5.25 2.35 5.25 5.25-2.35 5.25-5.25 5.25zm0-9c-2.07 0-3.75 1.68-3.75 3.75s1.68 3.75 3.75 3.75 3.75-1.68 3.75-3.75-1.68-3.75-3.75-3.75zM11.25 12l3-1.87-3-1.88V12z"/></svg>
                                <span class="social-label">YT Music</span>
                            </a>
                            <a href="https://open.spotify.com/intl-tr/artist/3ehpzEljsnmLH0uKnkQvJ6?si=VaLPwk27T1eXFhqpgzH_Bw&amp;nd=1&amp;dlsi=73e3511ea73749f2" class="social-item social-spotify">
                                <svg viewBox="0 0 24 24"><path d="M12 0C5.372 0 0 5.372 0 12s5.372 12 12 12 12-5.372 12-12S18.628 0 12 0zm5.508 17.302c-.223.367-.703.484-1.066.262-2.955-1.807-6.674-2.215-11.055-1.213-.418.095-.838-.17-.933-.588-.095-.419.17-.839.588-.934 4.808-1.1 8.918-.636 12.245 1.405.364.223.482.703.261 1.066zm1.467-3.262c-.28.455-.879.601-1.332.321-3.383-2.079-8.541-2.684-12.539-1.469-.512.155-1.05-.143-1.206-.655-.155-.512.143-1.05.655-1.206 4.569-1.387 10.252-.71 14.1 1.656.453.279.6.877.322 1.333zm.126-3.418C15.222 8.252 8.826 8.04 5.093 9.173a1.071 1.071 0 0 1-1.314-.73c-.198-.564.11-1.176.674-1.374 4.275-1.298 11.353-1.056 15.82 1.597a1.071 1.071 0 0 1-.366 2.01c-.266 0-.532-.085-.758-.254z"/></svg>
                                <span class="social-label">Spotify</span>
                            </a>
                            <a href="https://music.apple.com/tr/artist/senseys/1866420388" class="social-item social-apple">
                                <svg viewBox="0 0 24 24"><path d="M12 0C5.373 0 0 5.373 0 12s5.373 12 12 12 12-5.373 12-12S18.627 0 12 0zm4.5 16.5c-1.31 0-2.43-.88-2.82-2.1l-.1-.31V8.25c0-.62.5-1.12 1.12-1.12.23 0 .44.07.62.19l.1.08c1.33.91 2.08 2.38 2.08 3.93 0 1.25-.43 2.4-1.15 3.32-.43.56-1.1 1-1.85 1zm-7.5 0c-1.31 0-2.43-.88-2.82-2.1l-.1-.31V8.25c0-.62.5-1.12 1.12-1.12.23 0 .44.07.62.19l.1.08c.55.37.98.88 1.25 1.48V14.1c-.21 1.35-1.37 2.4-2.82 2.4z"/></svg>
                                <span class="social-label">Apple Music</span>
                            </a>
                            <a href="https://www.tiktok.com/@senseysaimusic" class="social-item social-tiktok">
                                <svg viewBox="0 0 24 24"><path d="M12.525.02c1.31-.02 2.61-.01 3.91-.02.08 1.53.63 3.09 1.75 4.17 1.12 1.11 2.7 1.62 4.24 1.79v4.03c-1.44-.17-2.81-.6-4.03-1.37-.01 2.13-.01 4.26-.01 6.39 0 2.02-.45 4.1-1.84 5.51-1.26 1.34-3.13 1.99-4.96 1.88-1.86-.06-3.7-.93-4.73-2.48-1.12-1.63-1.13-3.87-.21-5.58 1-1.86 3.12-2.91 5.21-2.61.12.01.24.03.35.05v4.14c-.39-.12-.8-.16-1.21-.11-.99.1-1.82.91-2 1.89-.25 1.38.68 2.87 2.03 3.13 1.13.25 2.51-.31 3.03-1.36.19-.38.25-.8.24-1.21-.01-3.66-.01-7.32-.01-10.98-.01-1.13.01-2.27.01-3.41z"/></svg>
                                <span class="social-label">TikTok</span>
                            </a>
                            <a href="https://www.instagram.com/senseysaimusic" class="social-item social-ig">
                                <svg viewBox="0 0 24 24"><path d="M12 2.163c3.204 0 3.584.012 4.85.07 1.366.062 2.633.332 3.608 1.308.975.975 1.245 2.242 1.308 3.608.058 1.266.07 1.646.07 4.85s-.012 3.584-.07 4.85c-.063 1.366-.333 2.633-1.308 3.608-.975.975-2.242 1.245-3.608 1.308-1.266.058-1.646.07-4.85.07s-3.584-.012-4.85-.07c-1.366-.063-2.633-.333-3.608-1.308-.975-.975-1.245-2.242-1.308-3.608-.058-1.266-.07-1.646-.07-4.85s.012-3.584.07-4.85c.062-1.366.332-2.633 1.308-3.608.975-.975 2.242-1.245 3.608-1.308 1.266-.058 1.646-.07 4.85-.07zM12 0C8.741 0 8.333.014 7.053.072 2.695.272.273 2.69.073 7.052.014 8.333 0 8.741 0 12s.014 3.667.072 4.947c.2 4.353 2.615 6.772 6.978 6.97.127.006 1.616.072 4.947.072s3.667-.014 4.947-.072c4.351-.2 6.772-2.615 6.97-6.977.058-1.28.072-1.688.072-4.947s-.014-3.667-.072-4.947c-.2-4.353-2.615-6.772-6.97-6.97C15.667.014 15.259 0 12 0zm0 5.838a6.162 6.162 0 1 0 0 12.324 6.162 6.162 0 0 0 0-12.324zM12 16a4 4 0 1 1 0-8 4 4 0 0 1 0 8zm6.406-11.845a1.44 1.44 0 1 0 0 2.881 1.44 1.44 0 0 0 0-2.881z"/></svg>
                                <span class="social-label">Instagram</span>
                            </a>
                        </div>
                    </div>

                    <div class="home-version-footer">Sensey's Auto Browser v$verName (Build $verCode)</div>
                </div>

                <script>
                    function toggleSenseysSocials() {
                        var bar = document.getElementById('senseysSocialBar');
                        bar.classList.toggle('active');
                    }
                    window.__updateAssistantCardState = function(listening) {
                        var card = document.getElementById('assistantCard');
                        var icon = document.getElementById('assistantCardIcon');
                        var title = document.getElementById('assistantCardTitle');
                        var desc = document.getElementById('assistantCardDesc');
                        if (!card) return;
                        if (listening) {
                            card.style.background = 'linear-gradient(135deg, #d50000 0%, #7f0000 100%)';
                            card.style.borderColor = '#ff5252';
                            if (icon) icon.textContent = '🔴';
                            if (title) title.textContent = 'Dinleniyor...';
                            if (desc) desc.textContent = 'Örn: "Baba Radyo aç", "TV8 aç", "YouTube aç"';
                        } else {
                            card.style.background = '';
                            card.style.borderColor = '';
                            if (icon) icon.textContent = '🎙️';
                            if (title) title.textContent = 'Sesli Asistan';
                            if (desc) desc.textContent = 'Dokun ve istediğini söyle';
                        }
                    };
                </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun buildAndroidAutoSettingsHtml(): String {
        val ctx = rootView.context
        val r = AndroidAutoManager.inspectStatus(ctx)

        val visibilityBadge = if (r.isVisibleInAndroidAuto) {
            """<span class="badge badge-ok">✅ ANDROID AUTO'DA GÖRÜNÜR (HAZIR)</span>"""
        } else {
            """<span class="badge badge-warn">⚠️ KURULUM / SHIZUKU İŞLEMİ GEREKLİ</span>"""
        }

        val aaInstalledRow = if (r.isAndroidAutoInstalled) {
            """<span class="val-ok">✅ Yüklü (${r.androidAutoVersion})</span>"""
        } else {
            """<span class="val-err">❌ Yüklü Değil</span>"""
        }

        val installerRow = if (r.isInstallerPlayStore) {
            """<span class="val-ok">✅ Google Play Store (com.android.vending)</span>"""
        } else {
            """<span class="val-warn">⚠️ ${r.installingPackage ?: "Bilinmeyen Kaynak (Sideload)"}</span>"""
        }

        val shellTrapRow = if (!r.isShellTrapDetected) {
            """<span class="val-ok">✅ Temiz (${r.initiatingPackage ?: "Paket Yükleyici"})</span>"""
        } else {
            """<span class="val-err">❌ com.android.shell Kısıtlaması Algılandı (Hibrit Kurulum Gerekli)</span>"""
        }

        val shizukuStatusRow = when {
            r.isShizukuRunning && r.isShizukuPermissionGranted -> {
                val mode = if (r.shizukuUid == 0) "Root (UID 0)" else "ADB / Kablosuz Hata Ayıklama (UID ${r.shizukuUid})"
                """<span class="val-ok">✅ Çalışıyor ve Yetkili ($mode)</span>"""
            }
            r.isShizukuRunning && !r.isShizukuPermissionGranted -> {
                """<span class="val-warn">🔑 Shizuku Çalışıyor — İzin Bekleniyor</span>"""
            }
            r.isShizukuInstalled -> {
                """<span class="val-warn">⏸️ Shizuku Yüklü — Servis Başlatılmamış</span>"""
            }
            else -> {
                """<span class="val-err">❌ Shizuku Yüklü Değil</span>"""
            }
        }

        val batteryRow = if (r.isBatteryUnrestricted) {
            """<span class="val-ok">✅ Kısıtlama Yok (Arka Planda Serbest)</span>"""
        } else {
            """<span class="val-warn">⚠️ Pil Kısıtlaması Açık (Sürüşte Kapanabilir)</span>"""
        }

        fun toggleChip(enabled: Boolean): String = if (enabled) {
            """<span class="switch on"><span class="knob"></span></span>"""
        } else {
            """<span class="switch off"><span class="knob"></span></span>"""
        }

        return """
            <!DOCTYPE html>
            <html lang="tr">
            <head>
                <meta charset="UTF-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                <title>Ayarlar &amp; Android Auto</title>
                <style>
                    * {
                        box-sizing: border-box;
                        margin: 0;
                        padding: 0;
                        user-select: none;
                        -webkit-user-select: none;
                        -webkit-tap-highlight-color: transparent;
                    }
                    html, body {
                        width: 100%;
                        min-height: 100%;
                        background: radial-gradient(circle at top, #172133 0%, #0d1017 80%);
                        color: #f1f5f9;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                    }
                    body {
                        padding: 16px 14px 36px 14px;
                        display: flex;
                        justify-content: center;
                    }
                    .wrap {
                        width: 100%;
                        max-width: 960px;
                        display: flex;
                        flex-direction: column;
                        gap: 16px;
                    }
                    .top-bar {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 10px;
                        flex-wrap: wrap;
                        background: rgba(255, 255, 255, 0.04);
                        border: 1px solid rgba(255, 255, 255, 0.1);
                        border-radius: 16px;
                        padding: 14px 16px;
                    }
                    .top-title {
                        font-size: 18px;
                        font-weight: 800;
                        color: #ffffff;
                    }
                    .top-sub {
                        font-size: 12px;
                        color: #94a3b8;
                        margin-top: 2px;
                    }
                    .badge {
                        font-size: 11px;
                        font-weight: 800;
                        padding: 6px 12px;
                        border-radius: 999px;
                        letter-spacing: 0.4px;
                    }
                    .badge-ok {
                        background: rgba(0, 200, 83, 0.18);
                        border: 1px solid rgba(105, 240, 174, 0.5);
                        color: #69f0ae;
                    }
                    .badge-warn {
                        background: rgba(255, 171, 0, 0.2);
                        border: 1px solid rgba(255, 193, 7, 0.55);
                        color: #ffd54f;
                    }
                    .section {
                        background: rgba(21, 27, 40, 0.88);
                        border: 1px solid rgba(255, 255, 255, 0.11);
                        border-radius: 18px;
                        padding: 16px;
                        display: flex;
                        flex-direction: column;
                        gap: 12px;
                        box-shadow: 0 10px 26px rgba(0, 0, 0, 0.35);
                    }
                    .section-header {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 8px;
                        border-bottom: 1px solid rgba(255, 255, 255, 0.08);
                        padding-bottom: 10px;
                    }
                    .section-title {
                        font-size: 16px;
                        font-weight: 800;
                        color: #00e5ff;
                        display: flex;
                        align-items: center;
                        gap: 8px;
                    }
                    .section-desc {
                        font-size: 12px;
                        color: #94a3b8;
                        line-height: 1.45;
                    }
                    .check-list {
                        display: flex;
                        flex-direction: column;
                        gap: 8px;
                    }
                    .check-row {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 10px;
                        padding: 10px 12px;
                        background: rgba(255, 255, 255, 0.04);
                        border-radius: 12px;
                        font-size: 13px;
                        flex-wrap: wrap;
                    }
                    .check-label {
                        font-weight: 700;
                        color: #cbd5e1;
                    }
                    .val-ok { color: #69f0ae; font-weight: 700; }
                    .val-warn { color: #ffd54f; font-weight: 700; }
                    .val-err { color: #ff8a80; font-weight: 700; }
                    .status-log {
                        background: rgba(0, 229, 255, 0.09);
                        border: 1px solid rgba(0, 229, 255, 0.3);
                        border-radius: 12px;
                        padding: 11px 13px;
                        font-size: 12px;
                        color: #e0f7fa;
                        line-height: 1.45;
                    }
                    .btn-grid {
                        display: grid;
                        grid-template-columns: repeat(2, minmax(0, 1fr));
                        gap: 10px;
                    }
                    .btn {
                        text-decoration: none;
                        padding: 13px 14px;
                        border-radius: 13px;
                        font-size: 13px;
                        font-weight: 800;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        gap: 8px;
                        text-align: center;
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        color: #ffffff;
                        background: rgba(255, 255, 255, 0.07);
                    }
                    .btn:active {
                        transform: scale(0.98);
                    }
                    .btn-primary {
                        grid-column: span 2;
                        background: linear-gradient(135deg, #00b0ff 0%, #0069c0 100%);
                        border-color: rgba(128, 216, 255, 0.5);
                        font-size: 14px;
                        padding: 15px;
                    }
                    .btn-hybrid {
                        grid-column: span 2;
                        background: linear-gradient(135deg, #00897b 0%, #004d40 100%);
                        border-color: rgba(100, 255, 218, 0.4);
                    }
                    .setting-item {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 14px;
                        padding: 13px 14px;
                        background: rgba(255, 255, 255, 0.04);
                        border: 1px solid rgba(255, 255, 255, 0.08);
                        border-radius: 14px;
                        text-decoration: none;
                        color: #ffffff;
                    }
                    .setting-item:active {
                        background: rgba(0, 229, 255, 0.1);
                    }
                    .setting-text {
                        display: flex;
                        flex-direction: column;
                        gap: 3px;
                        flex: 1;
                    }
                    .setting-name {
                        font-size: 14px;
                        font-weight: 800;
                        color: #f8fafc;
                    }
                    .setting-sub {
                        font-size: 12px;
                        color: #94a3b8;
                        line-height: 1.35;
                    }
                    .switch {
                        width: 50px;
                        height: 28px;
                        border-radius: 999px;
                        padding: 3px;
                        display: inline-flex;
                        align-items: center;
                        flex-shrink: 0;
                        transition: background 0.15s ease;
                    }
                    .switch.on {
                        background: #00c853;
                        justify-content: flex-end;
                    }
                    .switch.off {
                        background: #475569;
                        justify-content: flex-start;
                    }
                    .knob {
                        width: 22px;
                        height: 22px;
                        border-radius: 50%;
                        background: #ffffff;
                        box-shadow: 0 2px 5px rgba(0,0,0,0.35);
                    }
                    @media (max-width: 640px) {
                        .btn-grid {
                            grid-template-columns: 1fr;
                        }
                        .btn-primary, .btn-hybrid {
                            grid-column: span 1;
                        }
                    }
                </style>
            </head>
            <body>
                <div class="wrap">
                    <div class="top-bar">
                        <div>
                            <div class="top-title">⚙️ Ayarlar &amp; Android Auto Merkezi</div>
                            <div class="top-sub">Shizuku Kurulum Sihirbazı • Görünürlük Kontrolü • Araç Hareket Halinde Çalışma Ayarları</div>
                        </div>
                        $visibilityBadge
                    </div>

                    <!-- BÖLÜM 1: KURULUM & SHIZUKU KONTROLÜ -->
                    <div class="section">
                        <div class="section-header">
                            <div class="section-title">🛡️ 1. Kurulum &amp; Android Auto Görünürlük Kontrolü</div>
                            <a class="btn" style="padding:7px 12px; font-size:12px;" href="senseys://aa-action?cmd=refresh">🔄 Yeniden Kontrol Et</a>
                        </div>
                        <div class="section-desc">
                            Uygulamanın Android Auto başlatıcısında görünmesi için Google Play Store kurulum kimliği (<code>com.android.vending</code>) ve Shizuku izinleri otomatik olarak kontrol edilir.
                        </div>

                        <div class="check-list">
                            <div class="check-row">
                                <span class="check-label">1. Android Auto Uygulaması</span>
                                $aaInstalledRow
                            </div>
                            <div class="check-row">
                                <span class="check-label">2. Kurulum Kaynağı (Play Store Kimliği)</span>
                                $installerRow
                            </div>
                            <div class="check-row">
                                <span class="check-label">3. Android 14+ Shell Kısıtlaması Kontrolü</span>
                                $shellTrapRow
                            </div>
                            <div class="check-row">
                                <span class="check-label">4. Araç Projeksiyon Servisi (CarBrowserService)</span>
                                <span class="val-ok">${if (r.isProjectionServiceEnabled) "✅ Aktif ve Tanımlı" else "❌ Bulunamadı"}</span>
                            </div>
                            <div class="check-row">
                                <span class="check-label">5. Shizuku Servis ve İzin Durumu</span>
                                $shizukuStatusRow
                            </div>
                            <div class="check-row">
                                <span class="check-label">6. Arka Plan Pil Kısıtlaması Muafiyeti</span>
                                $batteryRow
                            </div>
                        </div>

                        <div class="status-log">
                            <strong>Son İşlem Durumu:</strong> ${r.lastLog}
                        </div>

                        <div class="btn-grid">
                            <a class="btn btn-primary" href="senseys://aa-action?cmd=shizuku-fix">
                                ⚡ Shizuku ile Kurulumu Yap ve Android Auto'da Görünür Kıl
                            </a>
                            <a class="btn btn-hybrid" href="senseys://aa-action?cmd=hybrid-install">
                                📦 Play Store Kimliğiyle Yeniden Kur (Android 14+ Hibrit Kurulum)
                            </a>
                            <a class="btn" href="senseys://aa-action?cmd=request-shizuku">
                                🔑 Shizuku İzni İste
                            </a>
                            <a class="btn" href="senseys://aa-action?cmd=open-shizuku">
                                📲 Shizuku Uygulamasını Aç / İndir
                            </a>
                            <a class="btn" href="senseys://aa-action?cmd=open-dev-options">
                                🛠️ Kablosuz Hata Ayıklama (Geliştirici Seçenekleri)
                            </a>
                            <a class="btn" href="senseys://aa-action?cmd=ignore-battery">
                                🔋 Pil Kısıtlamasını Kaldır
                            </a>
                        </div>
                    </div>

                    <!-- BÖLÜM 2: AYARLAR -> ANDROID AUTO BAŞLIĞI -->
                    <div class="section">
                        <div class="section-header">
                            <div class="section-title">🚗 2. Android Auto Ayarları (Araç Hareket Halindeyken Çalışma)</div>
                        </div>
                        <div class="section-desc">
                            Araç <strong>Park (P)</strong> konumundan <strong>Sürüş (D)</strong> konumuna geçtiğinde veya hareket halindeyken Android Auto'nun uygulamayı duraklatmasını ve ekranı kilitlemesini engelleyen ayarlar:
                        </div>

                        <a class="setting-item" href="senseys://aa-action?cmd=toggle-drive-bypass">
                            <div class="setting-text">
                                <div class="setting-name">🚗 Araç Hareket Halindeyken Çalışma (Sürüş Kilidini Kaldır)</div>
                                <div class="setting-sub">Araç hareket ettiğinde Android Auto'nun gönderdiği hız/hareket kısıtlamalarını ve aktivite sıfırlamalarını (0xFFFF Config Bypass) devre dışı bırakır.</div>
                            </div>
                            ${toggleChip(r.driveBypassEnabled)}
                        </a>

                        <a class="setting-item" href="senseys://aa-action?cmd=toggle-auto-video-resume">
                            <div class="setting-text">
                                <div class="setting-name">🎬 Sürüşte Video &amp; Web Oynatma Koruyucusu</div>
                                <div class="setting-sub">Vites geçişlerinde, geri görüş kamerası açılıp kapandığında veya sürüş uyarısı geldiğinde videoların/yayınların duraklamasını engeller ve otomatik devam ettirir.</div>
                            </div>
                            ${toggleChip(r.autoVideoResumeEnabled)}
                        </a>

                        <a class="setting-item" href="senseys://aa-action?cmd=toggle-media-session">
                            <div class="setting-text">
                                <div class="setting-name">🎵 Aktif Araç Medya Oturumu (MediaSession &amp; Ses Odağı Kalkanı)</div>
                                <div class="setting-sub">Android Auto'ya kesintisiz ses/medya oturumu bildirerek araç hareket halindeyken sesin kesilmesini ve uygulamanın arka plana atılmasını önler.</div>
                            </div>
                            ${toggleChip(r.mediaSessionKeepAliveEnabled)}
                        </a>

                        <a class="setting-item" href="senseys://aa-action?cmd=toggle-unlimited-touch">
                            <div class="setting-text">
                                <div class="setting-name">⌨️ Sürüş Esnasında Dokunma &amp; Klavye Kilidi İptali (6-Dokunuş Sınırını Kaldır)</div>
                                <div class="setting-sub">Araç giderken Android Auto'nun 6 dokunuş sınırını ve klavye kilidini aşmak için yerleşik araç içi dokunmatik klavyeyi ve kaydırma kilidi korumasını aktif tutar.</div>
                            </div>
                            ${toggleChip(r.unlimitedTouchEnabled)}
                        </a>

                        <a class="setting-item" href="senseys://aa-action?cmd=toggle-fullscreen-projection">
                            <div class="setting-text">
                                <div class="setting-name">⛶ Android Auto Tam Ekran Projeksiyon (Üst Sistem Çubuğunu Gizle)</div>
                                <div class="setting-sub">Araç ekranında üst başlık, saat ve durum çubuğunu gizleyerek tarayıcı ve videolar için tam ekran alan sağlar.</div>
                            </div>
                            ${toggleChip(r.fullscreenProjectionEnabled)}
                        </a>

                        <div class="btn-grid" style="margin-top: 4px;">
                            <a class="btn" href="senseys://aa-action?cmd=open-aa-settings">
                                🚘 Android Auto Ayarlarını Aç (Bilinmeyen Kaynaklar &amp; Başlatıcı)
                            </a>
                            <a class="btn" href="senseys://home">
                                🏠 Ana Ekrana Dön
                            </a>
                        </div>
                    </div>
                </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun buildOnlineRadioHtml(): String {
        return """
            <!DOCTYPE html>
            <html lang="tr">
            <head>
                <meta charset="UTF-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                <title>Online Radyo — Sensey's Auto Browser</title>
                <script src="https://cdn.jsdelivr.net/npm/hls.js@1.5.15/dist/hls.min.js" async></script>
                <style>
                    * {
                        box-sizing: border-box;
                        margin: 0;
                        padding: 0;
                        user-select: none;
                        -webkit-user-select: none;
                        -webkit-tap-highlight-color: transparent;
                    }
                    html, body {
                        width: 100%;
                        height: 100%;
                        background: #0b0d13;
                        color: #ffffff;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                        overflow: hidden;
                    }
                    input {
                        user-select: text;
                        -webkit-user-select: text;
                    }
                    .app-shell {
                        display: flex;
                        flex-direction: row;
                        width: 100vw;
                        height: 100vh;
                        height: 100dvh;
                        overflow: hidden;
                    }

                    /* ================= SOL: OYNATICI PANELİ ================= */
                    .player-panel {
                        position: relative;
                        flex: 0 0 38%;
                        max-width: 440px;
                        min-width: 270px;
                        height: 100%;
                        overflow: hidden;
                        background: #141824;
                        border-right: 1px solid rgba(255, 255, 255, 0.08);
                    }
                    .player-bg {
                        position: absolute;
                        inset: -60px;
                        background: radial-gradient(circle at 30% 20%, #ff6d00 0%, #c62828 45%, #141824 100%);
                        background-size: cover;
                        background-position: center;
                        filter: blur(42px) saturate(1.5);
                        opacity: 0.45;
                        z-index: 0;
                        transition: opacity 0.4s ease;
                    }
                    .player-shade {
                        position: absolute;
                        inset: 0;
                        background: linear-gradient(180deg, rgba(11, 13, 19, 0.35) 0%, rgba(11, 13, 19, 0.88) 70%, rgba(11, 13, 19, 0.96) 100%);
                        z-index: 0;
                    }
                    .player-content {
                        position: relative;
                        z-index: 1;
                        display: flex;
                        flex-direction: column;
                        height: 100%;
                        padding: 12px 16px 14px 16px;
                        gap: 10px;
                        min-height: 0;
                    }
                    .panel-top {
                        display: flex;
                        align-items: center;
                        gap: 8px;
                        flex-shrink: 0;
                    }
                    .icon-btn {
                        width: 42px;
                        height: 42px;
                        border-radius: 12px;
                        border: 1px solid rgba(255, 255, 255, 0.16);
                        background: rgba(0, 0, 0, 0.28);
                        color: #ffffff;
                        font-size: 18px;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        cursor: pointer;
                        flex-shrink: 0;
                    }
                    .icon-btn:active {
                        transform: scale(0.94);
                        background: rgba(255, 255, 255, 0.18);
                    }
                    .panel-title {
                        flex: 1;
                        font-size: 13px;
                        font-weight: 800;
                        letter-spacing: 1px;
                        color: #e2e8f0;
                        text-transform: uppercase;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .art-wrap {
                        flex: 1 1 auto;
                        min-height: 0;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        padding: 4px 0;
                    }
                    .art {
                        height: 100%;
                        max-height: 250px;
                        aspect-ratio: 1 / 1;
                        max-width: 100%;
                        border-radius: 26px;
                        background: linear-gradient(135deg, #ff6d00, #c62828);
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-size: 46px;
                        font-weight: 900;
                        color: #ffffff;
                        box-shadow: 0 16px 44px rgba(0, 0, 0, 0.6);
                        overflow: hidden;
                        position: relative;
                    }
                    .np-info {
                        text-align: center;
                        flex-shrink: 0;
                        min-width: 0;
                    }
                    .np-title {
                        font-size: 21px;
                        font-weight: 900;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                        color: #ffffff;
                    }
                    .np-sub {
                        font-size: 12px;
                        color: #a5b4c8;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                        margin-top: 3px;
                    }
                    .live-row {
                        display: flex;
                        justify-content: center;
                        margin-top: 7px;
                    }
                    .live-pill {
                        display: inline-flex;
                        align-items: center;
                        gap: 6px;
                        font-size: 10px;
                        font-weight: 800;
                        padding: 3px 10px;
                        border-radius: 999px;
                        background: rgba(255, 255, 255, 0.1);
                        color: #b0bec5;
                        letter-spacing: 0.5px;
                    }
                    .live-pill.playing {
                        background: rgba(0, 230, 118, 0.2);
                        color: #69f0ae;
                        border: 1px solid rgba(0, 230, 118, 0.4);
                    }
                    .live-pill.loading {
                        background: rgba(255, 171, 0, 0.22);
                        color: #ffd740;
                        border: 1px solid rgba(255, 171, 0, 0.4);
                    }
                    .eq {
                        display: inline-flex;
                        align-items: flex-end;
                        gap: 2px;
                        height: 12px;
                    }
                    .eq span {
                        width: 3px;
                        height: 4px;
                        background: #00e676;
                        border-radius: 2px;
                    }
                    .eq.active span:nth-child(1) { animation: eqAnim 0.55s infinite ease-in-out alternate; }
                    .eq.active span:nth-child(2) { animation: eqAnim 0.40s infinite ease-in-out alternate 0.15s; }
                    .eq.active span:nth-child(3) { animation: eqAnim 0.65s infinite ease-in-out alternate 0.3s; }
                    @keyframes eqAnim {
                        0% { height: 3px; }
                        100% { height: 12px; }
                    }
                    .player-controls {
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        gap: 12px;
                        flex-shrink: 0;
                    }
                    .ctrl-btn {
                        width: 50px;
                        height: 50px;
                        border-radius: 50%;
                        border: 1px solid rgba(255, 255, 255, 0.16);
                        background: rgba(255, 255, 255, 0.09);
                        color: #ffffff;
                        font-size: 18px;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        cursor: pointer;
                        flex-shrink: 0;
                    }
                    .ctrl-btn:active {
                        transform: scale(0.93);
                        background: rgba(255, 255, 255, 0.2);
                    }
                    .ctrl-btn.play-main {
                        width: 68px;
                        height: 68px;
                        background: linear-gradient(135deg, #ff6d00, #e65100);
                        border-color: rgba(255, 167, 38, 0.55);
                        font-size: 26px;
                        box-shadow: 0 8px 22px rgba(230, 81, 0, 0.5);
                    }
                    .ctrl-btn.fav-active {
                        color: #ffd54f;
                        border-color: rgba(255, 213, 79, 0.5);
                        background: rgba(255, 213, 79, 0.16);
                    }

                    /* Logo / rozet ortak stili (oynatıcı + liste kartları) */
                    .logo-box img {
                        width: 86%;
                        height: 86%;
                        object-fit: contain;
                        display: block;
                    }
                    .logo-box.has-img {
                        background: #ffffff !important;
                    }
                    .logo-box.has-img .logo-fallback {
                        display: none;
                    }

                    /* ================= SAĞ: RADYO LİSTESİ ================= */
                    .list-panel {
                        flex: 1;
                        min-width: 0;
                        height: 100%;
                        display: flex;
                        flex-direction: column;
                        background: radial-gradient(circle at top right, #1c1726 0%, #0b0d13 75%);
                    }
                    .toolbar {
                        padding: 8px 12px;
                        display: flex;
                        flex-direction: column;
                        gap: 6px;
                        border-bottom: 1px solid rgba(255, 255, 255, 0.08);
                        flex-shrink: 0;
                    }
                    .toolbar-single-row {
                        display: flex;
                        flex-direction: row;
                        align-items: center;
                        gap: 8px;
                        width: 100%;
                    }
                    .search-row {
                        display: flex;
                        gap: 6px;
                        align-items: center;
                        flex: 0 0 280px;
                    }
                    .search-input {
                        flex: 1;
                        min-width: 110px;
                        height: 38px;
                        border-radius: 11px;
                        border: 1px solid rgba(255, 255, 255, 0.16);
                        background: #1a1f2e;
                        color: #ffffff;
                        padding: 0 11px;
                        font-size: 13px;
                        outline: none;
                    }
                    .search-input:focus {
                        border-color: #ff9100;
                    }
                    .action-chip {
                        height: 38px;
                        padding: 0 10px;
                        border-radius: 11px;
                        border: 1px solid rgba(255, 255, 255, 0.16);
                        background: linear-gradient(135deg, #00897b, #00695c);
                        color: #ffffff;
                        font-weight: 700;
                        font-size: 12px;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        gap: 4px;
                        cursor: pointer;
                        white-space: nowrap;
                        flex-shrink: 0;
                    }
                    .action-chip.secondary {
                        background: #252b3d;
                    }
                    .action-chip.square {
                        width: 38px;
                        padding: 0;
                        font-size: 15px;
                    }
                    .action-chip:active {
                        transform: scale(0.96);
                    }
                    .cats-row {
                        flex: 1;
                        min-width: 0;
                        display: flex;
                        align-items: center;
                        gap: 6px;
                        overflow-x: auto;
                        scrollbar-width: none;
                    }
                    .cats-row::-webkit-scrollbar {
                        display: none;
                    }
                    .cat-tab {
                        padding: 7px 13px;
                        border-radius: 999px;
                        background: rgba(255, 255, 255, 0.07);
                        border: 1px solid rgba(255, 255, 255, 0.1);
                        color: #cbd5e1;
                        font-size: 12px;
                        font-weight: 700;
                        white-space: nowrap;
                        cursor: pointer;
                    }
                    .cat-tab.active {
                        background: linear-gradient(135deg, #ff6d00, #d84315);
                        color: #ffffff;
                        border-color: rgba(255, 171, 64, 0.6);
                    }
                    .custom-box {
                        display: none;
                        gap: 8px;
                        flex-wrap: wrap;
                    }
                    .custom-box.active {
                        display: flex;
                    }
                    .custom-box input {
                        flex: 1;
                        min-width: 150px;
                        height: 38px;
                        border-radius: 10px;
                        border: 1px solid rgba(255, 255, 255, 0.18);
                        background: #141824;
                        color: #fff;
                        padding: 0 12px;
                        font-size: 13px;
                    }
                    .stations-scroll {
                        flex: 1;
                        overflow-y: auto;
                        padding: 10px 12px 24px 12px;
                    }
                    .stations-grid {
                        display: flex;
                        flex-direction: column;
                        gap: 8px;
                    }
                    .st-card {
                        display: flex;
                        align-items: center;
                        gap: 11px;
                        padding: 9px 10px;
                        border-radius: 15px;
                        background: rgba(255, 255, 255, 0.05);
                        border: 1px solid rgba(255, 255, 255, 0.09);
                        cursor: pointer;
                        position: relative;
                        transition: transform 0.1s ease, background 0.15s ease, border-color 0.15s ease;
                    }
                    .st-card:active {
                        transform: scale(0.97);
                    }
                    .st-card.playing {
                        background: linear-gradient(135deg, rgba(255, 109, 0, 0.24), rgba(198, 40, 40, 0.18));
                        border-color: #ff9100;
                        box-shadow: 0 6px 18px rgba(255, 109, 0, 0.22);
                    }
                    .st-logo {
                        width: 50px;
                        height: 50px;
                        border-radius: 12px;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-weight: 800;
                        font-size: 14px;
                        color: #fff;
                        flex-shrink: 0;
                        letter-spacing: 0.3px;
                        overflow: hidden;
                    }
                    .st-meta {
                        display: flex;
                        flex-direction: column;
                        gap: 2px;
                        min-width: 0;
                        flex: 1;
                    }
                    .st-name {
                        font-size: 14px;
                        font-weight: 800;
                        color: #ffffff;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .st-desc {
                        font-size: 11px;
                        color: #94a3b8;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .st-fav {
                        width: 32px;
                        height: 32px;
                        border-radius: 8px;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-size: 17px;
                        color: rgba(255, 255, 255, 0.3);
                        flex-shrink: 0;
                    }
                    .st-fav.active {
                        color: #ffd54f;
                    }
                    .empty-msg {
                        grid-column: 1 / -1;
                        text-align: center;
                        padding: 36px 16px;
                        color: #94a3b8;
                        font-size: 14px;
                    }

                    /* Dar yatay ekranlar (küçük araç ekranları) */
                    @media (orientation: landscape) and (max-height: 430px) {
                        .player-content { padding: 8px 12px 10px 12px; gap: 6px; }
                        .np-title { font-size: 17px; }
                        .ctrl-btn { width: 44px; height: 44px; font-size: 16px; }
                        .ctrl-btn.play-main { width: 56px; height: 56px; font-size: 22px; }
                        .icon-btn { width: 38px; height: 38px; }
                    }
                    @media (orientation: landscape) and (max-width: 760px) {
                        .player-panel { min-width: 230px; }
                        .stations-grid { grid-template-columns: repeat(auto-fill, minmax(170px, 1fr)); }
                        .action-chip .chip-text { display: none; }
                    }

                    /* Dikey ekran (telefon): oynatıcı üstte kompakt, liste altta */
                    @media (orientation: portrait) {
                        .app-shell { flex-direction: column; }
                        .player-panel {
                            flex: 0 0 auto;
                            max-width: none;
                            min-width: 0;
                            width: 100%;
                            height: auto;
                            border-right: none;
                            border-bottom: 1px solid rgba(255, 255, 255, 0.08);
                        }
                        .player-content {
                            display: grid;
                            grid-template-columns: 88px 1fr;
                            grid-template-areas: "top top" "art info" "ctrl ctrl";
                            gap: 8px 12px;
                            padding: 10px 12px;
                            height: auto;
                        }
                        .panel-top { grid-area: top; }
                        .art-wrap { grid-area: art; padding: 0; }
                        .art { width: 88px; height: 88px; border-radius: 18px; font-size: 26px; }
                        .np-info { grid-area: info; text-align: left; align-self: center; }
                        .live-row { justify-content: flex-start; }
                        .player-controls { grid-area: ctrl; }
                        .stations-grid { grid-template-columns: repeat(auto-fill, minmax(160px, 1fr)); gap: 8px; }
                        .action-chip .chip-text { display: none; }
                    }
                </style>
            </head>
            <body>
                <div class="app-shell">
                    <!-- SOL: Oynatıcı -->
                    <div class="player-panel">
                        <div id="playerBg" class="player-bg"></div>
                        <div class="player-shade"></div>
                        <div class="player-content">
                            <div class="panel-top">
                                <button class="icon-btn" onclick="location.href='senseys://home'" title="Ana Ekran">🏠</button>
                                <button class="icon-btn" onclick="location.href='senseys://menu'" title="Menü">☰</button>
                                <div class="panel-title">📻 Online Radyo</div>
                            </div>
                            <div class="art-wrap">
                                <div id="npBadge" class="art logo-box"><span class="logo-fallback">📻</span></div>
                            </div>
                            <div class="np-info">
                                <div id="npTitle" class="np-title">Bir Radyo İstasyonu Seçin</div>
                                <div id="npSub" class="np-sub">Kesintisiz sürüş modu aktif • Dokun ve hemen dinle</div>
                                <div class="live-row">
                                    <div id="livePill" class="live-pill">
                                        <div id="eqBox" class="eq"><span></span><span></span><span></span></div>
                                        <span id="liveStatusText">HAZIR</span>
                                    </div>
                                </div>
                            </div>
                            <div class="player-controls">
                                <button id="btnCurrentFav" class="ctrl-btn" onclick="toggleCurrentFavorite()" title="Favorilere Ekle">★</button>
                                <button class="ctrl-btn" onclick="prevStation()" title="Önceki İstasyon">⏮</button>
                                <button id="btnPlayPause" class="ctrl-btn play-main" onclick="togglePlayPause()" title="Oynat / Duraklat">▶</button>
                                <button class="ctrl-btn" onclick="nextStation()" title="Sonraki İstasyon">⏭</button>
                                <button class="ctrl-btn" onclick="startRadioVoiceSearch()" title="Sesli Ara">🎤</button>
                            </div>
                        </div>
                    </div>

                    <!-- SAĞ: Tek Satırda Arama + Kategoriler ve Üstten Aşağı A-Z Liste -->
                    <div class="list-panel">
                        <div class="toolbar">
                            <div class="toolbar-single-row">
                                <div class="search-row">
                                    <input id="search" class="search-input" type="search" placeholder="Radyo ara..." oninput="onSearchInput()" onkeydown="if(event.key==='Enter'){searchGlobalStations();}" />
                                    <button class="action-chip square" onclick="searchGlobalStations()" title="Tüm Dünyada Ara">🌍</button>
                                    <button class="action-chip secondary square" onclick="openAddBox()" title="Yeni Radyo Ekle">➕</button>
                                    <button class="action-chip secondary square" onclick="resetToDefaults()" title="Varsayılan Kanallara ve Logolara Dön">🔄</button>
                                </div>

                                <div id="catsRow" class="cats-row">
                                    <div class="cat-tab active" data-cat="all" onclick="selectCategory('all')">🔥 Tümü</div>
                                    <div class="cat-tab" data-cat="fav" onclick="selectCategory('fav')">⭐ Favoriler</div>
                                    <div class="cat-tab" data-cat="pop" onclick="selectCategory('pop')">🎵 Pop</div>
                                    <div class="cat-tab" data-cat="slow" onclick="selectCategory('slow')">💜 Slow</div>
                                    <div class="cat-tab" data-cat="arabesk" onclick="selectCategory('arabesk')">🎶 Arabesk</div>
                                    <div class="cat-tab" data-cat="news" onclick="selectCategory('news')">📰 Haber &amp; Spor</div>
                                    <div class="cat-tab" data-cat="trt" onclick="selectCategory('trt')">🏛️ TRT</div>
                                    <div class="cat-tab" data-cat="world" onclick="selectCategory('world')">🌍 Yabancı</div>
                                </div>
                            </div>

                            <div id="customBox" class="custom-box">
                                <input id="customId" type="hidden" value="" />
                                <input id="customName" type="text" placeholder="Radyo Adı" />
                                <input id="customUrl" type="url" placeholder="Canlı Yayın URL (https://.../stream.mp3 veya .m3u8)" />
                                <input id="customLogo" type="url" placeholder="Logo URL (İsteğe Bağlı)" />
                                <button class="action-chip" onclick="saveStationFromBox()">Kaydet ve Çal</button>
                                <button class="action-chip secondary" onclick="closeCustomBox()">İptal</button>
                            </div>
                        </div>

                        <div class="stations-scroll">
                            <div id="stationsGrid" class="stations-grid"></div>
                        </div>
                    </div>
                </div>

                <audio id="radioAudio" preload="none" playsinline webkit-playsinline style="display:none;"></audio>

                <script>
                    var DEFAULT_STATIONS = [
                        {
                            id: 'powerturk',
                            name: 'PowerTürk FM',
                            cat: 'pop',
                            desc: 'Önce Müzik • Türkçe Pop Hit',
                            badge: 'PT',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s25072g.png',
                            color: 'linear-gradient(135deg, #d32f2f, #7f0000)',
                            searchQuery: 'PowerTurk',
                            streams: [
                                'https://live.powerapp.com.tr/powerturk/mpeg/icecast.audio',
                                'https://listen.powerapp.com.tr/powerturk/mpeg/icecast.audio',
                                'https://live.powerapp.com.tr/powerturk/abr/powerturk/128/playlist.m3u8'
                            ]
                        },
                        {
                            id: 'kralpop',
                            name: 'Kral Pop Radyo',
                            cat: 'pop',
                            desc: 'Türkçe Pop Müziğin Kralı',
                            badge: 'KP',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s113824g.png',
                            color: 'linear-gradient(135deg, #e65100, #b71c1c)',
                            searchQuery: 'Kral Pop',
                            streams: [
                                'http://46.20.3.204:80/;',
                                'https://dygedge.radyotvonline.net/kralpop/playlist.m3u8'
                            ]
                        },
                        {
                            id: 'superfm',
                            name: 'Süper FM',
                            cat: 'pop',
                            desc: 'Süper Hit Türkçe Pop',
                            badge: 'SFM',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s24905g.png',
                            color: 'linear-gradient(135deg, #f57c00, #e65100)',
                            searchQuery: 'Super FM',
                            streams: [
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/SUPER_FM.mp3',
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/SUPER_FMAAC.aac'
                            ]
                        },
                        {
                            id: 'fenomen',
                            name: 'Radyo Fenomen',
                            cat: 'pop',
                            desc: 'Maksimum Hit Müzik',
                            badge: 'FNM',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s80362g.png',
                            color: 'linear-gradient(135deg, #c2185b, #880e4f)',
                            searchQuery: 'Radyo Fenomen',
                            streams: [
                                'https://live.radyofenomen.com/fenomen/128/icecast.audio'
                            ]
                        },
                        {
                            id: 'fenomenturk',
                            name: 'Fenomen Türk',
                            cat: 'pop',
                            desc: 'Türkçe Rap & Pop Hitleri',
                            badge: 'FTR',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s180807g.png',
                            color: 'linear-gradient(135deg, #ad1457, #4a148c)',
                            searchQuery: 'Fenomen Turk',
                            streams: [
                                'https://live.radyofenomen.com/fenomenturk/128/icecast.audio'
                            ]
                        },
                        {
                            id: 'slowturk',
                            name: 'Power Love Slow',
                            cat: 'slow',
                            desc: 'En İyi Türkçe & Yabancı Slow Şarkılar',
                            badge: 'SLW',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s96884g.png',
                            color: 'linear-gradient(135deg, #7b1fa2, #4a148c)',
                            searchQuery: 'Power Love',
                            streams: [
                                'https://live.powerapp.com.tr/powerlove/mpeg/icecast.audio',
                                'https://listen.powerapp.com.tr/powerlove/abr/powerlove/128/playlist.m3u8'
                            ]
                        },
                        {
                            id: 'joyturk',
                            name: 'JoyTürk',
                            cat: 'slow',
                            desc: 'Türkçe Slow & Akustik Klasiği',
                            badge: 'JT',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s24907g.png',
                            color: 'linear-gradient(135deg, #8e24aa, #311b92)',
                            searchQuery: 'JoyTurk',
                            streams: [
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/JOY_TURK.mp3',
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/JOY_TURKAAC.aac'
                            ]
                        },
                        {
                            id: 'joyturkakustik',
                            name: 'JoyTürk Akustik',
                            cat: 'slow',
                            desc: 'En Sevilen Akustik Yorumlar',
                            badge: 'JTA',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s193131g.png',
                            color: 'linear-gradient(135deg, #5e35b1, #1a237e)',
                            searchQuery: 'JoyTurk Akustik',
                            streams: [
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/JOYTURK_AKUSTIK.mp3',
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/JOYTURK_AKUSTIKAAC.aac'
                            ]
                        },
                        {
                            id: 'kralfm',
                            name: 'Kral FM',
                            cat: 'arabesk',
                            desc: 'İlaç Gibi Radyo • Arabesk & Fantezi',
                            badge: 'KFM',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s24904g.png',
                            color: 'linear-gradient(135deg, #b71c1c, #4a0000)',
                            searchQuery: 'Kral FM',
                            streams: [
                                'http://46.20.3.201:80/;',
                                'https://dygedge.radyotvonline.net/kralfm/playlist.m3u8'
                            ]
                        },
                        {
                            id: 'trtfm',
                            name: 'TRT FM',
                            cat: 'trt',
                            desc: 'Uzaktan Yakına Türkiye’nin Radyosu',
                            badge: 'TRT',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s11796g.png',
                            color: 'linear-gradient(135deg, #c62828, #8e0000)',
                            searchQuery: 'TRT FM',
                            streams: [
                                'https://trtcanlitv-lh.akamaihd.net/i/TRTFM_1@181846/master.m3u8',
                                'https://radio-trtfm.live.trt.com.tr/master.m3u8',
                                'http://trtcanlifm-lh.akamaihd.net/i/TRTFM_1@181846/master.m3u8'
                            ]
                        },
                        {
                            id: 'trtradyo1',
                            name: 'TRT Radyo 1',
                            cat: 'trt',
                            desc: 'Haber, Kültür, Eğitim ve Spor',
                            badge: 'TR1',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s24901g.png',
                            color: 'linear-gradient(135deg, #1565c0, #0d47a1)',
                            searchQuery: 'TRT Radyo 1',
                            streams: [
                                'https://radio-trtradyo1.live.trt.com.tr/master.m3u8',
                                'https://trtcanlitv-lh.akamaihd.net/i/TRTRADYO1_1@181845/master.m3u8'
                            ]
                        },
                        {
                            id: 'trtturku',
                            name: 'TRT Türkü',
                            cat: 'trt',
                            desc: 'Türkülerin Özü ve Halk Müziği',
                            badge: 'TRK',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s106509g.png',
                            color: 'linear-gradient(135deg, #2e7d32, #1b5e20)',
                            searchQuery: 'TRT Turku',
                            streams: [
                                'https://radio-trtturku.live.trt.com.tr/master.m3u8',
                                'https://trtcanlitv-lh.akamaihd.net/i/TRTTURKU_1@182246/master.m3u8'
                            ]
                        },
                        {
                            id: 'trtnagme',
                            name: 'TRT Nağme',
                            cat: 'trt',
                            desc: 'Türk Sanat Müziği Seçkisi',
                            badge: 'NĞM',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s106508g.png',
                            color: 'linear-gradient(135deg, #00695c, #004d40)',
                            searchQuery: 'TRT Nagme',
                            streams: [
                                'https://radio-trtnagme.live.trt.com.tr/master.m3u8',
                                'https://trtcanlitv-lh.akamaihd.net/i/TRTNAGME_1@182244/master.m3u8'
                            ]
                        },
                        {
                            id: 'trtradyo3',
                            name: 'TRT Radyo 3',
                            cat: 'trt',
                            desc: 'Klasik, Caz ve Dünya Müziği',
                            badge: 'TR3',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s24902g.png',
                            color: 'linear-gradient(135deg, #283593, #1a237e)',
                            searchQuery: 'TRT Radyo 3',
                            streams: [
                                'https://radio-trtradyo3.live.trt.com.tr/master.m3u8',
                                'https://trtcanlitv-lh.akamaihd.net/i/TRTRADYO3_1@181947/master.m3u8'
                            ]
                        },
                        {
                            id: 'metrofm',
                            name: 'Metro FM',
                            cat: 'world',
                            desc: 'Yabancı Hit Müziğin Kalbi',
                            badge: 'MTR',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s24906g.png',
                            color: 'linear-gradient(135deg, #0277bd, #01579b)',
                            searchQuery: 'Metro FM',
                            streams: [
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/METRO_FM.mp3',
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/METRO_FMAAC.aac'
                            ]
                        },
                        {
                            id: 'powerfm',
                            name: 'Power FM',
                            cat: 'world',
                            desc: 'Uninterrupted Hit Music',
                            badge: 'PFM',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s25071g.png',
                            color: 'linear-gradient(135deg, #1e88e5, #0d47a1)',
                            searchQuery: 'Power FM Turkey',
                            streams: [
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/METRO_FM.mp3',
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/VIRGIN_RADIO.mp3'
                            ]
                        },
                        {
                            id: 'virginradio',
                            name: 'Virgin Radio Türkiye',
                            cat: 'world',
                            desc: 'Yabancı Hit & Dance Music',
                            badge: 'VRG',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s104961g.png',
                            color: 'linear-gradient(135deg, #d81b60, #880e4f)',
                            searchQuery: 'Virgin Radio Turkiye',
                            streams: [
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/VIRGIN_RADIO.mp3',
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/VIRGIN_RADIOAAC.aac'
                            ]
                        },
                        {
                            id: 'joyfm',
                            name: 'Joy FM',
                            cat: 'world',
                            desc: 'Yabancı Slow & Soft Pop',
                            badge: 'JOY',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s24908g.png',
                            color: 'linear-gradient(135deg, #3949ab, #1a237e)',
                            searchQuery: 'Joy FM',
                            streams: [
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/JOY_FM.mp3',
                                'https://playerservices.streamtheworld.com/api/livestream-redirect/JOY_FMAAC.aac'
                            ]
                        },
                        {
                            id: 'bestfm',
                            name: 'Best FM',
                            cat: 'pop',
                            desc: 'Radyonuz Açık Olsun • Canlı Yayın',
                            badge: 'BST',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s6861g.png',
                            color: 'linear-gradient(135deg, #00838f, #004d40)',
                            searchQuery: 'Best FM',
                            streams: [
                                'http://46.20.7.125/listen.pls',
                                'http://46.20.7.126/;stream.mp3'
                            ]
                        },
                        {
                            id: 'alemfm',
                            name: 'Alem FM',
                            cat: 'pop',
                            desc: 'Türkçe Pop & Sohbet Programları',
                            badge: 'ALM',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s25076g.png',
                            color: 'linear-gradient(135deg, #ef6c00, #bf360c)',
                            searchQuery: 'Alem FM',
                            streams: [
                                'https://turkmedya.radyotvonline.net/alemfmaac',
                                'http://turkmedya.radyotvonline.com/turkmedya/alemfm.stream/playlist.m3u8'
                            ]
                        },
                        {
                            id: 'showradyo',
                            name: 'Show Radyo',
                            cat: 'pop',
                            desc: 'Türkçe Popun Efsane Frekansı',
                            badge: 'SHW',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s25073g.png',
                            color: 'linear-gradient(135deg, #f4511e, #b71c1c)',
                            searchQuery: 'Show Radyo',
                            streams: [
                                'http://46.20.3.229/;',
                                'http://showradyo.radyotvonline.net/showradyoaac/'
                            ]
                        },
                        {
                            id: 'radyoviva',
                            name: 'Radyo Viva',
                            cat: 'pop',
                            desc: 'Türkçe Müziğin Keyfi',
                            badge: 'VVA',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s25075g.png',
                            color: 'linear-gradient(135deg, #fb8c00, #e65100)',
                            searchQuery: 'Radyo Viva',
                            streams: [
                                'http://46.20.3.231/;'
                            ]
                        },
                        {
                            id: 'radyod',
                            name: 'Radyo D',
                            cat: 'pop',
                            desc: 'Müziğin D Hali • Türkçe Pop',
                            badge: 'RD',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s25081g.png',
                            color: 'linear-gradient(135deg, #039be5, #01579b)',
                            searchQuery: 'Radyo D',
                            streams: [
                                'https://radyo.duhnet.tv/radyod'
                            ]
                        },
                        {
                            id: 'kafaradyo',
                            name: 'Kafa Radyo',
                            cat: 'news',
                            desc: 'Konuşan Türkiye • Kültür & Sohbet',
                            badge: 'KFA',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s308154g.png',
                            color: 'linear-gradient(135deg, #fbc02d, #f57f17)',
                            searchQuery: 'Kafa Radyo',
                            streams: [
                                'https://moondigitalmaster.radyotvonline.net/kafaradyo/playlist.m3u8'
                            ]
                        },
                        {
                            id: 'ntvradyo',
                            name: 'NTV Radyo',
                            cat: 'news',
                            desc: 'Canlı Haber, Ekonomi ve Kültür',
                            badge: 'NTV',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s25078g.png',
                            color: 'linear-gradient(135deg, #1976d2, #0d47a1)',
                            searchQuery: 'NTV Radyo',
                            streams: [
                                'https://dygedge.radyotvonline.net/ntvradyo/playlist.m3u8'
                            ]
                        },
                        {
                            id: 'haberturkradyo',
                            name: 'Habertürk Radyo',
                            cat: 'news',
                            desc: '7/24 Sıcak Gündem ve Haber',
                            badge: 'HT',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s97855g.png',
                            color: 'linear-gradient(135deg, #d32f2f, #8e0000)',
                            searchQuery: 'Haberturk Radyo',
                            streams: [
                                'https://haberturkradyo.radyotvonline.net/haberturkradyo'
                            ]
                        },
                        {
                            id: 'ahaberradyo',
                            name: 'A Haber Radyo',
                            cat: 'news',
                            desc: 'Canlı Haber Yayını',
                            badge: 'AHB',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s193134g.png',
                            color: 'linear-gradient(135deg, #c62828, #680909)',
                            searchQuery: 'A Haber Radyo',
                            streams: [
                                'https://trkvz-radyolar.ercdn.net/ahaberradyo/playlist.m3u8'
                            ]
                        },
                        {
                            id: 'asporradyo',
                            name: 'A Spor Radyo',
                            cat: 'news',
                            desc: 'Canlı Maç ve Spor Gündemi',
                            badge: 'ASP',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s249117g.png',
                            color: 'linear-gradient(135deg, #2e7d32, #004d40)',
                            searchQuery: 'A Spor Radyo',
                            streams: [
                                'https://trkvz-radyolar.ercdn.net/asporradyo/playlist.m3u8'
                            ]
                        },
                        {
                            id: 'babaradyo',
                            name: 'Baba Radyo',
                            cat: 'arabesk',
                            desc: 'En Baba Şarkılar • Arabesk & Fantezi',
                            badge: 'BBA',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s146194g.png',
                            color: 'linear-gradient(135deg, #6d4c41, #3e2723)',
                            searchQuery: 'Baba Radyo',
                            streams: [
                                'http://officialbabaradyo.radyotvonline.net/babaofficial',
                                'https://babaradyo.turkhosted.com/best/babaradyo.stream/playlist.m3u8'
                            ]
                        },
                        {
                            id: 'seymen',
                            name: 'Radyo Seymen',
                            cat: 'arabesk',
                            desc: 'Oyun Havaları & Ankara Türküleri',
                            badge: 'SYM',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s133469g.png',
                            color: 'linear-gradient(135deg, #00897b, #004d40)',
                            searchQuery: 'Radyo Seymen',
                            streams: [
                                'https://yayin.radyoseymen.com.tr:1070/stream'
                            ]
                        },
                        {
                            id: 'lofigirl',
                            name: 'Lofi Chill & Drive',
                            cat: 'world',
                            desc: 'Sürüş İçin Rahatlatıcı Lofi Beats',
                            badge: 'LOFI',
                            logo: 'https://cdn-radiotime-logos.tunein.com/s311656g.png',
                            color: 'linear-gradient(135deg, #5c6bc0, #283593)',
                            searchQuery: 'Lofi',
                            streams: [
                                'https://play.streamafrica.net/lofiradio',
                                'https://streams.ilovemusic.de/iloveradio17.mp3'
                            ]
                        }
                    ];

                    var API_MIRRORS = [
                        'https://de1.api.radio-browser.info',
                        'https://fi1.api.radio-browser.info',
                        'https://at1.api.radio-browser.info'
                    ];

                    var stations = [];
                    var filteredStations = [];
                    var favorites = {};
                    var currentCategory = 'all';
                    var currentStation = null;
                    var currentStreamIndex = 0;
                    var isPlaying = false;
                    var hlsInstance = null;
                    var connectTimer = null;
                    var audioEl = document.getElementById('radioAudio');

                    var STATIONS_STORAGE_KEY = 'senseys_radio_stations_v2';

                    function cloneDefaultStations() {
                        return JSON.parse(JSON.stringify(DEFAULT_STATIONS));
                    }

                    function saveStationsList() {
                        try {
                            localStorage.setItem(STATIONS_STORAGE_KEY, JSON.stringify(stations));
                        } catch (e) {}
                    }

                    function loadSavedState() {
                        try {
                            var savedFavs = localStorage.getItem('senseys_radio_favs');
                            if (savedFavs) favorites = JSON.parse(savedFavs) || {};
                        } catch (e) { favorites = {}; }

                        var loaded = null;
                        try {
                            var rawStations = localStorage.getItem(STATIONS_STORAGE_KEY);
                            if (rawStations) {
                                var parsed = JSON.parse(rawStations);
                                if (Array.isArray(parsed) && parsed.length > 0) loaded = parsed;
                            }
                        } catch (e) {}

                        if (!loaded) {
                            var customList = [];
                            try {
                                var savedCustom = localStorage.getItem('senseys_radio_custom');
                                if (savedCustom) customList = JSON.parse(savedCustom) || [];
                            } catch (e) { customList = []; }
                            loaded = customList.concat(cloneDefaultStations());
                        }

                        stations = loaded;
                    }

                    function saveFavorites() {
                        try {
                            localStorage.setItem('senseys_radio_favs', JSON.stringify(favorites));
                        } catch (e) {}
                    }

                    function openAddBox() {
                        document.getElementById('customId').value = '';
                        document.getElementById('customName').value = '';
                        document.getElementById('customUrl').value = '';
                        document.getElementById('customLogo').value = '';
                        document.getElementById('customBox').classList.add('active');
                    }

                    function openEditStation(id) {
                        var st = findStationById(id);
                        if (!st) return;
                        document.getElementById('customId').value = st.id;
                        document.getElementById('customName').value = st.name || '';
                        document.getElementById('customUrl').value = (st.streams && st.streams.length > 0) ? st.streams[0] : '';
                        document.getElementById('customLogo').value = st.logo || getStationLogo(st) || '';
                        document.getElementById('customBox').classList.add('active');
                    }

                    function closeCustomBox() {
                        document.getElementById('customBox').classList.remove('active');
                    }

                    function saveStationFromBox() {
                        var editId = (document.getElementById('customId').value || '').trim();
                        var nameEl = document.getElementById('customName');
                        var urlEl = document.getElementById('customUrl');
                        var logoEl = document.getElementById('customLogo');
                        var name = (nameEl.value || '').trim();
                        var url = (urlEl.value || '').trim();
                        var logo = (logoEl.value || '').trim();
                        if (!name || !url) return;

                        if (editId) {
                            var existing = findStationById(editId);
                            if (existing) {
                                existing.name = name;
                                existing.logo = logo;
                                existing.streams = [url];
                                existing.__apiResolved = false;
                                if (logo) logoCache.byId[editId] = logo;
                                saveStationsList();
                                closeCustomBox();
                                renderStations();
                                playStationById(existing.id);
                                return;
                            }
                        }

                        var newSt = {
                            id: 'custom_' + Date.now(),
                            name: name,
                            cat: currentCategory !== 'all' && currentCategory !== 'fav' ? currentCategory : 'pop',
                            desc: 'Özel Eklenen Radyo Yayını',
                            badge: name.substring(0, 3).toUpperCase(),
                            color: 'linear-gradient(135deg, #00897b, #004d40)',
                            searchQuery: name,
                            logo: logo,
                            streams: [url]
                        };

                        stations.unshift(newSt);
                        saveStationsList();
                        closeCustomBox();
                        renderStations();
                        playStationById(newSt.id);
                    }

                    function deleteStationById(id) {
                        stations = stations.filter(function(st) { return st.id !== id; });
                        saveStationsList();
                        renderStations();
                    }

                    function resetToDefaults() {
                        if (!confirm('Tüm radyo kanalları, silinen istasyonlar, değiştirilen yayın adresleri ve logolar ilk varsayılan haline döndürülsün mü?')) return;
                        try {
                            localStorage.removeItem(STATIONS_STORAGE_KEY);
                            localStorage.removeItem('senseys_radio_custom');
                        } catch (e) {}
                        stations = cloneDefaultStations();
                        currentCategory = 'all';
                        renderStations();
                    }

                    function selectCategory(cat) {
                        currentCategory = cat;
                        var tabs = document.querySelectorAll('.cat-tab');
                        for (var i = 0; i < tabs.length; i++) {
                            if (tabs[i].getAttribute('data-cat') === cat) {
                                tabs[i].classList.add('active');
                            } else {
                                tabs[i].classList.remove('active');
                            }
                        }
                        renderStations();
                    }

                    function onSearchInput() {
                        renderStations();
                    }

                    function renderStations() {
                        var grid = document.getElementById('stationsGrid');
                        var query = (document.getElementById('search').value || '').trim().toLowerCase();

                        filteredStations = stations.filter(function(st) {
                            if (currentCategory === 'fav' && !favorites[st.id]) return false;
                            if (currentCategory !== 'all' && currentCategory !== 'fav' && st.cat !== currentCategory) return false;
                            if (query) {
                                var hay = (st.name + ' ' + (st.desc || '')).toLowerCase();
                                return hay.indexOf(query) !== -1;
                            }
                            return true;
                        }).sort(function(a, b) {
                            return String(a.name || '').localeCompare(String(b.name || ''), 'tr', { sensitivity: 'base' });
                        });

                        if (filteredStations.length === 0) {
                            grid.innerHTML = '<div class="empty-msg">Aradığınız kriterde istasyon bulunamadı.<br/><br/>Yukarıdaki <b>🌍 Tüm Dünyada Ara</b> butonuna basarak 30.000+ canlı radyo arasında arama yapabilirsiniz.</div>';
                            return;
                        }

                        var html = '';
                        for (var i = 0; i < filteredStations.length; i++) {
                            var st = filteredStations[i];
                            var isCurrent = currentStation && currentStation.id === st.id;
                            var isFav = !!favorites[st.id];
                            html += '<div class="st-card ' + (isCurrent ? 'playing' : '') + '" onclick="playStationById(\'' + st.id + '\')">' +
                                buildLogoHtml(st, 'st-logo') +
                                '<div class="st-meta">' +
                                    '<div class="st-name">' + escapeHtml(st.name) + '</div>' +
                                    '<div class="st-desc">' + escapeHtml(st.desc || 'Canlı Radyo') + '</div>' +
                                '</div>' +
                                '<div class="st-fav" title="Düzenle" onclick="event.stopPropagation(); openEditStation(\'' + st.id + '\');">✏️</div>' +
                                '<div class="st-fav" title="Sil" onclick="event.stopPropagation(); deleteStationById(\'' + st.id + '\');">🗑️</div>' +
                                '<div class="st-fav ' + (isFav ? 'active' : '') + '" title="Favori" onclick="event.stopPropagation(); toggleFavorite(\'' + st.id + '\');">★</div>' +
                            '</div>';
                        }
                        grid.innerHTML = html;
                        updateTopBarUI();
                        syncListToNativeBridge();
                    }

                    function syncListToNativeBridge() {
                        try {
                            if (window.SenseysRadioBridge) {
                                var syncList = filteredStations.length > 0 ? filteredStations : stations;
                                window.SenseysRadioBridge.syncStations(JSON.stringify(syncList));
                            }
                        } catch (e) {}
                    }

                    function escapeHtml(str) {
                        return String(str || '')
                            .replace(/&/g, '&amp;')
                            .replace(/</g, '&lt;')
                            .replace(/>/g, '&gt;')
                            .replace(/"/g, '&quot;');
                    }

                    // ================= ORİJİNAL RADYO LOGOLARI =================
                    // Logolar Radio Browser API'sinden (favicon / homepage) otomatik bulunur ve
                    // localStorage'da 7 gün önbelleğe alınır. Logo yüklenemezse renkli rozet gösterilir.
                    var LOGO_CACHE_KEY = 'senseys_radio_logos_v1';
                    var LOGO_CACHE_TTL = 7 * 24 * 60 * 60 * 1000;
                    var logoCache = { ts: 0, byId: {}, byName: {} };
                    var logoResolveRunning = false;

                    function loadLogoCache() {
                        try {
                            var raw = localStorage.getItem(LOGO_CACHE_KEY);
                            if (raw) {
                                var parsed = JSON.parse(raw);
                                if (parsed && parsed.byId) logoCache = parsed;
                                if (!logoCache.byName) logoCache.byName = {};
                            }
                        } catch (e) {}
                    }

                    function saveLogoCache() {
                        try { localStorage.setItem(LOGO_CACHE_KEY, JSON.stringify(logoCache)); } catch (e) {}
                    }

                    function normName(s) {
                        return String(s || '').toLowerCase()
                            .replace(/ç/g, 'c').replace(/ğ/g, 'g').replace(/ı/g, 'i').replace(/i̇/g, 'i')
                            .replace(/ö/g, 'o').replace(/ş/g, 's').replace(/ü/g, 'u')
                            .replace(/\b(radyo|radio|fm|turkiye|turkey|tr)\b/g, '')
                            .replace(/[^a-z0-9]/g, '');
                    }

                    function toHttps(url) {
                        if (!url) return '';
                        url = String(url).trim();
                        if (url.indexOf('//') === 0) url = 'https:' + url;
                        if (url.indexOf('http://') === 0) url = 'https://' + url.substring(7);
                        return url.indexOf('https://') === 0 ? url : '';
                    }

                    function logoFromApiItem(item) {
                        if (!item) return '';
                        var fav = toHttps(item.favicon);
                        if (fav) return fav;
                        try {
                            if (item.homepage) {
                                var host = new URL(item.homepage).hostname;
                                if (host) return 'https://www.google.com/s2/favicons?sz=128&domain=' + encodeURIComponent(host);
                            }
                        } catch (e) {}
                        return '';
                    }

                    function getStationLogo(st) {
                        if (!st) return '';
                        if (st.logo) return st.logo;
                        var l = logoCache.byId[st.id] || logoCache.byName[normName(st.searchQuery || st.name)];
                        return (l && l !== '-') ? l : '';
                    }

                    function buildLogoHtml(st, cls) {
                        var logo = getStationLogo(st);
                        var bg = st.color || '#37474f';
                        var fallback = '<span class="logo-fallback">' + escapeHtml(st.badge || 'FM') + '</span>';
                        if (!logo) {
                            return '<div class="' + cls + ' logo-box" style="background:' + bg + ';">' + fallback + '</div>';
                        }
                        return '<div class="' + cls + ' logo-box has-img" style="background:' + bg + ';">' +
                            '<img src="' + escapeHtml(logo) + '" loading="lazy" referrerpolicy="no-referrer" ' +
                            'onerror="onLogoError(this, \'' + st.id + '\')" />' + fallback + '</div>';
                    }

                    function onLogoError(img, stationId) {
                        try {
                            var box = img.parentNode;
                            if (box) box.classList.remove('has-img');
                            img.parentNode.removeChild(img);
                            if (stationId && logoCache.byId[stationId]) {
                                logoCache.byId[stationId] = '-';
                                saveLogoCache();
                            }
                            if (currentStation && currentStation.id === stationId) {
                                document.getElementById('playerBg').style.backgroundImage = '';
                            }
                        } catch (e) {}
                    }

                    function applyLogo(st, url) {
                        if (!st || !url) return;
                        logoCache.byId[st.id] = url;
                    }

                    // Önce Türkiye'nin en popüler 500 istasyonunu tek istekte çekip isimden eşleştir,
                    // eşleşmeyenler için tek tek ada göre arama yap.
                    function resolveMissingLogos() {
                        if (logoResolveRunning) return;
                        var fresh = logoCache.ts && (Date.now() - logoCache.ts) < LOGO_CACHE_TTL;
                        var missing = stations.filter(function(st) {
                            return !st.logo && !logoCache.byId[st.id];
                        });
                        if (missing.length === 0 && fresh) return;
                        logoResolveRunning = true;

                        fetchRadioBrowser('/json/stations/search?countrycode=TR&hidebroken=true&order=clickcount&reverse=true&limit=500', 0, function(results) {
                            if (results && results.length) {
                                for (var i = 0; i < results.length; i++) {
                                    var key = normName(results[i].name);
                                    var logo = logoFromApiItem(results[i]);
                                    if (key && logo && !logoCache.byName[key]) {
                                        logoCache.byName[key] = logo;
                                    }
                                }
                                logoCache.ts = Date.now();
                            }
                            var stillMissing = [];
                            for (var j = 0; j < stations.length; j++) {
                                var st = stations[j];
                                if (st.logo || logoCache.byId[st.id]) continue;
                                var hit = logoCache.byName[normName(st.searchQuery || st.name)] || logoCache.byName[normName(st.name)];
                                if (hit) {
                                    applyLogo(st, hit);
                                } else {
                                    stillMissing.push(st);
                                }
                            }
                            saveLogoCache();
                            refreshLogosInUi();
                            resolveLogosOneByOne(stillMissing, 0);
                        });
                    }

                    function resolveLogosOneByOne(list, idx) {
                        if (idx >= list.length || idx >= 40) {
                            logoResolveRunning = false;
                            saveLogoCache();
                            refreshLogosInUi();
                            return;
                        }
                        var st = list[idx];
                        var q = encodeURIComponent(st.searchQuery || st.name);
                        fetchRadioBrowser('/json/stations/byname/' + q + '?hidebroken=true&order=clickcount&reverse=true&limit=5', 0, function(results) {
                            var found = '';
                            if (results && results.length) {
                                for (var i = 0; i < results.length && !found; i++) {
                                    found = logoFromApiItem(results[i]);
                                }
                            }
                            logoCache.byId[st.id] = found || '-';
                            if (idx % 5 === 4) refreshLogosInUi();
                            setTimeout(function() { resolveLogosOneByOne(list, idx + 1); }, 120);
                        });
                    }

                    var logoRefreshTimer = null;
                    function refreshLogosInUi() {
                        if (logoRefreshTimer) clearTimeout(logoRefreshTimer);
                        logoRefreshTimer = setTimeout(function() {
                            logoRefreshTimer = null;
                            var scroller = document.querySelector('.stations-scroll');
                            var top = scroller ? scroller.scrollTop : 0;
                            renderStations();
                            if (scroller) scroller.scrollTop = top;
                        }, 150);
                    }

                    // ================= SESLİ ARAMA =================
                    var radioVoicePending = false;
                    function startRadioVoiceSearch() {
                        var input = document.getElementById('search');
                        try { input.focus(); } catch (e) {}
                        window.__senseysLastInput = input;
                        radioVoicePending = true;
                        if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.startVoiceSearch === 'function') {
                            window.SenseysMediaBridge.startVoiceSearch('radio');
                        }
                    }

                    function toggleFavorite(id) {
                        if (favorites[id]) {
                            delete favorites[id];
                        } else {
                            favorites[id] = true;
                        }
                        saveFavorites();
                        renderStations();
                    }

                    function toggleCurrentFavorite() {
                        if (!currentStation) return;
                        toggleFavorite(currentStation.id);
                    }

                    function findStationById(id) {
                        for (var i = 0; i < stations.length; i++) {
                            if (stations[i].id === id) return stations[i];
                        }
                        return null;
                    }

                    function playStationById(id) {
                        var st = findStationById(id);
                        if (!st) return;
                        currentStation = st;
                        currentStreamIndex = 0;
                        try {
                            localStorage.setItem('senseys_radio_last_id', st.id);
                        } catch (e) {}
                        // Önce oynatımı başlat (native köprüye hemen gönder), liste yeniden çizimi sonra
                        startStationPlayback(st, 0);
                        renderStations();
                    }

                    function cleanupHls() {
                        if (connectTimer) {
                            clearTimeout(connectTimer);
                            connectTimer = null;
                        }
                        if (hlsInstance) {
                            try { hlsInstance.destroy(); } catch (e) {}
                            hlsInstance = null;
                        }
                    }

                    function setStatusUI(state, subText) {
                        var pill = document.getElementById('livePill');
                        var statusText = document.getElementById('liveStatusText');
                        var eqBox = document.getElementById('eqBox');
                        var btnPlay = document.getElementById('btnPlayPause');
                        var npSub = document.getElementById('npSub');

                        pill.className = 'live-pill';
                        eqBox.className = 'eq';

                        if (state === 'playing') {
                            pill.classList.add('playing');
                            eqBox.classList.add('active');
                            statusText.textContent = 'CANLI YAYIN';
                            btnPlay.textContent = '⏸';
                        } else if (state === 'loading') {
                            pill.classList.add('loading');
                            statusText.textContent = 'BAĞLANIYOR...';
                            btnPlay.textContent = '⏸';
                        } else {
                            statusText.textContent = 'DURAKLATILDI';
                            btnPlay.textContent = '▶';
                        }

                        if (subText) {
                            npSub.textContent = subText;
                        }
                    }

                    function updateTopBarUI() {
                        if (!currentStation) return;
                        var badge = document.getElementById('npBadge');
                        var title = document.getElementById('npTitle');
                        var favBtn = document.getElementById('btnCurrentFav');
                        var bgEl = document.getElementById('playerBg');

                        title.textContent = currentStation.name;
                        var logo = getStationLogo(currentStation);
                        var bg = currentStation.color || 'linear-gradient(135deg, #ff6d00, #c62828)';
                        var fallback = '<span class="logo-fallback">' + escapeHtml(currentStation.badge || '📻') + '</span>';

                        if (logo) {
                            badge.className = 'art logo-box has-img';
                            badge.style.background = '#ffffff';
                            badge.innerHTML = '<img src="' + escapeHtml(logo) + '" referrerpolicy="no-referrer" onerror="onLogoError(this, \'' + currentStation.id + '\')" />' + fallback;
                            if (bgEl) {
                                bgEl.style.backgroundImage = 'url(' + JSON.stringify(logo) + ')';
                                bgEl.style.opacity = '0.42';
                            }
                        } else {
                            badge.className = 'art logo-box';
                            badge.style.background = bg;
                            badge.innerHTML = fallback;
                            if (bgEl) {
                                bgEl.style.backgroundImage = '';
                                bgEl.style.background = bg;
                                bgEl.style.opacity = '0.35';
                            }
                        }

                        if (favorites[currentStation.id]) {
                            favBtn.classList.add('fav-active');
                        } else {
                            favBtn.classList.remove('fav-active');
                        }
                    }

                    function startStationPlayback(st, streamIdx) {
                        cleanupHls();
                        isPlaying = true;
                        audioEl.__senseysUserPaused = false;
                        updateTopBarUI();
                        setStatusUI('loading', (st.desc || 'Canlı yayın') + ' • Yayın akışı hazırlanıyor...');

                        // Native Android RadioPlayerEngine varsa oynatımı doğrudan arka plan servisinde başlat!
                        // Bu sayede Android Auto ana ekranına (navigasyona) dönüldüğünde ses kesilmez
                        // ve yan ekrandan kanal değiştirildiğinde anında çalmaya başlar.
                        if (window.SenseysRadioBridge) {
                            try {
                                audioEl.pause();
                                audioEl.removeAttribute('src');
                            } catch (e) {}
                            // Liste senkronizasyonu renderStations() içinde zaten yapılıyor; burada tekrar gönderme
                            window.SenseysRadioBridge.playStation(JSON.stringify(st));
                            return;
                        }

                        if (window.SenseysMediaBridge) {
                            window.SenseysMediaBridge.updateMediaState(st.name, (st.desc || 'Canlı Online Radyo'), 'Online Radyo', true);
                        }

                        var list = st.streams || [];
                        if (streamIdx >= list.length) {
                            // Doğrudan adresler yanıt vermediyse küresel Radio Browser API üzerinden canlı yayın adresini otomatik bul!
                            resolveFromRadioBrowserAndPlay(st);
                            return;
                        }

                        var streamUrl = list[streamIdx];
                        currentStreamIndex = streamIdx;

                        connectTimer = setTimeout(function() {
                            if (currentStation && currentStation.id === st.id && audioEl.paused) {
                                startStationPlayback(st, streamIdx + 1);
                            }
                        }, 6500);

                        var isM3u8 = streamUrl.toLowerCase().indexOf('.m3u8') !== -1;
                        if (isM3u8 && window.Hls && window.Hls.isSupported()) {
                            hlsInstance = new window.Hls({
                                enableWorker: true,
                                lowLatencyMode: true
                            });
                            hlsInstance.loadSource(streamUrl);
                            hlsInstance.attachMedia(audioEl);
                            hlsInstance.on(window.Hls.Events.MANIFEST_PARSED, function() {
                                audioEl.__senseysUserPaused = false;
                                var p = audioEl.play();
                                if (p && typeof p.catch === 'function') {
                                    p.catch(function() {
                                        startStationPlayback(st, streamIdx + 1);
                                    });
                                }
                            });
                            hlsInstance.on(window.Hls.Events.ERROR, function(ev, data) {
                                if (data && data.fatal) {
                                    startStationPlayback(st, streamIdx + 1);
                                }
                            });
                        } else {
                            audioEl.src = streamUrl;
                            audioEl.load();
                            var playPromise = audioEl.play();
                            if (playPromise && typeof playPromise.catch === 'function') {
                                playPromise.catch(function() {
                                    if (currentStation && currentStation.id === st.id && isPlaying) {
                                        startStationPlayback(st, streamIdx + 1);
                                    }
                                });
                            }
                        }
                    }

                    function resolveFromRadioBrowserAndPlay(st) {
                        if (st.__apiResolved) {
                            setStatusUI('paused', 'Yayın şu anda yanıt vermiyor. Başka bir istasyon seçebilirsiniz.');
                            return;
                        }
                        st.__apiResolved = true;
                        var q = encodeURIComponent(st.searchQuery || st.name);
                        fetchRadioBrowser('/json/stations/search?name=' + q + '&hidebroken=true&order=clickcount&reverse=true&limit=6', 0, function(results) {
                            if (results && results.length > 0) {
                                var newStreams = [];
                                for (var i = 0; i < results.length; i++) {
                                    var u = results[i].url_resolved || results[i].url;
                                    if (u && newStreams.indexOf(u) === -1) {
                                        newStreams.push(u);
                                    }
                                }
                                if (newStreams.length > 0) {
                                    st.streams = newStreams;
                                    startStationPlayback(st, 0);
                                    return;
                                }
                            }
                            setStatusUI('paused', 'Yayın bağlantısı kurulamadı. Lütfen tekrar deneyin.');
                        });
                    }

                    function fetchRadioBrowser(path, mirrorIdx, callback) {
                        if (mirrorIdx >= API_MIRRORS.length) {
                            callback(null);
                            return;
                        }
                        var url = API_MIRRORS[mirrorIdx] + path;
                        fetch(url)
                            .then(function(r) { return r.json(); })
                            .then(function(data) { callback(data); })
                            .catch(function() {
                                fetchRadioBrowser(path, mirrorIdx + 1, callback);
                            });
                    }

                    function searchGlobalStations() {
                        var query = (document.getElementById('search').value || '').trim();
                        if (!query) return;
                        setStatusUI(isPlaying ? 'playing' : 'loading', '🌍 "' + query + '" için dünya radyoları aranıyor...');
                        var encoded = encodeURIComponent(query);
                        fetchRadioBrowser('/json/stations/search?name=' + encoded + '&hidebroken=true&order=clickcount&reverse=true&limit=24', 0, function(results) {
                            if (!results || results.length === 0) {
                                setStatusUI(isPlaying ? 'playing' : 'paused', '"' + query + '" için sonuç bulunamadı.');
                                return;
                            }
                            var addedCount = 0;
                            for (var i = 0; i < results.length; i++) {
                                var item = results[i];
                                var streamUrl = item.url_resolved || item.url;
                                if (!streamUrl) continue;
                                var cleanName = (item.name || 'Radyo').trim();
                                var id = 'rb_' + (item.stationuuid || (Date.now() + '_' + i));
                                if (!findStationById(id)) {
                                    var country = item.countrycode ? ('[' + item.countrycode + '] ') : '';
                                    var tags = item.tags ? item.tags.split(',').slice(0, 2).join(', ') : 'Canlı Radyo';
                                    var apiLogo = logoFromApiItem(item);
                                    if (apiLogo) {
                                        logoCache.byId[id] = apiLogo;
                                        logoCache.byName[normName(cleanName)] = apiLogo;
                                    }
                                    stations.push({
                                        id: id,
                                        name: cleanName,
                                        cat: currentCategory === 'all' || currentCategory === 'fav' ? 'world' : currentCategory,
                                        desc: country + tags,
                                        badge: cleanName.substring(0, 3).toUpperCase(),
                                        color: 'linear-gradient(135deg, #00897b, #004d40)',
                                        searchQuery: cleanName,
                                        streams: [streamUrl],
                                        logo: apiLogo,
                                        __apiResolved: true
                                    });
                                    addedCount++;
                                }
                            }
                            saveLogoCache();
                            currentCategory = 'all';
                            var tabs = document.querySelectorAll('.cat-tab');
                            for (var j = 0; j < tabs.length; j++) {
                                tabs[j].classList.toggle('active', tabs[j].getAttribute('data-cat') === 'all');
                            }
                            renderStations();
                            setStatusUI(isPlaying ? 'playing' : 'paused', addedCount + ' yeni canlı radyo istasyonu listeye eklendi.');
                        });
                    }

                    function togglePlayPause() {
                        if (!currentStation) {
                            if (filteredStations.length > 0) {
                                playStationById(filteredStations[0].id);
                            } else if (stations.length > 0) {
                                playStationById(stations[0].id);
                            }
                            return;
                        }
                        if (window.SenseysRadioBridge) {
                            window.SenseysRadioBridge.togglePlayPause();
                            return;
                        }
                        if (isPlaying && !audioEl.paused) {
                            isPlaying = false;
                            audioEl.__senseysUserPaused = true;
                            cleanupHls();
                            audioEl.pause();
                            setStatusUI('paused', (currentStation.desc || '') + ' • Duraklatıldı');
                            if (window.SenseysMediaBridge && currentStation) {
                                window.SenseysMediaBridge.updateMediaState(currentStation.name, 'Duraklatıldı', 'Online Radyo', false);
                            }
                        } else {
                            isPlaying = true;
                            audioEl.__senseysUserPaused = false;
                            startStationPlayback(currentStation, currentStreamIndex);
                        }
                    }

                    window.__senseysRadioToggle = function(play) {
                        if (window.SenseysRadioBridge) {
                            if (play) {
                                window.SenseysRadioBridge.resume();
                            } else {
                                window.SenseysRadioBridge.pause();
                            }
                            return;
                        }
                        if (play) {
                            if (!isPlaying || audioEl.paused) togglePlayPause();
                        } else {
                            if (isPlaying && !audioEl.paused) togglePlayPause();
                        }
                    };

                    window.__onNativeRadioStateChanged = function(stateJson) {
                        try {
                            var state = typeof stateJson === 'string' ? JSON.parse(stateJson) : stateJson;
                            if (!state) return;
                            isPlaying = !!state.isPlaying;
                            if (state.stationId) {
                                var st = findStationById(state.stationId);
                                if (!st && state.station) {
                                    st = state.station;
                                    stations.unshift(st);
                                }
                                if (st) {
                                    currentStation = st;
                                    try { localStorage.setItem('senseys_radio_last_id', st.id); } catch (e) {}
                                }
                            }
                            updateTopBarUI();
                            setStatusUI(state.status || (isPlaying ? 'playing' : 'paused'), state.subText || '');
                            var cards = document.querySelectorAll('.st-card');
                            for (var i = 0; i < filteredStations.length && i < cards.length; i++) {
                                var isCur = currentStation && filteredStations[i].id === currentStation.id;
                                cards[i].classList.toggle('playing', !!isCur);
                            }
                        } catch (e) {}
                    };

                    function nextStation() {
                        if (window.SenseysRadioBridge) {
                            syncListToNativeBridge();
                            window.SenseysRadioBridge.nextStation();
                            return;
                        }
                        var list = filteredStations.length > 0 ? filteredStations : stations;
                        if (list.length === 0) return;
                        if (!currentStation) {
                            playStationById(list[0].id);
                            return;
                        }
                        var idx = -1;
                        for (var i = 0; i < list.length; i++) {
                            if (list[i].id === currentStation.id) { idx = i; break; }
                        }
                        var nextIdx = (idx + 1) % list.length;
                        playStationById(list[nextIdx].id);
                    }

                    function prevStation() {
                        if (window.SenseysRadioBridge) {
                            syncListToNativeBridge();
                            window.SenseysRadioBridge.prevStation();
                            return;
                        }
                        var list = filteredStations.length > 0 ? filteredStations : stations;
                        if (list.length === 0) return;
                        if (!currentStation) {
                            playStationById(list[0].id);
                            return;
                        }
                        var idx = 0;
                        for (var i = 0; i < list.length; i++) {
                            if (list[i].id === currentStation.id) { idx = i; break; }
                        }
                        var prevIdx = (idx - 1 + list.length) % list.length;
                        playStationById(list[prevIdx].id);
                    }

                    audioEl.addEventListener('playing', function() {
                        if (connectTimer) {
                            clearTimeout(connectTimer);
                            connectTimer = null;
                        }
                        isPlaying = true;
                        audioEl.__senseysUserPaused = false;
                        if (currentStation) {
                            setStatusUI('playing', (currentStation.desc || 'Canlı Yayın') + ' • Kesintisiz Sürüş Modu');
                            if (window.SenseysMediaBridge) {
                                window.SenseysMediaBridge.updateMediaState(currentStation.name, (currentStation.desc || 'Canlı Online Radyo'), 'Online Radyo', true);
                            }
                        }
                    });

                    audioEl.addEventListener('waiting', function() {
                        if (isPlaying && currentStation) {
                            setStatusUI('loading', (currentStation.desc || '') + ' • Önbelleğe alınıyor...');
                        }
                    });

                    audioEl.addEventListener('error', function() {
                        if (isPlaying && currentStation) {
                            startStationPlayback(currentStation, currentStreamIndex + 1);
                        }
                    });

                    loadSavedState();
                    loadLogoCache();
                    renderStations();
                    setTimeout(resolveMissingLogos, 300);

                    try {
                        var restoredFromNative = false;
                        if (window.SenseysRadioBridge) {
                            var rawState = window.SenseysRadioBridge.getState();
                            if (rawState) {
                                var parsedState = JSON.parse(rawState);
                                if (parsedState && parsedState.stationId) {
                                    window.__onNativeRadioStateChanged(parsedState);
                                    renderStations();
                                    restoredFromNative = true;
                                }
                            }
                        }
                        if (!restoredFromNative) {
                            var lastId = localStorage.getItem('senseys_radio_last_id');
                            if (lastId) {
                                var lastSt = findStationById(lastId);
                                if (lastSt) {
                                    currentStation = lastSt;
                                    updateTopBarUI();
                                    renderStations();
                                    if (window.SenseysMediaBridge) {
                                        window.SenseysMediaBridge.updateMediaState(lastSt.name, (lastSt.desc || 'Online Radyo'), 'Online Radyo', false);
                                    }
                                }
                            }
                        }
                    } catch (e) {}
                </script>
            </body>
            </html>
        """.trimIndent()
    }

    fun onResume() {
        val ctx = rootView.context
        if (!isMirrorModeActive) {
            webView.keepMediaAlive = AndroidAutoManager.isDriveBypassEnabled(ctx)
            webView.onResume()
        }
        webView.resumeTimers()
        AndroidAutoManager.ensureDrivingMediaSessionActive(ctx)
    }

    /**
     * Araç hareket ettiğinde veya park kamerası / sürüş bildirimi açıldığında
     * Activity onPause çağrılsa bile WebView'i duraklatma; oynatmaya devam et.
     */
    fun onPause() {
        val ctx = rootView.context
        if (!isMirrorModeActive) {
            webView.keepMediaAlive = AndroidAutoManager.isDriveBypassEnabled(ctx)
            webView.resumeTimers()
        }
    }

    fun onDestroy() {
        val ctx = rootView.context
        stopNativeVoiceSearch()
        try {
            ttsEngine?.stop()
            ttsEngine?.shutdown()
            ttsEngine = null
            isTtsReady = false
        } catch (_: Exception) {
        }
        RadioPlayerEngine.stop(ctx)
        AndroidAutoManager.setMediaSessionCallbackListener(null)
        AndroidAutoManager.releaseDrivingMediaSession(ctx)
        mainHandler.removeCallbacks(keepAliveRunnable)
        AndroidAutoManager.removeStateListener(androidAutoStateListener)
        ScreenMirrorService.setFrameListener(null)
        ScreenMirrorService.removeStateListener(projectionStateListener)
        ScreenMirrorService.stopCarReceiver()
        ScreenMirrorService.detachSurface(mirrorSurfaceView.holder.surface)
        try {
            webView.keepMediaAlive = false
            webView.evaluateJavascript(
                "try{document.querySelectorAll('video,audio').forEach(function(m){m.pause();m.removeAttribute('src');m.load();});}catch(e){}",
                null
            )
            fullscreenContainer.removeAllViews()
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.onPause()
            webView.pauseTimers()
            webView.webChromeClient = null
            webView.destroy()
        } catch (_: Exception) {
        }
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            rootView.resources.displayMetrics
        ).toInt()
    }
}
