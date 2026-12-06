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
import android.webkit.WebResourceResponse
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
        const val WELCOME_BASE_URL = "https://senseys.auto.local/welcome"
        const val GEMINI_BASE_URL = "https://senseys.auto.local/gemini"
        const val CHATGPT_BASE_URL = "https://senseys.auto.local/chatgpt"
        const val APPS_BASE_URL = "https://senseys.auto.local/apps"
        const val MUSIC_BASE_URL = "https://senseys.auto.local/music"
        const val URL_YOUTUBE = "https://m.youtube.com"
        const val URL_YOUTUBE_MUSIC = "https://music.youtube.com"
        const val URL_GOOGLE = "https://www.google.com"
        const val URL_LIVE_TV = "https://m.youtube.com/results?search_query=canl%C4%B1+tv+izle+hd"

        private const val PREFS_UI = "senseys_browser_ui_prefs"
        private const val KEY_VIDEO_FIT_MODE = "video_object_fit_mode" // "fill" | "cover" | "contain"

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

                // 5. YouTube'da videoya ilk tıklandığında standart büyüklükte oynat; kullanıcı menüden veya ⛶ ile
                // Ekrana Sığdır / Tam Doldur / Yakınlaştır seçtiğinde tam ekran görünüm uygula ve sol üst butonlar için boşluk bırak.
                window.__senseysVideoFitMode = window.__senseysVideoFitMode || 'contain';

                function ensureNativeFsSafePaddingStyle() {
                    var fit = window.__senseysVideoFitMode || 'contain';
                    var s = document.getElementById('__senseys_native_fs_safe_style');
                    if (!s) {
                        s = document.createElement('style');
                        s.id = '__senseys_native_fs_safe_style';
                        (document.head || document.documentElement).appendChild(s);
                    }
                    s.textContent =
                        'html.senseys-native-fs ytm-mobile-topbar-renderer, ' +
                        'html.senseys-native-fs #header-bar, ' +
                        'html.senseys-native-fs ytd-masthead, ' +
                        'html.senseys-native-fs .iptv-header-row, ' +
                        'html.senseys-native-fs .m3u-dialog-header, ' +
                        'html.senseys-native-fs .player-controls-top, ' +
                        'html.senseys-native-fs .ytp-chrome-top { ' +
                        '  padding-left: 205px !important; box-sizing: border-box !important; ' +
                        '} ' +
                        ':fullscreen, :-webkit-full-screen, ' +
                        ':fullscreen .html5-video-player, :-webkit-full-screen .html5-video-player, ' +
                        ':fullscreen .html5-video-container, :-webkit-full-screen .html5-video-container { ' +
                        '  position: fixed !important; inset: 0px !important; top: 0px !important; left: 0px !important; right: 0px !important; bottom: 0px !important; ' +
                        '  width: 100% !important; height: 100% !important; min-width: 100% !important; min-height: 100% !important; ' +
                        '  max-width: 100% !important; max-height: 100% !important; margin: 0px !important; padding: 0px !important; ' +
                        '  transform: none !important; background: #000 !important; ' +
                        '} ' +
                        ':fullscreen video, :-webkit-full-screen video, video:fullscreen, video:-webkit-full-screen { ' +
                        '  position: fixed !important; inset: 0px !important; top: 0px !important; left: 0px !important; right: 0px !important; bottom: 0px !important; ' +
                        '  width: 100% !important; height: 100% !important; min-width: 100% !important; min-height: 100% !important; ' +
                        '  max-width: 100% !important; max-height: 100% !important; margin: 0px !important; padding: 0px !important; ' +
                        '  transform: none !important; object-fit: ' + fit + ' !important; background: #000 !important; ' +
                        '} ' +
                        ':fullscreen #cinematic, :fullscreen .ytp-cinematic-container, :fullscreen ytm-cinematic-container-renderer, ' +
                        ':-webkit-full-screen #cinematic, :-webkit-full-screen .ytp-cinematic-container { ' +
                        '  display: none !important; ' +
                        '}';
                }
                ensureNativeFsSafePaddingStyle();

                function isNativeDomFullscreenActive() {
                    return !!(document.fullscreenElement || document.webkitFullscreenElement);
                }

                function applySingleVideoFullViewport(v) {
                    if (!v) return;
                    var href = window.location.href || '';
                    if (href.indexOf('senseys.auto.local') !== -1) return;
                    var isShorts = href.indexOf('youtube.com/shorts/') !== -1;
                    var baseFit = window.__senseysVideoFitMode || 'contain';
                    var isVertical = isShorts || (v.videoWidth > 0 && v.videoHeight > v.videoWidth * 1.15);
                    var effectiveFit = (isVertical && baseFit === 'fill') ? 'contain' : baseFit;

                    v.__senseysApplyingStyle = true;
                    try {
                        v.style.setProperty('position', 'fixed', 'important');
                        v.style.setProperty('inset', '0px', 'important');
                        v.style.setProperty('top', '0px', 'important');
                        v.style.setProperty('left', '0px', 'important');
                        v.style.setProperty('right', '0px', 'important');
                        v.style.setProperty('bottom', '0px', 'important');
                        v.style.setProperty('width', '100%', 'important');
                        v.style.setProperty('height', '100%', 'important');
                        v.style.setProperty('min-width', '100%', 'important');
                        v.style.setProperty('min-height', '100%', 'important');
                        v.style.setProperty('max-width', '100%', 'important');
                        v.style.setProperty('max-height', '100%', 'important');
                        v.style.setProperty('margin', '0px', 'important');
                        v.style.setProperty('padding', '0px', 'important');
                        v.style.setProperty('transform', 'none', 'important');
                        v.style.setProperty('object-fit', effectiveFit, 'important');
                    } finally {
                        setTimeout(function() { v.__senseysApplyingStyle = false; }, 0);
                    }
                }

                function attachVideoStyleGuard(v) {
                    if (!v || v.__senseysStyleGuardAttached) return;
                    v.__senseysStyleGuardAttached = true;
                    try {
                        var obs = new MutationObserver(function() {
                            if (v.__senseysApplyingStyle) return;
                            if (window.__senseysCssFullscreenActive || isNativeDomFullscreenActive()) {
                                applySingleVideoFullViewport(v);
                            }
                        });
                        obs.observe(v, { attributes: true, attributeFilter: ['style'] });
                    } catch (e) {}
                }

                function enforceVideoElementFullViewport() {
                    var activeFs = !!(window.__senseysCssFullscreenActive || isNativeDomFullscreenActive());
                    var vids = document.querySelectorAll('#movie_player video, video.html5-main-video, video.video-stream, ytm-player video, video');
                    for (var i = 0; i < vids.length; i++) {
                        attachVideoStyleGuard(vids[i]);
                        if (activeFs) {
                            applySingleVideoFullViewport(vids[i]);
                        }
                    }
                }
                window.__senseysForceNativeFsVideoFix = enforceVideoElementFullViewport;

                function onDomFullscreenChanged() {
                    ensureNativeFsSafePaddingStyle();
                    if (isNativeDomFullscreenActive() || window.__senseysCssFullscreenActive) {
                        enforceVideoElementFullViewport();
                        setTimeout(enforceVideoElementFullViewport, 120);
                        setTimeout(enforceVideoElementFullViewport, 350);
                    } else {
                        clearVideoElementInlineOverrides();
                    }
                }
                document.addEventListener('fullscreenchange', onDomFullscreenChanged, true);
                document.addEventListener('webkitfullscreenchange', onDomFullscreenChanged, true);

                function clearVideoElementInlineOverrides() {
                    var vids = document.querySelectorAll('#movie_player video, video.html5-main-video, video.video-stream, ytm-player video, video');
                    for (var i = 0; i < vids.length; i++) {
                        var v = vids[i];
                        if ((window.location.href || '').indexOf('senseys.auto.local') !== -1) continue;
                        v.style.removeProperty('position');
                        v.style.removeProperty('inset');
                        v.style.removeProperty('top');
                        v.style.removeProperty('left');
                        v.style.removeProperty('right');
                        v.style.removeProperty('bottom');
                        v.style.removeProperty('width');
                        v.style.removeProperty('height');
                        v.style.removeProperty('min-width');
                        v.style.removeProperty('min-height');
                        v.style.removeProperty('max-width');
                        v.style.removeProperty('max-height');
                        v.style.removeProperty('margin');
                        v.style.removeProperty('padding');
                        v.style.removeProperty('transform');
                        v.style.removeProperty('object-fit');
                    }
                }

                function applyCssVideoFullscreen(enable) {
                    window.__senseysCssFullscreenActive = !!enable;
                    ensureNativeFsSafePaddingStyle();
                    var fit = window.__senseysVideoFitMode || 'contain';
                    var styleEl = document.getElementById('__senseys_video_fs_style');
                    if (enable) {
                        if (!styleEl) {
                            styleEl = document.createElement('style');
                            styleEl.id = '__senseys_video_fs_style';
                            (document.head || document.documentElement).appendChild(styleEl);
                        }
                        styleEl.textContent =
                            'html, body { width: 100vw !important; height: 100vh !important; margin: 0 !important; padding: 0 !important; overflow: hidden !important; background: #000 !important; } ' +
                            'html, body, ytm-app, #app, .page-container, ytm-watch, .watch-main-col, .watch-below-the-player, ' +
                            '.player-container-sticky-placeholder, .player-container-parent, ytd-app, ytd-watch-flexy, #shorts-container { ' +
                            '  transform: none !important; -webkit-transform: none !important; contain: none !important; ' +
                            '  will-change: auto !important; filter: none !important; perspective: none !important; ' +
                            '} ' +
                            '#player-container-id, .player-container, #player, ytm-player, .player-size, #player-cinematic-container, ' +
                            '#movie_player, .html5-video-player, .html5-video-container, #shorts-player { ' +
                            '  position: fixed !important; inset: 0px !important; top: 0px !important; left: 0px !important; right: 0px !important; bottom: 0px !important; ' +
                            '  width: 100% !important; height: 100% !important; min-width: 100% !important; min-height: 100% !important; ' +
                            '  max-width: 100% !important; max-height: 100% !important; ' +
                            '  z-index: 99990 !important; background: #000 !important; margin: 0px !important; padding: 0px !important; padding-bottom: 0px !important; ' +
                            '  transform: none !important; ' +
                            '} ' +
                            '#movie_player video, video.html5-main-video, video.video-stream, ytm-player video { ' +
                            '  position: fixed !important; inset: 0px !important; top: 0px !important; left: 0px !important; right: 0px !important; bottom: 0px !important; ' +
                            '  width: 100% !important; height: 100% !important; min-width: 100% !important; min-height: 100% !important; ' +
                            '  max-width: 100% !important; max-height: 100% !important; ' +
                            '  margin: 0px !important; padding: 0px !important; transform: none !important; ' +
                            '  object-fit: ' + fit + ' !important; background: #000 !important; z-index: 99991 !important; ' +
                            '} ' +
                            '#cinematic, .ytp-cinematic-container, ytm-cinematic-container-renderer, #cinematic-container { display: none !important; } ' +
                            '#player-control-overlay, ytm-custom-control, .player-controls-content, .ytp-chrome-bottom, .ytp-chrome-top { ' +
                            '  position: fixed !important; left: 0 !important; right: 0 !important; ' +
                            '  z-index: 100010 !important; pointer-events: auto !important; ' +
                            '} ' +
                            '#player-control-overlay { inset: 0 !important; width: 100vw !important; height: 100vh !important; } ' +
                            '.player-controls-top, .ytp-chrome-top, .reel-player-header-renderer { ' +
                            '  padding-left: 205px !important; box-sizing: border-box !important; ' +
                            '} ' +
                            'ytm-mobile-topbar-renderer, #header-bar, ytd-masthead, ytm-pivot-bar-renderer { display: none !important; } ' +
                            'ytm-single-column-watch-next-results-renderer, #related, #comments, #secondary { visibility: hidden !important; pointer-events: none !important; }';
                        enforceVideoElementFullViewport();
                        try { window.dispatchEvent(new Event('resize')); } catch (e) {}
                        setTimeout(function() {
                            enforceVideoElementFullViewport();
                            try { window.dispatchEvent(new Event('resize')); } catch (e) {}
                        }, 250);
                    } else {
                        if (styleEl && styleEl.parentNode) {
                            styleEl.parentNode.removeChild(styleEl);
                        }
                        clearVideoElementInlineOverrides();
                        try { window.dispatchEvent(new Event('resize')); } catch (e) {}
                    }
                }
                window.__senseysSetCssVideoFullscreen = applyCssVideoFullscreen;
                window.__senseysSetVideoFitMode = function(mode) {
                    window.__senseysVideoFitMode = mode || 'contain';
                    ensureNativeFsSafePaddingStyle();
                    if (window.__senseysCssFullscreenActive || isNativeDomFullscreenActive()) {
                        applyCssVideoFullscreen(window.__senseysCssFullscreenActive);
                        enforceVideoElementFullViewport();
                    }
                    if (typeof window.__onNativeTvFitModeChanged === 'function') {
                        window.__onNativeTvFitModeChanged(window.__senseysVideoFitMode);
                    }
                };

                function syncYoutubeWatchLayout() {
                    try {
                        var href = window.location.href || '';
                        var isWatchPage = (href.indexOf('youtube.com/watch') !== -1 || href.indexOf('youtube.com/shorts/') !== -1);

                        // Videoya ilk tıklandığında standart büyüklükte başlar; sadece kullanıcı tam ekran / sığdır seçtiyse korur.
                        if (isWatchPage && window.__senseysCssFullscreenActive) {
                            enforceVideoElementFullViewport();
                        } else if (!isWatchPage && window.__senseysCssFullscreenActive && href.indexOf('youtube.com') !== -1) {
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

                setInterval(syncYoutubeWatchLayout, 350);
            })();
        """.trimIndent()
    }

    private val topBar: LinearLayout = rootView.findViewById(R.id.topBar)
    private val btnMenu: Button = rootView.findViewById(R.id.btnMenu)
    private val btnTopHome: Button = rootView.findViewById(R.id.btnTopHome)
    private val btnHome: Button = rootView.findViewById(R.id.btnHome)
    private val btnCustomizeHome: Button = rootView.findViewById(R.id.btnCustomizeHome)
    private val btnBack: Button = rootView.findViewById(R.id.btnBack)
    private val btnYoutube: Button = rootView.findViewById(R.id.btnYoutube)
    private val tvMenuVideoModeTitle: TextView = rootView.findViewById(R.id.tvMenuVideoModeTitle)
    private val btnMenuVideoStandard: Button = rootView.findViewById(R.id.btnMenuVideoStandard)
    private val btnMenuVideoContain: Button = rootView.findViewById(R.id.btnMenuVideoContain)
    private val btnMenuVideoFill: Button = rootView.findViewById(R.id.btnMenuVideoFill)
    private val btnMenuVideoCover: Button = rootView.findViewById(R.id.btnMenuVideoCover)
    private val btnYtMusic: Button = rootView.findViewById(R.id.btnYtMusic)
    private val btnChrome: Button = rootView.findViewById(R.id.btnChrome)
    private val btnGeminiAi: Button = rootView.findViewById(R.id.btnGeminiAi)
    private val btnChatGptAi: Button = rootView.findViewById(R.id.btnChatGptAi)
    private val btnAddCurrentFavorite: Button = rootView.findViewById(R.id.btnAddCurrentFavorite)
    private val btnPhoneApps: Button = rootView.findViewById(R.id.btnPhoneApps)
    private val btnLiveTv: Button = rootView.findViewById(R.id.btnLiveTv)
    private val btnLocalMusic: Button = rootView.findViewById(R.id.btnLocalMusic)
    private val btnRadio: Button = rootView.findViewById(R.id.btnRadio)
    private val btnWelcomeMessage: Button = rootView.findViewById(R.id.btnWelcomeMessage)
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
    private val btnVideoFitMode: Button = rootView.findViewById(R.id.btnVideoFitMode)
    private val btnFullscreenHome: Button = rootView.findViewById(R.id.btnFullscreenHome)
    private val btnExitFullscreen: Button = rootView.findViewById(R.id.btnExitFullscreen)
    private val mirrorOverlayControls: View = rootView.findViewById(R.id.mirrorOverlayControls)
    private val btnMirrorHome: Button = rootView.findViewById(R.id.btnMirrorHome)
    private val btnMirrorAppsList: Button = rootView.findViewById(R.id.btnMirrorAppsList)
    private val btnMirrorPhoneBack: Button = rootView.findViewById(R.id.btnMirrorPhoneBack)
    private val btnMirrorPhoneHome: Button = rootView.findViewById(R.id.btnMirrorPhoneHome)
    private val btnMirrorPocketDim: Button = rootView.findViewById(R.id.btnMirrorPocketDim)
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
    @Volatile
    private var isMusicPlayerFullscreenExpanded: Boolean = false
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
    private var pendingLiveTvChannelId: String? = null
    private var pendingLiveTvChannelQuery: String? = null
    private var isKeyboardKeysBuilt: Boolean = false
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
        if (ScreenMirrorService.isPhoneStreamReceiving() || (isMirrorModeActive && ScreenMirrorService.isLocalMirrorReady())) {
            enterInteractiveMirrorView()
        } else if (isMirrorModeActive || isWaitingForMirrorPermission) {
            if (mirrorImageView.visibility == View.VISIBLE) {
                mirrorImageView.visibility = View.GONE
                mirrorOverlayControls.visibility = View.GONE
                webView.visibility = View.VISIBLE
                setUiFullscreen(false)
            }
            if (webView.url?.startsWith(APPS_BASE_URL) != true) {
                refreshMirrorHubPage()
            }
        }
    }

    private val mirrorAppSessionListener: (String?) -> Unit = { _ ->
        enterInteractiveMirrorView()
    }

    private fun enterInteractiveMirrorView() {
        isWaitingForMirrorPermission = false
        isMirrorModeActive = true
        progressBar.visibility = View.GONE
        webView.keepMediaAlive = false
        webView.forcePauseForMirroring()
        webView.visibility = View.GONE
        mirrorSurfaceView.visibility = View.GONE
        mirrorImageView.visibility = View.VISIBLE
        topBar.visibility = View.GONE
        inAppKeyboard.visibility = View.GONE
        fullscreenOverlayControls.visibility = View.GONE
        mirrorOverlayControls.visibility = View.VISIBLE
        mirrorOverlayControls.bringToFront()
        updateMirrorPocketDimButtonUi()
        (rootView.context as? MainActivity)?.setSystemImmersiveFullscreen(true)
        val appLabel = PhoneAppsManager.getActiveMirroredAppLabel(rootView.context)
        urlInput.setText("📱 $appLabel Yansıtılıyor")
    }

    private fun updateMirrorPocketDimButtonUi() {
        val dimOn = PhoneAppsManager.isPocketDimEnabled(rootView.context)
        if (dimOn) {
            btnMirrorPocketDim.text = "🔆 Ekran Karartıldı"
            btnMirrorPocketDim.backgroundTintList =
                android.content.res.ColorStateList.valueOf(Color.parseColor("#DD00695C"))
            btnMirrorPocketDim.setTextColor(Color.parseColor("#69F0AE"))
        } else {
            btnMirrorPocketDim.text = "🌑 Cep Modu"
            btnMirrorPocketDim.backgroundTintList =
                android.content.res.ColorStateList.valueOf(Color.parseColor("#DD37474F"))
            btnMirrorPocketDim.setTextColor(Color.parseColor("#FFD54F"))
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

        @android.webkit.JavascriptInterface
        fun getVideoFitMode(): String {
            return controller.getVideoFitMode()
        }

        @android.webkit.JavascriptInterface
        fun cycleVideoFitMode(): String {
            val next = controller.cycleVideoFitMode()
            return next
        }

        @android.webkit.JavascriptInterface
        fun setImmersiveFullscreen(enabled: Boolean) {
            controller.mainHandler.post {
                (controller.rootView.context as? MainActivity)?.setSystemImmersiveFullscreen(enabled)
            }
        }

        @android.webkit.JavascriptInterface
        fun setMusicPlayerFullscreen(expanded: Boolean) {
            controller.onMusicPlayerFullscreenChanged(expanded)
        }
    }

    private fun buildWelcomeStateJsonObject(ctx: Context): JSONObject {
        val weather = SmartWeatherHelper.getWeatherStatusSummary(ctx)
        return JSONObject().apply {
            put("enabled", WelcomeVoiceManager.isEnabled(ctx))
            put("smartTimeGreeting", WelcomeVoiceManager.isSmartTimeGreetingEnabled(ctx))
            put("userTitle", WelcomeVoiceManager.getUserTitle(ctx))
            put("greetingTemplate", WelcomeVoiceManager.getGreetingTemplate(ctx))
            put("defaultGreetingTemplate", WelcomeVoiceManager.DEFAULT_GREETING_TEMPLATE)
            put("message", WelcomeVoiceManager.getMessage(ctx))
            put("weatherMasterEnabled", WelcomeVoiceManager.isWeatherMasterEnabled(ctx))
            put("currentWeather", WelcomeVoiceManager.isCurrentWeatherEnabled(ctx))
            put("rainForecast", WelcomeVoiceManager.isRainForecastEnabled(ctx))
            put("dailySummary", WelcomeVoiceManager.isDailySummaryEnabled(ctx))
            put("triggerMode", WelcomeVoiceManager.getTriggerMode(ctx))
            put("delaySec", WelcomeVoiceManager.getDelaySeconds(ctx))
            put("locationMode", weather.locationMode)
            put("manualCityName", SmartWeatherHelper.getManualCityName(ctx))
            put("locationLabel", weather.locationLabel)
            put("hasLocationPermission", weather.hasLocationPermission)
            put("weatherHasData", weather.hasData)
            put("weatherTemp", weather.currentTempC?.let { "$it°C" } ?: "")
            put("weatherDesc", weather.currentDesc ?: "")
            put("weatherMaxMin", if (weather.maxTempC != null && weather.minTempC != null) "En yüksek ${weather.maxTempC}° / En düşük ${weather.minTempC}°" else "")
            put("weatherRainNote", weather.rainWarningText ?: "")
            put("livePreview", SmartWeatherHelper.composeGreetingSpeech(ctx, forPreview = true))
        }
    }

    fun onLocationOrWeatherUpdated() {
        mainHandler.post {
            val currentUrl = webView.url.orEmpty()
            if (currentUrl.startsWith(WELCOME_BASE_URL) || currentUrl.startsWith(SETTINGS_BASE_URL)) {
                val jsonStr = buildWelcomeStateJsonObject(rootView.context).toString()
                val quoted = JSONObject.quote(jsonStr)
                webView.evaluateJavascript(
                    "if(typeof window.__onNativeWelcomeStateUpdated==='function'){window.__onNativeWelcomeStateUpdated($quoted);}",
                    null
                )
            }
        }
    }

    class WelcomeBridge(private val controller: BrowserController) {
        @android.webkit.JavascriptInterface
        fun getSettingsJson(): String {
            return controller.buildWelcomeStateJsonObject(controller.rootView.context).toString()
        }

        @android.webkit.JavascriptInterface
        fun saveMessage(message: String, showToast: Boolean): String {
            val ctx = controller.rootView.context
            val trimmed = message.trim()
            if (trimmed.isNotEmpty()) {
                WelcomeVoiceManager.setMessage(ctx, trimmed)
                if (showToast) {
                    controller.mainHandler.post {
                        Toast.makeText(ctx, "✅ Karşılama metni kaydedildi!", Toast.LENGTH_SHORT).show()
                    }
                }
            } else if (showToast) {
                controller.mainHandler.post {
                    Toast.makeText(ctx, "⚠️ Lütfen bir metin yazın.", Toast.LENGTH_SHORT).show()
                }
            }
            return controller.buildWelcomeStateJsonObject(ctx).toString()
        }

        @android.webkit.JavascriptInterface
        fun saveGreetingTemplate(template: String, userTitle: String, showToast: Boolean): String {
            val ctx = controller.rootView.context
            val trimmed = template.trim()
            if (trimmed.isNotEmpty()) {
                WelcomeVoiceManager.setGreetingTemplate(ctx, trimmed)
                WelcomeVoiceManager.setUserTitle(ctx, userTitle.trim())
                WelcomeVoiceManager.setSmartTimeGreetingEnabled(ctx, true)
                if (showToast) {
                    controller.mainHandler.post {
                        Toast.makeText(ctx, "✅ Karşılama metni şablonu kaydedildi!", Toast.LENGTH_SHORT).show()
                    }
                }
            } else if (showToast) {
                controller.mainHandler.post {
                    Toast.makeText(ctx, "⚠️ Lütfen bir karşılama metni yazın.", Toast.LENGTH_SHORT).show()
                }
            }
            return controller.buildWelcomeStateJsonObject(ctx).toString()
        }

        @android.webkit.JavascriptInterface
        fun resetGreetingTemplate(): String {
            val ctx = controller.rootView.context
            WelcomeVoiceManager.resetGreetingTemplate(ctx)
            controller.mainHandler.post {
                Toast.makeText(ctx, "🔄 Varsayılan karşılama metni geri yüklendi!", Toast.LENGTH_SHORT).show()
            }
            return controller.buildWelcomeStateJsonObject(ctx).toString()
        }

        @android.webkit.JavascriptInterface
        fun saveUserTitle(title: String, showToast: Boolean): String {
            val ctx = controller.rootView.context
            WelcomeVoiceManager.setUserTitle(ctx, title.trim())
            if (showToast) {
                controller.mainHandler.post {
                    Toast.makeText(ctx, "✅ Hitap ismi kaydedildi!", Toast.LENGTH_SHORT).show()
                }
            }
            return controller.buildWelcomeStateJsonObject(ctx).toString()
        }

        @android.webkit.JavascriptInterface
        fun setSmartTimeGreeting(enabled: Boolean): String {
            val ctx = controller.rootView.context
            WelcomeVoiceManager.setSmartTimeGreetingEnabled(ctx, enabled)
            return controller.buildWelcomeStateJsonObject(ctx).toString()
        }

        @android.webkit.JavascriptInterface
        fun setWeatherMasterEnabled(enabled: Boolean): String {
            val ctx = controller.rootView.context
            WelcomeVoiceManager.setWeatherMasterEnabled(ctx, enabled)
            if (enabled) {
                SmartWeatherHelper.refreshWeatherAsync(ctx) {
                    controller.onLocationOrWeatherUpdated()
                }
            }
            return controller.buildWelcomeStateJsonObject(ctx).toString()
        }

        @android.webkit.JavascriptInterface
        fun setSmartAddon(addonKey: String, enabled: Boolean): String {
            val ctx = controller.rootView.context
            if (enabled) {
                WelcomeVoiceManager.setWeatherMasterEnabled(ctx, true)
            }
            when (addonKey) {
                "currentWeather" -> WelcomeVoiceManager.setCurrentWeatherEnabled(ctx, enabled)
                "rainForecast" -> WelcomeVoiceManager.setRainForecastEnabled(ctx, enabled)
                "dailySummary" -> WelcomeVoiceManager.setDailySummaryEnabled(ctx, enabled)
            }
            if (enabled) {
                SmartWeatherHelper.refreshWeatherAsync(ctx) {
                    controller.onLocationOrWeatherUpdated()
                }
            }
            return controller.buildWelcomeStateJsonObject(ctx).toString()
        }

        @android.webkit.JavascriptInterface
        fun testSpeak(customDraft: String, userTitleDraft: String) {
            testSpeakFull("", customDraft, userTitleDraft)
        }

        @android.webkit.JavascriptInterface
        fun testSpeakFull(templateDraft: String, customDraft: String, userTitleDraft: String) {
            val ctx = controller.rootView.context
            if (WelcomeVoiceManager.isSmartTimeGreetingEnabled(ctx)) {
                WelcomeVoiceManager.setUserTitle(ctx, userTitleDraft.trim())
                if (templateDraft.trim().isNotEmpty()) {
                    WelcomeVoiceManager.setGreetingTemplate(ctx, templateDraft.trim())
                }
            } else if (customDraft.trim().isNotEmpty()) {
                WelcomeVoiceManager.setMessage(ctx, customDraft.trim())
            }
            WelcomeVoiceManager.speakComposedGreetingNow(ctx, isManualTest = true) { _ ->
                controller.onLocationOrWeatherUpdated()
            }
        }

        @android.webkit.JavascriptInterface
        fun stopSpeak() {
            WelcomeVoiceManager.stopSpeaking(controller.rootView.context)
        }

        @android.webkit.JavascriptInterface
        fun toggleLiveBriefingFromHome(): String {
            val ctx = controller.rootView.context
            if (WelcomeVoiceManager.isCurrentlySpeaking()) {
                WelcomeVoiceManager.stopSpeaking(ctx)
                return "STOPPED"
            }
            WelcomeVoiceManager.speakLiveBriefingNow(
                context = ctx,
                onStarted = { spokenText ->
                    val quoted = JSONObject.quote(spokenText)
                    controller.webView.evaluateJavascript(
                        "if(typeof window.__onHomeBriefingState==='function'){window.__onHomeBriefingState('speaking', $quoted);}",
                        null
                    )
                },
                onFinished = {
                    controller.webView.evaluateJavascript(
                        "if(typeof window.__onHomeBriefingState==='function'){window.__onHomeBriefingState('idle', '');}",
                        null
                    )
                }
            )
            return "LOADING"
        }

        @android.webkit.JavascriptInterface
        fun setEnabled(enabled: Boolean): String {
            val ctx = controller.rootView.context
            WelcomeVoiceManager.setEnabled(ctx, enabled)
            return controller.buildWelcomeStateJsonObject(ctx).toString()
        }

        @android.webkit.JavascriptInterface
        fun setTriggerMode(mode: String): String {
            val ctx = controller.rootView.context
            WelcomeVoiceManager.setTriggerMode(ctx, mode)
            if (mode == WelcomeVoiceManager.MODE_BT_OR_CAR) {
                controller.mainHandler.post {
                    WelcomeVoiceManager.ensureBluetoothPermissionIfNeeded(ctx as? android.app.Activity)
                }
            }
            return controller.buildWelcomeStateJsonObject(ctx).toString()
        }

        @android.webkit.JavascriptInterface
        fun setDelaySeconds(seconds: Int): String {
            val ctx = controller.rootView.context
            WelcomeVoiceManager.setDelaySeconds(ctx, seconds)
            return controller.buildWelcomeStateJsonObject(ctx).toString()
        }

        @android.webkit.JavascriptInterface
        fun selectAutoLocation() {
            val ctx = controller.rootView.context
            SmartWeatherHelper.setLocationMode(ctx, SmartWeatherHelper.LOC_MODE_AUTO)
            controller.mainHandler.post {
                if (!SmartWeatherHelper.hasLocationPermission(ctx)) {
                    SmartWeatherHelper.requestLocationPermission(ctx as? android.app.Activity)
                }
                SmartWeatherHelper.refreshWeatherAsync(ctx, force = true) {
                    controller.onLocationOrWeatherUpdated()
                }
            }
        }

        @android.webkit.JavascriptInterface
        fun refreshWeatherNow() {
            val ctx = controller.rootView.context
            SmartWeatherHelper.refreshWeatherAsync(ctx, force = true) {
                controller.onLocationOrWeatherUpdated()
            }
        }

        @android.webkit.JavascriptInterface
        fun searchAndSetCity(cityQuery: String) {
            searchAndSetCityWithProvince(cityQuery, "")
        }

        @android.webkit.JavascriptInterface
        fun searchAndSetCityWithProvince(cityQuery: String, provinceName: String) {
            val ctx = controller.rootView.context
            SmartWeatherHelper.searchAndSaveManualCity(ctx, cityQuery, provinceName) { res ->
                controller.mainHandler.post {
                    if (res.success) {
                        Toast.makeText(ctx, "📍 Konum ayarlandı: ${res.displayName}", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(ctx, "⚠️ ${res.errorMessage ?: "Konum bulunamadı"}", Toast.LENGTH_SHORT).show()
                    }
                    controller.onLocationOrWeatherUpdated()
                }
            }
        }

        @android.webkit.JavascriptInterface
        fun openInAppKeyboard() {
            controller.mainHandler.post {
                controller.keyboardTarget = KeyboardTarget.WEB_VIEW
                controller.lastFocusedTargetIsUrlBar = false
                controller.updateTargetIndicatorButton()
                controller.toggleInAppKeyboard(true)
            }
        }
    }

    class PhoneAppsBridge(private val controller: BrowserController) {
        @android.webkit.JavascriptInterface
        fun loadAppsAsync() {
            val ctx = controller.rootView.context
            Thread {
                val jsonStr = PhoneAppsManager.buildAppsStateJson(ctx)
                val quoted = JSONObject.quote(jsonStr)
                controller.mainHandler.post {
                    controller.webView.evaluateJavascript(
                        "if(typeof window.__onPhoneAppsLoaded==='function'){window.__onPhoneAppsLoaded($quoted);}",
                        null
                    )
                }
            }.start()
        }

        @android.webkit.JavascriptInterface
        fun launchApp(packageName: String, forceMirror: Boolean): String {
            val ctx = controller.rootView.context
            val status = PhoneAppsManager.launchAppInBrowserMirror(ctx, packageName, forceMirror)
            if (status == "WAITING_PERMISSION") {
                controller.mainHandler.post {
                    Toast.makeText(
                        ctx,
                        "📱 Lütfen telefon ekranında çıkan tek seferlik 'Şimdi Başlat' onayına dokunun.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            return status
        }

        @android.webkit.JavascriptInterface
        fun startFullMirror(): String {
            val ctx = controller.rootView.context
            return if (ScreenMirrorService.hasPermission()) {
                PhoneAppsManager.onMirrorPermissionGranted(ctx, null)
                "MIRROR_STARTED"
            } else {
                MirrorPermissionActivity.launchOnPhoneDisplay(ctx, null)
                controller.mainHandler.post {
                    Toast.makeText(
                        ctx,
                        "📱 Lütfen telefon ekranında çıkan 'Şimdi Başlat' onayına dokunun.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                "WAITING_PERMISSION"
            }
        }

        @android.webkit.JavascriptInterface
        fun togglePin(packageName: String): Boolean {
            return PhoneAppsManager.togglePinApp(controller.rootView.context, packageName)
        }

        @android.webkit.JavascriptInterface
        fun setPocketDim(enabled: Boolean): Boolean {
            val ok = PhoneAppsManager.setPocketDimEnabled(controller.rootView.context, enabled)
            controller.mainHandler.post {
                controller.updateMirrorPocketDimButtonUi()
            }
            return if (ok) enabled else PhoneAppsManager.isPocketDimEnabled(controller.rootView.context)
        }

        @android.webkit.JavascriptInterface
        fun openAccessibilitySettings() {
            PhoneAppsManager.openAccessibilitySettingsOnPhone(controller.rootView.context)
        }

        @android.webkit.JavascriptInterface
        fun openInAppKeyboard() {
            controller.mainHandler.post {
                controller.keyboardTarget = KeyboardTarget.WEB_VIEW
                controller.lastFocusedTargetIsUrlBar = false
                controller.updateTargetIndicatorButton()
                controller.toggleInAppKeyboard(true)
            }
        }
    }

    class GeminiAndFavoritesBridge(private val controller: BrowserController) {
        @android.webkit.JavascriptInterface
        fun askQuestion(question: String) {
            val ctx = controller.rootView.context
            GeminiVoiceHelper.askGeminiAsync(ctx, question) { res ->
                controller.mainHandler.post {
                    val payload = JSONObject().apply {
                        put("success", res.success)
                        put("reply", res.replyText)
                        put("error", res.errorMessage ?: "")
                        put("history", GeminiVoiceHelper.getHistoryJsonArray())
                    }.toString()
                    val quoted = JSONObject.quote(payload)
                    controller.webView.evaluateJavascript(
                        "if(typeof window.__onGeminiAnswerReady==='function'){window.__onGeminiAnswerReady($quoted);}",
                        null
                    )
                    if (res.success && res.replyText.isNotBlank()) {
                        WelcomeVoiceManager.speakNow(
                            ctx,
                            res.replyText,
                            isManualTest = false,
                            onComplete = {
                                val curUrl = controller.webView.url.orEmpty()
                                if (GeminiVoiceHelper.isAutoListenLoopEnabled(ctx) &&
                                    curUrl.startsWith(GEMINI_BASE_URL)
                                ) {
                                    controller.mainHandler.postDelayed({
                                        controller.startNativeVoiceSearch("gemini_native")
                                    }, 350L)
                                }
                            }
                        )
                    }
                }
            }
        }

        @android.webkit.JavascriptInterface
        fun saveApiKey(key: String): String {
            val ctx = controller.rootView.context
            GeminiVoiceHelper.setApiKey(ctx, key)
            controller.mainHandler.post {
                val msg = if (GeminiVoiceHelper.hasApiKey(ctx)) "✅ Gemini API anahtarı kaydedildi!" else "ℹ️ API anahtarı temizlendi."
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            }
            return JSONObject().apply {
                put("hasApiKey", GeminiVoiceHelper.hasApiKey(ctx))
                put("maskedKey", GeminiVoiceHelper.maskApiKey(GeminiVoiceHelper.getApiKey(ctx)))
            }.toString()
        }

        @android.webkit.JavascriptInterface
        fun clearConversation() {
            GeminiVoiceHelper.clearHistory()
            WelcomeVoiceManager.stopSpeaking(controller.rootView.context)
        }

        @android.webkit.JavascriptInterface
        fun setAutoListenLoop(enabled: Boolean) {
            GeminiVoiceHelper.setAutoListenLoopEnabled(controller.rootView.context, enabled)
        }

        @android.webkit.JavascriptInterface
        fun setWebAutoSpeak(enabled: Boolean) {
            GeminiVoiceHelper.setWebAutoSpeakEnabled(controller.rootView.context, enabled)
        }

        @android.webkit.JavascriptInterface
        fun speakWebReply(rawReply: String) {
            val ctx = controller.rootView.context
            if (!GeminiVoiceHelper.isWebAutoSpeakEnabled(ctx)) return
            val cleaned = GeminiVoiceHelper.cleanTextForSpeech(rawReply)
            if (cleaned.isNotEmpty()) {
                WelcomeVoiceManager.speakNow(ctx, cleaned, isManualTest = false)
            }
        }

        @android.webkit.JavascriptInterface
        fun stopSpeaking() {
            WelcomeVoiceManager.stopSpeaking(controller.rootView.context)
        }

        @android.webkit.JavascriptInterface
        fun openInAppKeyboard() {
            controller.mainHandler.post {
                controller.keyboardTarget = KeyboardTarget.WEB_VIEW
                controller.lastFocusedTargetIsUrlBar = false
                controller.updateTargetIndicatorButton()
                controller.toggleInAppKeyboard(true)
            }
        }

        // --- Ana Ekran Favori İşlemleri ---

        @android.webkit.JavascriptInterface
        fun getFavoritesJson(): String {
            return HomeFavoritesManager.toJsonArrayString(controller.rootView.context)
        }

        @android.webkit.JavascriptInterface
        fun addFavorite(title: String, url: String): String {
            val ctx = controller.rootView.context
            val added = HomeFavoritesManager.addFavorite(ctx, title, url)
            if (added != null) {
                controller.mainHandler.post {
                    Toast.makeText(ctx, "⭐ \"${added.title}\" ana ekrana eklendi!", Toast.LENGTH_SHORT).show()
                }
            }
            return HomeFavoritesManager.toJsonArrayString(ctx)
        }

        @android.webkit.JavascriptInterface
        fun removeFavorite(id: String): String {
            val ctx = controller.rootView.context
            HomeFavoritesManager.removeFavorite(ctx, id)
            return HomeFavoritesManager.toJsonArrayString(ctx)
        }

        // --- Ana Ekran Düzeni Özelleştirme İşlemleri ---

        @android.webkit.JavascriptInterface
        fun getHomeLayoutJson(): String {
            return HomeFavoritesManager.buildHomeLayoutJson(controller.rootView.context)
        }

        @android.webkit.JavascriptInterface
        fun updateHomeSlot(
            slotIndex: Int,
            type: String,
            customTitle: String,
            customDesc: String,
            customUrl: String
        ): String {
            val ctx = controller.rootView.context
            return HomeFavoritesManager.updateHomeSlot(
                context = ctx,
                slotIndex = slotIndex,
                type = type,
                customTitle = customTitle,
                customDesc = customDesc,
                customUrl = customUrl
            )
        }

        @android.webkit.JavascriptInterface
        fun setFavoritesBarVisible(visible: Boolean): String {
            val ctx = controller.rootView.context
            return HomeFavoritesManager.setFavoritesBarVisible(ctx, visible)
        }

        @android.webkit.JavascriptInterface
        fun resetHomeLayoutToDefault(): String {
            val ctx = controller.rootView.context
            val updatedJson = HomeFavoritesManager.resetHomeLayoutToDefault(ctx)
            controller.mainHandler.post {
                Toast.makeText(
                    ctx,
                    "🔄 Ana ekran varsayılan görünüme döndürüldü!",
                    Toast.LENGTH_SHORT
                ).show()
            }
            return updatedJson
        }

        // --- Tam Ekran Ayarlar Merkezi: Ekolayzer & Video Boyutu Köprüleri ---

        private fun buildEqJson(ctx: Context): String {
            val bands = SoundEqualizerManager.getBandsDb(ctx)
            val bandsArr = org.json.JSONArray()
            for (b in bands) bandsArr.put(b)
            return JSONObject().apply {
                put("enabled", SoundEqualizerManager.isEnabled(ctx))
                put("presetId", SoundEqualizerManager.getCurrentPresetId(ctx))
                put("bands", bandsArr)
            }.toString()
        }

        @android.webkit.JavascriptInterface
        fun getEqualizerStateJson(): String {
            val ctx = controller.rootView.context
            return buildEqJson(ctx)
        }

        @android.webkit.JavascriptInterface
        fun toggleEqualizer(): String {
            val ctx = controller.rootView.context
            SoundEqualizerManager.toggleEnabled(ctx)
            controller.mainHandler.post { controller.refreshEqualizerUi() }
            return buildEqJson(ctx)
        }

        @android.webkit.JavascriptInterface
        fun selectEqualizerPreset(presetId: String): String {
            val ctx = controller.rootView.context
            SoundEqualizerManager.selectPreset(ctx, presetId)
            controller.mainHandler.post { controller.refreshEqualizerUi() }
            return buildEqJson(ctx)
        }

        @android.webkit.JavascriptInterface
        fun setEqualizerBand(bandIndex: Int, valueDb: Int): String {
            val ctx = controller.rootView.context
            SoundEqualizerManager.setBandLevelDb(ctx, bandIndex, valueDb)
            controller.mainHandler.post { controller.refreshEqualizerUi() }
            return buildEqJson(ctx)
        }

        @android.webkit.JavascriptInterface
        fun getVideoFitPreference(): String {
            return if (!controller.isUiFullscreen && controller.customVideoView == null) {
                val saved = controller.rootView.context
                    .getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
                    .getString("video_pref_selected_ui", null)
                saved ?: controller.getVideoFitMode()
            } else {
                controller.getVideoFitMode()
            }
        }

        @android.webkit.JavascriptInterface
        fun setVideoFitPreference(mode: String): String {
            val ctx = controller.rootView.context
            val prefs = ctx.getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
            if (mode == "standard") {
                prefs.edit().putString("video_pref_selected_ui", "standard").apply()
                controller.mainHandler.post {
                    controller.isAutoYoutubeFullscreen = false
                    controller.refreshVideoModeMenuUi()
                    Toast.makeText(ctx, "▢ Video Boyutu: Standart olarak ayarlandı", Toast.LENGTH_SHORT).show()
                }
                return "standard"
            }
            val cleanFit = when (mode) {
                "fill", "cover", "contain" -> mode
                else -> "contain"
            }
            prefs.edit()
                .putString(KEY_VIDEO_FIT_MODE, cleanFit)
                .putString("video_pref_selected_ui", cleanFit)
                .apply()
            controller.mainHandler.post {
                controller.updateVideoFitButtonUi()
                controller.refreshVideoModeMenuUi()
                val label = when (cleanFit) {
                    "contain" -> "📐 Video Boyutu: Ekrana Sığdır"
                    "fill" -> "↔ Video Boyutu: Tam Doldur"
                    else -> "🔍 Video Boyutu: Yakınlaştır"
                }
                Toast.makeText(ctx, label, Toast.LENGTH_SHORT).show()
            }
            return cleanFit
        }
    }

    class ChatGptBridge(private val controller: BrowserController) {
        @android.webkit.JavascriptInterface
        fun askQuestion(question: String) {
            val ctx = controller.rootView.context
            ChatGptVoiceHelper.askChatGptAsync(ctx, question) { res ->
                controller.mainHandler.post {
                    val payload = JSONObject().apply {
                        put("success", res.success)
                        put("reply", res.replyText)
                        put("error", res.errorMessage ?: "")
                        put("history", ChatGptVoiceHelper.getHistoryJsonArray())
                    }.toString()
                    val quoted = JSONObject.quote(payload)
                    controller.webView.evaluateJavascript(
                        "if(typeof window.__onChatGptAnswerReady==='function'){window.__onChatGptAnswerReady($quoted);}",
                        null
                    )
                    if (res.success && res.replyText.isNotBlank()) {
                        WelcomeVoiceManager.speakNow(
                            ctx,
                            res.replyText,
                            isManualTest = false,
                            onComplete = {
                                val curUrl = controller.webView.url.orEmpty()
                                if (ChatGptVoiceHelper.isAutoListenLoopEnabled(ctx) &&
                                    curUrl.startsWith(CHATGPT_BASE_URL)
                                ) {
                                    controller.mainHandler.postDelayed({
                                        controller.startNativeVoiceSearch("chatgpt_native")
                                    }, 350L)
                                }
                            }
                        )
                    }
                }
            }
        }

        @android.webkit.JavascriptInterface
        fun saveApiKey(key: String): String {
            val ctx = controller.rootView.context
            ChatGptVoiceHelper.setApiKey(ctx, key)
            controller.mainHandler.post {
                val msg = if (ChatGptVoiceHelper.hasApiKey(ctx)) "✅ OpenAI API anahtarı kaydedildi!" else "ℹ️ API anahtarı temizlendi."
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            }
            return JSONObject().apply {
                put("hasApiKey", ChatGptVoiceHelper.hasApiKey(ctx))
                put("maskedKey", ChatGptVoiceHelper.maskApiKey(ChatGptVoiceHelper.getApiKey(ctx)))
            }.toString()
        }

        @android.webkit.JavascriptInterface
        fun clearConversation() {
            ChatGptVoiceHelper.clearHistory()
            WelcomeVoiceManager.stopSpeaking(controller.rootView.context)
        }

        @android.webkit.JavascriptInterface
        fun setAutoListenLoop(enabled: Boolean) {
            ChatGptVoiceHelper.setAutoListenLoopEnabled(controller.rootView.context, enabled)
        }

        @android.webkit.JavascriptInterface
        fun setWebAutoSpeak(enabled: Boolean) {
            ChatGptVoiceHelper.setWebAutoSpeakEnabled(controller.rootView.context, enabled)
        }

        @android.webkit.JavascriptInterface
        fun speakWebReply(rawReply: String) {
            val ctx = controller.rootView.context
            if (!ChatGptVoiceHelper.isWebAutoSpeakEnabled(ctx)) return
            val cleaned = ChatGptVoiceHelper.cleanTextForSpeech(rawReply)
            if (cleaned.isNotEmpty()) {
                WelcomeVoiceManager.speakNow(ctx, cleaned, isManualTest = false)
            }
        }

        @android.webkit.JavascriptInterface
        fun stopSpeaking() {
            WelcomeVoiceManager.stopSpeaking(controller.rootView.context)
        }

        @android.webkit.JavascriptInterface
        fun openInAppKeyboard() {
            controller.mainHandler.post {
                controller.keyboardTarget = KeyboardTarget.WEB_VIEW
                controller.lastFocusedTargetIsUrlBar = false
                controller.updateTargetIndicatorButton()
                controller.toggleInAppKeyboard(true)
            }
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
            if (isPlaying && album != "Online Radyo") {
                if (RadioPlayerEngine.isRadioSessionActive()) {
                    RadioPlayerEngine.stop(rootView.context)
                }
                if (LocalMusicPlayerManager.isMusicSessionActive()) {
                    LocalMusicPlayerManager.stop(rootView.context)
                }
            }
            if ((!RadioPlayerEngine.isRadioSessionActive() && !LocalMusicPlayerManager.isMusicSessionActive()) || album == "Online Radyo") {
                AndroidAutoManager.updateMediaSessionMetadata(rootView.context, title, artist, album, isPlaying)
            }
            if (album != "Online Radyo" && !RadioPlayerEngine.isRadioSessionActive() && !LocalMusicPlayerManager.isMusicSessionActive()) {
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
        setupMirrorTouchAndOverlayControls()
        setupWebView()
        setupInAppKeyboard()
        AndroidAutoManager.setMediaSessionCallbackListener(mediaSessionCallbackListener)
        AndroidAutoManager.addStateListener(androidAutoStateListener)
        PhoneAppsManager.addMirrorSessionListener(mirrorAppSessionListener)
        ScreenMirrorService.setFrameListener { bitmap ->
            mirrorImageView.setImageBitmap(bitmap)
            if ((isMirrorModeActive || ScreenMirrorService.isPhoneStreamReceiving()) &&
                mirrorImageView.visibility != View.VISIBLE
            ) {
                enterInteractiveMirrorView()
            }
        }
        ScreenMirrorService.addStateListener(projectionStateListener)
        if (RadioPlayerEngine.isRadioSessionActive()) {
            loadOnlineRadioHub()
        } else if (LocalMusicPlayerManager.isMusicSessionActive()) {
            loadLocalMusicHub()
        } else {
            loadHomeDashboard()
        }
        // İlk ekran çizimini (Android Auto Projection Surface el sıkışmasını) geciktirmemek için
        // ağ dinleyicisini ve periyodik bekçiyi ana ekran yüklendikten sonra başlat
        mainHandler.postDelayed({
            if (ScreenMirrorService.isCarDevice(rootView.context) || rootView.context is CarBrowserActivity) {
                ScreenMirrorService.startCarReceiver()
            }
        }, 1200L)
        mainHandler.postDelayed(keepAliveRunnable, 1800L)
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
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadAndroidAutoSettingsHub()
        }

        menuScrim.setOnClickListener {
            closeMenuDrawer()
        }

        btnTopHome.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            navigateHomeWithMusicPromptIfNeeded(openCustomize = false)
        }

        btnHome.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            navigateHomeWithMusicPromptIfNeeded(openCustomize = false)
        }

        btnCustomizeHome.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            navigateHomeWithMusicPromptIfNeeded(openCustomize = true)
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

        btnGeminiAi.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadGeminiVoiceHub()
        }

        btnChatGptAi.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadChatGptVoiceHub()
        }

        btnAddCurrentFavorite.setOnClickListener {
            closeMenuDrawer()
            pinCurrentPageToHomeFavorites()
        }

        btnPhoneApps.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadPhoneAppsHub()
        }

        btnLiveTv.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadLiveTvHub()
        }

        btnLocalMusic.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadLocalMusicHub()
        }

        btnRadio.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadOnlineRadioHub()
        }

        btnWelcomeMessage.setOnClickListener {
            closeMenuDrawer()
            exitAllFullscreenModes()
            stopScreenMirroringView()
            loadWelcomeMessageHub()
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

        mainHandler.postDelayed({ updateMenuAaStatusBadge() }, 1800L)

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
            if (nextState) {
                isAutoYoutubeFullscreen = true
                setUiFullscreen(true)
                val fit = JSONObject.quote(getVideoFitMode())
                webView.evaluateJavascript(
                    "window.__senseysVideoFitMode=$fit; if (window.__senseysSetCssVideoFullscreen) window.__senseysSetCssVideoFullscreen(true);",
                    null
                )
            } else {
                exitAllFullscreenModes()
            }
        }

        btnMenuVideoStandard.setOnClickListener {
            applyMenuVideoScreenMode("standard")
        }
        btnMenuVideoContain.setOnClickListener {
            applyMenuVideoScreenMode("contain")
        }
        btnMenuVideoFill.setOnClickListener {
            applyMenuVideoScreenMode("fill")
        }
        btnMenuVideoCover.setOnClickListener {
            applyMenuVideoScreenMode("cover")
        }

        btnVideoFitMode.setOnClickListener {
            closeMenuDrawer()
            cycleVideoFitMode()
        }
        updateVideoFitButtonUi()
        refreshVideoModeMenuUi()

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
        AndroidAutoManager.inspectStatusAsync(rootView.context) { report ->
            try {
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
            refreshVideoModeMenuUi()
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

    @SuppressLint("ClickableViewAccessibility")
    private fun setupMirrorTouchAndOverlayControls() {
        val ctx = rootView.context

        btnMirrorHome.setOnClickListener {
            closeMenuDrawer()
            stopScreenMirroringView()
            exitAllFullscreenModes()
            loadHomeDashboard()
        }

        btnMirrorAppsList.setOnClickListener {
            closeMenuDrawer()
            stopScreenMirroringView()
            exitAllFullscreenModes()
            loadPhoneAppsHub()
        }

        btnMirrorPhoneBack.setOnClickListener {
            PhoneAppsManager.injectGlobalAction(ctx, "BACK")
        }

        btnMirrorPhoneHome.setOnClickListener {
            PhoneAppsManager.injectGlobalAction(ctx, "HOME")
        }

        btnMirrorPocketDim.setOnClickListener {
            val nowDim = PhoneAppsManager.togglePocketDimWhileMirroring(ctx)
            updateMirrorPocketDimButtonUi()
            val msg = if (nowDim) {
                "🌑 Cep Modu aktif: Telefon ekranı karartıldı, araç ekranı parlak kalmaya devam ediyor."
            } else {
                "🔆 Cep Modu kapatıldı: Telefon ekran ışığı eski seviyesine döndürüldü."
            }
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }

        var downViewX = 0f
        var downViewY = 0f
        var downPhoneX = -1
        var downPhoneY = -1
        var downTimeMs = 0L

        fun mapViewTouchToPhoneCoords(vx: Float, vy: Float): Pair<Int, Int>? {
            val vw = mirrorImageView.width.toFloat()
            val vh = mirrorImageView.height.toFloat()
            val drawable = mirrorImageView.drawable ?: return null
            val dw = drawable.intrinsicWidth.toFloat()
            val dh = drawable.intrinsicHeight.toFloat()
            if (vw <= 1f || vh <= 1f || dw <= 1f || dh <= 1f) return null

            val scale = minOf(vw / dw, vh / dh)
            val drawnW = dw * scale
            val drawnH = dh * scale
            val offsetX = (vw - drawnW) / 2f
            val offsetY = (vh - drawnH) / 2f

            // Siyah kenar boşluklarına (letterbox) yapılan yanlış dokunuşları yoksay
            if (vx < offsetX || vx > offsetX + drawnW || vy < offsetY || vy > offsetY + drawnH) {
                return null
            }

            val normX = ((vx - offsetX) / drawnW).coerceIn(0f, 1f)
            val normY = ((vy - offsetY) / drawnH).coerceIn(0f, 1f)
            val (phoneRealW, phoneRealH) = ScreenMirrorService.getPhoneRealDimensions()
            val px = (normX * phoneRealW).toInt().coerceIn(1, (phoneRealW - 1).coerceAtLeast(1))
            val py = (normY * phoneRealH).toInt().coerceIn(1, (phoneRealH - 1).coerceAtLeast(1))
            return px to py
        }

        mirrorImageView.setOnTouchListener { v, event ->
            if (!isMirrorModeActive) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    downViewX = event.x
                    downViewY = event.y
                    downTimeMs = SystemClock.uptimeMillis()
                    val mapped = mapViewTouchToPhoneCoords(event.x, event.y)
                    if (mapped != null) {
                        downPhoneX = mapped.first
                        downPhoneY = mapped.second
                    } else {
                        downPhoneX = -1
                        downPhoneY = -1
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (downPhoneX >= 0 && downPhoneY >= 0) {
                        val elapsed = (SystemClock.uptimeMillis() - downTimeMs).coerceAtLeast(35L)
                        val dist = kotlin.math.hypot(
                            (event.x - downViewX).toDouble(),
                            (event.y - downViewY).toDouble()
                        )
                        val touchSlopPx = dpToPx(16).toDouble()
                        if (dist <= touchSlopPx) {
                            val tapDur = if (elapsed >= 450L) elapsed.coerceIn(500L, 1000L) else 55L
                            PhoneAppsManager.injectTap(ctx, downPhoneX, downPhoneY, tapDur)
                        } else {
                            val endMapped = mapViewTouchToPhoneCoords(
                                event.x.coerceIn(0f, mirrorImageView.width.toFloat()),
                                event.y.coerceIn(0f, mirrorImageView.height.toFloat())
                            )
                            val endX = endMapped?.first ?: downPhoneX
                            val endY = endMapped?.second ?: downPhoneY
                            PhoneAppsManager.injectSwipe(
                                ctx,
                                downPhoneX,
                                downPhoneY,
                                endX,
                                endY,
                                elapsed.coerceIn(90L, 650L)
                            )
                        }
                    }
                    downPhoneX = -1
                    downPhoneY = -1
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    downPhoneX = -1
                    downPhoneY = -1
                    true
                }
                else -> true
            }
        }
    }

    /**
     * Ekran yansıtma görünümünü kapatıp tekrar WebView moduna döner.
     */
    fun stopScreenMirroringView() {
        isWaitingForMirrorPermission = false
        PhoneAppsManager.onMirrorViewClosed(rootView.context)
        mirrorOverlayControls.visibility = View.GONE
        if (!isMirrorModeActive && mirrorSurfaceView.visibility != View.VISIBLE && mirrorImageView.visibility != View.VISIBLE) return
        isMirrorModeActive = false
        ScreenMirrorService.detachSurface(mirrorSurfaceView.holder.surface)
        mirrorSurfaceView.visibility = View.GONE
        mirrorImageView.visibility = View.GONE
        webView.visibility = View.VISIBLE
        val hideOuterTopBar = isRadioUrl(webView.url) || (webView.url?.startsWith(LIVETV_BASE_URL) == true)
        topBar.visibility = if (hideOuterTopBar) View.GONE else View.VISIBLE
        (rootView.context as? MainActivity)?.setSystemImmersiveFullscreen(false)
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

        // CookieManager SQLite ilk açılış yükünü ana ekran çiziminden sonraya ertele
        mainHandler.postDelayed({
            try {
                val cookieManager = CookieManager.getInstance()
                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(webView, true)
                Thread {
                    clearYoutubeDesktopModeCookie(cookieManager)
                }.start()
            } catch (_: Throwable) {
            }
        }, 2000L)

        try {
            webView.addJavascriptInterface(IptvBridge(webView), "SenseysIptvBridge")
            webView.addJavascriptInterface(MediaSessionBridge(this), "SenseysMediaBridge")
            webView.addJavascriptInterface(WelcomeBridge(this), "SenseysWelcomeBridge")
            webView.addJavascriptInterface(PhoneAppsBridge(this), "SenseysAppsBridge")
            webView.addJavascriptInterface(
                LocalMusicPlayerManager.MusicBridge(
                    rootView.context,
                    webView,
                    onOpenEqualizerDrawer = { toggleMenuDrawer() },
                    onOpenInAppKeyboard = {
                        keyboardTarget = KeyboardTarget.WEB_VIEW
                        lastFocusedTargetIsUrlBar = false
                        updateTargetIndicatorButton()
                        toggleInAppKeyboard(true)
                    }
                ),
                "SenseysMusicBridge"
            )
            webView.addJavascriptInterface(GeminiAndFavoritesBridge(this), "SenseysGeminiBridge")
            webView.addJavascriptInterface(ChatGptBridge(this), "SenseysChatGptBridge")
            webView.addJavascriptInterface(
                RadioPlayerEngine.RadioBridge(rootView.context, webView),
                "SenseysRadioBridge"
            )
        } catch (_: Exception) {
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val urlStr = request?.url?.toString() ?: return super.shouldInterceptRequest(view, request)
                if (urlStr.startsWith("https://senseys.auto.local/music-art")) {
                    val trackId = request.url?.getQueryParameter("id").orEmpty()
                    if (trackId.isNotBlank()) {
                        val artBytes = LocalMusicPlayerManager.getCoverArtBytes(rootView.context, trackId)
                        if (artBytes != null && artBytes.isNotEmpty()) {
                            val mime = if (artBytes.size > 2 && artBytes[0] == 0x89.toByte() && artBytes[1] == 0x50.toByte()) {
                                "image/png"
                            } else {
                                "image/jpeg"
                            }
                            return WebResourceResponse(
                                mime,
                                null,
                                java.io.ByteArrayInputStream(artBytes)
                            )
                        }
                    }
                    return WebResourceResponse(
                        "image/png",
                        "UTF-8",
                        404,
                        "Not Found",
                        mapOf("Access-Control-Allow-Origin" to "*"),
                        java.io.ByteArrayInputStream(ByteArray(0))
                    )
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val targetUrl = request?.url?.toString() ?: return false
                if (targetUrl.startsWith("senseys://home-confirmed")) {
                    val openCust = request.url?.getQueryParameter("customize") == "1"
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    loadHomeDashboard(openCustomize = openCust)
                    return true
                }
                if (targetUrl.startsWith("senseys://home-customize")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    navigateHomeWithMusicPromptIfNeeded(openCustomize = true)
                    return true
                }
                if (targetUrl.startsWith("senseys://home")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    navigateHomeWithMusicPromptIfNeeded(openCustomize = false)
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
                if (targetUrl.startsWith("senseys://apps")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    loadPhoneAppsHub()
                    return true
                }
                if (targetUrl.startsWith("senseys://music")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    loadLocalMusicHub()
                    return true
                }
                if (targetUrl.startsWith("senseys://settings")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    loadAndroidAutoSettingsHub()
                    return true
                }
                if (targetUrl.startsWith("senseys://welcome")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    loadWelcomeMessageHub()
                    return true
                }
                if (targetUrl.startsWith("senseys://gemini")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    loadGeminiVoiceHub()
                    return true
                }
                if (targetUrl.startsWith("senseys://chatgpt")) {
                    exitAllFullscreenModes()
                    stopScreenMirroringView()
                    loadChatGptVoiceHub()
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
                val isLocalHub = url.isNullOrBlank() || url.contains("senseys.auto.local")
                val isHome = url.isNullOrBlank() || url.startsWith(HOME_BASE_URL)
                progressBar.visibility = if (isHome || isLocalHub) View.GONE else View.VISIBLE
                progressBar.progress = 15
                updateUrlBarText(url)
                updateAutoFullscreenOverlayState(url)
                if (!isLocalHub) {
                    injectDriveAndStealthScript(view)
                    AdSkipper.inject(view)
                    injectGeminiWebOverlayIfNeeded(view, url)
                }
                injectInputTrackerScript(view)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                progressBar.visibility = View.GONE
                updateUrlBarText(url)
                updateAutoFullscreenOverlayState(url)
                val isLocalHub = url.isNullOrBlank() || url.contains("senseys.auto.local")
                if (!isLocalHub) {
                    Thread {
                        try { CookieManager.getInstance().flush() } catch (_: Throwable) {}
                    }.start()
                    injectDriveAndStealthScript(view)
                    AdSkipper.inject(view)
                    injectGeminiWebOverlayIfNeeded(view, url)
                }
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
                injectGeminiWebOverlayIfNeeded(view, url)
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
                    !currentUrl.startsWith(WELCOME_BASE_URL) &&
                    !currentUrl.startsWith(GEMINI_BASE_URL) &&
                    !currentUrl.startsWith(CHATGPT_BASE_URL) &&
                    !currentUrl.startsWith(APPS_BASE_URL) &&
                    !currentUrl.startsWith(MUSIC_BASE_URL) &&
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
                (rootView.context as? MainActivity)?.setSystemImmersiveFullscreen(true)
                webView.evaluateJavascript(
                    "if(window.__senseysForceNativeFsVideoFix){window.__senseysForceNativeFsVideoFix();}",
                    null
                )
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
     * YouTube'da bir videoya ilk tıklandığında (/watch?v=... veya /shorts/...) standart büyüklükte açılır.
     * Kullanıcı menüden "Ekrana Sığdır / Tam Doldur / Yakınlaştır" veya ⛶ seçtiğinde tam ekrana geçer;
     * yeni bir videoya tıklandığında veya video sayfasından çıkıldığında standart görünüme döner.
     */
    private fun updateAutoFullscreenOverlayState(url: String?) {
        val current = url.orEmpty()
        val isYoutubeWatch = current.contains("youtube.com/watch") || current.contains("youtube.com/shorts/")
        if (isYoutubeWatch) {
            if (current != lastAutoFullscreenUrl) {
                lastAutoFullscreenUrl = current
                if ((isUiFullscreen || isAutoYoutubeFullscreen) && customVideoView == null) {
                    isAutoYoutubeFullscreen = false
                    setUiFullscreen(false)
                    webView.evaluateJavascript(
                        "if(window.__senseysSetCssVideoFullscreen){window.__senseysSetCssVideoFullscreen(false);}",
                        null
                    )
                }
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
        val rawUa = fallbackUa?.takeIf { it.isNotBlank() } ?: try {
            WebSettings.getDefaultUserAgent(context)
        } catch (_: Exception) {
            ""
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
            (rootView.context as? MainActivity)?.setSystemImmersiveFullscreen(false)
        } else {
            fullscreenOverlayControls.visibility = View.VISIBLE
            fullscreenOverlayControls.bringToFront()
            (rootView.context as? MainActivity)?.setSystemImmersiveFullscreen(true)
        }
    }

    private fun setUiFullscreen(fullscreen: Boolean) {
        isUiFullscreen = fullscreen
        if (fullscreen) {
            topBar.visibility = View.GONE
            inAppKeyboard.visibility = View.GONE
            fullscreenOverlayControls.visibility = View.VISIBLE
            fullscreenOverlayControls.bringToFront()
            (rootView.context as? MainActivity)?.setSystemImmersiveFullscreen(true)
        } else {
            val hideOuterTopBar = isRadioUrl(webView.url) ||
                (webView.url?.startsWith(LIVETV_BASE_URL) == true) ||
                (webView.url?.startsWith(MUSIC_BASE_URL) == true) ||
                (webView.url?.startsWith(SETTINGS_BASE_URL) == true)
            topBar.visibility = if (hideOuterTopBar) View.GONE else View.VISIBLE
            if (customVideoView != null) {
                fullscreenOverlayControls.visibility = View.VISIBLE
                fullscreenOverlayControls.bringToFront()
                (rootView.context as? MainActivity)?.setSystemImmersiveFullscreen(true)
            } else {
                fullscreenOverlayControls.visibility = View.GONE
                (rootView.context as? MainActivity)?.setSystemImmersiveFullscreen(false)
            }
        }
        val overlayVisible = (fullscreenOverlayControls.visibility == View.VISIBLE)
        refreshVideoModeMenuUi()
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
        if (!url.isNullOrBlank() && url.startsWith(MUSIC_BASE_URL)) {
            topBar.visibility = View.GONE
            fullscreenOverlayControls.visibility = View.GONE
            if (!urlInput.hasFocus()) {
                urlInput.setText("")
                urlInput.hint = "🎵 Müzik Çalar — Telefondaki Müzikler & Klasörler"
            }
            return
        }
        if (!url.isNullOrBlank() && url.startsWith(SETTINGS_BASE_URL)) {
            topBar.visibility = View.GONE
            fullscreenOverlayControls.visibility = View.GONE
            if (!urlInput.hasFocus()) {
                urlInput.setText("")
                urlInput.hint = "⚙️ Tüm Ayarlar — Kontrol Merkezi, Ekolayzer & Android Auto"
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
        if (!url.isNullOrBlank() && url.startsWith(WELCOME_BASE_URL)) {
            if (!urlInput.hasFocus()) {
                urlInput.setText("")
                urlInput.hint = "👋 Karşılama Mesajı — Arabaya Biniş Sesli Karşılama Ayarları"
            }
            return
        }
        if (!url.isNullOrBlank() && url.startsWith(GEMINI_BASE_URL)) {
            if (!urlInput.hasFocus()) {
                urlInput.setText("")
                urlInput.hint = "✨ Gemini Sesli Yapay Zeka — Eller Serbest Araç Sohbeti"
            }
            return
        }
        if (!url.isNullOrBlank() && url.startsWith(CHATGPT_BASE_URL)) {
            if (!urlInput.hasFocus()) {
                urlInput.setText("")
                urlInput.hint = "🤖 ChatGPT Sesli Yapay Zeka — Eller Serbest Araç Sohbeti"
            }
            return
        }
        if (!url.isNullOrBlank() && url.startsWith(APPS_BASE_URL)) {
            if (!urlInput.hasFocus()) {
                urlInput.setText("")
                urlInput.hint = "📱 Telefon Uygulamaları — Dokunmatik Araç Ekranı & Cep Modu"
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
            navigateHomeWithMusicPromptIfNeeded(openCustomize = false)
            return
        }
        if (trimmed.equals("senseys://home-customize", ignoreCase = true)) {
            exitAllFullscreenModes()
            loadHomeDashboard(openCustomize = true)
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
        if (trimmed.equals("senseys://apps", ignoreCase = true)) {
            exitAllFullscreenModes()
            loadPhoneAppsHub()
            return
        }
        if (trimmed.equals("senseys://music", ignoreCase = true)) {
            exitAllFullscreenModes()
            loadLocalMusicHub()
            return
        }
        if (trimmed.equals("senseys://settings", ignoreCase = true)) {
            exitAllFullscreenModes()
            loadAndroidAutoSettingsHub()
            return
        }
        if (trimmed.equals("senseys://welcome", ignoreCase = true)) {
            exitAllFullscreenModes()
            loadWelcomeMessageHub()
            return
        }
        if (trimmed.equals("senseys://gemini", ignoreCase = true)) {
            exitAllFullscreenModes()
            loadGeminiVoiceHub()
            return
        }
        if (trimmed.equals("senseys://chatgpt", ignoreCase = true)) {
            exitAllFullscreenModes()
            loadChatGptVoiceHub()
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
        LocalMusicPlayerManager.setMusicHubVisible(false)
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

    private fun getVideoFitMode(): String {
        val prefs = rootView.context.getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_VIDEO_FIT_MODE, "contain") ?: "contain"
        return when (raw) {
            "fill", "cover", "contain" -> raw
            else -> "contain"
        }
    }

    private fun applyMenuVideoScreenMode(mode: String) {
        closeMenuDrawer()
        if (mode == "standard") {
            exitAllFullscreenModes()
            refreshVideoModeMenuUi()
            Toast.makeText(rootView.context, "▢ Ekran Modu: Standart Boyut", Toast.LENGTH_SHORT).show()
            return
        }

        val cleanFit = when (mode) {
            "fill", "cover", "contain" -> mode
            else -> "contain"
        }
        rootView.context.getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_VIDEO_FIT_MODE, cleanFit)
            .apply()

        isAutoYoutubeFullscreen = true
        setUiFullscreen(true)
        updateVideoFitButtonUi()
        refreshVideoModeMenuUi()

        val label = when (cleanFit) {
            "contain" -> "📐 Ekran Modu: Ekrana Sığdır (Orijinal Oran)"
            "fill" -> "↔ Ekran Modu: Tam Doldur (Genişlet)"
            else -> "🔍 Ekran Modu: Yakınlaştır (Kenarları Doldur)"
        }
        Toast.makeText(rootView.context, label, Toast.LENGTH_SHORT).show()

        val quoted = JSONObject.quote(cleanFit)
        webView.evaluateJavascript(
            "window.__senseysVideoFitMode=$quoted;" +
                "if(window.__senseysSetCssVideoFullscreen){window.__senseysSetCssVideoFullscreen(true);}" +
                "if(window.__senseysSetVideoFitMode){window.__senseysSetVideoFitMode($quoted);}" +
                "if(window.__onNativeTvFitModeChanged){window.__onNativeTvFitModeChanged($quoted);}",
            null
        )
    }

    private fun cycleVideoFitMode(): String {
        val current = getVideoFitMode()
        val next = when (current) {
            "contain" -> "fill"
            "fill" -> "cover"
            else -> "contain"
        }
        rootView.context.getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_VIDEO_FIT_MODE, next)
            .apply()

        mainHandler.post {
            updateVideoFitButtonUi()
            refreshVideoModeMenuUi()
            val label = when (next) {
                "contain" -> "📐 Ekran Modu: Ekrana Sığdır (Orijinal Oran)"
                "fill" -> "↔ Ekran Modu: Tam Doldur (Genişlet)"
                else -> "🔍 Ekran Modu: Yakınlaştır (Kenarları Doldur)"
            }
            Toast.makeText(rootView.context, label, Toast.LENGTH_SHORT).show()
            val quoted = JSONObject.quote(next)
            webView.evaluateJavascript(
                "if(window.__senseysSetVideoFitMode){window.__senseysSetVideoFitMode($quoted);}" +
                    "if(window.__onNativeTvFitModeChanged){window.__onNativeTvFitModeChanged($quoted);}",
                null
            )
        }
        return next
    }

    private fun updateVideoFitButtonUi() {
        val mode = getVideoFitMode()
        btnVideoFitMode.text = when (mode) {
            "contain" -> "📐 Sığdır"
            "fill" -> "↔ Doldur"
            else -> "🔍 Yakın"
        }
    }

    private fun refreshVideoModeMenuUi() {
        val inFullscreen = isUiFullscreen || customVideoView != null
        val fit = getVideoFitMode()
        val activeKey = if (!inFullscreen) "standard" else fit

        val modeTitle = when (activeKey) {
            "standard" -> "📺 Video Ekran Boyutu: Standart"
            "contain" -> "📺 Video Ekran Boyutu: Ekrana Sığdır"
            "fill" -> "📺 Video Ekran Boyutu: Tam Doldur"
            else -> "📺 Video Ekran Boyutu: Yakınlaştır"
        }
        tvMenuVideoModeTitle.text = modeTitle

        val buttons = listOf(
            "standard" to btnMenuVideoStandard,
            "contain" to btnMenuVideoContain,
            "fill" to btnMenuVideoFill,
            "cover" to btnMenuVideoCover
        )
        for ((key, btn) in buttons) {
            val colorHex = if (key == activeKey) "#00897B" else "#252A3A"
            btn.backgroundTintList =
                android.content.res.ColorStateList.valueOf(Color.parseColor(colorHex))
        }
    }

    private fun injectDriveAndStealthScript(view: WebView?) {
        val overlayVisible = (fullscreenOverlayControls.visibility == View.VISIBLE)
        val fitQuoted = JSONObject.quote(getVideoFitMode())
        view?.evaluateJavascript("window.__senseysVideoFitMode = $fitQuoted;", null)
        view?.evaluateJavascript(DRIVE_AND_STEALTH_SCRIPT, null)
        view?.evaluateJavascript(
            "if (document.documentElement) document.documentElement.classList.toggle('senseys-native-fs', $overlayVisible);",
            null
        )
    }

    private fun navigateHomeWithMusicPromptIfNeeded(openCustomize: Boolean = false) {
        val curUrl = webView.url.orEmpty()
        if ((curUrl.startsWith(MUSIC_BASE_URL) || LocalMusicPlayerManager.isMusicHubCurrentlyVisible()) &&
            LocalMusicPlayerManager.isCurrentlyPlaying()
        ) {
            val custFlag = if (openCustomize) "true" else "false"
            webView.evaluateJavascript(
                "if(typeof window.__promptStopMusicBeforeHome==='function'){window.__promptStopMusicBeforeHome($custFlag);}",
                null
            )
            return
        }
        loadHomeDashboard(openCustomize = openCustomize)
    }

    fun onMusicPlayerFullscreenChanged(expanded: Boolean) {
        isMusicPlayerFullscreenExpanded = expanded
        mainHandler.post {
            (rootView.context as? MainActivity)?.setSystemImmersiveFullscreen(expanded)
        }
    }

    fun loadHomeDashboard(openCustomize: Boolean = false) {
        isMusicPlayerFullscreenExpanded = false
        LocalMusicPlayerManager.setMusicHubVisible(false)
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
            buildHomeDashboardHtml(openCustomize = openCustomize),
            "text/html",
            "UTF-8",
            HOME_BASE_URL
        )
    }

    fun loadLiveTvHub() {
        LocalMusicPlayerManager.setMusicHubVisible(false)
        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        RadioPlayerEngine.stop(rootView.context)
        LocalMusicPlayerManager.stop(rootView.context)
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
            LIVETV_BASE_URL
        )
    }

    fun loadOnlineRadioHub(forceOfflineFallback: Boolean = false) {
        LocalMusicPlayerManager.setMusicHubVisible(false)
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
                RADIO_BASE_URL
            )
        } else {
            webView.loadUrl(RADIO_WEB_URL)
        }
    }

    fun loadAndroidAutoSettingsHub() {
        LocalMusicPlayerManager.setMusicHubVisible(false)
        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        exitAllFullscreenModes()
        stopScreenMirroringView()
        lastFocusedTargetIsUrlBar = false
        updateTargetIndicatorButton()
        urlInput.setText("")
        urlInput.hint = "⚙️ Tüm Ayarlar — Kontrol Merkezi, Ekolayzer & Android Auto"
        topBar.visibility = View.GONE
        fullscreenOverlayControls.visibility = View.GONE
        WelcomeVoiceManager.prewarmTts(rootView.context)
        refreshAndroidAutoSettingsPage()
        SmartWeatherHelper.refreshWeatherAsync(rootView.context) {
            onLocationOrWeatherUpdated()
        }
    }

    private fun refreshAndroidAutoSettingsPage() {
        webView.loadDataWithBaseURL(
            SETTINGS_BASE_URL,
            buildAndroidAutoSettingsHtml(),
            "text/html",
            "UTF-8",
            SETTINGS_BASE_URL
        )
    }

    fun loadWelcomeMessageHub(openCityPicker: Boolean = false) {
        LocalMusicPlayerManager.setMusicHubVisible(false)
        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        exitAllFullscreenModes()
        stopScreenMirroringView()
        lastFocusedTargetIsUrlBar = false
        updateTargetIndicatorButton()
        urlInput.setText("")
        urlInput.hint = "👋 Akıllı Karşılama — Saat, Hava Durumu & Günün Özeti"
        WelcomeVoiceManager.prewarmTts(rootView.context)
        webView.loadDataWithBaseURL(
            WELCOME_BASE_URL,
            buildWelcomeMessageHtml(),
            "text/html",
            "UTF-8",
            WELCOME_BASE_URL
        )
        if (openCityPicker) {
            mainHandler.postDelayed({
                webView.evaluateJavascript(
                    "if(typeof window.jumpToCityPicker==='function'){window.jumpToCityPicker();}",
                    null
                )
            }, 280L)
        }
        SmartWeatherHelper.refreshWeatherAsync(rootView.context) {
            onLocationOrWeatherUpdated()
        }
    }

    fun loadGeminiVoiceHub() {
        LocalMusicPlayerManager.setMusicHubVisible(false)
        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        exitAllFullscreenModes()
        stopScreenMirroringView()
        lastFocusedTargetIsUrlBar = false
        updateTargetIndicatorButton()
        urlInput.setText("")
        urlInput.hint = "✨ Gemini Sesli Yapay Zeka — Eller Serbest Araç Sohbeti"
        WelcomeVoiceManager.prewarmTts(rootView.context)
        webView.loadDataWithBaseURL(
            GEMINI_BASE_URL,
            GeminiVoiceHelper.buildGeminiHubHtml(rootView.context),
            "text/html",
            "UTF-8",
            GEMINI_BASE_URL
        )
    }

    fun loadChatGptVoiceHub() {
        LocalMusicPlayerManager.setMusicHubVisible(false)
        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        exitAllFullscreenModes()
        stopScreenMirroringView()
        lastFocusedTargetIsUrlBar = false
        updateTargetIndicatorButton()
        urlInput.setText("")
        urlInput.hint = "🤖 ChatGPT Sesli Yapay Zeka — Eller Serbest Araç Sohbeti"
        WelcomeVoiceManager.prewarmTts(rootView.context)
        webView.loadDataWithBaseURL(
            CHATGPT_BASE_URL,
            ChatGptVoiceHelper.buildChatGptHubHtml(rootView.context),
            "text/html",
            "UTF-8",
            CHATGPT_BASE_URL
        )
    }

    fun loadPhoneAppsHub() {
        LocalMusicPlayerManager.setMusicHubVisible(false)
        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        exitAllFullscreenModes()
        stopScreenMirroringView()
        lastFocusedTargetIsUrlBar = false
        updateTargetIndicatorButton()
        urlInput.setText("")
        urlInput.hint = "📱 Telefon Uygulamaları — Dokunmatik Araç Ekranı & Cep Modu"
        AndroidAutoManager.tryRequestShizukuBinderFromManager(rootView.context)
        webView.loadDataWithBaseURL(
            APPS_BASE_URL,
            buildPhoneAppsHubHtml(),
            "text/html",
            "UTF-8",
            APPS_BASE_URL
        )
    }

    fun loadLocalMusicHub() {
        isMusicPlayerFullscreenExpanded = false
        inAppKeyboard.visibility = View.GONE
        hideSystemSoftKeyboard()
        exitAllFullscreenModes()
        stopScreenMirroringView()
        lastFocusedTargetIsUrlBar = false
        updateTargetIndicatorButton()
        urlInput.setText("")
        urlInput.hint = "🎵 Müzik Çalar — Telefondaki Müzikler & Klasörler"
        topBar.visibility = View.GONE
        fullscreenOverlayControls.visibility = View.GONE
        webView.keepMediaAlive = true
        try {
            var guard = 0
            while (webView.zoomOut() && guard < 10) {
                guard++
            }
        } catch (_: Exception) {
        }
        LocalMusicPlayerManager.attachWebView(rootView.context, webView)
        LocalMusicPlayerManager.setMusicHubVisible(true)
        webView.loadDataWithBaseURL(
            MUSIC_BASE_URL,
            buildLocalMusicHubHtml(),
            "text/html",
            "UTF-8",
            MUSIC_BASE_URL
        )
    }

    private fun pinCurrentPageToHomeFavorites() {
        val ctx = rootView.context
        val curUrl = webView.url.orEmpty().trim()
        if (curUrl.isEmpty() ||
            curUrl.startsWith(HOME_BASE_URL) ||
            curUrl.startsWith(SETTINGS_BASE_URL) ||
            curUrl.startsWith(WELCOME_BASE_URL) ||
            curUrl.startsWith(GEMINI_BASE_URL) ||
            curUrl.startsWith(CHATGPT_BASE_URL) ||
            curUrl.startsWith(APPS_BASE_URL) ||
            curUrl.startsWith(MUSIC_BASE_URL) ||
            curUrl == "about:blank"
        ) {
            loadHomeDashboard()
            mainHandler.postDelayed({
                webView.evaluateJavascript(
                    "if(typeof window.openAddFavoriteModal==='function'){window.openAddFavoriteModal();}",
                    null
                )
            }, 350L)
            return
        }
        val pageTitle = webView.title.orEmpty()
            .replace("- YouTube", "")
            .replace("— YouTube", "")
            .trim()
        val added = HomeFavoritesManager.addFavorite(ctx, pageTitle, curUrl)
        if (added != null) {
            Toast.makeText(ctx, "⭐ \"${added.title}\" ana ekran favorilerine eklendi!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun injectGeminiWebOverlayIfNeeded(view: WebView?, url: String?) {
        if (view == null || url.isNullOrBlank()) return
        val lower = url.lowercase()
        if (lower.contains("gemini.google.com")) {
            val autoSpeak = GeminiVoiceHelper.isWebAutoSpeakEnabled(rootView.context)
            WelcomeVoiceManager.prewarmTts(rootView.context)
            view.evaluateJavascript(GeminiVoiceHelper.buildWebGeminiOverlayScript(autoSpeak), null)
        } else if (lower.contains("chatgpt.com") || lower.contains("chat.openai.com")) {
            val autoSpeak = ChatGptVoiceHelper.isWebAutoSpeakEnabled(rootView.context)
            WelcomeVoiceManager.prewarmTts(rootView.context)
            view.evaluateJavascript(ChatGptVoiceHelper.buildWebChatGptOverlayScript(autoSpeak), null)
        }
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
            "toggle-welcome-voice" -> {
                val next = !WelcomeVoiceManager.isEnabled(ctx)
                WelcomeVoiceManager.setEnabled(ctx, next)
                refreshAndroidAutoSettingsPage()
            }
            "toggle-welcome-weather" -> {
                val next = !WelcomeVoiceManager.isWeatherMasterEnabled(ctx)
                WelcomeVoiceManager.setWeatherMasterEnabled(ctx, next)
                if (next) {
                    SmartWeatherHelper.refreshWeatherAsync(ctx)
                }
                refreshAndroidAutoSettingsPage()
            }
            "open-welcome-city" -> {
                loadWelcomeMessageHub(openCityPicker = true)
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
        if (isMirrorModeActive || isWaitingForMirrorPermission) {
            stopScreenMirroringView()
            loadPhoneAppsHub()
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
        if (inAppKeyboard.visibility == View.VISIBLE) {
            inAppKeyboard.visibility = View.GONE
            return true
        }
        val currentUrl = webView.url.orEmpty()
        if (currentUrl.startsWith(MUSIC_BASE_URL) && isMusicPlayerFullscreenExpanded) {
            isMusicPlayerFullscreenExpanded = false
            (rootView.context as? MainActivity)?.setSystemImmersiveFullscreen(false)
            webView.evaluateJavascript(
                "if(typeof window.__exitMusicPlayerFullscreen==='function'){window.__exitMusicPlayerFullscreen();}",
                null
            )
            return true
        }
        if (isRadioUrl(currentUrl) || currentUrl.startsWith(MUSIC_BASE_URL)) {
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
                    currentUrl.startsWith(WELCOME_BASE_URL) ||
                    currentUrl.startsWith(GEMINI_BASE_URL) ||
                    currentUrl.startsWith(CHATGPT_BASE_URL) ||
                    currentUrl.startsWith(APPS_BASE_URL) ||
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
                ensureKeyboardKeysBuilt()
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

        updateTargetIndicatorButton()
        // 53 adet tuş görünümünü ilk kare çizimini bekletmemek için arka planda boştayken hazırla
        mainHandler.postDelayed({ ensureKeyboardKeysBuilt() }, 1600L)
    }

    private fun ensureKeyboardKeysBuilt() {
        if (isKeyboardKeysBuilt) return
        isKeyboardKeysBuilt = true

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
                LocalMusicPlayerManager.setDuckingVolume(true)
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
                LocalMusicPlayerManager.setDuckingVolume(false)
            }
            val isAsm = listening && activeVoiceHint == "assistant"
            val isGemNative = listening && activeVoiceHint == "gemini_native"
            val isGemWeb = listening && activeVoiceHint == "gemini_web"
            val isGptNative = listening && activeVoiceHint == "chatgpt_native"
            val isGptWeb = listening && activeVoiceHint == "chatgpt_web"
            val isSearch = listening && !isAsm && !isGemNative && !isGemWeb && !isGptNative && !isGptWeb
            btnVoiceSearch.text = if (isSearch) "🔴" else "🎤"
            btnKbVoice.text = if (isSearch) "🔴 Dinleniyor..." else "🎤 Sesli Ara"
            btnChrome.text = if (isAsm) "🔴   Dinleniyor..." else "🎙️   Sesli Asistan"
            btnGeminiAi.text = if (isGemNative || isGemWeb) "🔴   Dinleniyor..." else "✨   Gemini Sesli AI"
            btnChatGptAi.text = if (isGptNative || isGptWeb) "🔴   Dinleniyor..." else "🤖   ChatGPT Sesli AI"
            webView.evaluateJavascript(
                "if(typeof window.__updateAssistantCardState==='function')window.__updateAssistantCardState($isAsm);" +
                    "if(typeof window.__updateGeminiNativeMicState==='function')window.__updateGeminiNativeMicState($isGemNative);" +
                    "if(typeof window.__updateWebGeminiMicState==='function')window.__updateWebGeminiMicState($isGemWeb);" +
                    "if(typeof window.__updateChatGptNativeMicState==='function')window.__updateChatGptNativeMicState($isGptNative);" +
                    "if(typeof window.__updateWebChatGptMicState==='function')window.__updateWebChatGptMicState($isGptWeb);",
                null
            )
        }
    }

    fun startVoiceAssistant() {
        startNativeVoiceSearch("assistant")
    }

    private fun initTtsIfNeeded() {
        WelcomeVoiceManager.prewarmTts(rootView.context)
    }

    private fun speakAssistantFeedback(message: String) {
        WelcomeVoiceManager.speakNow(rootView.context, message, isManualTest = false)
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
            LocalMusicPlayerManager.stop(ctx)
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
            when {
                LocalMusicPlayerManager.isMusicSessionActive() -> LocalMusicPlayerManager.pause(ctx)
                RadioPlayerEngine.isRadioSessionActive() -> RadioPlayerEngine.pause(ctx)
                else -> mediaSessionCallbackListener.onPause()
            }
            return
        }

        if (norm == "devam et" || norm == "oynat" || norm == "cal" || norm == "baslat") {
            Toast.makeText(ctx, "🎙️ Oynatılıyor", Toast.LENGTH_SHORT).show()
            when {
                LocalMusicPlayerManager.isMusicSessionActive() -> LocalMusicPlayerManager.resume(ctx)
                RadioPlayerEngine.isRadioSessionActive() -> RadioPlayerEngine.resume(ctx)
                else -> mediaSessionCallbackListener.onPlay()
            }
            return
        }

        if (norm.contains("sonraki kanal") || norm.contains("sonraki sarki") || norm.contains("sonraki radyo") || norm == "sonraki" || norm == "siradaki") {
            Toast.makeText(ctx, "🎙️ Sonraki", Toast.LENGTH_SHORT).show()
            when {
                LocalMusicPlayerManager.isMusicSessionActive() -> LocalMusicPlayerManager.nextTrack(ctx)
                RadioPlayerEngine.isRadioSessionActive() -> RadioPlayerEngine.nextStation(ctx)
                else -> mediaSessionCallbackListener.onSkipToNext()
            }
            return
        }

        if (norm.contains("onceki kanal") || norm.contains("onceki sarki") || norm.contains("onceki radyo") || norm == "onceki") {
            Toast.makeText(ctx, "🎙️ Önceki", Toast.LENGTH_SHORT).show()
            when {
                LocalMusicPlayerManager.isMusicSessionActive() -> LocalMusicPlayerManager.prevTrack(ctx)
                RadioPlayerEngine.isRadioSessionActive() -> RadioPlayerEngine.prevStation(ctx)
                else -> mediaSessionCallbackListener.onSkipToPrevious()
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

        if (compact.contains("chatgpt") || norm.contains("chat gpt") || compact.contains("openai")) {
            Toast.makeText(ctx, "🤖 ChatGPT Sesli Yapay Zeka açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("ChatGPT açılıyor")
            loadChatGptVoiceHub()
            return
        }

        if (norm.contains("gemini") || norm.contains("yapay zeka")) {
            Toast.makeText(ctx, "✨ Gemini Sesli Yapay Zeka açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Gemini yapay zeka açılıyor")
            loadGeminiVoiceHub()
            return
        }

        if (norm.contains("hava durumu ozeti") ||
            norm.contains("gunun ozeti") ||
            norm.contains("hava kac derece") ||
            norm == "hava durumu"
        ) {
            Toast.makeText(ctx, "🌤️ Güncel hava ve gün özeti okunuyor...", Toast.LENGTH_SHORT).show()
            WelcomeVoiceManager.speakLiveBriefingNow(ctx)
            return
        }

        if (norm.contains("karsilama") || norm.contains("hos geldin mesaji") || norm.contains("hosgeldin mesaji")) {
            Toast.makeText(ctx, "👋 Karşılama Mesajı menüsü açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Karşılama mesajı menüsü açılıyor")
            loadWelcomeMessageHub()
            return
        }

        if (norm.contains("ayarlar") || norm.contains("android auto") || norm.contains("shizuku")) {
            Toast.makeText(ctx, "⚙️ Ayarlar açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Ayarlar açılıyor")
            loadAndroidAutoSettingsHub()
            return
        }

        if (norm.contains("muzik calar") ||
            norm.contains("telefondaki muzikler") ||
            norm.contains("muziklerimi ac") ||
            norm.contains("karisik muzik") ||
            norm == "muzikler" ||
            norm == "mp3 calar"
        ) {
            Toast.makeText(ctx, "🎵 Müzik Çalar açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Müzik çalar açılıyor")
            loadLocalMusicHub()
            if (norm.contains("karisik")) {
                LocalMusicPlayerManager.scanLibraryAsync(ctx) {
                    LocalMusicPlayerManager.playAll(ctx, forceShuffle = true)
                }
            }
            return
        }

        if (norm.contains("telefon uygulamalari") ||
            norm.contains("uygulamalari ac") ||
            norm.contains("uygulama menusu") ||
            norm == "uygulamalar" ||
            norm == "uygulamalari goster"
        ) {
            Toast.makeText(ctx, "📱 Telefon Uygulamaları açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Telefon uygulamaları açılıyor")
            loadPhoneAppsHub()
            return
        }

        if (norm.contains("ekran yansit") || norm.contains("telefonu yansit") || norm.contains("yansitma")) {
            Toast.makeText(ctx, "📱 Ekran Yansıtma açılıyor...", Toast.LENGTH_SHORT).show()
            speakAssistantFeedback("Ekran yansıtma açılıyor")
            startScreenMirroring()
            return
        }

        // Telefonda yüklü bir uygulama adı söylendiyse ("WhatsApp aç", "Yandex aç", "E-Devlet aç" vb.)
        if (norm.endsWith(" ac") || norm.startsWith("ac ") || norm.contains(" uygulamasini")) {
            val matchedInstalledApp = PhoneAppsManager.findInstalledAppByVoiceCommand(ctx, norm)
            if (matchedInstalledApp != null) {
                Toast.makeText(ctx, "📱 ${matchedInstalledApp.label} açılıyor...", Toast.LENGTH_SHORT).show()
                speakAssistantFeedback("${matchedInstalledApp.label} açılıyor")
                PhoneAppsManager.launchAppInBrowserMirror(ctx, matchedInstalledApp.packageName, forceMirrorOnPhone = true)
                return
            }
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
        if (hint == "music_search") {
            Toast.makeText(ctx, "🎤 \"$spokenText\"", Toast.LENGTH_SHORT).show()
            val escaped = JSONObject.quote(spokenText)
            webView.evaluateJavascript(
                "if(typeof window.__onMusicVoiceSearch==='function'){window.__onMusicVoiceSearch($escaped);}",
                null
            )
            return
        }
        if (hint == "apps_search") {
            Toast.makeText(ctx, "🎤 \"$spokenText\"", Toast.LENGTH_SHORT).show()
            val escaped = JSONObject.quote(spokenText)
            webView.evaluateJavascript(
                "if(typeof window.__onAppsVoiceSearch==='function'){window.__onAppsVoiceSearch($escaped);}",
                null
            )
            return
        }
        if (hint == "welcome") {
            Toast.makeText(ctx, "🎤 \"$spokenText\"", Toast.LENGTH_SHORT).show()
            val escapedWelcome = JSONObject.quote(spokenText)
            webView.evaluateJavascript(
                "if(typeof window.__onWelcomeVoiceResult==='function'){window.__onWelcomeVoiceResult($escapedWelcome);}",
                null
            )
            return
        }
        if (hint == "gemini_native") {
            Toast.makeText(ctx, "🗣️ \"$spokenText\"", Toast.LENGTH_SHORT).show()
            val escapedPrompt = JSONObject.quote(spokenText)
            webView.evaluateJavascript(
                "if(typeof window.__onGeminiVoiceSpoken==='function'){window.__onGeminiVoiceSpoken($escapedPrompt);}",
                null
            )
            return
        }
        if (hint == "gemini_web") {
            Toast.makeText(ctx, "✨ \"$spokenText\"", Toast.LENGTH_SHORT).show()
            val escapedPrompt = JSONObject.quote(spokenText)
            webView.evaluateJavascript(
                "if(typeof window.__onWebGeminiVoicePrompt==='function'){window.__onWebGeminiVoicePrompt($escapedPrompt);}",
                null
            )
            return
        }
        if (hint == "chatgpt_native") {
            Toast.makeText(ctx, "🗣️ \"$spokenText\"", Toast.LENGTH_SHORT).show()
            val escapedPrompt = JSONObject.quote(spokenText)
            webView.evaluateJavascript(
                "if(typeof window.__onChatGptVoiceSpoken==='function'){window.__onChatGptVoiceSpoken($escapedPrompt);}",
                null
            )
            return
        }
        if (hint == "chatgpt_web") {
            Toast.makeText(ctx, "🤖 \"$spokenText\"", Toast.LENGTH_SHORT).show()
            val escapedPrompt = JSONObject.quote(spokenText)
            webView.evaluateJavascript(
                "if(typeof window.__onWebChatGptVoicePrompt==='function'){window.__onWebChatGptVoicePrompt($escapedPrompt);}",
                null
            )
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

                    // 3) Sayfada input ve klavye açma butonu dışındaki herhangi bir yere tıklandığında açık kalmış dahili klavyeyi kapat
                    if (t.closest && t.closest('[data-keep-kb="1"]')) {
                        return;
                    }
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

    private fun buildHomeDashboardHtml(openCustomize: Boolean = false): String {
        val ctx = rootView.context
        val initialFavsJson = HomeFavoritesManager.toJsonArrayString(ctx).replace("</", "<\\/")
        val initialHomeLayoutJson = HomeFavoritesManager.buildHomeLayoutJson(ctx).replace("</", "<\\/")
        val initialCustomizeFlag = if (openCustomize) "true" else "false"
        val (verName, verCode) = try {
            val pInfo = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            val vName = pInfo.versionName ?: "1.31.0"
            val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pInfo.versionCode.toLong()
            }
            vName to vCode
        } catch (_: Exception) {
            "1.31.0" to 32L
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
                    input, textarea {
                        user-select: text !important;
                        -webkit-user-select: text !important;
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
                        cursor: pointer;
                    }
                    .card:active {
                        transform: scale(0.97);
                    }
                    .span-2 {
                        grid-column: span 2;
                    }
                    .span-6 {
                        grid-column: span 6;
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
                    .card-music {
                        background: linear-gradient(135deg, #7c3aed 0%, #4c1d95 100%);
                        border-color: rgba(196, 181, 253, 0.38);
                    }
                    .card-apps {
                        background: linear-gradient(135deg, #1d4ed8 0%, #1e3a8a 100%);
                        border-color: rgba(147, 197, 253, 0.38);
                    }
                    .card-weather {
                        background: linear-gradient(135deg, #0284c7 0%, #0f766e 100%);
                        border-color: rgba(125, 211, 252, 0.38);
                    }
                    .card-weather.speaking {
                        background: linear-gradient(135deg, #d97706 0%, #b45309 100%);
                        border-color: rgba(253, 224, 71, 0.72);
                    }
                    .card-gemini {
                        background: linear-gradient(135deg, #4527a0 0%, #0277bd 100%);
                        border-color: rgba(128, 216, 255, 0.38);
                    }
                    .card-chatgpt {
                        background: linear-gradient(135deg, #10a37f 0%, #065f46 100%);
                        border-color: rgba(110, 231, 183, 0.38);
                    }
                    .card-welcome {
                        background: linear-gradient(135deg, #00838f 0%, #004d40 100%);
                    }
                    .card-settings {
                        background: linear-gradient(135deg, #37474f 0%, #1c262b 100%);
                    }
                    .card-custom {
                        background: linear-gradient(135deg, #3949ab 0%, #1a237e 100%);
                        border-color: rgba(159, 168, 218, 0.38);
                    }
                    .card-empty-slot {
                        visibility: hidden;
                        pointer-events: none;
                        box-shadow: none;
                        border: none;
                        background: transparent;
                    }
                    .card-customize-editable {
                        border: 2px dashed rgba(128, 216, 255, 0.75) !important;
                        box-shadow: 0 0 0 2px rgba(0, 229, 255, 0.14), 0 8px 22px rgba(0, 0, 0, 0.38);
                    }
                    .card-customize-empty {
                        background: rgba(18, 26, 42, 0.72);
                        border: 2px dashed rgba(148, 163, 184, 0.45);
                        box-shadow: none;
                        justify-content: center;
                        color: #94a3b8;
                    }
                    .slot-edit-badge {
                        position: absolute;
                        top: 8px;
                        right: 8px;
                        display: inline-flex;
                        align-items: center;
                        gap: 4px;
                        padding: 4px 8px;
                        border-radius: 999px;
                        background: rgba(15, 23, 42, 0.78);
                        border: 1px solid rgba(128, 216, 255, 0.55);
                        color: #80d8ff;
                        font-size: 10.5px;
                        font-weight: 800;
                    }
                    .slot-clear-badge {
                        position: absolute;
                        bottom: 8px;
                        right: 8px;
                        padding: 4px 8px;
                        border-radius: 999px;
                        background: rgba(239, 68, 68, 0.24);
                        border: 1px solid rgba(252, 165, 165, 0.48);
                        color: #fecaca;
                        font-size: 10.5px;
                        font-weight: 800;
                        z-index: 3;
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
                        flex: 1;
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

                    /* Ana Ekran Özelleştirme Üst Araç Çubuğu */
                    .customize-toolbar {
                        display: none;
                        width: 100%;
                        background: linear-gradient(135deg, rgba(16, 28, 48, 0.96) 0%, rgba(20, 24, 38, 0.96) 100%);
                        border: 1px solid rgba(0, 229, 255, 0.42);
                        border-radius: 16px;
                        padding: 11px 14px;
                        align-items: center;
                        justify-content: space-between;
                        flex-wrap: wrap;
                        gap: 10px;
                        box-shadow: 0 10px 26px rgba(0, 0, 0, 0.45);
                    }
                    .customize-toolbar.open {
                        display: flex;
                    }
                    .customize-toolbar-info {
                        display: flex;
                        flex-direction: column;
                        gap: 2px;
                        min-width: 180px;
                        flex: 1;
                    }
                    .customize-toolbar-title {
                        font-size: 13.5px;
                        font-weight: 800;
                        color: #80d8ff;
                    }
                    .customize-toolbar-sub {
                        font-size: 11.5px;
                        color: #cbd5e1;
                    }
                    .customize-toolbar-actions {
                        display: flex;
                        align-items: center;
                        flex-wrap: wrap;
                        gap: 8px;
                    }
                    .cust-btn {
                        display: inline-flex;
                        align-items: center;
                        gap: 6px;
                        padding: 8px 12px;
                        border-radius: 12px;
                        border: 1px solid rgba(255, 255, 255, 0.18);
                        background: rgba(255, 255, 255, 0.08);
                        color: #ffffff;
                        font-size: 12px;
                        font-weight: 800;
                        cursor: pointer;
                        transition: transform 0.12s ease;
                    }
                    .cust-btn:active {
                        transform: scale(0.96);
                    }
                    .cust-btn-fav-on {
                        background: rgba(14, 165, 233, 0.22);
                        border-color: rgba(125, 211, 252, 0.55);
                        color: #e0f2fe;
                    }
                    .cust-btn-fav-off {
                        background: rgba(245, 158, 11, 0.2);
                        border-color: rgba(252, 211, 77, 0.55);
                        color: #fef3c7;
                    }
                    .cust-btn-reset {
                        background: rgba(239, 68, 68, 0.2);
                        border-color: rgba(252, 165, 165, 0.52);
                        color: #fecaca;
                    }
                    .cust-btn-done {
                        background: linear-gradient(135deg, #00c853 0%, #009624 100%);
                        border-color: rgba(185, 246, 202, 0.65);
                        color: #ffffff;
                    }

                    /* Yuva Buton Seçici Modalı */
                    .slot-picker-backdrop {
                        display: none;
                        position: fixed;
                        inset: 0;
                        z-index: 9000;
                        background: rgba(7, 10, 18, 0.84);
                        padding: 14px;
                        align-items: center;
                        justify-content: center;
                        overflow-y: auto;
                    }
                    .slot-picker-backdrop.open {
                        display: flex;
                    }
                    .slot-picker-panel {
                        width: 100%;
                        max-width: 820px;
                        max-height: 92vh;
                        overflow-y: auto;
                        background: #141b29;
                        border: 1px solid rgba(128, 216, 255, 0.38);
                        border-radius: 20px;
                        padding: 16px;
                        display: flex;
                        flex-direction: column;
                        gap: 12px;
                        box-shadow: 0 18px 44px rgba(0, 0, 0, 0.65);
                    }
                    .slot-picker-header {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 10px;
                    }
                    .slot-picker-title {
                        font-size: 15px;
                        font-weight: 800;
                        color: #80d8ff;
                    }
                    .slot-options-grid {
                        display: grid;
                        grid-template-columns: repeat(3, minmax(0, 1fr));
                        gap: 9px;
                    }
                    .slot-opt-item {
                        display: flex;
                        align-items: center;
                        gap: 10px;
                        padding: 11px 12px;
                        border-radius: 14px;
                        background: rgba(255, 255, 255, 0.06);
                        border: 1px solid rgba(255, 255, 255, 0.12);
                        color: #f8fafc;
                        cursor: pointer;
                        min-width: 0;
                        transition: transform 0.1s ease, border-color 0.12s ease;
                    }
                    .slot-opt-item:active {
                        transform: scale(0.97);
                    }
                    .slot-opt-item.selected {
                        border-color: #00e5ff;
                        background: rgba(0, 229, 255, 0.14);
                    }
                    .slot-opt-empty {
                        border-style: dashed;
                        border-color: rgba(248, 113, 113, 0.55);
                        background: rgba(239, 68, 68, 0.12);
                    }
                    .slot-opt-icon {
                        width: 36px;
                        height: 36px;
                        border-radius: 10px;
                        background: rgba(255, 255, 255, 0.12);
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-size: 18px;
                        flex-shrink: 0;
                    }
                    .slot-opt-texts {
                        display: flex;
                        flex-direction: column;
                        min-width: 0;
                        flex: 1;
                    }
                    .slot-opt-name {
                        font-size: 13px;
                        font-weight: 800;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .slot-opt-desc {
                        font-size: 10.5px;
                        color: #94a3b8;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .slot-custom-box {
                        border-top: 1px solid rgba(255, 255, 255, 0.1);
                        padding-top: 10px;
                        display: flex;
                        flex-direction: column;
                        gap: 8px;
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
                        margin-top: 4px;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        flex-wrap: wrap;
                        gap: 8px;
                        text-align: center;
                        font-size: 11.5px;
                        font-weight: 800;
                        color: rgba(148, 163, 184, 0.78);
                        letter-spacing: 0.4px;
                    }
                    .footer-action-link {
                        display: inline-flex;
                        align-items: center;
                        gap: 4px;
                        padding: 3px 9px;
                        border-radius: 999px;
                        background: rgba(255, 255, 255, 0.06);
                        border: 1px solid rgba(255, 255, 255, 0.12);
                        color: #93c5fd;
                        font-size: 11px;
                        font-weight: 800;
                        cursor: pointer;
                    }
                    .footer-action-link:active {
                        transform: scale(0.96);
                    }
                    /* Ana Ekran Hızlı Favoriler & Gemini AI Şeridi */
                    .fav-bar-wrap {
                        width: 100%;
                        background: rgba(18, 24, 38, 0.82);
                        border: 1px solid rgba(255, 255, 255, 0.1);
                        border-radius: 16px;
                        padding: 10px 12px;
                        display: flex;
                        flex-direction: column;
                        gap: 9px;
                    }
                    .fav-row {
                        display: flex;
                        align-items: center;
                        flex-wrap: wrap;
                        gap: 8px;
                        width: 100%;
                    }
                    .fav-pill {
                        display: inline-flex;
                        align-items: center;
                        gap: 7px;
                        padding: 9px 14px;
                        border-radius: 13px;
                        background: rgba(255, 255, 255, 0.07);
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        color: #f8fafc;
                        font-size: 13px;
                        font-weight: 800;
                        text-decoration: none;
                        cursor: pointer;
                        transition: transform 0.12s ease;
                    }
                    .fav-pill:active {
                        transform: scale(0.96);
                    }
                    .fav-pill-gemini {
                        background: linear-gradient(135deg, #4527a0 0%, #0277bd 100%);
                        border-color: rgba(128, 216, 255, 0.55);
                        box-shadow: 0 4px 14px rgba(101, 31, 255, 0.35);
                        color: #ffffff;
                    }
                    .fav-pill-chatgpt {
                        background: linear-gradient(135deg, #10a37f 0%, #065f46 100%);
                        border-color: rgba(110, 231, 183, 0.55);
                        box-shadow: 0 4px 14px rgba(16, 163, 127, 0.32);
                        color: #ffffff;
                    }
                    .fav-pill-apps {
                        background: linear-gradient(135deg, #1d4ed8 0%, #1e3a8a 100%);
                        border-color: rgba(147, 197, 253, 0.6);
                        box-shadow: 0 4px 14px rgba(37, 99, 235, 0.35);
                        color: #ffffff;
                    }
                    .fav-pill-music {
                        background: linear-gradient(135deg, #7c3aed 0%, #4c1d95 100%);
                        border-color: rgba(196, 181, 253, 0.6);
                        box-shadow: 0 4px 14px rgba(124, 58, 237, 0.35);
                        color: #ffffff;
                    }
                    .fav-pill-weather {
                        background: linear-gradient(135deg, #0284c7 0%, #0f766e 100%);
                        border-color: rgba(125, 211, 252, 0.6);
                        box-shadow: 0 4px 14px rgba(2, 132, 199, 0.34);
                        color: #ffffff;
                    }
                    .fav-pill-weather.speaking {
                        background: linear-gradient(135deg, #d97706 0%, #b45309 100%);
                        border-color: rgba(253, 224, 71, 0.75);
                        box-shadow: 0 4px 16px rgba(245, 158, 11, 0.45);
                    }
                    .fav-pill-add {
                        background: rgba(0, 229, 255, 0.08);
                        border: 1px dashed rgba(0, 229, 255, 0.45);
                        color: #80d8ff;
                        font-size: 12px;
                    }
                    .fav-del-x {
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        width: 18px;
                        height: 18px;
                        margin-left: 2px;
                        border-radius: 50%;
                        background: rgba(239, 68, 68, 0.28);
                        color: #fca5a5;
                        font-size: 11px;
                        font-weight: 900;
                    }
                    .fav-add-modal {
                        display: none;
                        flex-direction: column;
                        gap: 8px;
                        padding-top: 8px;
                        border-top: 1px solid rgba(255, 255, 255, 0.09);
                    }
                    .fav-add-modal.open {
                        display: flex;
                    }
                    .fav-inputs {
                        display: flex;
                        flex-wrap: wrap;
                        gap: 8px;
                    }
                    .fav-inp {
                        flex: 1;
                        min-width: 140px;
                        padding: 9px 12px;
                        border-radius: 10px;
                        border: 1px solid rgba(255, 255, 255, 0.18);
                        background: #0f1422;
                        color: #ffffff;
                        font-size: 13px;
                        outline: none;
                        user-select: text !important;
                        -webkit-user-select: text !important;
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
                        .span-6 {
                            grid-column: span 2;
                        }
                        .card {
                            flex-direction: column;
                            align-items: flex-start;
                            justify-content: center;
                            padding: 16px 14px;
                            min-height: 112px;
                            gap: 10px;
                        }
                        .card-empty-slot {
                            display: none;
                        }
                        .card-title {
                            font-size: 15px;
                        }
                        .slot-options-grid {
                            grid-template-columns: repeat(2, minmax(0, 1fr));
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
                    <!-- ANA EKRAN ÖZELLEŞTİRME ARAÇ ÇUBUĞU -->
                    <div id="homeCustomizeToolbar" class="customize-toolbar">
                        <div class="customize-toolbar-info">
                            <div class="customize-toolbar-title">🎨 Ana Ekran Özelleştirme Modu</div>
                            <div class="customize-toolbar-sub">Değiştirmek veya boş bırakmak istediğiniz ana butona dokunun.</div>
                        </div>
                        <div class="customize-toolbar-actions">
                            <button id="btnToggleFavBarVisibility" type="button" class="cust-btn cust-btn-fav-on" onclick="toggleFavoritesBarVisibility()">
                                ⭐ Alt Favoriler: Açık
                            </button>
                            <button type="button" class="cust-btn cust-btn-reset" onclick="resetHomeToDefaultLayout()">
                                🔄 Varsayılan Görünüme Dön
                            </button>
                            <button type="button" class="cust-btn cust-btn-done" onclick="toggleHomeCustomizeMode(false)">
                                ✔ Tamam
                            </button>
                        </div>
                    </div>

                    <!-- 6 ANA BUTON IZGARASI (DİNAMİK) -->
                    <div id="homeMainGrid" class="grid"></div>

                    <!-- HIZLI FAVORİLER VE GEMINI SESLİ YAPAY ZEKA ÇUBUĞU -->
                    <div id="favBarWrap" class="fav-bar-wrap">
                        <div id="favPillsRow" class="fav-row"></div>
                        <div id="favAddModal" class="fav-add-modal">
                            <div style="font-size:12px; font-weight:800; color:#80d8ff;">⭐ Ana Ekrana Yeni Favori Kısayolu Ekle</div>
                            <div class="fav-inputs">
                                <input id="favTitleInput" type="text" class="fav-inp" placeholder="Kısayol Adı (Örn: Haberler, Skor)" />
                                <input id="favUrlInput" type="text" class="fav-inp" placeholder="Adres (Örn: ntv.com.tr, mackolik.com)" />
                                <button type="button" class="fav-pill" style="background:#00c853; border-color:#69f0ae;" onclick="saveNewFavorite()">💾 Ekle</button>
                                <button type="button" class="fav-pill" onclick="openFavKeyboard('favUrlInput')">⌨️</button>
                            </div>
                            <div class="fav-row">
                                <span class="fav-pill" style="font-size:11.5px; padding:6px 10px;" onclick="quickAddFav('Hava Durumu', 'https://www.mgm.gov.tr')">🌤️ Hava Durumu</span>
                                <span class="fav-pill" style="font-size:11.5px; padding:6px 10px;" onclick="quickAddFav('Canlı Skor', 'https://www.mackolik.com')">⚽ Canlı Skor</span>
                                <span class="fav-pill" style="font-size:11.5px; padding:6px 10px;" onclick="quickAddFav('Haberler', 'https://www.ntv.com.tr')">📰 Haberler</span>
                                <span class="fav-pill" style="font-size:11.5px; padding:6px 10px;" onclick="quickAddFav('Spotify', 'https://open.spotify.com')">🎧 Spotify</span>
                                <span class="fav-pill" style="font-size:11.5px; padding:6px 10px;" onclick="quickAddFav('WhatsApp', 'https://web.whatsapp.com')">💬 WhatsApp</span>
                            </div>
                        </div>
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

                    <div class="home-version-footer">
                        <span>Sensey's Auto Browser v$verName (Build $verCode)</span>
                        <span class="footer-action-link" onclick="toggleHomeCustomizeMode()">🎨 Ana Ekranı Özelleştir</span>
                        <span id="footerResetDefaultBtn" class="footer-action-link" style="display:none; color:#fca5a5; border-color:rgba(252,165,165,0.35);" onclick="resetHomeToDefaultLayout()">🔄 Varsayılan Görünüm</span>
                    </div>
                </div>

                <!-- YUVA ATAMA / DEĞİŞTİRME SEÇİCİ MODALI -->
                <div id="slotPickerModal" class="slot-picker-backdrop" onclick="onSlotModalBackdropClick(event)">
                    <div class="slot-picker-panel">
                        <div class="slot-picker-header">
                            <div id="slotPickerTitle" class="slot-picker-title">Yuva #1 İçin Buton Seçin</div>
                            <button type="button" class="cust-btn" onclick="closeSlotPicker()">✕ Kapat</button>
                        </div>
                        <div id="slotOptionsGrid" class="slot-options-grid"></div>
                        <div class="slot-custom-box">
                            <div style="font-size:12px; font-weight:800; color:#80d8ff;">🔗 Veya Özel Web Sitesi / Kısayol Ata</div>
                            <div class="fav-inputs">
                                <input id="slotCustomTitleInp" type="text" class="fav-inp" placeholder="Buton Adı (Örn: Spotify, Haberler)" />
                                <input id="slotCustomUrlInp" type="text" class="fav-inp" placeholder="Adres (Örn: open.spotify.com)" />
                                <button type="button" class="cust-btn cust-btn-done" onclick="saveCustomSlotAssignment()">💾 Yuvaya Ata</button>
                                <button type="button" class="cust-btn" onclick="openFavKeyboard('slotCustomUrlInp')">⌨️</button>
                            </div>
                        </div>
                    </div>
                </div>

                <script>
                    var homeFavs = $initialFavsJson;
                    var homeLayout = $initialHomeLayoutJson;
                    var homeCustomizeMode = $initialCustomizeFlag;
                    var activeSlotIndex = 0;
                    var favEditMode = false;
                    var homeBriefingState = 'idle';

                    var SLOT_CATALOG = [
                        { type: 'empty', title: 'Boş Bırak', desc: 'Bu yuvada buton gösterme', icon: '⬜', cls: 'card-customize-empty' },
                        { type: 'music', title: 'Müzik Çalar', desc: 'Telefondaki müzikler & klasörler', icon: '🎶', cls: 'card-music', href: 'senseys://music' },
                        { type: 'apps', title: 'Telefon Uygulamaları', desc: 'Uygulamaları ekranda aç', icon: '📱', cls: 'card-apps', href: 'senseys://apps' },
                        { type: 'weather_brief', title: 'Hava & Gün Özeti', desc: 'Güncel hava ve gün özeti oku', icon: '🌤️', cls: 'card-weather', action: 'weather_briefing' },
                        { type: 'youtube', title: 'YouTube', desc: 'Tam ekran reklamsız video', icon: '▶', cls: 'card-yt', href: '$URL_YOUTUBE' },
                        { type: 'ytmusic', title: 'YouTube Music', desc: 'Kesintisiz müzik keyfi', icon: '🎵', cls: 'card-ytm', href: '$URL_YOUTUBE_MUSIC' },
                        { type: 'assistant', title: 'Sesli Asistan', desc: 'Dokun ve istediğini söyle', icon: '🎙️', cls: 'card-google', href: 'senseys://assistant' },
                        { type: 'livetv', title: 'Canlı TV & IPTV', desc: 'Ulusal • Spor • Haber • M3U', icon: '📺', cls: 'card-tv', href: 'senseys://livetv' },
                        { type: 'radio', title: 'Online Radyo', desc: 'Canlı Türkçe & Dünya radyoları', icon: '📻', cls: 'card-radio', href: 'senseys://radio' },
                        { type: 'senseys', title: 'SENSEYS', desc: 'Web sitem & sosyal medya', icon: '🎧', cls: 'card-senseys', action: 'senseys_socials' },
                        { type: 'gemini', title: 'Gemini Sesli AI', desc: 'Eller serbest yapay zeka', icon: '✨', cls: 'card-gemini', href: 'senseys://gemini' },
                        { type: 'chatgpt', title: 'ChatGPT Sesli AI', desc: 'Sesli yapay zeka sohbeti', icon: '🤖', cls: 'card-chatgpt', href: 'senseys://chatgpt' },
                        { type: 'welcome', title: 'Karşılama Mesajı', desc: 'Akıllı karşılama ayarları', icon: '👋', cls: 'card-welcome', href: 'senseys://welcome' },
                        { type: 'settings', title: 'Ayarlar', desc: 'Android Auto & sistem ayarları', icon: '⚙️', cls: 'card-settings', href: 'senseys://settings' },
                        { type: 'google', title: 'Google Arama', desc: 'Web üzerinde hızlı arama', icon: '🌐', cls: 'card-google', href: 'https://www.google.com' }
                    ];

                    function getCatalogItem(type) {
                        for (var i = 0; i < SLOT_CATALOG.length; i++) {
                            if (SLOT_CATALOG[i].type === type) return SLOT_CATALOG[i];
                        }
                        return null;
                    }

                    function escFavHtml(s) {
                        return String(s || '')
                            .replace(/&/g, '&amp;')
                            .replace(/</g, '&lt;')
                            .replace(/>/g, '&gt;')
                            .replace(/"/g, '&quot;');
                    }

                    function toggleSenseysSocials() {
                        var bar = document.getElementById('senseysSocialBar');
                        if (bar) bar.classList.toggle('active');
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

                    window.triggerHomeWeatherBriefing = function() {
                        if (!window.SenseysWelcomeBridge || typeof window.SenseysWelcomeBridge.toggleLiveBriefingFromHome !== 'function') {
                            return;
                        }
                        var res = window.SenseysWelcomeBridge.toggleLiveBriefingFromHome();
                        if (res === 'STOPPED') {
                            homeBriefingState = 'idle';
                        } else if (res === 'LOADING') {
                            homeBriefingState = 'loading';
                        }
                        updateHomeBriefingPillUi();
                    };

                    window.__onHomeBriefingState = function(st, spokenText) {
                        homeBriefingState = st || 'idle';
                        updateHomeBriefingPillUi();
                    };

                    function updateHomeBriefingPillUi() {
                        var btn = document.getElementById('btnHomeWeatherBriefing');
                        if (btn) {
                            if (homeBriefingState === 'loading') {
                                btn.className = 'fav-pill fav-pill-weather speaking';
                                btn.innerHTML = '<span>⏳</span><span>Güncel Hava Alınıyor...</span>';
                            } else if (homeBriefingState === 'speaking') {
                                btn.className = 'fav-pill fav-pill-weather speaking';
                                btn.innerHTML = '<span>🔊</span><span>Özeti Durdur</span>';
                            } else {
                                btn.className = 'fav-pill fav-pill-weather';
                                btn.innerHTML = '<span>🌤️</span><span>Hava &amp; Gün Özeti</span>';
                            }
                        }
                        var mainCard = document.getElementById('mainWeatherBriefCard');
                        var mainIcon = document.getElementById('mainWeatherBriefIcon');
                        var mainTitle = document.getElementById('mainWeatherBriefTitle');
                        var mainDesc = document.getElementById('mainWeatherBriefDesc');
                        if (mainCard && !homeCustomizeMode) {
                            if (homeBriefingState === 'loading') {
                                mainCard.classList.add('speaking');
                                if (mainIcon) mainIcon.textContent = '⏳';
                                if (mainTitle) mainTitle.textContent = 'Hava Alınıyor...';
                                if (mainDesc) mainDesc.textContent = 'Canlı hava durumu güncelleniyor';
                            } else if (homeBriefingState === 'speaking') {
                                mainCard.classList.add('speaking');
                                if (mainIcon) mainIcon.textContent = '🔊';
                                if (mainTitle) mainTitle.textContent = 'Özeti Durdur';
                                if (mainDesc) mainDesc.textContent = 'Sesli gün özeti okunuyor...';
                            } else {
                                mainCard.classList.remove('speaking');
                                if (mainIcon) mainIcon.textContent = '🌤️';
                                if (mainTitle) mainTitle.textContent = 'Hava & Gün Özeti';
                                if (mainDesc) mainDesc.textContent = 'Güncel hava ve gün özeti oku';
                            }
                        }
                    }

                    function resolveSlotDisplay(slotObj) {
                        if (!slotObj || !slotObj.type || slotObj.type === 'empty') {
                            return { type: 'empty' };
                        }
                        if (slotObj.type === 'custom') {
                            return {
                                type: 'custom',
                                title: slotObj.customTitle || 'Özel Kısayol',
                                desc: slotObj.customDesc || slotObj.customUrl || 'Özel bağlantı',
                                icon: slotObj.customIcon || '⭐',
                                cls: 'card-custom',
                                href: slotObj.customUrl || 'https://www.google.com'
                            };
                        }
                        var cat = getCatalogItem(slotObj.type);
                        if (!cat) return { type: 'empty' };
                        return cat;
                    }

                    function renderHomeLayout() {
                        var grid = document.getElementById('homeMainGrid');
                        var toolbar = document.getElementById('homeCustomizeToolbar');
                        var favWrap = document.getElementById('favBarWrap');
                        var favToggleBtn = document.getElementById('btnToggleFavBarVisibility');
                        var footerResetBtn = document.getElementById('footerResetDefaultBtn');
                        if (!grid) return;

                        var slots = (homeLayout && homeLayout.slots && homeLayout.slots.length === 6)
                            ? homeLayout.slots
                            : [
                                { type: 'youtube' },
                                { type: 'ytmusic' },
                                { type: 'assistant' },
                                { type: 'livetv' },
                                { type: 'radio' },
                                { type: 'senseys' }
                            ];

                        var showFavs = !(homeLayout && homeLayout.showFavoritesBar === false);
                        var isDefault = !!(homeLayout && homeLayout.isDefault);

                        if (toolbar) {
                            toolbar.classList.toggle('open', !!homeCustomizeMode);
                        }
                        if (favWrap) {
                            favWrap.style.display = showFavs ? 'flex' : 'none';
                        }
                        if (favToggleBtn) {
                            if (showFavs) {
                                favToggleBtn.className = 'cust-btn cust-btn-fav-on';
                                favToggleBtn.innerHTML = '⭐ Alt Favoriler: Açık (Gizle)';
                            } else {
                                favToggleBtn.className = 'cust-btn cust-btn-fav-off';
                                favToggleBtn.innerHTML = '🙈 Alt Favoriler: Gizli (Göster)';
                            }
                        }
                        if (footerResetBtn) {
                            footerResetBtn.style.display = (!isDefault && !homeCustomizeMode) ? 'inline-flex' : 'none';
                        }

                        var hasSenseysSlot = false;
                        for (var sIdx = 0; sIdx < 6; sIdx++) {
                            if (slots[sIdx] && slots[sIdx].type === 'senseys') {
                                hasSenseysSlot = true;
                            }
                        }
                        if (!hasSenseysSlot) {
                            var sBar = document.getElementById('senseysSocialBar');
                            if (sBar) sBar.classList.remove('active');
                        }

                        var topRowEmpty = (!slots[0] || slots[0].type === 'empty') &&
                            (!slots[1] || slots[1].type === 'empty') &&
                            (!slots[2] || slots[2].type === 'empty');
                        var botRowEmpty = (!slots[3] || slots[3].type === 'empty') &&
                            (!slots[4] || slots[4].type === 'empty') &&
                            (!slots[5] || slots[5].type === 'empty');
                        var allEmpty = topRowEmpty && botRowEmpty;

                        if (!homeCustomizeMode && allEmpty) {
                            grid.innerHTML =
                                '<div class="card span-6 card-customize-empty" onclick="toggleHomeCustomizeMode(true)" style="min-height:90px;">' +
                                '<div class="card-info" style="align-items:center; text-align:center;">' +
                                '<div class="card-title" style="color:#cbd5e1;">Ana butonlar boş bırakıldı</div>' +
                                '<div class="card-desc">Buton atamak veya varsayılan görünüme dönmek için dokunun (🎨 Özelleştir)</div>' +
                                '</div></div>';
                            return;
                        }

                        var assistantIdAssigned = false;
                        var weatherIdAssigned = false;
                        var html = '';

                        for (var i = 0; i < 6; i++) {
                            if (!homeCustomizeMode) {
                                if (topRowEmpty && i < 3) continue;
                                if (botRowEmpty && i >= 3) continue;
                            }
                            var info = resolveSlotDisplay(slots[i]);
                            if (homeCustomizeMode) {
                                if (info.type === 'empty') {
                                    html += '<div class="card span-2 card-customize-empty" onclick="openSlotPicker(' + i + ')">' +
                                        '<div class="card-icon" style="background:rgba(148,163,184,0.14);">➕</div>' +
                                        '<div class="card-info">' +
                                        '<div class="card-title" style="color:#e2e8f0;">Yuva #' + (i + 1) + ' (Boş)</div>' +
                                        '<div class="card-desc">Buton atamak için dokunun</div>' +
                                        '</div>' +
                                        '</div>';
                                } else {
                                    html += '<div class="card span-2 ' + escFavHtml(info.cls) + ' card-customize-editable" onclick="openSlotPicker(' + i + ')">' +
                                        '<span class="slot-edit-badge">✏️ Değiştir</span>' +
                                        '<span class="slot-clear-badge" onclick="clearSlotDirect(event, ' + i + ')">⬜ Boş</span>' +
                                        '<div class="card-icon">' + escFavHtml(info.icon) + '</div>' +
                                        '<div class="card-info">' +
                                        '<div class="card-title">' + escFavHtml(info.title) + '</div>' +
                                        '<div class="card-desc">' + escFavHtml(info.desc) + '</div>' +
                                        '</div>' +
                                        '</div>';
                                }
                            } else {
                                if (info.type === 'empty') {
                                    html += '<div class="card span-2 card-empty-slot"></div>';
                                } else if (info.type === 'assistant' && !assistantIdAssigned) {
                                    assistantIdAssigned = true;
                                    html += '<a id="assistantCard" class="card span-2 ' + escFavHtml(info.cls) + '" href="senseys://assistant">' +
                                        '<div id="assistantCardIcon" class="card-icon">' + escFavHtml(info.icon) + '</div>' +
                                        '<div class="card-info">' +
                                        '<div id="assistantCardTitle" class="card-title">' + escFavHtml(info.title) + '</div>' +
                                        '<div id="assistantCardDesc" class="card-desc">' + escFavHtml(info.desc) + '</div>' +
                                        '</div></a>';
                                } else if (info.action === 'weather_briefing') {
                                    var wCardId = !weatherIdAssigned ? ' id="mainWeatherBriefCard"' : '';
                                    var wIconId = !weatherIdAssigned ? ' id="mainWeatherBriefIcon"' : '';
                                    var wTitleId = !weatherIdAssigned ? ' id="mainWeatherBriefTitle"' : '';
                                    var wDescId = !weatherIdAssigned ? ' id="mainWeatherBriefDesc"' : '';
                                    weatherIdAssigned = true;
                                    html += '<a' + wCardId + ' class="card span-2 ' + escFavHtml(info.cls) + '" href="javascript:void(0)" onclick="triggerHomeWeatherBriefing()">' +
                                        '<div' + wIconId + ' class="card-icon">' + escFavHtml(info.icon) + '</div>' +
                                        '<div class="card-info">' +
                                        '<div' + wTitleId + ' class="card-title">' + escFavHtml(info.title) + '</div>' +
                                        '<div' + wDescId + ' class="card-desc">' + escFavHtml(info.desc) + '</div>' +
                                        '</div></a>';
                                } else if (info.action === 'senseys_socials') {
                                    html += '<a class="card span-2 ' + escFavHtml(info.cls) + '" href="javascript:void(0)" onclick="toggleSenseysSocials()">' +
                                        '<div class="card-icon">' + escFavHtml(info.icon) + '</div>' +
                                        '<div class="card-info">' +
                                        '<div class="card-title">' + escFavHtml(info.title) + '</div>' +
                                        '<div class="card-desc">' + escFavHtml(info.desc) + '</div>' +
                                        '</div></a>';
                                } else {
                                    html += '<a class="card span-2 ' + escFavHtml(info.cls) + '" href="' + escFavHtml(info.href) + '">' +
                                        '<div class="card-icon">' + escFavHtml(info.icon) + '</div>' +
                                        '<div class="card-info">' +
                                        '<div class="card-title">' + escFavHtml(info.title) + '</div>' +
                                        '<div class="card-desc">' + escFavHtml(info.desc) + '</div>' +
                                        '</div></a>';
                                }
                            }
                        }

                        grid.innerHTML = html;
                        updateHomeBriefingPillUi();
                    }

                    window.toggleHomeCustomizeMode = function(forceState) {
                        if (typeof forceState === 'boolean') {
                            homeCustomizeMode = forceState;
                        } else {
                            homeCustomizeMode = !homeCustomizeMode;
                        }
                        if (!homeCustomizeMode) {
                            closeSlotPicker();
                        }
                        renderHomeLayout();
                        renderHomeFavorites();
                    };

                    function toggleFavoritesBarVisibility() {
                        var curVisible = !(homeLayout && homeLayout.showFavoritesBar === false);
                        var nextVisible = !curVisible;
                        if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.setFavoritesBarVisible === 'function') {
                            homeLayout = JSON.parse(window.SenseysGeminiBridge.setFavoritesBarVisible(nextVisible));
                        } else {
                            homeLayout.showFavoritesBar = nextVisible;
                        }
                        renderHomeLayout();
                    }

                    window.resetHomeToDefaultLayout = function() {
                        if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.resetHomeLayoutToDefault === 'function') {
                            homeLayout = JSON.parse(window.SenseysGeminiBridge.resetHomeLayoutToDefault());
                        }
                        closeSlotPicker();
                        homeCustomizeMode = false;
                        renderHomeLayout();
                        renderHomeFavorites();
                    };

                    function clearSlotDirect(ev, slotIdx) {
                        if (ev && ev.stopPropagation) ev.stopPropagation();
                        assignPresetToSlot(slotIdx, 'empty');
                    }

                    function openSlotPicker(slotIdx) {
                        activeSlotIndex = slotIdx;
                        var modal = document.getElementById('slotPickerModal');
                        var titleEl = document.getElementById('slotPickerTitle');
                        var gridEl = document.getElementById('slotOptionsGrid');
                        if (!modal || !gridEl) return;

                        var curSlot = (homeLayout && homeLayout.slots && homeLayout.slots[slotIdx]) ? homeLayout.slots[slotIdx] : { type: 'empty' };
                        if (titleEl) {
                            titleEl.textContent = 'Yuva #' + (slotIdx + 1) + ' İçin Buton Seçin';
                        }

                        var optHtml = '';
                        for (var i = 0; i < SLOT_CATALOG.length; i++) {
                            var item = SLOT_CATALOG[i];
                            var isSel = (curSlot.type === item.type);
                            var extraCls = (item.type === 'empty' ? ' slot-opt-empty' : '') + (isSel ? ' selected' : '');
                            optHtml += '<div class="slot-opt-item' + extraCls + '" onclick="assignPresetToSlot(' + slotIdx + ', \'' + item.type + '\')">' +
                                '<div class="slot-opt-icon">' + escFavHtml(item.icon) + '</div>' +
                                '<div class="slot-opt-texts">' +
                                '<div class="slot-opt-name">' + escFavHtml(item.title) + (isSel ? ' ✓' : '') + '</div>' +
                                '<div class="slot-opt-desc">' + escFavHtml(item.desc) + '</div>' +
                                '</div></div>';
                        }
                        gridEl.innerHTML = optHtml;

                        var tInp = document.getElementById('slotCustomTitleInp');
                        var uInp = document.getElementById('slotCustomUrlInp');
                        if (tInp) tInp.value = (curSlot.type === 'custom' ? (curSlot.customTitle || '') : '');
                        if (uInp) uInp.value = (curSlot.type === 'custom' ? (curSlot.customUrl || '') : '');

                        modal.classList.add('open');
                    }

                    function closeSlotPicker() {
                        var modal = document.getElementById('slotPickerModal');
                        if (modal) modal.classList.remove('open');
                    }

                    function onSlotModalBackdropClick(ev) {
                        if (ev && ev.target && ev.target.id === 'slotPickerModal') {
                            closeSlotPicker();
                        }
                    }

                    function assignPresetToSlot(slotIdx, presetType) {
                        if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.updateHomeSlot === 'function') {
                            homeLayout = JSON.parse(window.SenseysGeminiBridge.updateHomeSlot(slotIdx, presetType, '', '', ''));
                        }
                        closeSlotPicker();
                        renderHomeLayout();
                    }

                    function saveCustomSlotAssignment() {
                        var t = (document.getElementById('slotCustomTitleInp').value || '').trim();
                        var u = (document.getElementById('slotCustomUrlInp').value || '').trim();
                        if (!u) return;
                        if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.updateHomeSlot === 'function') {
                            homeLayout = JSON.parse(window.SenseysGeminiBridge.updateHomeSlot(activeSlotIndex, 'custom', t, '', u));
                        }
                        closeSlotPicker();
                        renderHomeLayout();
                    }

                    function renderHomeFavorites() {
                        var row = document.getElementById('favPillsRow');
                        if (!row) return;
                        var html =
                            '<span id="btnHomeWeatherBriefing" class="fav-pill fav-pill-weather" onclick="triggerHomeWeatherBriefing()">' +
                            '<span>🌤️</span><span>Hava &amp; Gün Özeti</span>' +
                            '</span>' +
                            '<a class="fav-pill fav-pill-music" href="senseys://music">' +
                            '<span>🎵</span><span>Müzik Çalar</span>' +
                            '</a>' +
                            '<a class="fav-pill fav-pill-apps" href="senseys://apps">' +
                            '<span>📱</span><span>Telefon Uygulamaları</span>' +
                            '</a>' +
                            '<a class="fav-pill fav-pill-gemini" href="senseys://gemini">' +
                            '<span>✨</span><span>Gemini Sesli AI</span>' +
                            '</a>' +
                            '<a class="fav-pill fav-pill-chatgpt" href="senseys://chatgpt">' +
                            '<span>🤖</span><span>ChatGPT Sesli AI</span>' +
                            '</a>';

                        for (var i = 0; i < homeFavs.length; i++) {
                            var f = homeFavs[i];
                            if (favEditMode) {
                                html += '<span class="fav-pill" onclick="deleteFavById(\'' + escFavHtml(f.id) + '\')">' +
                                    '<span>' + escFavHtml(f.icon || '⭐') + '</span>' +
                                    '<span>' + escFavHtml(f.title) + '</span>' +
                                    '<span class="fav-del-x">✕</span>' +
                                    '</span>';
                            } else {
                                html += '<a class="fav-pill" href="' + escFavHtml(f.url) + '">' +
                                    '<span>' + escFavHtml(f.icon || '⭐') + '</span>' +
                                    '<span>' + escFavHtml(f.title) + '</span>' +
                                    '</a>';
                            }
                        }

                        html += '<span class="fav-pill fav-pill-add" onclick="openAddFavoriteModal()">➕ Favori Ekle</span>';
                        if (homeFavs.length > 0) {
                            html += '<span class="fav-pill" style="font-size:11.5px; padding:8px 11px; opacity:0.85;" onclick="toggleFavEditMode()">' +
                                (favEditMode ? '✔ Bitti' : '✏️') + '</span>';
                        }
                        html += '<span class="fav-pill" style="font-size:11.5px; padding:8px 11px; border-color:rgba(128,216,255,0.4); color:#80d8ff;" onclick="toggleHomeCustomizeMode()">🎨 Özelleştir</span>';
                        row.innerHTML = html;
                        updateHomeBriefingPillUi();
                    }

                    window.openAddFavoriteModal = function() {
                        var modal = document.getElementById('favAddModal');
                        if (!modal) return;
                        modal.classList.toggle('open');
                        if (modal.classList.contains('open')) {
                            var inp = document.getElementById('favTitleInput');
                            try { inp.focus(); } catch (e) {}
                            window.__senseysLastInput = inp;
                        }
                    };

                    function toggleFavEditMode() {
                        favEditMode = !favEditMode;
                        renderHomeFavorites();
                    }

                    function saveNewFavorite() {
                        var t = (document.getElementById('favTitleInput').value || '').trim();
                        var u = (document.getElementById('favUrlInput').value || '').trim();
                        if (!u) return;
                        if (window.SenseysGeminiBridge) {
                            homeFavs = JSON.parse(window.SenseysGeminiBridge.addFavorite(t, u));
                        }
                        document.getElementById('favTitleInput').value = '';
                        document.getElementById('favUrlInput').value = '';
                        document.getElementById('favAddModal').classList.remove('open');
                        renderHomeFavorites();
                    }

                    function quickAddFav(title, url) {
                        if (window.SenseysGeminiBridge) {
                            homeFavs = JSON.parse(window.SenseysGeminiBridge.addFavorite(title, url));
                        }
                        document.getElementById('favAddModal').classList.remove('open');
                        renderHomeFavorites();
                    }

                    function deleteFavById(id) {
                        if (window.SenseysGeminiBridge) {
                            homeFavs = JSON.parse(window.SenseysGeminiBridge.removeFavorite(id));
                        }
                        if (homeFavs.length === 0) favEditMode = false;
                        renderHomeFavorites();
                    }

                    function openFavKeyboard(fallbackInputId) {
                        var active = document.activeElement;
                        var allowedIds = ['favTitleInput', 'favUrlInput', 'slotCustomTitleInp', 'slotCustomUrlInp'];
                        if (!active || allowedIds.indexOf(active.id) === -1) {
                            var inp = document.getElementById(fallbackInputId || 'favUrlInput');
                            if (inp) {
                                try { inp.focus(); } catch (e) {}
                                window.__senseysLastInput = inp;
                            }
                        }
                        if (window.SenseysGeminiBridge) {
                            window.SenseysGeminiBridge.openInAppKeyboard();
                        }
                    }

                    (function initHomeFavs() {
                        try {
                            if (window.SenseysGeminiBridge) {
                                if (typeof window.SenseysGeminiBridge.getFavoritesJson === 'function') {
                                    homeFavs = JSON.parse(window.SenseysGeminiBridge.getFavoritesJson());
                                }
                                if (typeof window.SenseysGeminiBridge.getHomeLayoutJson === 'function') {
                                    homeLayout = JSON.parse(window.SenseysGeminiBridge.getHomeLayoutJson());
                                }
                            }
                        } catch (e) {}
                        renderHomeLayout();
                        renderHomeFavorites();
                    })();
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

        val initialEqJson = JSONObject().apply {
            put("enabled", SoundEqualizerManager.isEnabled(ctx))
            put("presetId", SoundEqualizerManager.getCurrentPresetId(ctx))
            val bArr = org.json.JSONArray()
            for (b in SoundEqualizerManager.getBandsDb(ctx)) bArr.put(b)
            put("bands", bArr)
        }.toString().replace("</", "<\\/")

        val savedVideoPref = ctx.getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
            .getString("video_pref_selected_ui", null) ?: getVideoFitMode()
        val initialVideoFitQuoted = JSONObject.quote(savedVideoPref)
        val initialHomeLayoutJson = HomeFavoritesManager.buildHomeLayoutJson(ctx).replace("</", "<\\/")

        return """
            <!DOCTYPE html>
            <html lang="tr">
            <head>
                <meta charset="UTF-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                <title>Tüm Ayarlar &amp; Kontrol Merkezi</title>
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
                    html, body {
                        width: 100%;
                        min-height: 100%;
                        overflow-x: hidden;
                        overflow-y: auto;
                        -webkit-overflow-scrolling: touch;
                        background: radial-gradient(circle at top, #172133 0%, #0d1017 80%);
                        color: #f1f5f9;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                    }
                    body {
                        padding: 12px 14px 42px 14px;
                        display: flex;
                        justify-content: center;
                    }
                    .wrap {
                        width: 100%;
                        max-width: 1020px;
                        display: flex;
                        flex-direction: column;
                        gap: 16px;
                    }
                    .top-bar {
                        position: sticky;
                        top: 8px;
                        z-index: 200;
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 12px;
                        flex-wrap: wrap;
                        background: rgba(15, 23, 42, 0.94);
                        backdrop-filter: blur(8px);
                        -webkit-backdrop-filter: blur(8px);
                        border: 1px solid rgba(0, 229, 255, 0.32);
                        border-radius: 16px;
                        padding: 11px 14px;
                        box-shadow: 0 10px 26px rgba(0, 0, 0, 0.55);
                    }
                    .top-left-group {
                        display: flex;
                        align-items: center;
                        gap: 12px;
                        min-width: 0;
                        flex: 1;
                    }
                    .home-back-btn {
                        display: inline-flex;
                        align-items: center;
                        gap: 6px;
                        padding: 10px 14px;
                        border-radius: 12px;
                        background: linear-gradient(135deg, #2563eb 0%, #1d4ed8 100%);
                        border: 1px solid rgba(147, 197, 253, 0.55);
                        color: #ffffff;
                        font-size: 13.5px;
                        font-weight: 800;
                        text-decoration: none;
                        white-space: nowrap;
                        flex-shrink: 0;
                    }
                    .home-back-btn:active {
                        transform: scale(0.96);
                    }
                    .top-title {
                        font-size: 17.5px;
                        font-weight: 900;
                        color: #ffffff;
                    }
                    .top-sub {
                        font-size: 11.5px;
                        color: #94a3b8;
                        margin-top: 2px;
                    }
                    .eq-presets-grid {
                        display: grid;
                        grid-template-columns: repeat(6, minmax(0, 1fr));
                        gap: 8px;
                    }
                    .eq-preset-btn {
                        padding: 11px 8px;
                        border-radius: 12px;
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        background: rgba(255, 255, 255, 0.06);
                        color: #f8fafc;
                        font-size: 12.5px;
                        font-weight: 800;
                        cursor: pointer;
                        text-align: center;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .eq-preset-btn:active {
                        transform: scale(0.96);
                    }
                    .eq-preset-btn.active {
                        background: linear-gradient(135deg, #00897b 0%, #00695c 100%);
                        border-color: #64ffda;
                        color: #ffffff;
                    }
                    .eq-preset-btn.active-bass {
                        background: linear-gradient(135deg, #ff6d00 0%, #d84315 100%);
                        border-color: #ffd180;
                        color: #ffffff;
                    }
                    .eq-band-row {
                        display: flex;
                        align-items: center;
                        gap: 12px;
                        padding: 8px 12px;
                        border-radius: 12px;
                        background: rgba(255, 255, 255, 0.04);
                    }
                    .eq-band-label {
                        width: 86px;
                        font-size: 12.5px;
                        font-weight: 800;
                        color: #cbd5e1;
                        flex-shrink: 0;
                    }
                    .eq-band-slider {
                        flex: 1;
                        min-width: 0;
                        height: 8px;
                        accent-color: #00e5ff;
                        cursor: pointer;
                    }
                    .eq-band-val {
                        width: 56px;
                        text-align: right;
                        font-size: 12.5px;
                        font-weight: 900;
                        color: #ffd54f;
                        font-variant-numeric: tabular-nums;
                        flex-shrink: 0;
                    }
                    .video-modes-grid {
                        display: grid;
                        grid-template-columns: repeat(4, minmax(0, 1fr));
                        gap: 9px;
                    }
                    .vid-mode-btn {
                        padding: 13px 10px;
                        border-radius: 13px;
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        background: rgba(255, 255, 255, 0.06);
                        color: #f8fafc;
                        font-size: 13px;
                        font-weight: 800;
                        cursor: pointer;
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        gap: 4px;
                        text-align: center;
                    }
                    .vid-mode-btn.active {
                        background: linear-gradient(135deg, #00897b 0%, #004d40 100%);
                        border-color: #64ffda;
                    }
                    .quick-modules-grid {
                        display: grid;
                        grid-template-columns: repeat(4, minmax(0, 1fr));
                        gap: 9px;
                    }
                    .quick-mod-link {
                        padding: 12px 11px;
                        border-radius: 13px;
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        background: rgba(255, 255, 255, 0.06);
                        color: #ffffff;
                        font-size: 13px;
                        font-weight: 800;
                        text-decoration: none;
                        display: flex;
                        align-items: center;
                        gap: 8px;
                        min-width: 0;
                    }
                    .quick-mod-link span {
                        overflow: hidden;
                        text-overflow: ellipsis;
                        white-space: nowrap;
                    }
                    .quick-mod-link:active {
                        transform: scale(0.97);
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
                        .eq-presets-grid {
                            grid-template-columns: repeat(3, minmax(0, 1fr));
                        }
                        .video-modes-grid {
                            grid-template-columns: repeat(2, minmax(0, 1fr));
                        }
                        .quick-modules-grid {
                            grid-template-columns: repeat(2, minmax(0, 1fr));
                        }
                    }
                </style>
            </head>
            <body>
                <div class="wrap">
                    <div class="top-bar">
                        <div class="top-left-group">
                            <a class="home-back-btn" href="senseys://home">🏠 Ana Ekran</a>
                            <div>
                                <div class="top-title">⚙️ Tüm Ayarlar &amp; Kontrol Merkezi</div>
                                <div class="top-sub">Ekolayzer • Video Ekran Oranı • Ana Ekran Görünümü • Karşılama • Android Auto</div>
                            </div>
                        </div>
                        $visibilityBadge
                    </div>

                    <!-- SANDVİÇ MENÜ 1: 5-BANT SES EKOLAYZER & SÜPER BASS -->
                    <div class="section" style="border-color: rgba(255, 145, 0, 0.4); background: linear-gradient(135deg, rgba(62, 30, 18, 0.42) 0%, rgba(21, 27, 40, 0.94) 100%);">
                        <div class="section-header">
                            <div>
                                <div class="section-title" style="color: #ffd180;">🎛️ Ses Ekolayzer &amp; Süper Bass</div>
                                <div id="fsEqSubtitle" class="section-desc" style="margin-top:3px;">Aktif şablon ve 5 bant donanım ses filtresi</div>
                            </div>
                            <button id="fsEqToggleBtn" type="button" class="btn" style="padding:9px 16px; min-width:110px;" onclick="fsToggleEq()">
                                KAPALI ○
                            </button>
                        </div>

                        <div class="eq-presets-grid">
                            <button id="fsEqPreset_super_bass" type="button" class="eq-preset-btn" onclick="fsSelectEqPreset('super_bass')">🔥 Süper Bass</button>
                            <button id="fsEqPreset_pop" type="button" class="eq-preset-btn" onclick="fsSelectEqPreset('pop')">🎵 Pop</button>
                            <button id="fsEqPreset_rock" type="button" class="eq-preset-btn" onclick="fsSelectEqPreset('rock')">🎸 Rock</button>
                            <button id="fsEqPreset_vocal" type="button" class="eq-preset-btn" onclick="fsSelectEqPreset('vocal')">🎙️ Vokal</button>
                            <button id="fsEqPreset_cinema" type="button" class="eq-preset-btn" onclick="fsSelectEqPreset('cinema')">🎬 Sinema</button>
                            <button id="fsEqPreset_flat" type="button" class="eq-preset-btn" onclick="fsSelectEqPreset('flat')">⚖️ Düz</button>
                        </div>

                        <div style="display:flex; flex-direction:column; gap:7px;">
                            <div class="eq-band-row">
                                <span class="eq-band-label">Bas 60Hz</span>
                                <input id="fsEqBand_0" type="range" class="eq-band-slider" min="-10" max="10" step="1" value="10" oninput="fsOnBandInput(0, this.value)" />
                                <span id="fsEqVal_0" class="eq-band-val">+10 dB</span>
                            </div>
                            <div class="eq-band-row">
                                <span class="eq-band-label">Alt 230Hz</span>
                                <input id="fsEqBand_1" type="range" class="eq-band-slider" min="-10" max="10" step="1" value="7" oninput="fsOnBandInput(1, this.value)" />
                                <span id="fsEqVal_1" class="eq-band-val">+7 dB</span>
                            </div>
                            <div class="eq-band-row">
                                <span class="eq-band-label">Orta 910Hz</span>
                                <input id="fsEqBand_2" type="range" class="eq-band-slider" min="-10" max="10" step="1" value="0" oninput="fsOnBandInput(2, this.value)" />
                                <span id="fsEqVal_2" class="eq-band-val">0 dB</span>
                            </div>
                            <div class="eq-band-row">
                                <span class="eq-band-label">Üst 3.6kHz</span>
                                <input id="fsEqBand_3" type="range" class="eq-band-slider" min="-10" max="10" step="1" value="2" oninput="fsOnBandInput(3, this.value)" />
                                <span id="fsEqVal_3" class="eq-band-val">+2 dB</span>
                            </div>
                            <div class="eq-band-row">
                                <span class="eq-band-label">Tiz 14kHz</span>
                                <input id="fsEqBand_4" type="range" class="eq-band-slider" min="-10" max="10" step="1" value="4" oninput="fsOnBandInput(4, this.value)" />
                                <span id="fsEqVal_4" class="eq-band-val">+4 dB</span>
                            </div>
                        </div>
                    </div>

                    <!-- SANDVİÇ MENÜ 2: VİDEO EKRAN BOYUTU & ORAN SEÇENEKLERİ -->
                    <div class="section">
                        <div class="section-header">
                            <div class="section-title">📺 Video Ekran Boyutu &amp; Oran Seçenekleri</div>
                            <span id="fsVideoModeBadge" class="badge badge-ok">📐 Ekrana Sığdır</span>
                        </div>
                        <div class="section-desc">
                            YouTube ve Canlı TV videolarında tam ekran izlerken kullanılacak varsayılan görüntüleme oranını seçin:
                        </div>
                        <div class="video-modes-grid">
                            <button id="fsVid_standard" type="button" class="vid-mode-btn" onclick="fsSelectVideoMode('standard')">
                                <span>▢ Standart</span>
                                <span style="font-size:10.5px; color:#94a3b8; font-weight:600;">Normal Pencere</span>
                            </button>
                            <button id="fsVid_contain" type="button" class="vid-mode-btn" onclick="fsSelectVideoMode('contain')">
                                <span>📐 Ekrana Sığdır</span>
                                <span style="font-size:10.5px; color:#94a3b8; font-weight:600;">Orijinal Oran</span>
                            </button>
                            <button id="fsVid_fill" type="button" class="vid-mode-btn" onclick="fsSelectVideoMode('fill')">
                                <span>↔ Tam Doldur</span>
                                <span style="font-size:10.5px; color:#94a3b8; font-weight:600;">Ekranı Kapla</span>
                            </button>
                            <button id="fsVid_cover" type="button" class="vid-mode-btn" onclick="fsSelectVideoMode('cover')">
                                <span>🔍 Yakınlaştır</span>
                                <span style="font-size:10.5px; color:#94a3b8; font-weight:600;">Kenarları Doldur</span>
                            </button>
                        </div>
                    </div>

                    <!-- SANDVİÇ MENÜ 3: ANA EKRAN ÖZELLEŞTİRME & GÖRÜNÜM -->
                    <div class="section">
                        <div class="section-header">
                            <div class="section-title">🎨 Ana Ekran Görünümü &amp; Özelleştirme</div>
                        </div>
                        <div class="setting-item" style="cursor:pointer;" onclick="fsToggleHomeFavoritesBar()">
                            <div class="setting-text">
                                <div class="setting-name">⭐ Ana Ekranda Alt Favoriler Alanını Göster</div>
                                <div class="setting-sub">Kapatıldığında ana ekrandaki alt favoriler ve hızlı kısayol şeridi tamamen gizlenir.</div>
                            </div>
                            <span id="fsFavBarSwitch" class="switch on"><span class="knob"></span></span>
                        </div>
                        <div class="btn-grid">
                            <a class="btn" style="background:linear-gradient(135deg, #1e40af 0%, #1e3a8a 100%); border-color:rgba(147,197,253,0.5);" href="senseys://home-customize">
                                🎨 Ana Butonları Değiştir / Boş Bırak
                            </a>
                            <button type="button" class="btn" style="background:rgba(239,68,68,0.18); border-color:rgba(252,165,165,0.45); color:#fecaca;" onclick="fsResetHomeDefault()">
                                🔄 Varsayılan Ana Ekran Görünümüne Dön
                            </button>
                        </div>
                    </div>

                    <!-- SANDVİÇ MENÜ 4: TÜM HIZLI MENÜ MODÜLLERİ -->
                    <div class="section">
                        <div class="section-header">
                            <div class="section-title">🧭 Hızlı Menü &amp; Tüm Modüller</div>
                        </div>
                        <div class="quick-modules-grid">
                            <a class="quick-mod-link" style="background:rgba(183,28,28,0.35); border-color:rgba(248,113,113,0.4);" href="$URL_YOUTUBE"><span>▶ YouTube</span></a>
                            <a class="quick-mod-link" style="background:rgba(173,20,87,0.35); border-color:rgba(244,114,182,0.4);" href="$URL_YOUTUBE_MUSIC"><span>🎵 YouTube Music</span></a>
                            <a class="quick-mod-link" style="background:rgba(21,101,192,0.35); border-color:rgba(147,197,253,0.4);" href="senseys://assistant"><span>🎙️ Sesli Asistan</span></a>
                            <a class="quick-mod-link" style="background:rgba(124,58,237,0.35); border-color:rgba(196,181,253,0.4);" href="senseys://music"><span>🎶 Müzik Çalar</span></a>
                            <a class="quick-mod-link" style="background:rgba(30,64,175,0.35); border-color:rgba(147,197,253,0.4);" href="senseys://apps"><span>📱 Telefon Uygulamaları</span></a>
                            <a class="quick-mod-link" style="background:rgba(0,105,92,0.35); border-color:rgba(94,234,212,0.4);" href="senseys://livetv"><span>📺 Canlı TV &amp; IPTV</span></a>
                            <a class="quick-mod-link" style="background:rgba(230,81,0,0.35); border-color:rgba(253,186,116,0.4);" href="senseys://radio"><span>📻 Online Radyo</span></a>
                            <a class="quick-mod-link" style="background:rgba(69,39,160,0.35); border-color:rgba(196,181,253,0.4);" href="senseys://gemini"><span>✨ Gemini Sesli AI</span></a>
                            <a class="quick-mod-link" style="background:rgba(14,124,97,0.35); border-color:rgba(110,231,183,0.4);" href="senseys://chatgpt"><span>🤖 ChatGPT Sesli AI</span></a>
                            <a class="quick-mod-link" style="background:rgba(106,27,154,0.35); border-color:rgba(216,180,254,0.4);" href="senseys://welcome"><span>👋 Karşılama Ayarları</span></a>
                            <a class="quick-mod-link" href="https://www.google.com"><span>🌐 Google Arama</span></a>
                            <a class="quick-mod-link" style="background:rgba(37,99,235,0.28); border-color:rgba(147,197,253,0.45);" href="senseys://home"><span>🏠 Ana Ekrana Dön</span></a>
                        </div>
                    </div>

                    <!-- HIZLI KISAYOL: SESLİ KARŞILAMA MESAJI MENÜSÜ -->
                    <div class="section" style="border-color: rgba(186, 104, 200, 0.45); background: linear-gradient(135deg, rgba(74, 20, 140, 0.36) 0%, rgba(21, 27, 40, 0.92) 100%);">
                        <div class="section-header">
                            <div class="section-title" style="color: #e1bee7;">👋 Arabaya Biniş Sesli Karşılama &amp; Hava Durumu</div>
                            <span class="badge ${if (WelcomeVoiceManager.isEnabled(ctx)) "badge-ok" else "badge-warn"}">
                                ${if (WelcomeVoiceManager.isEnabled(ctx)) "🔊 AKTİF" else "🔇 KAPALI"}
                            </span>
                        </div>

                        <a class="setting-item" href="senseys://aa-action?cmd=toggle-welcome-voice">
                            <div class="setting-text">
                                <div class="setting-name">👋 Arabaya Binişte Sesli Karşılama Mesajı</div>
                                <div class="setting-sub">Arabaya bindiğinizde araç hoparlöründen sesli karşılama mesajını tek tıkla açar veya kapatır.</div>
                            </div>
                            ${toggleChip(WelcomeVoiceManager.isEnabled(ctx))}
                        </a>

                        <a class="setting-item" href="senseys://aa-action?cmd=toggle-welcome-weather">
                            <div class="setting-text">
                                <div class="setting-name">🌤️ Hava Durumu, Yağış Uyarısı ve Gün Özeti Mesajı</div>
                                <div class="setting-sub">Karşılama cümlesinden sonra okunan sıcaklık, yağış ihtimali ve gün özeti bilgisini tek tıkla açar veya kapatır.</div>
                            </div>
                            ${toggleChip(WelcomeVoiceManager.isWeatherMasterEnabled(ctx))}
                        </a>

                        ${run {
                            val wSum = SmartWeatherHelper.getWeatherStatusSummary(ctx)
                            val modeText = if (wSum.locationMode == SmartWeatherHelper.LOC_MODE_MANUAL) {
                                "Sabit İl / İlçe"
                            } else if (wSum.hasLocationPermission) {
                                "Otomatik GPS Konumu"
                            } else {
                                "Otomatik GPS (İzin Bekleniyor)"
                            }
                            val tempSub = if (wSum.hasData && wSum.currentTempC != null) {
                                " • Şu an ${wSum.currentTempC}°C${wSum.currentDesc?.let { ", $it" } ?: ""}"
                            } else {
                                ""
                            }
                            """
                            <a class="setting-item" href="senseys://aa-action?cmd=open-welcome-city">
                                <div class="setting-text">
                                    <div class="setting-name">📍 Seçili İl / İlçe: <span style="color:#80d8ff;">${escapeHtmlText(wSum.locationLabel)}</span></div>
                                    <div class="setting-sub">${escapeHtmlText(modeText + tempSub)} — Değiştirmek için dokunun.</div>
                                </div>
                                <span class="chip chip-ok" style="background:rgba(0,229,255,0.16); border-color:rgba(128,216,255,0.5); color:#80d8ff;">🏙️ Değiştir</span>
                            </a>
                            """.trimIndent()
                        }}

                        <div class="section-desc" style="color: #e2e8f0;">
                            🎙️ Şu anki karşılama önizlemesi:<br/>
                            <strong id="settingsWelcomePreview" style="display:block; margin-top:6px; padding:11px 13px; border-radius:12px; background:rgba(10,14,23,0.72); border:1px solid rgba(0,229,255,0.28); color:#f8fafc; font-size:14px; line-height:1.45;">"${escapeHtmlText(SmartWeatherHelper.composeGreetingSpeech(ctx, forPreview = true))}"</strong>
                        </div>

                        <!-- AYARLAR MENÜSÜNDEN DOĞRUDAN KARŞILAMA METNİ DÜZENLEME PANELİ -->
                        <div style="display:flex; flex-direction:column; gap:10px; padding:13px; border-radius:14px; background:rgba(15,23,42,0.75); border:1px solid rgba(186,104,200,0.35);">
                            <div style="display:flex; align-items:center; justify-content:space-between; gap:8px; flex-wrap:wrap;">
                                <span style="font-size:13.5px; font-weight:800; color:#e1bee7;">✍️ Karşılama Metnini Buradan Değiştirin</span>
                                <span id="settingsSaveStatus" style="font-size:12px; font-weight:700; color:#69f0ae;"></span>
                            </div>

                            <div style="display:flex; gap:8px; align-items:center; flex-wrap:wrap;">
                                <span style="font-size:12px; font-weight:700; color:#cbd5e1;">👤 Hitap İsmi:</span>
                                <input
                                    id="settingsUserTitleInput"
                                    type="text"
                                    maxlength="80"
                                    value="${escapeHtmlText(WelcomeVoiceManager.getUserTitle(ctx))}"
                                    placeholder="Örn: Şevki Abi"
                                    style="flex:1; min-width:160px; padding:9px 12px; border-radius:10px; border:1px solid rgba(186,104,200,0.45); background:#10141f; color:#ffffff; font-size:14px; font-weight:700; outline:none;" />
                            </div>

                            <textarea
                                id="settingsTemplateInput"
                                rows="3"
                                maxlength="450"
                                placeholder="Karşılama metni veya şablonu yazın..."
                                style="width:100%; padding:11px 13px; border-radius:12px; border:2px solid rgba(186,104,200,0.45); background:#10141f; color:#ffffff; font-size:14.5px; font-weight:700; line-height:1.42; outline:none; font-family:inherit; resize:vertical;">${escapeHtmlText(WelcomeVoiceManager.getGreetingTemplate(ctx))}</textarea>

                            <div style="display:flex; flex-wrap:wrap; gap:6px; align-items:center;">
                                <span style="font-size:11px; color:#94a3b8; font-weight:700;">Değişken ekle:</span>
                                <button type="button" class="btn" style="padding:5px 9px; font-size:11px; border-radius:999px;" onclick="insertSettingsTag('{hitap}')">+ {hitap}</button>
                                <button type="button" class="btn" style="padding:5px 9px; font-size:11px; border-radius:999px;" onclick="insertSettingsTag('{isim}')">+ {isim}</button>
                                <button type="button" class="btn" style="padding:5px 9px; font-size:11px; border-radius:999px;" onclick="insertSettingsTag('{tarih}')">+ {tarih}</button>
                                <button type="button" class="btn" style="padding:5px 9px; font-size:11px; border-radius:999px;" onclick="insertSettingsTag('{konum}')">+ {konum}</button>
                                <button type="button" class="btn" style="padding:5px 9px; font-size:11px; border-radius:999px;" onclick="insertSettingsTag('{derece}')">+ {derece}</button>
                                <button type="button" class="btn" style="padding:5px 9px; font-size:11px; border-radius:999px;" onclick="insertSettingsTag('{min}')">+ {min}</button>
                                <button type="button" class="btn" style="padding:5px 9px; font-size:11px; border-radius:999px;" onclick="insertSettingsTag('{max}')">+ {max}</button>
                                <button type="button" class="btn" style="padding:5px 9px; font-size:11px; border-radius:999px;" onclick="insertSettingsTag('{yagis}')">+ {yagis}</button>
                            </div>

                            <div style="display:flex; flex-wrap:wrap; gap:8px;">
                                <button type="button" class="btn" style="padding:8px 12px; font-size:12px;" onclick="startSettingsDictation()">🎤 Sesle Yazdır</button>
                                <button type="button" class="btn" data-keep-kb="1" style="padding:8px 12px; font-size:12px;" onclick="openSettingsCarKeyboard('settingsTemplateInput', event)">⌨️ Araç Klavyesi</button>
                                <button type="button" class="btn" style="padding:8px 12px; font-size:12px;" onclick="resetSettingsWelcomeTemplate()">🔄 Varsayılan Metne Dön</button>
                            </div>

                            <div class="btn-grid">
                                <button type="button" class="btn" style="background:linear-gradient(135deg, #00c853 0%, #00897b 100%); border-color:rgba(105,240,174,0.5);" onclick="saveSettingsWelcomeTemplate(true)">
                                    💾 Metni Kaydet
                                </button>
                                <button type="button" class="btn" style="background:linear-gradient(135deg, #8e24aa 0%, #3949ab 100%); border-color:rgba(225,190,231,0.55);" onclick="listenSettingsWelcomeTemplate()">
                                    🔊 Kaydet ve Sesli Dinle
                                </button>
                            </div>
                        </div>

                        <div class="btn-grid">
                            <a class="btn" style="background: rgba(142, 36, 170, 0.22); border-color: rgba(225, 190, 231, 0.45);" href="senseys://welcome">
                                ⚙️ Tüm Karşılama &amp; Süre Ayarları
                            </a>
                            <a class="btn" style="background: rgba(0, 176, 255, 0.16); border-color: rgba(128, 216, 255, 0.45); color: #e0f7fa;" href="senseys://aa-action?cmd=open-welcome-city">
                                🏙️ Hava Durumu İl / İlçe Seç (${escapeHtmlText(SmartWeatherHelper.getWeatherStatusSummary(ctx).locationLabel)})
                            </a>
                        </div>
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
                <script>
                    (function() {
                        var tplInput = document.getElementById('settingsTemplateInput');
                        var titleInput = document.getElementById('settingsUserTitleInput');
                        var previewEl = document.getElementById('settingsWelcomePreview');
                        var statusEl = document.getElementById('settingsSaveStatus');
                        var statusTimer = null;

                        [tplInput, titleInput].forEach(function(el) {
                            if (!el) return;
                            el.addEventListener('focus', function() {
                                window.__senseysLastInput = el;
                            });
                        });

                        function flashStatus(msg) {
                            if (!statusEl) return;
                            statusEl.textContent = msg || '';
                            if (statusTimer) clearTimeout(statusTimer);
                            statusTimer = setTimeout(function() {
                                statusEl.textContent = '';
                            }, 2500);
                        }

                        function applyWelcomeState(rawJson, syncFields) {
                            if (!rawJson) return;
                            try {
                                var st = typeof rawJson === 'string' ? JSON.parse(rawJson) : rawJson;
                                if (!st) return;
                                if (previewEl && st.livePreview) {
                                    previewEl.textContent = '"' + st.livePreview + '"';
                                }
                                if (syncFields) {
                                    if (tplInput && st.greetingTemplate) tplInput.value = st.greetingTemplate;
                                    if (titleInput && st.userTitle !== undefined) titleInput.value = st.userTitle;
                                }
                            } catch (e) {}
                        }

                        window.__onNativeWelcomeStateUpdated = function(jsonStr) {
                            applyWelcomeState(jsonStr, false);
                        };

                        window.insertSettingsTag = function(tag) {
                            if (!tplInput) return;
                            var start = tplInput.selectionStart || tplInput.value.length;
                            var end = tplInput.selectionEnd || tplInput.value.length;
                            var cur = tplInput.value || '';
                            var prefix = (start > 0 && cur.charAt(start - 1) !== ' ') ? ' ' : '';
                            tplInput.value = cur.substring(0, start) + prefix + tag + cur.substring(end);
                            try {
                                tplInput.focus();
                                var pos = start + prefix.length + tag.length;
                                tplInput.setSelectionRange(pos, pos);
                            } catch (e) {}
                            window.__senseysLastInput = tplInput;
                            window.saveSettingsWelcomeTemplate(false);
                        };

                        window.saveSettingsWelcomeTemplate = function(showToast) {
                            var tplVal = tplInput ? (tplInput.value || '').trim() : '';
                            var titleVal = titleInput ? (titleInput.value || '').trim() : '';
                            if (window.SenseysWelcomeBridge && typeof window.SenseysWelcomeBridge.saveGreetingTemplate === 'function') {
                                var res = window.SenseysWelcomeBridge.saveGreetingTemplate(tplVal, titleVal, !!showToast);
                                applyWelcomeState(res, false);
                                flashStatus('✅ Kaydedildi');
                            }
                        };

                        window.listenSettingsWelcomeTemplate = function() {
                            var tplVal = tplInput ? (tplInput.value || '').trim() : '';
                            var titleVal = titleInput ? (titleInput.value || '').trim() : '';
                            flashStatus('🔊 Seslendiriliyor...');
                            if (window.SenseysWelcomeBridge) {
                                if (typeof window.SenseysWelcomeBridge.testSpeakFull === 'function') {
                                    window.SenseysWelcomeBridge.testSpeakFull(tplVal, '', titleVal);
                                } else {
                                    window.SenseysWelcomeBridge.testSpeak(tplVal, titleVal);
                                }
                            }
                        };

                        window.resetSettingsWelcomeTemplate = function() {
                            if (window.SenseysWelcomeBridge && typeof window.SenseysWelcomeBridge.resetGreetingTemplate === 'function') {
                                var res = window.SenseysWelcomeBridge.resetGreetingTemplate();
                                applyWelcomeState(res, true);
                                flashStatus('🔄 Varsayılan yüklendi');
                            }
                        };

                        window.openSettingsCarKeyboard = function(inputId, ev) {
                            if (ev && typeof ev.stopPropagation === 'function') ev.stopPropagation();
                            var el = document.getElementById(inputId || 'settingsTemplateInput');
                            if (el) {
                                try { el.focus(); } catch (e) {}
                                window.__senseysLastInput = el;
                            }
                            if (window.SenseysWelcomeBridge && typeof window.SenseysWelcomeBridge.openInAppKeyboard === 'function') {
                                window.SenseysWelcomeBridge.openInAppKeyboard();
                            }
                        };

                        window.startSettingsDictation = function() {
                            if (tplInput) {
                                try { tplInput.focus(); } catch (e) {}
                                window.__senseysLastInput = tplInput;
                            }
                            if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.startVoiceSearch === 'function') {
                                window.SenseysMediaBridge.startVoiceSearch('welcome');
                            }
                        };

                        window.__onWelcomeVoiceResult = function(spoken) {
                            if (!tplInput || !spoken) return;
                            tplInput.value = spoken;
                            window.saveSettingsWelcomeTemplate(true);
                        };

                        /* Tam Ekran Ekolayzer, Video Oranı ve Ana Ekran Kontrolleri */
                        var fsEqState = $initialEqJson;
                        var fsVideoFit = $initialVideoFitQuoted;
                        var fsHomeLayout = $initialHomeLayoutJson;

                        function fmtDb(v) {
                            var n = parseInt(v, 10) || 0;
                            return (n > 0 ? '+' + n : '' + n) + ' dB';
                        }

                        function renderFsEq() {
                            if (!fsEqState) return;
                            var en = !!fsEqState.enabled;
                            var pId = fsEqState.presetId || 'super_bass';
                            var tBtn = document.getElementById('fsEqToggleBtn');
                            var subEl = document.getElementById('fsEqSubtitle');
                            if (tBtn) {
                                tBtn.textContent = en ? 'AÇIK ●' : 'KAPALI ○';
                                tBtn.style.background = en ? 'linear-gradient(135deg, #00c853 0%, #009624 100%)' : 'rgba(55, 71, 79, 0.85)';
                                tBtn.style.borderColor = en ? 'rgba(185, 246, 202, 0.65)' : 'rgba(255, 255, 255, 0.16)';
                            }
                            var pNames = {
                                'super_bass': '🔥 Süper Bass',
                                'pop': '🎵 Pop',
                                'rock': '🎸 Rock',
                                'vocal': '🎙️ Vokal',
                                'cinema': '🎬 Sinema',
                                'flat': '⚖️ Düz (0 dB)'
                            };
                            var pTitle = pNames[pId] || '✍️ Manuel (Özel)';
                            if (subEl) {
                                subEl.textContent = en ? ('Aktif Şablon: ' + pTitle) : ('Ekolayzer Kapalı (' + pTitle + ')');
                                subEl.style.color = en ? '#69f0ae' : '#94a3b8';
                            }
                            var pKeys = ['super_bass', 'pop', 'rock', 'vocal', 'cinema', 'flat'];
                            for (var i = 0; i < pKeys.length; i++) {
                                var k = pKeys[i];
                                var el = document.getElementById('fsEqPreset_' + k);
                                if (!el) continue;
                                el.className = 'eq-preset-btn' + (pId === k ? (k === 'super_bass' ? ' active-bass' : ' active') : '');
                            }
                            var bands = fsEqState.bands || [0, 0, 0, 0, 0];
                            for (var b = 0; b < 5; b++) {
                                var dbVal = bands[b] || 0;
                                var sl = document.getElementById('fsEqBand_' + b);
                                var lb = document.getElementById('fsEqVal_' + b);
                                if (sl) sl.value = dbVal;
                                if (lb) lb.textContent = fmtDb(dbVal);
                            }
                        }

                        window.fsToggleEq = function() {
                            if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.toggleEqualizer === 'function') {
                                fsEqState = JSON.parse(window.SenseysGeminiBridge.toggleEqualizer());
                                renderFsEq();
                            }
                        };

                        window.fsSelectEqPreset = function(presetId) {
                            if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.selectEqualizerPreset === 'function') {
                                fsEqState = JSON.parse(window.SenseysGeminiBridge.selectEqualizerPreset(presetId));
                                renderFsEq();
                            }
                        };

                        window.fsOnBandInput = function(bandIdx, rawVal) {
                            var db = parseInt(rawVal, 10) || 0;
                            var lb = document.getElementById('fsEqVal_' + bandIdx);
                            if (lb) lb.textContent = fmtDb(db);
                            if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.setEqualizerBand === 'function') {
                                fsEqState = JSON.parse(window.SenseysGeminiBridge.setEqualizerBand(bandIdx, db));
                                var tBtn = document.getElementById('fsEqToggleBtn');
                                if (tBtn && fsEqState.enabled) {
                                    tBtn.textContent = 'AÇIK ●';
                                    tBtn.style.background = 'linear-gradient(135deg, #00c853 0%, #009624 100%)';
                                }
                                var subEl = document.getElementById('fsEqSubtitle');
                                if (subEl) {
                                    subEl.textContent = 'Aktif Şablon: ✍️ Manuel (Özel)';
                                    subEl.style.color = '#69f0ae';
                                }
                                var pKeys = ['super_bass', 'pop', 'rock', 'vocal', 'cinema', 'flat'];
                                for (var i = 0; i < pKeys.length; i++) {
                                    var el = document.getElementById('fsEqPreset_' + pKeys[i]);
                                    if (el) el.className = 'eq-preset-btn';
                                }
                            }
                        };

                        function renderFsVideoMode() {
                            var labels = {
                                'standard': '▢ Standart',
                                'contain': '📐 Ekrana Sığdır',
                                'fill': '↔ Tam Doldur',
                                'cover': '🔍 Yakınlaştır'
                            };
                            var badge = document.getElementById('fsVideoModeBadge');
                            if (badge) badge.textContent = labels[fsVideoFit] || '📐 Ekrana Sığdır';
                            var keys = ['standard', 'contain', 'fill', 'cover'];
                            for (var i = 0; i < keys.length; i++) {
                                var btn = document.getElementById('fsVid_' + keys[i]);
                                if (btn) {
                                    btn.className = 'vid-mode-btn' + (fsVideoFit === keys[i] ? ' active' : '');
                                }
                            }
                        }

                        window.fsSelectVideoMode = function(mode) {
                            if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.setVideoFitPreference === 'function') {
                                fsVideoFit = window.SenseysGeminiBridge.setVideoFitPreference(mode);
                            } else {
                                fsVideoFit = mode;
                            }
                            renderFsVideoMode();
                        };

                        function renderFsHomeControls() {
                            var showFavs = !(fsHomeLayout && fsHomeLayout.showFavoritesBar === false);
                            var sw = document.getElementById('fsFavBarSwitch');
                            if (sw) {
                                sw.className = 'switch ' + (showFavs ? 'on' : 'off');
                            }
                        }

                        window.fsToggleHomeFavoritesBar = function() {
                            var cur = !(fsHomeLayout && fsHomeLayout.showFavoritesBar === false);
                            if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.setFavoritesBarVisible === 'function') {
                                fsHomeLayout = JSON.parse(window.SenseysGeminiBridge.setFavoritesBarVisible(!cur));
                            }
                            renderFsHomeControls();
                        };

                        window.fsResetHomeDefault = function() {
                            if (window.SenseysGeminiBridge && typeof window.SenseysGeminiBridge.resetHomeLayoutToDefault === 'function') {
                                fsHomeLayout = JSON.parse(window.SenseysGeminiBridge.resetHomeLayoutToDefault());
                            }
                            renderFsHomeControls();
                        };

                        try {
                            if (window.SenseysGeminiBridge) {
                                if (typeof window.SenseysGeminiBridge.getEqualizerStateJson === 'function') {
                                    fsEqState = JSON.parse(window.SenseysGeminiBridge.getEqualizerStateJson());
                                }
                                if (typeof window.SenseysGeminiBridge.getVideoFitPreference === 'function') {
                                    fsVideoFit = window.SenseysGeminiBridge.getVideoFitPreference();
                                }
                                if (typeof window.SenseysGeminiBridge.getHomeLayoutJson === 'function') {
                                    fsHomeLayout = JSON.parse(window.SenseysGeminiBridge.getHomeLayoutJson());
                                }
                            }
                        } catch (e) {}
                        renderFsEq();
                        renderFsVideoMode();
                        renderFsHomeControls();
                    })();
                </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun escapeHtmlText(text: String): String {
        return text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
    }

    private fun buildWelcomeMessageHtml(): String {
        val ctx = rootView.context
        val initialJson = buildWelcomeStateJsonObject(ctx).toString().replace("</", "<\\/")
        val trProvincesJson = TurkeyLocationsData.toJsonArrayString().replace("</", "<\\/")

        return """
            <!DOCTYPE html>
            <html lang="tr">
            <head>
                <meta charset="UTF-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                <title>Akıllı Sesli Karşılama</title>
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
                    html, body {
                        width: 100%;
                        min-height: 100%;
                        background: radial-gradient(circle at top, #1e1836 0%, #0d1017 78%);
                        color: #f1f5f9;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                    }
                    body {
                        padding: 16px 14px 42px 14px;
                        display: flex;
                        justify-content: center;
                    }
                    .wrap {
                        width: 100%;
                        max-width: 920px;
                        display: flex;
                        flex-direction: column;
                        gap: 14px;
                    }
                    .top-bar {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 12px;
                        flex-wrap: wrap;
                        background: rgba(255, 255, 255, 0.05);
                        border: 1px solid rgba(255, 255, 255, 0.12);
                        border-radius: 18px;
                        padding: 14px 16px;
                    }
                    .top-title {
                        font-size: 18.5px;
                        font-weight: 800;
                        color: #ffffff;
                    }
                    .top-sub {
                        font-size: 12px;
                        color: #cbd5e1;
                        margin-top: 3px;
                    }
                    .top-actions {
                        display: flex;
                        align-items: center;
                        gap: 10px;
                    }
                    .badge {
                        font-size: 11px;
                        font-weight: 800;
                        padding: 6px 12px;
                        border-radius: 999px;
                        letter-spacing: 0.4px;
                    }
                    .badge-on {
                        background: rgba(0, 200, 83, 0.2);
                        border: 1px solid rgba(105, 240, 174, 0.55);
                        color: #69f0ae;
                    }
                    .badge-off {
                        background: rgba(148, 163, 184, 0.18);
                        border: 1px solid rgba(148, 163, 184, 0.4);
                        color: #cbd5e1;
                    }
                    .btn-home {
                        padding: 9px 14px;
                        border-radius: 12px;
                        background: rgba(255, 255, 255, 0.08);
                        border: 1px solid rgba(255, 255, 255, 0.16);
                        color: #ffffff;
                        font-size: 13px;
                        font-weight: 800;
                        text-decoration: none;
                    }
                    .card {
                        background: rgba(21, 27, 40, 0.92);
                        border: 1px solid rgba(255, 255, 255, 0.11);
                        border-radius: 18px;
                        padding: 16px;
                        display: flex;
                        flex-direction: column;
                        gap: 12px;
                        box-shadow: 0 10px 26px rgba(0, 0, 0, 0.35);
                    }
                    .preview-card {
                        background: linear-gradient(135deg, rgba(88, 28, 135, 0.42) 0%, rgba(15, 23, 42, 0.95) 100%);
                        border-color: rgba(192, 132, 252, 0.45);
                    }
                    .preview-quote {
                        background: rgba(10, 14, 23, 0.72);
                        border: 1px solid rgba(0, 229, 255, 0.28);
                        border-radius: 14px;
                        padding: 13px 15px;
                        font-size: 15.5px;
                        font-weight: 700;
                        color: #f8fafc;
                        line-height: 1.48;
                    }
                    .toggle-row {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 14px;
                        cursor: pointer;
                        padding: 6px 2px;
                    }
                    .addon-row {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 14px;
                        cursor: pointer;
                        padding: 12px 14px;
                        border-radius: 14px;
                        background: rgba(255, 255, 255, 0.04);
                        border: 1px solid rgba(255, 255, 255, 0.08);
                    }
                    .addon-row:active {
                        background: rgba(0, 229, 255, 0.09);
                    }
                    .toggle-title {
                        font-size: 14.5px;
                        font-weight: 800;
                        color: #ffffff;
                    }
                    .toggle-desc {
                        font-size: 12px;
                        color: #94a3b8;
                        margin-top: 3px;
                        line-height: 1.38;
                    }
                    .switch {
                        width: 52px;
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
                    .section-label {
                        font-size: 14px;
                        font-weight: 800;
                        color: #e1bee7;
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 8px;
                        flex-wrap: wrap;
                    }
                    .save-indicator {
                        font-size: 12px;
                        font-weight: 700;
                        color: #69f0ae;
                        opacity: 0;
                        transition: opacity 0.2s ease;
                    }
                    .save-indicator.visible {
                        opacity: 1;
                    }
                    .tabs-2 {
                        display: grid;
                        grid-template-columns: repeat(2, minmax(0, 1fr));
                        gap: 8px;
                    }
                    .tab-btn {
                        padding: 12px 12px;
                        border-radius: 13px;
                        background: rgba(255, 255, 255, 0.05);
                        border: 1px solid rgba(255, 255, 255, 0.11);
                        color: #cbd5e1;
                        font-size: 13px;
                        font-weight: 800;
                        text-align: center;
                        cursor: pointer;
                    }
                    .tab-btn.active {
                        background: linear-gradient(135deg, #00b0ff 0%, #283593 100%);
                        border-color: rgba(128, 216, 255, 0.65);
                        color: #ffffff;
                    }
                    .text-input, .msg-textarea {
                        width: 100%;
                        padding: 13px 15px;
                        border-radius: 14px;
                        border: 2px solid rgba(186, 104, 200, 0.42);
                        background: #10141f;
                        color: #ffffff;
                        font-size: 17px;
                        font-weight: 700;
                        line-height: 1.4;
                        outline: none;
                        font-family: inherit;
                    }
                    .msg-textarea {
                        min-height: 78px;
                        resize: vertical;
                    }
                    .text-input:focus, .msg-textarea:focus {
                        border-color: #00e5ff;
                        box-shadow: 0 0 0 3px rgba(0, 229, 255, 0.18);
                    }
                    .mini-tools {
                        display: flex;
                        flex-wrap: wrap;
                        gap: 8px;
                    }
                    .tool-btn {
                        padding: 8px 12px;
                        border-radius: 11px;
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        background: rgba(255, 255, 255, 0.07);
                        color: #f8fafc;
                        font-size: 12px;
                        font-weight: 700;
                        cursor: pointer;
                        display: inline-flex;
                        align-items: center;
                        gap: 6px;
                    }
                    .tool-btn:active {
                        transform: scale(0.97);
                    }
                    .action-row {
                        display: grid;
                        grid-template-columns: 2fr 1fr;
                        gap: 10px;
                    }
                    .btn-main {
                        padding: 14px 16px;
                        border-radius: 14px;
                        border: 1px solid rgba(255, 255, 255, 0.18);
                        color: #ffffff;
                        font-size: 14.5px;
                        font-weight: 800;
                        cursor: pointer;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        gap: 8px;
                        text-align: center;
                    }
                    .btn-main:active {
                        transform: scale(0.98);
                    }
                    .btn-listen {
                        background: linear-gradient(135deg, #8e24aa 0%, #3949ab 100%);
                        border-color: rgba(225, 190, 231, 0.55);
                    }
                    .btn-stop {
                        background: rgba(255, 255, 255, 0.08);
                        border-color: rgba(255, 255, 255, 0.18);
                    }
                    .btn-save {
                        background: linear-gradient(135deg, #00c853 0%, #00897b 100%);
                        border-color: rgba(105, 240, 174, 0.5);
                        width: 100%;
                    }
                    .chips-wrap {
                        display: flex;
                        flex-wrap: wrap;
                        gap: 7px;
                    }
                    .chip {
                        padding: 8px 12px;
                        border-radius: 999px;
                        background: rgba(186, 104, 200, 0.14);
                        border: 1px solid rgba(186, 104, 200, 0.35);
                        color: #f3e5f5;
                        font-size: 12px;
                        font-weight: 700;
                        cursor: pointer;
                    }
                    .chip:active {
                        transform: scale(0.96);
                        background: rgba(186, 104, 200, 0.3);
                    }
                    .weather-strip {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 10px;
                        flex-wrap: wrap;
                        padding: 12px 14px;
                        border-radius: 14px;
                        background: rgba(0, 229, 255, 0.08);
                        border: 1px solid rgba(0, 229, 255, 0.28);
                    }
                    .city-search-row {
                        display: flex;
                        gap: 8px;
                        align-items: center;
                        flex-wrap: wrap;
                    }
                    .city-picker-box {
                        display: flex;
                        flex-direction: column;
                        gap: 10px;
                        padding: 12px;
                        border-radius: 14px;
                        background: rgba(15, 23, 42, 0.78);
                        border: 1px solid rgba(128, 216, 255, 0.25);
                    }
                    .loc-scroll-grid {
                        display: flex;
                        flex-wrap: wrap;
                        gap: 7px;
                        max-height: 215px;
                        overflow-y: auto;
                        padding: 4px 2px;
                    }
                    .loc-pill {
                        padding: 8px 12px;
                        border-radius: 11px;
                        background: rgba(255, 255, 255, 0.06);
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        color: #e2e8f0;
                        font-size: 12.5px;
                        font-weight: 700;
                        cursor: pointer;
                        display: inline-flex;
                        align-items: center;
                        gap: 5px;
                    }
                    .loc-pill:active {
                        transform: scale(0.96);
                        background: rgba(0, 229, 255, 0.22);
                    }
                    .loc-pill.prov-pill {
                        background: rgba(56, 189, 248, 0.11);
                        border-color: rgba(56, 189, 248, 0.32);
                        color: #e0f2fe;
                    }
                    .loc-pill.dist-pill {
                        background: rgba(0, 200, 83, 0.12);
                        border-color: rgba(105, 240, 174, 0.35);
                        color: #dcfce7;
                    }
                    .loc-pill.active-loc {
                        background: linear-gradient(135deg, #00897b 0%, #0277bd 100%);
                        border-color: #80d8ff;
                        color: #ffffff;
                    }
                    .picker-subbar {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 8px;
                        flex-wrap: wrap;
                    }
                    .mode-list {
                        display: flex;
                        flex-direction: column;
                        gap: 8px;
                    }
                    .mode-option {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 12px;
                        padding: 12px 14px;
                        border-radius: 13px;
                        background: rgba(255, 255, 255, 0.04);
                        border: 1px solid rgba(255, 255, 255, 0.09);
                        cursor: pointer;
                    }
                    .mode-option.active {
                        background: rgba(0, 229, 255, 0.11);
                        border-color: rgba(0, 229, 255, 0.55);
                    }
                    .mode-name {
                        font-size: 13.5px;
                        font-weight: 800;
                        color: #f8fafc;
                    }
                    .mode-sub {
                        font-size: 11.5px;
                        color: #94a3b8;
                        margin-top: 2px;
                    }
                    .radio-dot {
                        width: 20px;
                        height: 20px;
                        border-radius: 50%;
                        border: 2px solid #94a3b8;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        flex-shrink: 0;
                    }
                    .mode-option.active .radio-dot {
                        border-color: #00e5ff;
                    }
                    .mode-option.active .radio-dot::after {
                        content: '';
                        width: 10px;
                        height: 10px;
                        border-radius: 50%;
                        background: #00e5ff;
                    }
                    .delay-row {
                        display: flex;
                        flex-wrap: wrap;
                        gap: 8px;
                    }
                    .delay-pill {
                        flex: 1;
                        min-width: 110px;
                        padding: 10px 12px;
                        border-radius: 12px;
                        background: rgba(255, 255, 255, 0.05);
                        border: 1px solid rgba(255, 255, 255, 0.11);
                        color: #cbd5e1;
                        font-size: 12.5px;
                        font-weight: 800;
                        text-align: center;
                        cursor: pointer;
                    }
                    .delay-pill.active {
                        background: rgba(142, 36, 170, 0.35);
                        border-color: #ce93d8;
                        color: #ffffff;
                    }
                    .hidden {
                        display: none !important;
                    }
                    @media (max-width: 640px) {
                        .tabs-2, .action-row {
                            grid-template-columns: 1fr;
                        }
                        .city-search-row {
                            flex-direction: column;
                            align-items: stretch;
                        }
                    }
                </style>
            </head>
            <body>
                <div class="wrap">
                    <div class="top-bar">
                        <div>
                            <div class="top-title">👋 Akıllı Sesli Karşılama Asistanı</div>
                            <div class="top-sub">Saate duyarlı hitap • Anlık sıcaklık • İlerleyen saatlerde yağış uyarısı • Günün özeti</div>
                        </div>
                        <div class="top-actions">
                            <span id="statusBadge" class="badge badge-on">🔊 AKTİF</span>
                            <a class="btn-home" href="senseys://home">🏠 Ana Ekran</a>
                        </div>
                    </div>

                    <!-- CANLI ÖNİZLEME VE DİNLEME KARTI -->
                    <div class="card preview-card">
                        <div class="toggle-row" onclick="toggleWelcomeEnabled()">
                            <div>
                                <div class="toggle-title">🔊 Arabaya Binişte Sesli Karşılama</div>
                                <div class="toggle-desc">Açık olduğunda arabaya bindiğinizde aşağıdaki metni araç hoparlöründen seslendirir.</div>
                            </div>
                            <span id="enabledSwitch" class="switch on"><span class="knob"></span></span>
                        </div>

                        <div class="toggle-row" style="border-top: 1px solid rgba(255,255,255,0.09); padding-top: 10px;" onclick="toggleWeatherMaster()">
                            <div>
                                <div class="toggle-title">🌤️ Hava Durumu ve Gün Özeti Mesajı</div>
                                <div class="toggle-desc">Tek tıkla hava durumu, yağış ihtimali ve gün özeti okumasını açıp kapatır.</div>
                            </div>
                            <span id="weatherMasterSwitch" class="switch on"><span class="knob"></span></span>
                        </div>

                        <div id="topSelectedLocationBar" class="weather-strip" style="padding:10px 13px; cursor:pointer;" onclick="jumpToCityPicker()">
                            <div style="display:flex; flex-direction:column; gap:2px;">
                                <div id="topSelectedCityText" style="font-size:13.5px; font-weight:800; color:#80d8ff;">📍 Seçili İl / İlçe: Yükleniyor...</div>
                                <div id="topSelectedCitySub" style="font-size:11.5px; color:#cbd5e1;">İl veya ilçe değiştirmek için dokunun</div>
                            </div>
                            <span class="tool-btn" style="padding:6px 11px; background:rgba(0,229,255,0.14); border-color:rgba(128,216,255,0.45); color:#e0f7fa;">🏙️ İl / İlçe Değiştir</span>
                        </div>

                        <div class="section-label" style="margin-top: 2px;">
                            <span>🎙️ Şu An Söylenecek Karşılama Özeti:</span>
                            <span id="saveIndicator" class="save-indicator">✅ Kaydedildi</span>
                        </div>
                        <div id="livePreviewBox" class="preview-quote"></div>

                        <div class="action-row">
                            <button type="button" class="btn-main btn-listen" onclick="listenSmartPreview()">
                                🔊 Kaydet ve Şimdi Sesli Dinle
                            </button>
                            <button type="button" class="btn-main btn-stop" onclick="stopSpeakingNow()">
                                ⏹ Durdur
                            </button>
                        </div>
                    </div>

                    <!-- HİTAP / KARŞILAMA ŞABLONU SEÇİMİ -->
                    <div class="card">
                        <div class="section-label">1. Karşılama Metni &amp; Şablon Düzenleme</div>
                        <div class="tabs-2">
                            <div id="tabSmartTime" class="tab-btn" onclick="selectGreetingStyle(true)">
                                🕒 Akıllı Şablon (Saat + Hava Durumu)
                            </div>
                            <div id="tabCustomFixed" class="tab-btn" onclick="selectGreetingStyle(false)">
                                ✍️ Sadece Sabit Özel Cümle
                            </div>
                        </div>

                        <!-- Akıllı Şablon & Saate Göre Hitap Kutusu -->
                        <div id="smartTimeBox" style="display:flex; flex-direction:column; gap:10px;">
                            <div style="font-size:12px; color:#94a3b8; line-height:1.45;">
                                Karşılama metnini aşağıdan dilediğiniz gibi değiştirebilirsiniz. <code>{hitap}</code> saate göre otomatik <strong>Günaydın / İyi Günler / İyi Akşamlar</strong> der; <code>{tarih}</code>, <code>{konum}</code>, <code>{derece}</code>, <code>{min}</code>, <code>{max}</code> ve <code>{yagis}</code> canlı verilerle doldurulur:
                            </div>
                            <div style="display:flex; gap:8px; align-items:center; flex-wrap:wrap;">
                                <span style="font-size:12.5px; font-weight:800; color:#e1bee7;">👤 Hitap İsmi (<code>{isim}</code>):</span>
                                <input
                                    id="userTitleInput"
                                    type="text"
                                    class="text-input"
                                    style="flex:1; min-width:180px; font-size:15px; padding:10px 13px;"
                                    maxlength="80"
                                    placeholder="Örn: Şevki Abi, Kaptan, Patron..." />
                            </div>
                            <div class="chips-wrap">
                                <span class="chip" onclick="applyUserTitle('Şevki Abi')">Şevki Abi</span>
                                <span class="chip" onclick="applyUserTitle('Kaptan')">Kaptan</span>
                                <span class="chip" onclick="applyUserTitle('Şefim')">Şefim</span>
                                <span class="chip" onclick="applyUserTitle('')">İsimsiz (Sadece Günaydın / İyi Akşamlar)</span>
                            </div>

                            <div style="font-size:12.5px; font-weight:800; color:#e1bee7; margin-top:4px;">📝 Karşılama Metni Şablonu:</div>
                            <textarea
                                id="templateInput"
                                class="msg-textarea"
                                rows="3"
                                maxlength="450"
                                placeholder="Örn: {hitap} {isim}, Bugün {tarih}, Hava {konum} şu an {derece} derece..."></textarea>

                            <div class="chips-wrap">
                                <span class="chip" onclick="insertTemplateTag('{hitap}')">+ {hitap}</span>
                                <span class="chip" onclick="insertTemplateTag('{isim}')">+ {isim}</span>
                                <span class="chip" onclick="insertTemplateTag('{tarih}')">+ {tarih}</span>
                                <span class="chip" onclick="insertTemplateTag('{konum}')">+ {konum}</span>
                                <span class="chip" onclick="insertTemplateTag('{derece}')">+ {derece}</span>
                                <span class="chip" onclick="insertTemplateTag('{durum}')">+ {durum}</span>
                                <span class="chip" onclick="insertTemplateTag('{min}')">+ {min}</span>
                                <span class="chip" onclick="insertTemplateTag('{max}')">+ {max}</span>
                                <span class="chip" onclick="insertTemplateTag('{yagis}')">+ {yagis}</span>
                            </div>

                            <div class="mini-tools">
                                <button type="button" class="tool-btn" onclick="startDictation('template')">🎤 Sesle Yazdır</button>
                                <button type="button" class="tool-btn" data-keep-kb="1" onclick="openCarKeyboard('templateInput', event)">⌨️ Araç Klavyesi</button>
                                <button type="button" class="tool-btn" onclick="resetTemplateToDefault()">🔄 Varsayılan Metne Dön</button>
                            </div>

                            <button type="button" class="btn-main btn-save" onclick="saveTemplateExplicit()">
                                💾 Karşılama Metnini Kaydet
                            </button>
                        </div>

                        <!-- Sabit Özel Cümle Kutusu -->
                        <div id="customFixedBox" class="hidden" style="display:flex; flex-direction:column; gap:10px;">
                            <div style="font-size:12px; color:#94a3b8; line-height:1.4;">
                                Aşağıya ne yazarsanız tam olarak o cümleyle başlar (Örn: <em>"Ooo Şevki Abi hoş geldin"</em>):
                            </div>
                            <textarea
                                id="welcomeInput"
                                class="msg-textarea"
                                rows="2"
                                maxlength="380"
                                placeholder="Örn: Ooo Şevki Abi hoş geldin"></textarea>

                            <div class="mini-tools">
                                <button type="button" class="tool-btn" onclick="startDictation('custom')">🎤 Sesle Yazdır</button>
                                <button type="button" class="tool-btn" data-keep-kb="1" onclick="openCarKeyboard('welcomeInput', event)">⌨️ Araç Klavyesi</button>
                                <button type="button" class="tool-btn" onclick="clearMessageInput()">🗑️ Temizle</button>
                            </div>

                            <button type="button" class="btn-main btn-save" onclick="saveExplicit()">
                                💾 Özel Metni Kaydet
                            </button>

                            <div class="chips-wrap">
                                <span class="chip" onclick="applySample('Ooo Şevki Abi hoş geldin')">Ooo Şevki Abi hoş geldin</span>
                                <span class="chip" onclick="applySample('Hoş geldin Şevki Abi, iyi ve dikkatli sürüşler')">Hoş geldin Şevki Abi, iyi ve dikkatli sürüşler</span>
                                <span class="chip" onclick="applySample('Ooo kaptan hoş geldin')">Ooo kaptan hoş geldin</span>
                            </div>
                        </div>
                    </div>

                    <!-- HAVA DURUMU, YAĞIŞ UYARISI VE GÜNÜN ÖZETİ -->
                    <div id="weatherDetailsCard" class="card">
                        <div class="section-label">2. Hava Durumu &amp; Günün Özeti Detayları</div>

                        <div class="addon-row" onclick="toggleAddon('currentWeather')">
                            <div>
                                <div class="toggle-title">🌡️ Anlık Sıcaklık ve Hava Durumu</div>
                                <div class="toggle-desc">Örn: "Bugün Alaşehir'de hava 12 derece ve parçalı bulutlu." (Sis, kar veya buzlanma varsa uyarır)</div>
                            </div>
                            <span id="sw_currentWeather" class="switch on"><span class="knob"></span></span>
                        </div>

                        <div class="addon-row" onclick="toggleAddon('rainForecast')">
                            <div>
                                <div class="toggle-title">🌧️ İlerleyen Saatlerde Yağış İhtimali Uyarısı</div>
                                <div class="toggle-desc">Önümüzdeki 12 saat içinde yağmur veya kar bekleniyorsa saatini ve yüzdesini haber verir.</div>
                            </div>
                            <span id="sw_rainForecast" class="switch on"><span class="knob"></span></span>
                        </div>

                        <div class="addon-row" onclick="toggleAddon('dailySummary')">
                            <div>
                                <div class="toggle-title">📅 Günün Özeti (Tarih + En Yüksek / En Düşük Sıcaklık)</div>
                                <div class="toggle-desc">Günün tarihini, beklenen en yüksek/en düşük sıcaklığı ve iyi yolculuklar dileğini ekler.</div>
                            </div>
                            <span id="sw_dailySummary" class="switch on"><span class="knob"></span></span>
                        </div>

                        <!-- Canlı Hava ve Konum Bilgi Şeridi -->
                        <div class="weather-strip">
                            <div style="display:flex; flex-direction:column; gap:3px; flex:1; min-width:200px;">
                                <div id="weatherLocLine" style="font-size:13.5px; font-weight:800; color:#80d8ff;">📍 Konum yükleniyor...</div>
                                <div id="weatherDetailLine" style="font-size:12px; color:#e2e8f0;">Hava durumu bilgisi alınıyor...</div>
                            </div>
                            <div style="display:flex; gap:6px; flex-wrap:wrap;">
                                <button type="button" class="tool-btn" onclick="useAutoGpsLocation()">📍 Otomatik GPS</button>
                                <button type="button" class="tool-btn" onclick="toggleCityPicker()">🏙️ İl / İlçe Seç</button>
                                <button type="button" class="tool-btn" onclick="refreshWeather()">🔄 Yenile</button>
                            </div>
                        </div>

                        <!-- Manuel İl & İlçe Seçme / Arama Kutusu (81 İl + Tüm İlçeler) -->
                        <div id="cityPickerPanel" class="city-picker-box hidden">
                            <div class="city-search-row">
                                <input
                                    id="cityQueryInput"
                                    type="text"
                                    class="text-input"
                                    style="flex:1; min-width:190px; font-size:14.5px; padding:10px 13px;"
                                    placeholder="İl veya ilçe ara (Örn: Alaşehir, Manisa, Salihli, Kadıköy)..." />
                                <button type="button" class="tool-btn" style="padding:10px 12px;" onclick="clearCitySearchInput()" title="Temizle">
                                    ✕
                                </button>
                                <button type="button" class="tool-btn" style="padding:10px 12px;" onclick="startDictation('city')" title="Sesle Söyle">
                                    🎤
                                </button>
                                <button type="button" class="tool-btn" data-keep-kb="1" style="padding:10px 12px;" onclick="openCarKeyboard('cityQueryInput', event)" title="Araç Klavyesi">
                                    ⌨️
                                </button>
                                <button type="button" class="tool-btn" style="padding:10px 15px; background:#00897b; border-color:#4db6ac;" onclick="submitManualCity()">
                                    🔍 Bul ve Kaydet
                                </button>
                            </div>

                            <!-- Yazarken Anlık Eşleşen İl ve İlçeler -->
                            <div id="cityLiveSuggestionsWrap" class="hidden" style="display:flex; flex-direction:column; gap:6px;">
                                <div style="font-size:11.5px; font-weight:800; color:#80d8ff;">⚡ Hızlı Eşleşen İl &amp; İlçeler (Seçmek için dokunun):</div>
                                <div id="cityLiveSuggestions" class="loc-scroll-grid"></div>
                            </div>

                            <!-- Seçili İlin Tüm İlçeleri Görünümü -->
                            <div id="districtBrowserBox" class="hidden" style="display:flex; flex-direction:column; gap:8px;">
                                <div class="picker-subbar">
                                    <div id="selectedProvinceTitle" style="font-size:13px; font-weight:800; color:#69f0ae;">📍 İlçeler</div>
                                    <button type="button" class="tool-btn" style="padding:6px 11px; font-size:11.5px;" onclick="showAllProvincesView()">
                                        🗺️ Başka İl Seç (81 İl)
                                    </button>
                                </div>
                                <div id="districtGrid" class="loc-scroll-grid"></div>
                            </div>

                            <!-- 81 İl Seçim Görünümü -->
                            <div id="provinceBrowserBox" style="display:flex; flex-direction:column; gap:7px;">
                                <div style="font-size:12px; font-weight:800; color:#cbd5e1;">
                                    🗺️ Önce İl Seçin (Ardından tüm ilçeleri açılır — Örn: 45 Manisa → Alaşehir):
                                </div>
                                <div id="provinceGrid" class="loc-scroll-grid"></div>
                            </div>
                        </div>
                    </div>

                    <!-- ÇALIŞMA ZAMANI AYARLARI -->
                    <div class="card">
                        <div class="section-label">3. Ne Zaman Söylesin?</div>
                        <div class="mode-list">
                            <div id="mode_car_only" class="mode-option" onclick="selectTriggerMode('car_only')">
                                <div>
                                    <div class="mode-name">🚗 Arabaya Bindiğimde (Android Auto / Araç Ekranı) — Önerilen</div>
                                    <div class="mode-sub">Android Auto bağlandığında veya araç ekranı açıldığında her sürüşte bir kez karşılar.</div>
                                </div>
                                <div class="radio-dot"></div>
                            </div>

                            <div id="mode_bt_or_car" class="mode-option" onclick="selectTriggerMode('bt_or_car')">
                                <div>
                                    <div class="mode-name">📘 Araç Bluetooth veya Android Auto Bağlandığında</div>
                                    <div class="mode-sub">Telefonunuz aracın Bluetooth ses sistemine veya Android Auto'ya bağlandığı anda söyler.</div>
                                </div>
                                <div class="radio-dot"></div>
                            </div>

                            <div id="mode_always" class="mode-option" onclick="selectTriggerMode('always')">
                                <div>
                                    <div class="mode-name">📱 + 🚗 Her Açılışta (Telefon ve Araçta)</div>
                                    <div class="mode-sub">Hem arabaya bağlandığında hem de uygulamayı telefonunuzda açtığınızda söyler.</div>
                                </div>
                                <div class="radio-dot"></div>
                            </div>
                        </div>

                        <div class="section-label" style="margin-top: 6px;">⏱️ Bağlantı Sonrası Bekleme Süresi</div>
                        <div class="delay-row">
                            <div id="delay_0" class="delay-pill" onclick="selectDelay(0)">⚡ Anında (0 sn)</div>
                            <div id="delay_2" class="delay-pill" onclick="selectDelay(2)">👍 2 Saniye (Önerilen)</div>
                            <div id="delay_4" class="delay-pill" onclick="selectDelay(4)">⏳ 4 Saniye</div>
                        </div>
                    </div>
                </div>

                <script>
                    var state = $initialJson;
                    var trProvinces = $trProvincesJson;
                    var activeBrowseProvince = null;
                    var autoSaveTimer = null;
                    var titleSaveTimer = null;
                    var indicatorTimer = null;
                    var dictationTarget = 'custom';

                    function normTr(str) {
                        if (!str) return '';
                        var s = String(str).trim();
                        var map = {
                            'İ':'i','I':'i','ı':'i','i':'i',
                            'Ş':'s','ş':'s','Ğ':'g','ğ':'g',
                            'Ü':'u','ü':'u','Ö':'o','ö':'o',
                            'Ç':'c','ç':'c','Â':'a','â':'a'
                        };
                        var out = '';
                        for (var i = 0; i < s.length; i++) {
                            var ch = s.charAt(i);
                            out += (map[ch] !== undefined) ? map[ch] : ch.toLowerCase();
                        }
                        return out.replace(/[^a-z0-9\s]/g, ' ').replace(/\s+/g, ' ').trim();
                    }

                    function findProvinceObjByName(name) {
                        var target = normTr(name);
                        if (!target) return null;
                        for (var i = 0; i < trProvinces.length; i++) {
                            if (normTr(trProvinces[i].n) === target) return trProvinces[i];
                        }
                        return null;
                    }

                    function detectCurrentSavedProvince() {
                        var label = (state && (state.manualCityName || state.locationLabel)) || '';
                        if (!label) return null;
                        var parts = label.split(',');
                        for (var i = parts.length - 1; i >= 0; i--) {
                            var p = findProvinceObjByName(parts[i]);
                            if (p) return p;
                        }
                        for (var j = 0; j < trProvinces.length; j++) {
                            if (normTr(label).indexOf(normTr(trProvinces[j].n)) !== -1) {
                                return trProvinces[j];
                            }
                        }
                        return null;
                    }

                    function applyNewStateJson(jsonStr) {
                        if (!jsonStr) return;
                        try {
                            var parsed = typeof jsonStr === 'string' ? JSON.parse(jsonStr) : jsonStr;
                            if (parsed) {
                                state = parsed;
                                syncUiFromState(false);
                            }
                        } catch (e) {}
                    }

                    window.__onNativeWelcomeStateUpdated = function(jsonStr) {
                        applyNewStateJson(jsonStr);
                    };

                    function syncUiFromState(updateInputs) {
                        var sw = document.getElementById('enabledSwitch');
                        var badge = document.getElementById('statusBadge');
                        if (state.enabled) {
                            sw.className = 'switch on';
                            badge.className = 'badge badge-on';
                            badge.textContent = '🔊 AKTİF';
                        } else {
                            sw.className = 'switch off';
                            badge.className = 'badge badge-off';
                            badge.textContent = '🔇 KAPALI';
                        }

                        var isSmartTime = !!state.smartTimeGreeting;
                        document.getElementById('tabSmartTime').classList.toggle('active', isSmartTime);
                        document.getElementById('tabCustomFixed').classList.toggle('active', !isSmartTime);
                        document.getElementById('smartTimeBox').classList.toggle('hidden', !isSmartTime);
                        document.getElementById('customFixedBox').classList.toggle('hidden', isSmartTime);

                        if (updateInputs) {
                            document.getElementById('userTitleInput').value = state.userTitle || '';
                            var tplEl = document.getElementById('templateInput');
                            if (tplEl) {
                                tplEl.value = state.greetingTemplate || state.defaultGreetingTemplate || '';
                            }
                            document.getElementById('welcomeInput').value = state.message || '';
                        }

                        var wMasterSw = document.getElementById('weatherMasterSwitch');
                        if (wMasterSw) {
                            wMasterSw.className = state.weatherMasterEnabled ? 'switch on' : 'switch off';
                        }
                        var wCard = document.getElementById('weatherDetailsCard');
                        if (wCard) {
                            wCard.classList.toggle('hidden', !state.weatherMasterEnabled);
                        }

                        document.getElementById('sw_currentWeather').className = state.currentWeather ? 'switch on' : 'switch off';
                        document.getElementById('sw_rainForecast').className = state.rainForecast ? 'switch on' : 'switch off';
                        document.getElementById('sw_dailySummary').className = state.dailySummary ? 'switch on' : 'switch off';

                        var previewBox = document.getElementById('livePreviewBox');
                        if (previewBox) {
                            previewBox.textContent = '"' + (state.livePreview || state.message || '') + '"';
                        }

                        var locLine = document.getElementById('weatherLocLine');
                        var detLine = document.getElementById('weatherDetailLine');
                        var activeLocLabel = state.locationLabel || state.manualCityName || 'Konum';
                        var modeTag = state.locationMode === 'manual' ? 'Sabit İl / İlçe' : (state.hasLocationPermission ? 'Otomatik GPS' : 'GPS İzni Bekleniyor');
                        locLine.textContent = '📍 Seçili İl / İlçe: ' + activeLocLabel + ' (' + modeTag + ')';

                        var topLocBar = document.getElementById('topSelectedLocationBar');
                        var topLocText = document.getElementById('topSelectedCityText');
                        var topLocSub = document.getElementById('topSelectedCitySub');
                        if (topLocBar) {
                            topLocBar.classList.toggle('hidden', !state.weatherMasterEnabled);
                        }
                        if (topLocText) {
                            topLocText.textContent = '📍 Seçili İl / İlçe: ' + activeLocLabel;
                        }
                        if (topLocSub) {
                            topLocSub.textContent = modeTag + (state.weatherHasData && state.weatherTemp ? (' • Şu an ' + state.weatherTemp + ' (' + state.weatherDesc + ')') : ' • Değiştirmek için dokunun');
                        }

                        if (state.weatherHasData) {
                            var detail = '🌡️ Şu an ' + state.weatherTemp + ' • ' + state.weatherDesc;
                            if (state.weatherMaxMin) {
                                detail += ' • ' + state.weatherMaxMin;
                            }
                            if (state.weatherRainNote) {
                                detail += ' | ☔ ' + state.weatherRainNote;
                            }
                            detLine.textContent = detail;
                        } else {
                            detLine.textContent = 'Hava durumu henüz çekilmedi — internet açıkken "🔄 Yenile" veya "🏙️ Şehir Seç" butonuna dokunun.';
                        }

                        var modes = ['car_only', 'bt_or_car', 'always'];
                        for (var i = 0; i < modes.length; i++) {
                            var el = document.getElementById('mode_' + modes[i]);
                            if (el) el.classList.toggle('active', state.triggerMode === modes[i]);
                        }

                        var delays = [0, 2, 4];
                        for (var j = 0; j < delays.length; j++) {
                            var delEl = document.getElementById('delay_' + delays[j]);
                            if (delEl) delEl.classList.toggle('active', state.delaySec === delays[j]);
                        }
                    }

                    function flashSavedIndicator(text) {
                        var ind = document.getElementById('saveIndicator');
                        if (!ind) return;
                        ind.textContent = text || '✅ Kaydedildi';
                        ind.classList.add('visible');
                        if (indicatorTimer) clearTimeout(indicatorTimer);
                        indicatorTimer = setTimeout(function() {
                            ind.classList.remove('visible');
                        }, 2200);
                    }

                    function toggleWelcomeEnabled() {
                        var next = !state.enabled;
                        if (window.SenseysWelcomeBridge) {
                            applyNewStateJson(window.SenseysWelcomeBridge.setEnabled(next));
                        }
                    }

                    function toggleWeatherMaster() {
                        var next = !state.weatherMasterEnabled;
                        if (window.SenseysWelcomeBridge) {
                            applyNewStateJson(window.SenseysWelcomeBridge.setWeatherMasterEnabled(next));
                        }
                        flashSavedIndicator(next ? '🌤️ Hava durumu mesajı açıldı' : '🔇 Hava durumu mesajı kapatıldı');
                    }

                    function selectGreetingStyle(useSmartTime) {
                        if (window.SenseysWelcomeBridge) {
                            applyNewStateJson(window.SenseysWelcomeBridge.setSmartTimeGreeting(useSmartTime));
                        }
                        flashSavedIndicator(useSmartTime ? '🕒 Saate göre hitap aktif' : '✍️ Özel cümle modu aktif');
                    }

                    function applyUserTitle(titleVal) {
                        var inp = document.getElementById('userTitleInput');
                        inp.value = titleVal;
                        if (window.SenseysWelcomeBridge) {
                            applyNewStateJson(window.SenseysWelcomeBridge.saveUserTitle(titleVal, false));
                        }
                        flashSavedIndicator('✅ Hitap güncellendi');
                    }

                    function toggleAddon(key) {
                        var next = !state[key];
                        if (window.SenseysWelcomeBridge) {
                            applyNewStateJson(window.SenseysWelcomeBridge.setSmartAddon(key, next));
                        }
                        flashSavedIndicator('✅ Özet ayarı güncellendi');
                    }

                    function saveTemplateExplicit() {
                        var tplInput = document.getElementById('templateInput');
                        var titleInput = document.getElementById('userTitleInput');
                        var tplVal = tplInput ? (tplInput.value || '').trim() : '';
                        var titleVal = titleInput ? (titleInput.value || '').trim() : '';
                        if (window.SenseysWelcomeBridge && typeof window.SenseysWelcomeBridge.saveGreetingTemplate === 'function') {
                            applyNewStateJson(window.SenseysWelcomeBridge.saveGreetingTemplate(tplVal, titleVal, true));
                        }
                        if (tplVal.length > 0) {
                            flashSavedIndicator('✅ Karşılama metni kaydedildi');
                        }
                    }

                    function resetTemplateToDefault() {
                        if (window.SenseysWelcomeBridge && typeof window.SenseysWelcomeBridge.resetGreetingTemplate === 'function') {
                            var freshJson = window.SenseysWelcomeBridge.resetGreetingTemplate();
                            try {
                                state = JSON.parse(freshJson);
                                syncUiFromState(true);
                            } catch (e) {}
                            flashSavedIndicator('🔄 Varsayılan metne dönüldü');
                        }
                    }

                    function insertTemplateTag(tag) {
                        var tplInput = document.getElementById('templateInput');
                        if (!tplInput) return;
                        var start = tplInput.selectionStart || tplInput.value.length;
                        var end = tplInput.selectionEnd || tplInput.value.length;
                        var cur = tplInput.value || '';
                        var prefix = (start > 0 && cur.charAt(start - 1) !== ' ') ? ' ' : '';
                        tplInput.value = cur.substring(0, start) + prefix + tag + cur.substring(end);
                        try {
                            tplInput.focus();
                            var pos = start + prefix.length + tag.length;
                            tplInput.setSelectionRange(pos, pos);
                        } catch (e) {}
                        window.__senseysLastInput = tplInput;
                        var titleVal = (document.getElementById('userTitleInput').value || '').trim();
                        if (window.SenseysWelcomeBridge && typeof window.SenseysWelcomeBridge.saveGreetingTemplate === 'function') {
                            applyNewStateJson(window.SenseysWelcomeBridge.saveGreetingTemplate(tplInput.value, titleVal, false));
                            flashSavedIndicator('✅ Değişken eklendi');
                        }
                    }

                    function saveExplicit() {
                        var input = document.getElementById('welcomeInput');
                        var val = (input.value || '').trim();
                        if (window.SenseysWelcomeBridge) {
                            applyNewStateJson(window.SenseysWelcomeBridge.saveMessage(val, true));
                        }
                        if (val.length > 0) {
                            flashSavedIndicator('✅ Özel metin kaydedildi');
                        }
                    }

                    function listenSmartPreview() {
                        var tplEl = document.getElementById('templateInput');
                        var tplVal = tplEl ? (tplEl.value || '').trim() : '';
                        var customVal = (document.getElementById('welcomeInput').value || '').trim();
                        var titleVal = (document.getElementById('userTitleInput').value || '').trim();
                        flashSavedIndicator('🔊 Hava durumu ve karşılama okunuyor...');
                        if (window.SenseysWelcomeBridge) {
                            if (typeof window.SenseysWelcomeBridge.testSpeakFull === 'function') {
                                window.SenseysWelcomeBridge.testSpeakFull(tplVal, customVal, titleVal);
                            } else {
                                window.SenseysWelcomeBridge.testSpeak(customVal, titleVal);
                            }
                        }
                    }

                    function stopSpeakingNow() {
                        if (window.SenseysWelcomeBridge) {
                            window.SenseysWelcomeBridge.stopSpeak();
                        }
                    }

                    function applySample(sampleText) {
                        var input = document.getElementById('welcomeInput');
                        input.value = sampleText;
                        if (window.SenseysWelcomeBridge) {
                            applyNewStateJson(window.SenseysWelcomeBridge.saveMessage(sampleText, false));
                        }
                        flashSavedIndicator('✅ Örnek metin seçildi');
                    }

                    function clearMessageInput() {
                        var input = document.getElementById('welcomeInput');
                        input.value = '';
                        try { input.focus(); } catch (e) {}
                        window.__senseysLastInput = input;
                    }

                    function startDictation(targetMode) {
                        dictationTarget = targetMode || 'custom';
                        var targetId = dictationTarget === 'city'
                            ? 'cityQueryInput'
                            : (dictationTarget === 'template' ? 'templateInput' : 'welcomeInput');
                        var input = document.getElementById(targetId);
                        if (input) {
                            try { input.focus(); } catch (e) {}
                            window.__senseysLastInput = input;
                        }
                        if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.startVoiceSearch === 'function') {
                            window.SenseysMediaBridge.startVoiceSearch('welcome');
                        }
                    }

                    function openCarKeyboard(inputId, ev) {
                        if (ev && typeof ev.stopPropagation === 'function') {
                            ev.stopPropagation();
                        }
                        var input = document.getElementById(inputId || 'welcomeInput');
                        if (input) {
                            try { input.focus(); } catch (e) {}
                            window.__senseysLastInput = input;
                        }
                        if (window.SenseysWelcomeBridge && typeof window.SenseysWelcomeBridge.openInAppKeyboard === 'function') {
                            window.SenseysWelcomeBridge.openInAppKeyboard();
                        }
                    }

                    window.__onWelcomeVoiceResult = function(spoken) {
                        if (dictationTarget === 'city') {
                            var cInput = document.getElementById('cityQueryInput');
                            if (cInput) {
                                cInput.value = spoken || '';
                                updateCityLiveSuggestions();
                            }
                            submitManualCity();
                            dictationTarget = 'custom';
                            return;
                        }
                        if (dictationTarget === 'template') {
                            var tInput = document.getElementById('templateInput');
                            if (tInput) {
                                tInput.value = spoken || '';
                                saveTemplateExplicit();
                            }
                            dictationTarget = 'custom';
                            return;
                        }
                        var input = document.getElementById('welcomeInput');
                        if (!input) return;
                        input.value = spoken;
                        if (window.SenseysWelcomeBridge) {
                            applyNewStateJson(window.SenseysWelcomeBridge.saveMessage(spoken, true));
                        }
                        flashSavedIndicator('🎤 Sesli metin kaydedildi');
                    };

                    function useAutoGpsLocation() {
                        document.getElementById('cityPickerPanel').classList.add('hidden');
                        flashSavedIndicator('📍 GPS konumu alınıyor...');
                        if (window.SenseysWelcomeBridge) {
                            window.SenseysWelcomeBridge.selectAutoLocation();
                        }
                    }

                    function renderProvinceGrid() {
                        var grid = document.getElementById('provinceGrid');
                        if (!grid) return;
                        grid.innerHTML = '';
                        var savedProv = detectCurrentSavedProvince();
                        for (var i = 0; i < trProvinces.length; i++) {
                            (function(prov) {
                                var span = document.createElement('span');
                                span.className = 'loc-pill prov-pill' + (savedProv && savedProv.p === prov.p ? ' active-loc' : '');
                                span.textContent = prov.p + ' ' + prov.n;
                                span.onclick = function() {
                                    openProvinceDistricts(prov);
                                };
                                grid.appendChild(span);
                            })(trProvinces[i]);
                        }
                    }

                    function openProvinceDistricts(prov) {
                        if (!prov) return;
                        activeBrowseProvince = prov;
                        document.getElementById('provinceBrowserBox').classList.add('hidden');
                        var dBox = document.getElementById('districtBrowserBox');
                        dBox.classList.remove('hidden');
                        document.getElementById('selectedProvinceTitle').textContent =
                            '📍 ' + prov.p + ' ' + prov.n + ' — İlçe Seçin (' + prov.d.length + ' ilçe):';

                        var grid = document.getElementById('districtGrid');
                        grid.innerHTML = '';

                        var rawSavedLabel = (state && (state.manualCityName || state.locationLabel)) || '';
                        var savedParts = rawSavedLabel.split(',');
                        var savedPrimaryNorm = normTr(savedParts[0] || '');
                        var isProvCenterActive = (savedPrimaryNorm === normTr(prov.n));

                        var centerBtn = document.createElement('span');
                        centerBtn.className = 'loc-pill prov-pill' + (isProvCenterActive ? ' active-loc' : '');
                        centerBtn.textContent = (isProvCenterActive ? '✅ ' : '🏙️ ') + prov.n + ' (İl Merkezi)';
                        centerBtn.onclick = function() {
                            selectCityWithProvince(prov.n, prov.n);
                        };
                        grid.appendChild(centerBtn);

                        for (var i = 0; i < prov.d.length; i++) {
                            (function(distName) {
                                var isDistActive = (savedPrimaryNorm === normTr(distName) && normTr(distName) !== 'merkez');
                                var pill = document.createElement('span');
                                pill.className = 'loc-pill dist-pill' + (isDistActive ? ' active-loc' : '');
                                pill.textContent = (isDistActive ? '✅ ' : '🏘️ ') + distName;
                                pill.onclick = function() {
                                    var actualQuery = (normTr(distName) === 'merkez') ? prov.n : distName;
                                    selectCityWithProvince(actualQuery, prov.n);
                                };
                                grid.appendChild(pill);
                            })(prov.d[i]);
                        }
                    }

                    function showAllProvincesView() {
                        activeBrowseProvince = null;
                        document.getElementById('districtBrowserBox').classList.add('hidden');
                        document.getElementById('provinceBrowserBox').classList.remove('hidden');
                        renderProvinceGrid();
                    }

                    function clearCitySearchInput() {
                        var inp = document.getElementById('cityQueryInput');
                        if (!inp) return;
                        inp.value = '';
                        updateCityLiveSuggestions();
                        try { inp.focus(); } catch (e) {}
                        window.__senseysLastInput = inp;
                    }

                    function updateCityLiveSuggestions() {
                        var inp = document.getElementById('cityQueryInput');
                        var wrap = document.getElementById('cityLiveSuggestionsWrap');
                        var box = document.getElementById('cityLiveSuggestions');
                        if (!inp || !wrap || !box) return;

                        var q = normTr(inp.value || '');
                        if (!q) {
                            wrap.classList.add('hidden');
                            box.innerHTML = '';
                            return;
                        }

                        var tokens = q.split(' ').filter(function(t) { return t.length > 0; });
                        var matches = [];

                        for (var i = 0; i < trProvinces.length; i++) {
                            var prov = trProvinces[i];
                            var pNorm = normTr(prov.n);

                            // İl eşleşmesi
                            if (pNorm.indexOf(q) === 0 || (tokens.length === 1 && pNorm.indexOf(tokens[0]) !== -1) || prov.p === q) {
                                matches.push({
                                    type: 'prov',
                                    prov: prov,
                                    dist: null,
                                    score: (pNorm === q || prov.p === q) ? 1000 : (pNorm.indexOf(q) === 0 ? 800 : 500)
                                });
                            }

                            // İlçe eşleşmeleri ("alaşehir", "alasehir", "manisa alaşehir", "alaşehir manisa" vb.)
                            for (var j = 0; j < prov.d.length; j++) {
                                var dName = prov.d[j];
                                var dNorm = normTr(dName);
                                var combo1 = pNorm + ' ' + dNorm;
                                var combo2 = dNorm + ' ' + pNorm;

                                var matched = false;
                                var sc = 0;
                                if (dNorm === q || combo1 === q || combo2 === q) {
                                    matched = true;
                                    sc = 980;
                                } else if (dNorm.indexOf(q) === 0 || combo1.indexOf(q) === 0 || combo2.indexOf(q) === 0) {
                                    matched = true;
                                    sc = 760;
                                } else if (tokens.length >= 2) {
                                    var allFound = true;
                                    for (var k = 0; k < tokens.length; k++) {
                                        if (combo1.indexOf(tokens[k]) === -1) {
                                            allFound = false;
                                            break;
                                        }
                                    }
                                    if (allFound) {
                                        matched = true;
                                        sc = 720;
                                    }
                                } else if (q.length >= 2 && dNorm.indexOf(q) !== -1) {
                                    matched = true;
                                    sc = 450;
                                }

                                if (matched) {
                                    matches.push({
                                        type: 'dist',
                                        prov: prov,
                                        dist: dName,
                                        score: sc
                                    });
                                }
                            }
                        }

                        matches.sort(function(a, b) { return b.score - a.score; });
                        var topMatches = matches.slice(0, 24);
                        box.innerHTML = '';

                        if (topMatches.length === 0) {
                            wrap.classList.add('hidden');
                            return;
                        }

                        wrap.classList.remove('hidden');
                        for (var m = 0; m < topMatches.length; m++) {
                            (function(item) {
                                var el = document.createElement('span');
                                if (item.type === 'prov') {
                                    el.className = 'loc-pill prov-pill';
                                    el.textContent = '🏙️ ' + item.prov.n + ' (İlçeleri Gör / Merkez)';
                                    el.onclick = function() {
                                        document.getElementById('cityQueryInput').value = '';
                                        updateCityLiveSuggestions();
                                        openProvinceDistricts(item.prov);
                                    };
                                } else {
                                    el.className = 'loc-pill dist-pill';
                                    var disp = (normTr(item.dist) === 'merkez')
                                        ? (item.prov.n + ' (İl Merkezi)')
                                        : (item.dist + ', ' + item.prov.n);
                                    el.textContent = '📍 ' + disp;
                                    el.onclick = function() {
                                        var qPlace = (normTr(item.dist) === 'merkez') ? item.prov.n : item.dist;
                                        selectCityWithProvince(qPlace, item.prov.n);
                                    };
                                }
                                box.appendChild(el);
                            })(topMatches[m]);
                        }
                    }

                    function selectCityWithProvince(placeName, provinceName) {
                        var disp = (provinceName && normTr(placeName) !== normTr(provinceName))
                            ? (placeName + ', ' + provinceName)
                            : placeName;
                        flashSavedIndicator('🔍 "' + disp + '" ayarlanıyor...');
                        if (window.SenseysWelcomeBridge) {
                            if (typeof window.SenseysWelcomeBridge.searchAndSetCityWithProvince === 'function') {
                                window.SenseysWelcomeBridge.searchAndSetCityWithProvince(placeName, provinceName || '');
                            } else {
                                window.SenseysWelcomeBridge.searchAndSetCity(disp);
                            }
                        }
                        document.getElementById('cityQueryInput').value = '';
                        updateCityLiveSuggestions();
                        document.getElementById('cityPickerPanel').classList.add('hidden');
                    }

                    window.jumpToCityPicker = function() {
                        if (!state.weatherMasterEnabled) {
                            toggleWeatherMaster();
                        }
                        var panel = document.getElementById('cityPickerPanel');
                        if (panel && panel.classList.contains('hidden')) {
                            toggleCityPicker();
                        }
                        if (panel && typeof panel.scrollIntoView === 'function') {
                            try { panel.scrollIntoView({ behavior: 'smooth', block: 'center' }); } catch (e) { panel.scrollIntoView(); }
                        }
                    };

                    function toggleCityPicker() {
                        var panel = document.getElementById('cityPickerPanel');
                        panel.classList.toggle('hidden');
                        if (!panel.classList.contains('hidden')) {
                            var inp = document.getElementById('cityQueryInput');
                            inp.value = '';
                            updateCityLiveSuggestions();
                            var currentProv = detectCurrentSavedProvince();
                            if (currentProv) {
                                openProvinceDistricts(currentProv);
                            } else {
                                showAllProvincesView();
                            }
                        }
                    }

                    function submitManualCity() {
                        var q = (document.getElementById('cityQueryInput').value || '').trim();
                        if (!q) return;
                        var provHint = activeBrowseProvince ? activeBrowseProvince.n : '';
                        // Eğer yazılan metin doğrudan başka bir ili veya başka ilin tekil ilçesini içeriyorsa il ipucunu zorlama
                        var qNorm = normTr(q);
                        if (provHint) {
                            var foundInActive = false;
                            if (normTr(provHint) === qNorm || qNorm === 'merkez') {
                                foundInActive = true;
                            } else {
                                for (var i = 0; i < activeBrowseProvince.d.length; i++) {
                                    if (normTr(activeBrowseProvince.d[i]) === qNorm) {
                                        foundInActive = true;
                                        break;
                                    }
                                }
                            }
                            if (!foundInActive) {
                                provHint = '';
                            }
                        }
                        flashSavedIndicator('🔍 "' + q + '" aranıyor...');
                        if (window.SenseysWelcomeBridge) {
                            if (provHint && typeof window.SenseysWelcomeBridge.searchAndSetCityWithProvince === 'function') {
                                window.SenseysWelcomeBridge.searchAndSetCityWithProvince(q, provHint);
                            } else {
                                window.SenseysWelcomeBridge.searchAndSetCity(q);
                            }
                        }
                        document.getElementById('cityQueryInput').value = '';
                        updateCityLiveSuggestions();
                        document.getElementById('cityPickerPanel').classList.add('hidden');
                    }

                    function quickSelectCity(cityName) {
                        selectCityWithProvince(cityName, '');
                    }

                    function refreshWeather() {
                        flashSavedIndicator('🔄 Hava durumu güncelleniyor...');
                        if (window.SenseysWelcomeBridge) {
                            window.SenseysWelcomeBridge.refreshWeatherNow();
                        }
                    }

                    function selectTriggerMode(mode) {
                        if (window.SenseysWelcomeBridge) {
                            applyNewStateJson(window.SenseysWelcomeBridge.setTriggerMode(mode));
                        }
                        flashSavedIndicator('✅ Çalışma modu güncellendi');
                    }

                    function selectDelay(sec) {
                        if (window.SenseysWelcomeBridge) {
                            applyNewStateJson(window.SenseysWelcomeBridge.setDelaySeconds(sec));
                        }
                        flashSavedIndicator('✅ Süre güncellendi');
                    }

                    (function initPage() {
                        try {
                            if (window.SenseysWelcomeBridge && typeof window.SenseysWelcomeBridge.getSettingsJson === 'function') {
                                var fresh = JSON.parse(window.SenseysWelcomeBridge.getSettingsJson());
                                if (fresh) state = fresh;
                            }
                        } catch (e) {}

                        var msgInput = document.getElementById('welcomeInput');
                        var tplInput = document.getElementById('templateInput');
                        var titleInput = document.getElementById('userTitleInput');
                        var cityInput = document.getElementById('cityQueryInput');
                        var tplSaveTimer = null;

                        [msgInput, tplInput, titleInput, cityInput].forEach(function(el) {
                            if (!el) return;
                            el.addEventListener('focus', function() {
                                window.__senseysLastInput = el;
                            });
                        });

                        if (tplInput) {
                            tplInput.addEventListener('input', function() {
                                if (tplSaveTimer) clearTimeout(tplSaveTimer);
                                tplSaveTimer = setTimeout(function() {
                                    var curTpl = (tplInput.value || '').trim();
                                    var curTitle = (titleInput.value || '').trim();
                                    if (curTpl.length > 0 && window.SenseysWelcomeBridge && typeof window.SenseysWelcomeBridge.saveGreetingTemplate === 'function') {
                                        applyNewStateJson(window.SenseysWelcomeBridge.saveGreetingTemplate(curTpl, curTitle, false));
                                        flashSavedIndicator('✅ Şablon otomatik kaydedildi');
                                    }
                                }, 400);
                            });
                        }

                        if (cityInput) {
                            cityInput.addEventListener('input', function() {
                                updateCityLiveSuggestions();
                            });
                            cityInput.addEventListener('keydown', function(ev) {
                                if (ev.key === 'Enter' || ev.keyCode === 13) {
                                    ev.preventDefault();
                                    submitManualCity();
                                }
                            });
                        }

                        renderProvinceGrid();

                        msgInput.addEventListener('input', function() {
                            if (autoSaveTimer) clearTimeout(autoSaveTimer);
                            autoSaveTimer = setTimeout(function() {
                                var currentVal = (msgInput.value || '').trim();
                                if (currentVal.length > 0 && window.SenseysWelcomeBridge) {
                                    applyNewStateJson(window.SenseysWelcomeBridge.saveMessage(currentVal, false));
                                    flashSavedIndicator('✅ Otomatik kaydedildi');
                                }
                            }, 350);
                        });

                        titleInput.addEventListener('input', function() {
                            if (titleSaveTimer) clearTimeout(titleSaveTimer);
                            titleSaveTimer = setTimeout(function() {
                                var val = (titleInput.value || '').trim();
                                if (window.SenseysWelcomeBridge) {
                                    applyNewStateJson(window.SenseysWelcomeBridge.saveUserTitle(val, false));
                                    flashSavedIndicator('✅ Hitap kaydedildi');
                                }
                            }, 350);
                        });

                        syncUiFromState(true);
                    })();
                </script>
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
                    input, textarea {
                        user-select: text !important;
                        -webkit-user-select: text !important;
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
                                <button class="icon-btn" onclick="location.href='senseys://settings'" title="Tüm Ayarlar ve Kontrol Merkezi">⚙️</button>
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

    private fun buildPhoneAppsHubHtml(): String {
        val ctx = rootView.context
        val isCarActivity = ctx is CarBrowserActivity
        val diag = AndroidAutoManager.inspectStatus(ctx)
        val a11yOn = PhoneControlAccessibilityService.isRunning()
        val shizukuOn = diag.isShizukuRunning && diag.isShizukuPermissionGranted
        val touchReady = a11yOn || shizukuOn
        val pocketDim = PhoneAppsManager.isPocketDimEnabled(ctx)

        return """
            <!DOCTYPE html>
            <html lang="tr">
            <head>
                <meta charset="UTF-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                <title>Telefon Uygulamaları</title>
                <style>
                    * {
                        box-sizing: border-box;
                        margin: 0;
                        padding: 0;
                        user-select: none;
                        -webkit-user-select: none;
                        -webkit-tap-highlight-color: transparent;
                    }
                    input {
                        user-select: text !important;
                        -webkit-user-select: text !important;
                    }
                    html, body {
                        width: 100%;
                        min-height: 100%;
                        background: radial-gradient(circle at top, #172554 0%, #0b0f19 78%);
                        color: #f8fafc;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                    }
                    body {
                        padding: 14px 14px 36px 14px;
                        display: flex;
                        justify-content: center;
                    }
                    .wrap {
                        width: 100%;
                        max-width: 1040px;
                        display: flex;
                        flex-direction: column;
                        gap: 12px;
                    }
                    .header-bar {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 10px;
                        flex-wrap: wrap;
                        background: rgba(30, 41, 59, 0.72);
                        border: 1px solid rgba(148, 163, 184, 0.22);
                        border-radius: 18px;
                        padding: 12px 15px;
                    }
                    .h-title {
                        font-size: 18px;
                        font-weight: 800;
                        color: #ffffff;
                    }
                    .h-sub {
                        font-size: 12px;
                        color: #94a3b8;
                        margin-top: 2px;
                    }
                    .h-actions {
                        display: flex;
                        align-items: center;
                        gap: 8px;
                        flex-wrap: wrap;
                    }
                    .pill-btn {
                        padding: 9px 13px;
                        border-radius: 12px;
                        border: 1px solid rgba(255, 255, 255, 0.16);
                        background: rgba(255, 255, 255, 0.08);
                        color: #ffffff;
                        font-size: 12.5px;
                        font-weight: 800;
                        text-decoration: none;
                        cursor: pointer;
                        display: inline-flex;
                        align-items: center;
                        gap: 6px;
                    }
                    .pill-btn:active {
                        transform: scale(0.97);
                    }
                    .pill-mirror {
                        background: linear-gradient(135deg, #2563eb 0%, #4f46e5 100%);
                        border-color: rgba(147, 197, 253, 0.55);
                    }
                    .controls-strip {
                        display: grid;
                        grid-template-columns: repeat(2, minmax(0, 1fr));
                        gap: 10px;
                    }
                    .ctrl-card {
                        background: rgba(15, 23, 42, 0.85);
                        border: 1px solid rgba(255, 255, 255, 0.11);
                        border-radius: 16px;
                        padding: 12px 14px;
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 10px;
                    }
                    .ctrl-title {
                        font-size: 13.5px;
                        font-weight: 800;
                        color: #f1f5f9;
                    }
                    .ctrl-desc {
                        font-size: 11.5px;
                        color: #94a3b8;
                        margin-top: 2px;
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
                        cursor: pointer;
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
                    }
                    .search-bar {
                        display: flex;
                        align-items: center;
                        gap: 8px;
                        background: rgba(15, 23, 42, 0.9);
                        border: 1px solid rgba(96, 165, 250, 0.35);
                        border-radius: 15px;
                        padding: 8px 10px;
                    }
                    .search-inp {
                        flex: 1;
                        min-width: 120px;
                        background: transparent;
                        border: none;
                        color: #ffffff;
                        font-size: 15px;
                        font-weight: 700;
                        outline: none;
                        padding: 6px;
                    }
                    .sec-heading {
                        font-size: 13px;
                        font-weight: 800;
                        color: #93c5fd;
                        padding: 2px 4px;
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                    }
                    .apps-grid {
                        display: grid;
                        grid-template-columns: repeat(auto-fill, minmax(112px, 1fr));
                        gap: 10px;
                    }
                    .app-tile {
                        position: relative;
                        background: rgba(30, 41, 59, 0.68);
                        border: 1px solid rgba(255, 255, 255, 0.09);
                        border-radius: 16px;
                        padding: 13px 8px 11px 8px;
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        gap: 8px;
                        cursor: pointer;
                        text-align: center;
                        transition: transform 0.12s ease, background 0.12s ease;
                    }
                    .app-tile:active {
                        transform: scale(0.95);
                        background: rgba(59, 130, 246, 0.25);
                    }
                    .app-tile.pinned {
                        border-color: rgba(250, 204, 21, 0.45);
                        background: linear-gradient(180deg, rgba(30, 58, 138, 0.55) 0%, rgba(15, 23, 42, 0.85) 100%);
                    }
                    .app-icon {
                        width: 50px;
                        height: 50px;
                        border-radius: 13px;
                        object-fit: contain;
                        background: rgba(255, 255, 255, 0.06);
                    }
                    .app-icon-fallback {
                        width: 50px;
                        height: 50px;
                        border-radius: 13px;
                        background: linear-gradient(135deg, #3b82f6 0%, #1d4ed8 100%);
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-size: 22px;
                        font-weight: 800;
                        color: #ffffff;
                    }
                    .app-name {
                        font-size: 12.5px;
                        font-weight: 700;
                        color: #f1f5f9;
                        line-height: 1.25;
                        max-width: 100%;
                        display: -webkit-box;
                        -webkit-line-clamp: 2;
                        -webkit-box-orient: vertical;
                        overflow: hidden;
                    }
                    .pin-star {
                        position: absolute;
                        top: 6px;
                        right: 6px;
                        width: 24px;
                        height: 24px;
                        border-radius: 50%;
                        background: rgba(15, 23, 42, 0.65);
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-size: 12px;
                        color: #94a3b8;
                    }
                    .app-tile.pinned .pin-star {
                        color: #facc15;
                    }
                    .loading-box {
                        padding: 28px;
                        text-align: center;
                        color: #cbd5e1;
                        font-size: 14px;
                        font-weight: 700;
                        background: rgba(15, 23, 42, 0.6);
                        border-radius: 16px;
                    }
                    .hidden {
                        display: none !important;
                    }
                    @media (max-width: 680px) {
                        .controls-strip {
                            grid-template-columns: 1fr;
                        }
                        .apps-grid {
                            grid-template-columns: repeat(auto-fill, minmax(96px, 1fr));
                        }
                    }
                </style>
            </head>
            <body>
                <div class="wrap">
                    <div class="header-bar">
                        <div>
                            <div class="h-title">📱 Telefondaki Uygulamalarım</div>
                            <div class="h-sub">Uygulamaya dokunduğunuzda browser ekranında açılır • Otomatik uyanık tutma aktif</div>
                        </div>
                        <div class="h-actions">
                            <button type="button" class="pill-btn pill-mirror" onclick="openDirectPhoneMirror()">
                                📲 Telefon Ana Ekranını Yansıt
                            </button>
                            <a class="pill-btn" href="senseys://home">🏠 Ana Ekran</a>
                        </div>
                    </div>

                    <div class="controls-strip">
                        <!-- Dokunmatik Kontrol Durumu -->
                        <div class="ctrl-card">
                            <div>
                                <div id="touchStatusTitle" class="ctrl-title">
                                    ${if (touchReady) "✅ Araçtan Dokunmatik Kontrol Hazır" else "⚠️ Dokunmatik Kontrol İzni Gerekli"}
                                </div>
                                <div id="touchStatusDesc" class="ctrl-desc">
                                    ${escapeHtmlText(PhoneAppsManager.getTouchControlMethodLabel(ctx))}
                                </div>
                            </div>
                            ${if (!a11yOn) """
                            <button type="button" class="pill-btn" style="background:rgba(59,130,246,0.25); border-color:rgba(96,165,250,0.5); white-space:nowrap;" onclick="enableTouchAccessibility()">
                                👆 İzin Aç
                            </button>
                            """ else """
                            <span style="font-size:12px; font-weight:800; color:#69f0ae; white-space:nowrap;">AKTİF</span>
                            """}
                        </div>

                        <!-- Cep / Ekran Karartma Modu -->
                        <div class="ctrl-card" style="cursor:pointer;" onclick="togglePocketDim()">
                            <div>
                                <div class="ctrl-title">🌑 Telefon Ekranını Karart (Cep Modu)</div>
                                <div class="ctrl-desc">Yansıtma sırasında telefon uyanık kalır, ışığı en düşüğe iner (ısınmaz &amp; göz almaz).</div>
                            </div>
                            <span id="pocketDimSwitch" class="switch ${if (pocketDim) "on" else "off"}"><span class="knob"></span></span>
                        </div>
                    </div>

                    <!-- Uygulama Arama Çubuğu -->
                    <div class="search-bar">
                        <span>🔍</span>
                        <input id="appSearchInput" type="text" class="search-inp" placeholder="Uygulama ara (Örn: WhatsApp, Haritalar, Yandex, Spotify, E-Devlet)..." />
                        <button type="button" class="pill-btn" style="padding:7px 10px;" onclick="clearAppSearch()">✕</button>
                        <button type="button" class="pill-btn" style="padding:7px 10px;" onclick="startAppVoiceSearch()">🎤</button>
                        <button type="button" class="pill-btn" data-keep-kb="1" style="padding:7px 10px;" onclick="openAppsCarKeyboard(event)">⌨️</button>
                    </div>

                    <!-- Son Açılanlar / Sabitlenenler -->
                    <div id="recentsSection" class="hidden" style="display:flex; flex-direction:column; gap:8px;">
                        <div class="sec-heading">
                            <span>⚡ Hızlı Erişim (Sabitlenen &amp; Son Açılanlar)</span>
                            <span style="font-size:11px; color:#94a3b8;">Sabitlemek için ★ simgesine dokunun</span>
                        </div>
                        <div id="recentsGrid" class="apps-grid"></div>
                    </div>

                    <!-- Tüm Yüklü Uygulamalar -->
                    <div style="display:flex; flex-direction:column; gap:8px;">
                        <div class="sec-heading">
                            <span id="allAppsTitle">📲 Yüklü Uygulamalar Yükleniyor...</span>
                        </div>
                        <div id="loadingIndicator" class="loading-box">⏳ Telefondaki uygulamalar listeleniyor...</div>
                        <div id="allAppsGrid" class="apps-grid"></div>
                    </div>
                </div>

                <script>
                    var allApps = [];
                    var pocketDimOn = $pocketDim;
                    var isCarProjected = $isCarActivity;

                    function normTr(str) {
                        if (!str) return '';
                        var map = {'İ':'i','I':'i','ı':'i','Ş':'s','ş':'s','Ğ':'g','ğ':'g','Ü':'u','ü':'u','Ö':'o','ö':'o','Ç':'c','ç':'c'};
                        var out = '';
                        for (var i = 0; i < str.length; i++) {
                            var c = str.charAt(i);
                            out += (map[c] !== undefined) ? map[c] : c.toLowerCase();
                        }
                        return out.trim();
                    }

                    function esc(s) {
                        return String(s || '')
                            .replace(/&/g, '&amp;')
                            .replace(/</g, '&lt;')
                            .replace(/>/g, '&gt;')
                            .replace(/"/g, '&quot;');
                    }

                    function buildTileHtml(app) {
                        var firstChar = esc((app.name || '?').charAt(0).toUpperCase());
                        var iconPart = app.icon
                            ? '<img class="app-icon" src="' + app.icon + '" alt="" />'
                            : '<div class="app-icon-fallback">' + firstChar + '</div>';
                        var pinCls = app.pinned ? ' pinned' : '';
                        var starChar = app.pinned ? '★' : '☆';
                        return '<div class="app-tile' + pinCls + '" onclick="openApp(\'' + esc(app.pkg) + '\')">' +
                            '<span class="pin-star" onclick="togglePinApp(\'' + esc(app.pkg) + '\', event)" title="Sabitle">' + starChar + '</span>' +
                            iconPart +
                            '<div class="app-name">' + esc(app.name) + '</div>' +
                            '</div>';
                    }

                    function renderApps() {
                        var q = normTr(document.getElementById('appSearchInput').value || '');
                        var recSec = document.getElementById('recentsSection');
                        var recGrid = document.getElementById('recentsGrid');
                        var allGrid = document.getElementById('allAppsGrid');
                        var titleEl = document.getElementById('allAppsTitle');

                        var filtered = [];
                        for (var i = 0; i < allApps.length; i++) {
                            var a = allApps[i];
                            if (!q || normTr(a.name).indexOf(q) !== -1 || normTr(a.pkg).indexOf(q) !== -1) {
                                filtered.push(a);
                            }
                        }

                        if (!q) {
                            var quick = allApps.filter(function(x) { return x.pinned || (x.recentIdx !== undefined && x.recentIdx >= 0); });
                            quick.sort(function(a, b) {
                                if (a.pinned !== b.pinned) return a.pinned ? -1 : 1;
                                return (a.recentIdx || 99) - (b.recentIdx || 99);
                            });
                            quick = quick.slice(0, 8);
                            if (quick.length > 0) {
                                recSec.classList.remove('hidden');
                                recGrid.innerHTML = quick.map(buildTileHtml).join('');
                            } else {
                                recSec.classList.add('hidden');
                                recGrid.innerHTML = '';
                            }
                        } else {
                            recSec.classList.add('hidden');
                        }

                        titleEl.textContent = q
                            ? ('🔍 Eşleşen Uygulamalar (' + filtered.length + ')')
                            : ('📲 Tüm Yüklü Uygulamalar (' + filtered.length + ')');
                        allGrid.innerHTML = filtered.map(buildTileHtml).join('');
                    }

                    window.__onPhoneAppsLoaded = function(rawJson) {
                        document.getElementById('loadingIndicator').classList.add('hidden');
                        try {
                            var data = typeof rawJson === 'string' ? JSON.parse(rawJson) : rawJson;
                            allApps = (data && data.apps) ? data.apps : [];
                            if (data && data.pocketDimEnabled !== undefined) {
                                pocketDimOn = !!data.pocketDimEnabled;
                                document.getElementById('pocketDimSwitch').className = pocketDimOn ? 'switch on' : 'switch off';
                            }
                            if (data && data.touchMethodLabel) {
                                document.getElementById('touchStatusDesc').textContent = data.touchMethodLabel;
                                document.getElementById('touchStatusTitle').textContent = data.touchReady
                                    ? '✅ Araçtan Dokunmatik Kontrol Hazır'
                                    : '⚠️ Dokunmatik Kontrol İzni Gerekli';
                            }
                        } catch (e) {}
                        renderApps();
                    };

                    window.openApp = function(pkg) {
                        if (window.SenseysAppsBridge) {
                            window.SenseysAppsBridge.launchApp(pkg, true);
                        }
                    };

                    window.openDirectPhoneMirror = function() {
                        if (window.SenseysAppsBridge) {
                            window.SenseysAppsBridge.startFullMirror();
                        }
                    };

                    window.togglePinApp = function(pkg, ev) {
                        if (ev && ev.stopPropagation) ev.stopPropagation();
                        if (!window.SenseysAppsBridge) return;
                        var nowPinned = window.SenseysAppsBridge.togglePin(pkg);
                        for (var i = 0; i < allApps.length; i++) {
                            if (allApps[i].pkg === pkg) {
                                allApps[i].pinned = !!nowPinned;
                                break;
                            }
                        }
                        renderApps();
                    };

                    window.togglePocketDim = function() {
                        if (!window.SenseysAppsBridge) return;
                        var next = !pocketDimOn;
                        pocketDimOn = !!window.SenseysAppsBridge.setPocketDim(next);
                        document.getElementById('pocketDimSwitch').className = pocketDimOn ? 'switch on' : 'switch off';
                    };

                    window.enableTouchAccessibility = function() {
                        if (window.SenseysAppsBridge) {
                            window.SenseysAppsBridge.openAccessibilitySettings();
                        }
                    };

                    window.clearAppSearch = function() {
                        var inp = document.getElementById('appSearchInput');
                        inp.value = '';
                        renderApps();
                        try { inp.focus(); } catch (e) {}
                        window.__senseysLastInput = inp;
                    };

                    window.startAppVoiceSearch = function() {
                        var inp = document.getElementById('appSearchInput');
                        try { inp.focus(); } catch (e) {}
                        window.__senseysLastInput = inp;
                        if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.startVoiceSearch === 'function') {
                            window.SenseysMediaBridge.startVoiceSearch('apps_search');
                        }
                    };

                    window.__onAppsVoiceSearch = function(spoken) {
                        var inp = document.getElementById('appSearchInput');
                        if (!inp) return;
                        inp.value = spoken || '';
                        renderApps();
                    };

                    window.openAppsCarKeyboard = function(ev) {
                        if (ev && ev.stopPropagation) ev.stopPropagation();
                        var inp = document.getElementById('appSearchInput');
                        if (inp) {
                            try { inp.focus(); } catch (e) {}
                            window.__senseysLastInput = inp;
                        }
                        if (window.SenseysAppsBridge) {
                            window.SenseysAppsBridge.openInAppKeyboard();
                        }
                    };

                    (function initAppsHub() {
                        var inp = document.getElementById('appSearchInput');
                        if (inp) {
                            inp.addEventListener('focus', function() { window.__senseysLastInput = inp; });
                            inp.addEventListener('input', function() { renderApps(); });
                        }
                        if (window.SenseysAppsBridge && typeof window.SenseysAppsBridge.loadAppsAsync === 'function') {
                            window.SenseysAppsBridge.loadAppsAsync();
                        }
                    })();
                </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun buildLocalMusicHubHtml(): String {
        return """
            <!DOCTYPE html>
            <html lang="tr">
            <head>
                <meta charset="UTF-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0, minimum-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                <title>Telefondaki Müzikler</title>
                <style>
                    * {
                        box-sizing: border-box;
                        margin: 0;
                        padding: 0;
                        user-select: none;
                        -webkit-user-select: none;
                        -webkit-tap-highlight-color: transparent;
                    }
                    input {
                        user-select: text !important;
                        -webkit-user-select: text !important;
                    }
                    html, body {
                        width: 100%;
                        height: 100%;
                        max-width: 100vw;
                        overflow: hidden;
                        background: radial-gradient(circle at top left, #2e1065 0%, #0b0f19 72%);
                        color: #f8fafc;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                    }
                    .shell {
                        position: fixed;
                        inset: 0;
                        width: 100%;
                        height: 100%;
                        max-width: 100vw;
                        overflow: hidden;
                        display: flex;
                        flex-direction: column;
                        padding: 6px 8px 8px 8px;
                        gap: 6px;
                    }

                    /* Tek Sıra Sabit Üst Menü */
                    .music-topbar {
                        height: 42px;
                        min-height: 42px;
                        max-height: 42px;
                        width: 100%;
                        min-width: 0;
                        flex-shrink: 0;
                        display: flex;
                        flex-direction: row;
                        align-items: center;
                        justify-content: space-between;
                        flex-wrap: nowrap;
                        gap: 6px;
                        background: rgba(15, 23, 42, 0.9);
                        border: 1px solid rgba(167, 139, 250, 0.26);
                        border-radius: 13px;
                        padding: 0 8px;
                        overflow: hidden;
                    }
                    .top-left {
                        display: flex;
                        align-items: center;
                        gap: 6px;
                        flex: 1;
                        min-width: 0;
                        overflow: hidden;
                    }
                    .top-right {
                        display: flex;
                        align-items: center;
                        gap: 6px;
                        flex-shrink: 0;
                    }
                    .icon-btn {
                        width: 34px;
                        height: 32px;
                        border-radius: 9px;
                        border: 1px solid rgba(255, 255, 255, 0.16);
                        background: rgba(255, 255, 255, 0.09);
                        color: #ffffff;
                        font-size: 14px;
                        font-weight: 800;
                        text-decoration: none;
                        cursor: pointer;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        flex-shrink: 0;
                    }
                    .icon-btn:active, .bar-btn:active {
                        transform: scale(0.95);
                    }
                    .bar-btn {
                        height: 32px;
                        padding: 0 10px;
                        border-radius: 9px;
                        border: 1px solid rgba(255, 255, 255, 0.16);
                        background: rgba(255, 255, 255, 0.08);
                        color: #ffffff;
                        font-size: 12px;
                        font-weight: 800;
                        white-space: nowrap;
                        cursor: pointer;
                        display: inline-flex;
                        align-items: center;
                        gap: 5px;
                        flex-shrink: 0;
                    }
                    .bar-btn-folder {
                        background: linear-gradient(135deg, #7c3aed 0%, #4f46e5 100%);
                        border-color: rgba(196, 181, 253, 0.55);
                    }
                    .scope-selector {
                        height: 32px;
                        padding: 0 10px;
                        border-radius: 9px;
                        background: rgba(124, 58, 237, 0.22);
                        border: 1px solid rgba(196, 181, 253, 0.45);
                        color: #ede9fe;
                        font-size: 12px;
                        font-weight: 800;
                        display: inline-flex;
                        align-items: center;
                        gap: 5px;
                        min-width: 0;
                        max-width: 100%;
                        cursor: pointer;
                        overflow: hidden;
                    }
                    .scope-selector-label {
                        overflow: hidden;
                        text-overflow: ellipsis;
                        white-space: nowrap;
                        min-width: 0;
                    }

                    /* Ana Gövde: Yatayda Sol Player + Sağ Liste, Dikeyde Üst Player + Alt Liste */
                    .music-body {
                        flex: 1;
                        min-height: 0;
                        width: 100%;
                        min-width: 0;
                        display: flex;
                        flex-direction: row;
                        gap: 8px;
                        overflow: hidden;
                    }

                    /* Sol Taraf: Player Kartı (Spotify Tarzı Tam Kapak Arka Plan + Şeffaf Kontroller) */
                    .player-pane {
                        position: relative;
                        isolation: isolate;
                        width: clamp(250px, 38vw, 380px);
                        flex-shrink: 0;
                        min-width: 0;
                        height: 100%;
                        min-height: 0;
                        background: linear-gradient(180deg, rgba(30, 27, 75, 0.92) 0%, rgba(15, 23, 42, 0.96) 100%);
                        border: 1px solid rgba(167, 139, 250, 0.28);
                        border-radius: 16px;
                        padding: clamp(9px, 1.8vh, 14px) 13px;
                        display: flex;
                        flex-direction: column;
                        justify-content: space-between;
                        gap: clamp(4px, 1vh, 8px);
                        overflow: hidden;
                        touch-action: manipulation;
                    }
                    .player-bg-art {
                        position: absolute;
                        inset: 0;
                        z-index: 0;
                        pointer-events: none;
                        opacity: 0;
                        transition: opacity 0.35s ease;
                        overflow: hidden;
                        border-radius: inherit;
                    }
                    .player-pane.has-cover-art .player-bg-art {
                        opacity: 1;
                    }
                    .player-bg-art img {
                        width: 100%;
                        height: 100%;
                        object-fit: cover;
                        object-position: center;
                        display: block;
                    }
                    .player-bg-scrim {
                        position: absolute;
                        inset: 0;
                        background: linear-gradient(
                            180deg,
                            rgba(6, 9, 20, 0.56) 0%,
                            rgba(6, 9, 20, 0.14) 44%,
                            rgba(6, 9, 20, 0.78) 100%
                        );
                    }
                    .art-row {
                        position: relative;
                        z-index: 2;
                        display: flex;
                        align-items: center;
                        gap: 10px;
                        width: 100%;
                        min-width: 0;
                        flex-shrink: 0;
                    }
                    .art-box {
                        width: clamp(46px, 12vh, 62px);
                        height: clamp(46px, 12vh, 62px);
                        border-radius: 14px;
                        background: linear-gradient(135deg, #6d28d9 0%, #1e40af 100%);
                        border: 1px solid rgba(255, 255, 255, 0.18);
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-size: clamp(22px, 5vh, 28px);
                        overflow: hidden;
                        flex-shrink: 0;
                        box-shadow: 0 6px 18px rgba(0, 0, 0, 0.42);
                    }
                    .player-pane.has-cover-art .art-box {
                        display: none;
                    }
                    .now-meta {
                        flex: 1;
                        min-width: 0;
                        display: flex;
                        flex-direction: column;
                        justify-content: center;
                        gap: 3px;
                        overflow: hidden;
                    }
                    .now-title-viewport {
                        width: 100%;
                        min-width: 0;
                        overflow: hidden;
                        white-space: nowrap;
                        font-size: clamp(15px, 3vh, 18px);
                        font-weight: 800;
                        color: #ffffff;
                        line-height: 1.25;
                        text-shadow: 0 2px 10px rgba(0, 0, 0, 0.85);
                    }
                    .now-artist {
                        font-size: 12.5px;
                        font-weight: 700;
                        color: #ddd6fe;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                        text-shadow: 0 1px 8px rgba(0, 0, 0, 0.85);
                    }
                    .player-fs-btn {
                        width: 30px;
                        height: 30px;
                        border-radius: 9px;
                        border: 1px solid rgba(255, 255, 255, 0.22);
                        background: rgba(15, 23, 42, 0.42);
                        backdrop-filter: blur(8px);
                        -webkit-backdrop-filter: blur(8px);
                        color: #f8fafc;
                        font-size: 14px;
                        font-weight: 800;
                        cursor: pointer;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        flex-shrink: 0;
                    }
                    .player-fs-btn:active {
                        transform: scale(0.92);
                    }

                    /* Müzik Ritim Görselleştirici: Yalnızca Büyütülmüş Çok Modlu Halka (Ring) */
                    .rhythm-visualizer {
                        position: relative;
                        z-index: 2;
                        width: 100%;
                        flex: 1;
                        min-height: clamp(118px, 34vh, 225px);
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        padding: 2px;
                        margin: 0;
                        cursor: pointer;
                        border-radius: 14px;
                        background: radial-gradient(circle at center, rgba(124, 58, 237, 0.14) 0%, rgba(10, 14, 28, 0) 72%);
                        border: none;
                        overflow: hidden;
                        touch-action: manipulation;
                    }
                    .player-pane.has-cover-art .rhythm-visualizer {
                        background: transparent;
                    }
                    .ring-viz-canvas {
                        display: block;
                        width: 100%;
                        height: 100%;
                        pointer-events: none;
                    }
                    .viz-mode-badge {
                        position: absolute;
                        bottom: 4px;
                        right: 6px;
                        font-size: 9.5px;
                        font-weight: 800;
                        color: rgba(241, 245, 249, 0.88);
                        background: rgba(15, 23, 42, 0.48);
                        backdrop-filter: blur(6px);
                        -webkit-backdrop-filter: blur(6px);
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        padding: 2px 7px;
                        border-radius: 999px;
                        pointer-events: none;
                        letter-spacing: 0.2px;
                    }

                    /* Kayan Yazı (Marquee) Animasyonu */
                    .marquee-static {
                        display: inline-block;
                        max-width: 100%;
                        overflow: hidden;
                        text-overflow: ellipsis;
                        white-space: nowrap;
                        vertical-align: bottom;
                    }
                    .marquee-track {
                        display: inline-flex;
                        align-items: center;
                        white-space: nowrap;
                        will-change: transform;
                        animation: senseysMarquee var(--mq-dur, 9s) linear infinite;
                    }
                    .marquee-track span {
                        padding-right: 44px;
                        white-space: nowrap;
                    }
                    @keyframes senseysMarquee {
                        0%, 12% { transform: translateX(0); }
                        100% { transform: translateX(-50%); }
                    }

                    .player-controls-overlay {
                        position: relative;
                        z-index: 2;
                        width: 100%;
                        min-width: 0;
                        display: flex;
                        flex-direction: column;
                        gap: 6px;
                        flex-shrink: 0;
                    }
                    .seek-wrap {
                        width: 100%;
                        min-width: 0;
                        display: flex;
                        flex-direction: column;
                        gap: 3px;
                    }
                    .seek-slider {
                        width: 100%;
                        min-width: 0;
                        height: 6px;
                        accent-color: #c084fc;
                        cursor: pointer;
                    }
                    .time-row {
                        display: flex;
                        justify-content: space-between;
                        font-size: 11px;
                        font-weight: 700;
                        color: #e2e8f0;
                        font-variant-numeric: tabular-nums;
                        text-shadow: 0 1px 6px rgba(0, 0, 0, 0.85);
                    }
                    .transport-row {
                        width: 100%;
                        min-width: 0;
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 6px;
                    }
                    .ctrl-btn {
                        flex: 1;
                        max-width: 50px;
                        height: clamp(36px, 9.2vh, 46px);
                        border-radius: 12px;
                        border: 1px solid rgba(255, 255, 255, 0.22);
                        background: rgba(15, 23, 42, 0.42);
                        backdrop-filter: blur(8px);
                        -webkit-backdrop-filter: blur(8px);
                        color: #f8fafc;
                        font-size: 16px;
                        font-weight: 800;
                        cursor: pointer;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        min-width: 0;
                    }
                    .ctrl-btn:active {
                        transform: scale(0.94);
                    }
                    .ctrl-btn.active {
                        background: rgba(168, 85, 247, 0.46);
                        border-color: #d8b4fe;
                        color: #ffffff;
                    }
                    .ctrl-play {
                        flex: 1.3;
                        max-width: 64px;
                        height: clamp(40px, 10.2vh, 52px);
                        border-radius: 14px;
                        background: linear-gradient(135deg, rgba(147, 51, 234, 0.86) 0%, rgba(37, 99, 235, 0.86) 100%);
                        border-color: rgba(216, 180, 254, 0.72);
                        font-size: 20px;
                        box-shadow: 0 5px 16px rgba(0, 0, 0, 0.45);
                    }
                    .sub-actions {
                        width: 100%;
                        min-width: 0;
                        display: grid;
                        grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
                        gap: 6px;
                    }
                    .sub-btn {
                        height: clamp(30px, 7.8vh, 36px);
                        padding: 0 8px;
                        border-radius: 10px;
                        border: 1px solid rgba(255, 255, 255, 0.15);
                        background: rgba(255, 255, 255, 0.07);
                        color: #ffffff;
                        font-size: 11.5px;
                        font-weight: 800;
                        cursor: pointer;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        gap: 4px;
                        min-width: 0;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }

                    /* Sağ Taraf: Şarkı / Klasör Listesi */
                    .playlist-pane {
                        flex: 1;
                        min-width: 0;
                        height: 100%;
                        min-height: 0;
                        background: rgba(15, 23, 42, 0.9);
                        border: 1px solid rgba(255, 255, 255, 0.1);
                        border-radius: 16px;
                        padding: 8px 10px;
                        display: flex;
                        flex-direction: column;
                        gap: 6px;
                        overflow: hidden;
                    }
                    .playlist-toolbar {
                        display: flex;
                        align-items: center;
                        gap: 6px;
                        width: 100%;
                        min-width: 0;
                        flex-shrink: 0;
                        flex-wrap: nowrap;
                    }
                    .tab-chip {
                        height: 30px;
                        padding: 0 9px;
                        border-radius: 9px;
                        background: rgba(255, 255, 255, 0.06);
                        border: 1px solid rgba(255, 255, 255, 0.12);
                        color: #cbd5e1;
                        font-size: 11.5px;
                        font-weight: 800;
                        white-space: nowrap;
                        cursor: pointer;
                        display: inline-flex;
                        align-items: center;
                        gap: 4px;
                        flex-shrink: 0;
                    }
                    .tab-chip.active {
                        background: linear-gradient(135deg, #7c3aed 0%, #2563eb 100%);
                        border-color: rgba(196, 181, 253, 0.65);
                        color: #ffffff;
                    }
                    .search-mini {
                        flex: 1;
                        min-width: 70px;
                        height: 30px;
                        display: flex;
                        align-items: center;
                        gap: 4px;
                        background: rgba(2, 6, 23, 0.68);
                        border: 1px solid rgba(148, 163, 184, 0.25);
                        border-radius: 9px;
                        padding: 0 7px;
                        overflow: hidden;
                    }
                    .search-inp {
                        flex: 1;
                        width: 100%;
                        min-width: 0;
                        background: transparent;
                        border: none;
                        color: #ffffff;
                        font-size: 12.5px;
                        font-weight: 700;
                        outline: none;
                    }
                    .search-clear {
                        color: #94a3b8;
                        font-size: 12px;
                        font-weight: 800;
                        padding: 2px 4px;
                        cursor: pointer;
                        flex-shrink: 0;
                    }

                    .list-scroll {
                        flex: 1;
                        min-height: 0;
                        width: 100%;
                        min-width: 0;
                        overflow-y: auto;
                        overflow-x: hidden;
                        display: flex;
                        flex-direction: column;
                        gap: 5px;
                    }

                    /* Şarkı Satırı: Sadece İşaret + Şarkı Adı + Süre */
                    .song-row {
                        width: 100%;
                        min-width: 0;
                        min-height: 40px;
                        padding: 8px 10px;
                        border-radius: 11px;
                        background: rgba(30, 41, 59, 0.52);
                        border: 1px solid rgba(255, 255, 255, 0.06);
                        display: flex;
                        flex-direction: row;
                        align-items: center;
                        gap: 9px;
                        cursor: pointer;
                        overflow: hidden;
                    }
                    .song-row:active {
                        background: rgba(124, 58, 237, 0.28);
                    }
                    .song-row.playing {
                        background: linear-gradient(90deg, rgba(124, 58, 237, 0.42) 0%, rgba(37, 99, 235, 0.28) 100%);
                        border-color: #c084fc;
                        box-shadow: inset 3px 0 0 #00e5ff;
                    }
                    .song-marker {
                        width: 24px;
                        font-size: 12.5px;
                        font-weight: 800;
                        color: #64748b;
                        text-align: center;
                        flex-shrink: 0;
                        font-variant-numeric: tabular-nums;
                    }
                    .song-row.playing .song-marker {
                        color: #69f0ae;
                        font-size: 14px;
                    }
                    .song-title-cell {
                        flex: 1;
                        min-width: 0;
                        overflow: hidden;
                        white-space: nowrap;
                        font-size: 13.5px;
                        font-weight: 700;
                        color: #e2e8f0;
                    }
                    .song-row.playing .song-title-cell {
                        color: #ffffff;
                        font-weight: 800;
                    }
                    .song-dur {
                        flex-shrink: 0;
                        font-size: 12px;
                        font-weight: 700;
                        color: #94a3b8;
                        font-variant-numeric: tabular-nums;
                        padding-left: 4px;
                    }
                    .song-row.playing .song-dur {
                        color: #e9d5ff;
                        font-weight: 800;
                    }

                    /* Klasör Seçim Satırı */
                    .folder-row {
                        width: 100%;
                        min-width: 0;
                        padding: 9px 10px;
                        border-radius: 11px;
                        background: rgba(30, 41, 59, 0.58);
                        border: 1px solid rgba(255, 255, 255, 0.08);
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 8px;
                        cursor: pointer;
                        overflow: hidden;
                    }
                    .folder-row.playing {
                        border-color: #c084fc;
                        background: rgba(124, 58, 237, 0.28);
                    }
                    .folder-info {
                        flex: 1;
                        min-width: 0;
                        overflow: hidden;
                    }
                    .folder-name {
                        font-size: 13.5px;
                        font-weight: 800;
                        color: #ffffff;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .folder-sub {
                        font-size: 11px;
                        color: #94a3b8;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .folder-btns {
                        display: flex;
                        align-items: center;
                        gap: 5px;
                        flex-shrink: 0;
                    }
                    .mini-act {
                        height: 28px;
                        padding: 0 9px;
                        border-radius: 8px;
                        border: 1px solid rgba(255, 255, 255, 0.16);
                        background: rgba(255, 255, 255, 0.08);
                        color: #ffffff;
                        font-size: 11px;
                        font-weight: 800;
                        cursor: pointer;
                    }
                    .mini-act-play {
                        background: linear-gradient(135deg, #00c853 0%, #00897b 100%);
                        border-color: rgba(105, 240, 174, 0.5);
                    }

                    .perm-box {
                        padding: 18px 14px;
                        border-radius: 14px;
                        background: rgba(30, 41, 59, 0.72);
                        border: 1px dashed rgba(167, 139, 250, 0.5);
                        text-align: center;
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        gap: 10px;
                    }
                    .hidden {
                        display: none !important;
                    }

                    /* Telefonda Dik Ekran (Portrait) Düzeni */
                    @media (orientation: portrait), (max-width: 540px) {
                        .music-body {
                            flex-direction: column;
                        }
                        .player-pane {
                            width: 100%;
                            height: auto;
                            flex-shrink: 0;
                            padding: 10px 12px;
                            gap: 6px;
                        }
                        .rhythm-visualizer {
                            flex: none;
                            height: clamp(134px, 26vh, 192px);
                            min-height: 134px;
                        }
                        .art-box {
                            width: 48px;
                            height: 48px;
                            font-size: 22px;
                        }
                        .now-title-viewport {
                            font-size: 15px;
                        }
                        .ctrl-btn {
                            height: 40px;
                            max-width: none;
                        }
                        .ctrl-play {
                            height: 44px;
                            max-width: none;
                        }
                        .sub-btn {
                            height: 33px;
                        }
                        .hide-xs {
                            display: none !important;
                        }
                    }

                    /* Çift Dokunuşla Tam Ekran Player + Orantılı Büyüyen Halka Visualizer */
                    .shell.player-fullscreen-active {
                        padding: 0 !important;
                        gap: 0 !important;
                    }
                    .shell.player-fullscreen-active .music-topbar,
                    .shell.player-fullscreen-active .playlist-pane {
                        display: none !important;
                    }
                    .shell.player-fullscreen-active .music-body {
                        width: 100%;
                        height: 100%;
                        gap: 0;
                    }
                    .shell.player-fullscreen-active .player-pane {
                        position: fixed;
                        inset: 0;
                        z-index: 600;
                        width: 100vw !important;
                        height: 100vh !important;
                        max-width: 100vw !important;
                        border-radius: 0 !important;
                        border: none !important;
                        padding: clamp(14px, 3.2vh, 28px) clamp(16px, 4.5vw, 44px) !important;
                        gap: clamp(8px, 1.8vh, 14px) !important;
                    }
                    .shell.player-fullscreen-active .art-row,
                    .shell.player-fullscreen-active .player-controls-overlay {
                        max-width: min(94vw, 680px);
                        margin-left: auto;
                        margin-right: auto;
                    }
                    .shell.player-fullscreen-active .now-title-viewport {
                        font-size: clamp(18px, 3.8vh, 25px) !important;
                    }
                    .shell.player-fullscreen-active .now-artist {
                        font-size: clamp(13.5px, 2.5vh, 16px) !important;
                    }
                    .shell.player-fullscreen-active .player-fs-btn {
                        width: auto;
                        padding: 0 11px;
                        height: 34px;
                        font-size: 12.5px;
                    }
                    .shell.player-fullscreen-active .rhythm-visualizer {
                        flex: 1 !important;
                        width: 100% !important;
                        height: auto !important;
                        min-height: 0 !important;
                    }
                    .shell.player-fullscreen-active .viz-mode-badge {
                        bottom: 8px;
                        right: 12px;
                        font-size: 11px;
                        padding: 3px 10px;
                    }
                    .shell.player-fullscreen-active .ctrl-btn {
                        max-width: 72px;
                        height: clamp(44px, 9.5vh, 54px);
                        font-size: 18px;
                    }
                    .shell.player-fullscreen-active .ctrl-play {
                        max-width: 90px;
                        height: clamp(48px, 10.5vh, 60px);
                        font-size: 23px;
                    }

                    /* Ana Ekran Tıklandığında Büyük Ortalanmış EVET / HAYIR Penceresi */
                    .stop-music-backdrop {
                        display: none;
                        position: fixed;
                        inset: 0;
                        z-index: 9999;
                        background: rgba(6, 9, 18, 0.84);
                        backdrop-filter: blur(5px);
                        -webkit-backdrop-filter: blur(5px);
                        padding: 18px;
                        align-items: center;
                        justify-content: center;
                    }
                    .stop-music-backdrop.open {
                        display: flex;
                    }
                    .stop-music-dialog {
                        position: relative;
                        width: min(92vw, 560px);
                        background: linear-gradient(160deg, #251454 0%, #0f172a 100%);
                        border: 2px solid rgba(196, 181, 253, 0.52);
                        border-radius: 26px;
                        padding: clamp(22px, 4.5vh, 34px) clamp(18px, 4vw, 32px);
                        box-shadow: 0 24px 64px rgba(0, 0, 0, 0.82);
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        gap: clamp(14px, 2.8vh, 22px);
                        text-align: center;
                    }
                    .stop-music-close {
                        position: absolute;
                        top: 12px;
                        right: 12px;
                        width: 34px;
                        height: 34px;
                        border-radius: 50%;
                        border: 1px solid rgba(255, 255, 255, 0.18);
                        background: rgba(255, 255, 255, 0.08);
                        color: #cbd5e1;
                        font-size: 15px;
                        font-weight: 800;
                        cursor: pointer;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                    }
                    .stop-music-icon {
                        width: 60px;
                        height: 60px;
                        border-radius: 18px;
                        background: linear-gradient(135deg, #7c3aed 0%, #2563eb 100%);
                        border: 1px solid rgba(216, 180, 254, 0.55);
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-size: 28px;
                        box-shadow: 0 8px 22px rgba(124, 58, 237, 0.45);
                    }
                    .stop-music-title {
                        font-size: clamp(20px, 3.6vw, 26px);
                        font-weight: 900;
                        color: #ffffff;
                        line-height: 1.3;
                        letter-spacing: 0.2px;
                    }
                    .stop-music-sub {
                        font-size: 13px;
                        font-weight: 600;
                        color: #cbd5e1;
                        line-height: 1.4;
                    }
                    .stop-music-actions {
                        width: 100%;
                        display: grid;
                        grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
                        gap: 14px;
                        margin-top: 4px;
                    }
                    .stop-choice-btn {
                        min-height: clamp(64px, 14vh, 84px);
                        border-radius: 18px;
                        padding: 12px 10px;
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        justify-content: center;
                        gap: 4px;
                        color: #ffffff;
                        cursor: pointer;
                        transition: transform 0.12s ease;
                    }
                    .stop-choice-btn:active {
                        transform: scale(0.96);
                    }
                    .stop-choice-yes {
                        background: linear-gradient(135deg, #ef4444 0%, #b91c1c 100%);
                        border: 2px solid rgba(252, 165, 165, 0.7);
                        box-shadow: 0 10px 24px rgba(220, 38, 38, 0.42);
                    }
                    .stop-choice-no {
                        background: linear-gradient(135deg, #10b981 0%, #047857 100%);
                        border: 2px solid rgba(110, 231, 183, 0.7);
                        box-shadow: 0 10px 24px rgba(16, 185, 129, 0.38);
                    }
                    .stop-choice-main {
                        font-size: clamp(20px, 3.2vw, 25px);
                        font-weight: 900;
                        letter-spacing: 0.8px;
                    }
                    .stop-choice-hint {
                        font-size: 11.5px;
                        font-weight: 700;
                        color: rgba(255, 255, 255, 0.88);
                    }
                </style>
            </head>
            <body>
                <div id="musicShell" class="shell">
                    <!-- TEK SIRA ÜST MENÜ -->
                    <div class="music-topbar">
                        <div class="top-left">
                            <a class="icon-btn" href="senseys://settings" title="Tüm Ayarlar ve Kontrol Merkezi">⚙️</a>
                            <button type="button" class="bar-btn" onclick="onMusicHomeClicked(false)" title="Ana Ekran">
                                <span>🏠</span><span class="hide-xs">Ana Ekran</span>
                            </button>
                            <div id="scopeSelectorBtn" class="scope-selector" onclick="toggleFoldersView()">
                                <span>📁</span>
                                <span id="scopeBadge" class="scope-selector-label">Tüm Müzikler</span>
                                <span style="font-size:10px; opacity:0.8;">▾</span>
                            </div>
                        </div>
                        <div class="top-right">
                            <button type="button" class="bar-btn bar-btn-folder" onclick="pickCustomFolder()">
                                <span>📂</span><span>Klasör Seç</span>
                            </button>
                            <button type="button" class="icon-btn" onclick="rescanMusic()" title="Yeniden Tara">🔄</button>
                        </div>
                    </div>

                    <div class="music-body">
                        <!-- SOL TARAF (DİK EKRANDA ÜST): PLAYER -->
                        <div id="playerPane" class="player-pane">
                            <div id="playerBgArt" class="player-bg-art">
                                <img id="playerBgArtImg" alt="" />
                                <div class="player-bg-scrim"></div>
                            </div>

                            <div class="art-row">
                                <div id="artBox" class="art-box">🎵</div>
                                <div class="now-meta">
                                    <div id="nowTitleViewport" class="now-title-viewport">Şarkı Seçin</div>
                                    <div id="nowArtist" class="now-artist">Telefondaki Müzikler</div>
                                </div>
                                <button id="btnPlayerExpand" type="button" class="player-fs-btn" onclick="onExpandBtnClick(event)" title="Tam Ekran (Çift Dokunuş)">⛶</button>
                            </div>

                            <!-- MÜZİK RİTİM GÖRSELLEŞTİRİCİ (YALNIZCA HALKA ANİMASYONLARI: TEK TIK MOD, ÇİFT TIK TAM EKRAN) -->
                            <div id="rhythmVis" class="rhythm-visualizer" title="Tek dokunuş: Halka animasyonu değiştir • Çift dokunuş: Tam ekran">
                                <canvas id="ringVizCanvas" class="ring-viz-canvas"></canvas>
                                <span id="vizModeBadge" class="viz-mode-badge">🌀 Klasik Halka</span>
                            </div>

                            <div class="player-controls-overlay">
                                <div class="seek-wrap">
                                    <input id="seekSlider" type="range" class="seek-slider" min="0" max="1000" value="0" />
                                    <div class="time-row">
                                        <span id="curTimeText">00:00</span>
                                        <span id="durTimeText">00:00</span>
                                    </div>
                                </div>

                                <div class="transport-row">
                                    <button id="btnShuffle" type="button" class="ctrl-btn" onclick="toggleShuffle()" title="Karışık Çal">🔀</button>
                                    <button type="button" class="ctrl-btn" onclick="prevTrack()">⏮</button>
                                    <button id="btnPlayPause" type="button" class="ctrl-btn ctrl-play" onclick="togglePlayPause()">▶</button>
                                    <button type="button" class="ctrl-btn" onclick="nextTrack()">⏭</button>
                                    <button id="btnRepeat" type="button" class="ctrl-btn active" onclick="cycleRepeat()" title="Tekrar Modu">🔁</button>
                                </div>
                            </div>
                        </div>

                        <!-- SAĞ TARAF (DİK EKRANDA ALT): SEÇİLEN KLASÖRDEKİ ŞARKILAR -->
                        <div class="playlist-pane">
                            <div class="playlist-toolbar">
                                <span id="chipCurrentFolder" class="tab-chip active" onclick="showActiveSongsList()">🎵 Şarkılar</span>
                                <span id="chipFolders" class="tab-chip" onclick="switchView('folders')">📁 Klasörler</span>
                                <span id="chipAll" class="tab-chip" onclick="selectAllTracksScope()">Tümü</span>
                                <span id="chipFavs" class="tab-chip" onclick="selectFavsScope()">❤️</span>
                                <div class="search-mini">
                                    <span style="font-size:11px;">🔍</span>
                                    <input id="musicSearchInput" type="text" class="search-inp" placeholder="Ara..." />
                                    <span class="search-clear" onclick="clearSearch()">✕</span>
                                </div>
                                <button type="button" class="icon-btn" style="width:30px; height:30px; font-size:12px;" onclick="startMusicVoice()">🎤</button>
                                <button type="button" class="icon-btn hide-xs" data-keep-kb="1" style="width:30px; height:30px; font-size:12px;" onclick="openMusicKeyboard(event)">⌨️</button>
                            </div>

                            <div id="permPromptBox" class="perm-box hidden">
                                <div style="font-size:14px; font-weight:800;">🔓 Müziklere Erişim İzni Gerekli</div>
                                <div style="font-size:12px; color:#cbd5e1; line-height:1.4;">
                                    Tüm müzikleri görmek için izin verin veya üstten klasör seçin.
                                </div>
                                <div style="display:flex; gap:8px; flex-wrap:wrap; justify-content:center;">
                                    <button type="button" class="bar-btn bar-btn-folder" onclick="grantAudioPerm()">🔓 İzin Ver</button>
                                    <button type="button" class="bar-btn" onclick="pickCustomFolder()">📂 Klasör Seç</button>
                                </div>
                            </div>

                            <div id="listContainer" class="list-scroll"></div>
                        </div>
                    </div>
                </div>

                <!-- ANA EKRANA DÖNERKEN MÜZİĞİ DURDURMA ONAY PENCERESİ -->
                <div id="stopMusicConfirmModal" class="stop-music-backdrop" onclick="onStopModalBackdropClick(event)">
                    <div class="stop-music-dialog">
                        <button type="button" class="stop-music-close" onclick="closeStopMusicModal()" title="Vazgeç">✕</button>
                        <div class="stop-music-icon">🎵</div>
                        <div class="stop-music-title">Müziği durdurmak istiyor musunuz?</div>
                        <div class="stop-music-sub">Ana ekrana geçiliyor. "Hayır" seçerseniz müzik arka planda çalmaya devam eder.</div>
                        <div class="stop-music-actions">
                            <button type="button" class="stop-choice-btn stop-choice-yes" onclick="confirmStopMusicChoice(true)">
                                <span class="stop-choice-main">EVET</span>
                                <span class="stop-choice-hint">Müziği Durdur</span>
                            </button>
                            <button type="button" class="stop-choice-btn stop-choice-no" onclick="confirmStopMusicChoice(false)">
                                <span class="stop-choice-main">HAYIR</span>
                                <span class="stop-choice-hint">Çalmaya Devam Et</span>
                            </button>
                        </div>
                    </div>
                </div>

                <script>
                    var tracks = [];
                    var folders = [];
                    var hasPerm = true;
                    var pState = {
                        isActive: false,
                        isPlaying: false,
                        activeScope: 'ALL',
                        scopeLabel: 'Tüm Müzikler',
                        shuffle: false,
                        repeat: 'ALL',
                        posMs: 0,
                        durMs: 0,
                        currentTrack: null
                    };
                    var viewMode = 'songs'; // 'songs' | 'folders'
                    var browsingScope = 'ALL'; // 'ALL' | 'FAVS' | 'FOLDER:<id>'
                    var lastRenderedTrackId = '';
                    var lastNowPlayingTitle = null;
                    var lastArtTrackId = '';
                    var pendingArtCheckId = '';
                    var currentTrackHasArt = false;
                    var isPlayerFullscreen = false;
                    var isUserSeeking = false;
                    var pendingHomeCustomize = false;

                    function syncPlayerCoverArt(tr) {
                        var pane = document.getElementById('playerPane');
                        var bgImg = document.getElementById('playerBgArtImg');
                        var artBox = document.getElementById('artBox');
                        if (!pane || !bgImg || !artBox) return;

                        if (!tr || !tr.art) {
                            lastArtTrackId = '';
                            pendingArtCheckId = '';
                            currentTrackHasArt = false;
                            pane.classList.remove('has-cover-art');
                            bgImg.removeAttribute('src');
                            artBox.textContent = (pState && pState.isPlaying) ? '🎶' : '🎵';
                            return;
                        }

                        if (lastArtTrackId === tr.id) {
                            if (!currentTrackHasArt) {
                                artBox.textContent = (pState && pState.isPlaying) ? '🎶' : '🎵';
                            }
                            return;
                        }

                        lastArtTrackId = tr.id;
                        pendingArtCheckId = tr.id;
                        var checkId = tr.id;
                        var checkUrl = tr.art;
                        var probe = new Image();
                        probe.onload = function() {
                            if (pendingArtCheckId !== checkId) return;
                            if (probe.naturalWidth > 0 && probe.naturalHeight > 0) {
                                currentTrackHasArt = true;
                                bgImg.src = checkUrl;
                                pane.classList.add('has-cover-art');
                            } else {
                                currentTrackHasArt = false;
                                pane.classList.remove('has-cover-art');
                                bgImg.removeAttribute('src');
                                artBox.textContent = (pState && pState.isPlaying) ? '🎶' : '🎵';
                            }
                        };
                        probe.onerror = function() {
                            if (pendingArtCheckId !== checkId) return;
                            currentTrackHasArt = false;
                            pane.classList.remove('has-cover-art');
                            bgImg.removeAttribute('src');
                            artBox.textContent = (pState && pState.isPlaying) ? '🎶' : '🎵';
                        };
                        probe.src = checkUrl;
                    }

                    window.__promptStopMusicBeforeHome = function(openCustomize) {
                        pendingHomeCustomize = !!openCustomize;
                        var modal = document.getElementById('stopMusicConfirmModal');
                        if (modal) modal.classList.add('open');
                    };

                    window.onMusicHomeClicked = function(openCustomize) {
                        var playingNow = !!pState.isPlaying;
                        try {
                            if (window.SenseysMusicBridge && typeof window.SenseysMusicBridge.isMusicPlayingNow === 'function') {
                                playingNow = playingNow || !!window.SenseysMusicBridge.isMusicPlayingNow();
                            }
                        } catch (e) {}
                        if (playingNow) {
                            window.__promptStopMusicBeforeHome(openCustomize);
                        } else {
                            window.location.href = openCustomize
                                ? 'senseys://home-confirmed?customize=1'
                                : 'senseys://home-confirmed';
                        }
                    };

                    window.closeStopMusicModal = function() {
                        var modal = document.getElementById('stopMusicConfirmModal');
                        if (modal) modal.classList.remove('open');
                    };

                    window.onStopModalBackdropClick = function(ev) {
                        if (ev && ev.target && ev.target.id === 'stopMusicConfirmModal') {
                            closeStopMusicModal();
                        }
                    };

                    window.confirmStopMusicChoice = function(shouldStop) {
                        closeStopMusicModal();
                        if (shouldStop && window.SenseysMusicBridge && typeof window.SenseysMusicBridge.stopMusicAction === 'function') {
                            window.SenseysMusicBridge.stopMusicAction();
                        }
                        window.location.href = pendingHomeCustomize
                            ? 'senseys://home-confirmed?customize=1'
                            : 'senseys://home-confirmed';
                    };

                    function esc(s) {
                        return String(s || '')
                            .replace(/&/g, '&amp;')
                            .replace(/</g, '&lt;')
                            .replace(/>/g, '&gt;')
                            .replace(/"/g, '&quot;');
                    }

                    function escJs(s) {
                        return String(s || '').replace(/\\/g, '\\\\').replace(/'/g, "\\'");
                    }

                    function normTr(str) {
                        if (!str) return '';
                        var map = {'İ':'i','I':'i','ı':'i','Ş':'s','ş':'s','Ğ':'g','ğ':'g','Ü':'u','ü':'u','Ö':'o','ö':'o','Ç':'c','ç':'c'};
                        var out = '';
                        for (var i = 0; i < str.length; i++) {
                            var c = str.charAt(i);
                            out += (map[c] !== undefined) ? map[c] : c.toLowerCase();
                        }
                        return out.trim();
                    }

                    function fmtTime(ms) {
                        if (!ms || ms <= 0) return '--:--';
                        var totalSec = Math.max(0, Math.floor(ms / 1000));
                        var m = Math.floor(totalSec / 60);
                        var s = totalSec % 60;
                        return (m < 10 ? '0' + m : m) + ':' + (s < 10 ? '0' + s : s);
                    }

                    /* Yalnızca metin kutuya sığmıyorsa kayan yazı (marquee) uygular */
                    function applySmartMarquee(containerEl, rawText) {
                        if (!containerEl) return;
                        var text = String(rawText || '');
                        containerEl.innerHTML = '<span class="marquee-static">' + esc(text) + '</span>';
                        requestAnimationFrame(function() {
                            var probe = containerEl.firstElementChild;
                            if (!probe) return;
                            if (probe.scrollWidth > containerEl.clientWidth + 2) {
                                var durSec = Math.max(6.5, Math.min(22, text.length * 0.24)).toFixed(1) + 's';
                                containerEl.innerHTML =
                                    '<div class="marquee-track" style="--mq-dur:' + durSec + ';">' +
                                        '<span>' + esc(text) + '</span>' +
                                        '<span>' + esc(text) + '</span>' +
                                    '</div>';
                            }
                        });
                    }

                    function updatePlayerUi(forceTitleCheck) {
                        document.getElementById('scopeBadge').textContent = pState.scopeLabel || 'Tüm Müzikler';
                        var tr = pState.currentTrack;
                        var artBox = document.getElementById('artBox');
                        var titleVp = document.getElementById('nowTitleViewport');
                        var rVis = document.getElementById('rhythmVis');

                        if (rVis) {
                            rVis.classList.toggle('playing', !!pState.isPlaying);
                        }

                        if (tr) {
                            var newTitle = tr.title || 'Bilinmeyen Şarkı';
                            if (forceTitleCheck || lastNowPlayingTitle !== newTitle) {
                                lastNowPlayingTitle = newTitle;
                                applySmartMarquee(titleVp, newTitle);
                            }
                            var artistEl = document.getElementById('nowArtist');
                            if (artistEl) artistEl.textContent = tr.artist || '';
                            var folderEl = document.getElementById('nowFolder');
                            if (folderEl) folderEl.textContent = '📂 ' + (tr.folderName || 'Müzik');
                            syncPlayerCoverArt(tr);
                            var favBtn = document.getElementById('btnFavCurrent');
                            if (favBtn) favBtn.textContent = tr.fav ? '❤️ Favoride' : '🤍 Favori';
                        } else {
                            titleVp.textContent = 'Şarkı Seçin';
                            syncPlayerCoverArt(null);
                        }

                        document.getElementById('btnPlayPause').textContent = pState.isPlaying ? '⏸' : '▶';
                        document.getElementById('btnShuffle').classList.toggle('active', !!pState.shuffle);

                        var repBtn = document.getElementById('btnRepeat');
                        if (pState.repeat === 'ONE') {
                            repBtn.textContent = '🔂';
                            repBtn.classList.add('active');
                        } else if (pState.repeat === 'ALL') {
                            repBtn.textContent = '🔁';
                            repBtn.classList.add('active');
                        } else {
                            repBtn.textContent = '➡️';
                            repBtn.classList.remove('active');
                        }

                        if (!isUserSeeking) {
                            updateSeekUi(pState.posMs || 0, pState.durMs || 0);
                        }
                    }

                    function updateSeekUi(posMs, durMs) {
                        document.getElementById('curTimeText').textContent = posMs > 0 ? fmtTime(posMs) : '00:00';
                        document.getElementById('durTimeText').textContent = durMs > 0 ? fmtTime(durMs) : '00:00';
                        var slider = document.getElementById('seekSlider');
                        if (durMs > 0) {
                            slider.value = Math.min(1000, Math.max(0, Math.round((posMs / durMs) * 1000)));
                        } else {
                            slider.value = 0;
                        }
                    }

                    function getFolderObj(fId) {
                        for (var i = 0; i < folders.length; i++) {
                            if (folders[i].id === fId) return folders[i];
                        }
                        return null;
                    }

                    function updateToolbarChips() {
                        var isFolders = (viewMode === 'folders');
                        var isAll = (!isFolders && browsingScope === 'ALL');
                        var isFavs = (!isFolders && browsingScope === 'FAVS');
                        var isFolderSongs = (!isFolders && browsingScope.indexOf('FOLDER:') === 0);

                        var folderChip = document.getElementById('chipCurrentFolder');
                        if (browsingScope.indexOf('FOLDER:') === 0) {
                            var fObj = getFolderObj(browsingScope.substring(7));
                            folderChip.textContent = '📁 ' + (fObj ? fObj.name : 'Klasör');
                            folderChip.classList.remove('hidden');
                        } else {
                            folderChip.textContent = '🎵 Liste';
                            folderChip.classList.toggle('hidden', isAll || isFavs);
                        }

                        folderChip.classList.toggle('active', isFolderSongs);
                        document.getElementById('chipFolders').classList.toggle('active', isFolders);
                        document.getElementById('chipAll').classList.toggle('active', isAll);
                        document.getElementById('chipFavs').classList.toggle('active', isFavs);
                    }

                    function renderList(scrollActiveIntoView) {
                        updateToolbarChips();
                        var permBox = document.getElementById('permPromptBox');
                        var listEl = document.getElementById('listContainer');
                        var q = normTr(document.getElementById('musicSearchInput').value || '');

                        if (!hasPerm && tracks.length === 0) {
                            permBox.classList.remove('hidden');
                            listEl.innerHTML = '';
                            return;
                        }
                        permBox.classList.add('hidden');

                        if (viewMode === 'folders') {
                            var fMatches = folders.filter(function(f) {
                                return !q || normTr(f.name).indexOf(q) !== -1 || normTr(f.path).indexOf(q) !== -1;
                            });
                            if (fMatches.length === 0) {
                                listEl.innerHTML = '<div style="padding:18px; text-align:center; color:#94a3b8; font-size:12.5px; font-weight:700;">Klasör bulunamadı. Üstteki "📂 Klasör Seç" butonuyla klasör ekleyebilirsiniz.</div>';
                                return;
                            }
                            var fHtml = '';
                            for (var i = 0; i < fMatches.length; i++) {
                                var f = fMatches[i];
                                var isPlayingFolder = (pState.activeScope === ('FOLDER:' + f.id));
                                var remBtn = f.isCustom
                                    ? '<button type="button" class="mini-act" style="color:#fca5a5;" onclick="removeSafFolder(\'' + escJs(f.safUri) + '\', event)">✕</button>'
                                    : '';
                                fHtml += '<div class="folder-row' + (isPlayingFolder ? ' playing' : '') + '" onclick="openAndListFolder(\'' + escJs(f.id) + '\', false)">' +
                                    '<div class="folder-info">' +
                                        '<div class="folder-name">' + (isPlayingFolder ? '🔊 ' : '📁 ') + esc(f.name) + '</div>' +
                                        '<div class="folder-sub">' + f.count + ' şarkı • ' + esc(f.path) + '</div>' +
                                    '</div>' +
                                    '<div class="folder-btns">' +
                                        '<button type="button" class="mini-act mini-act-play" onclick="openAndListFolder(\'' + escJs(f.id) + '\', true, false, event)">▶ Çal</button>' +
                                        '<button type="button" class="mini-act" onclick="openAndListFolder(\'' + escJs(f.id) + '\', true, true, event)">🔀</button>' +
                                        remBtn +
                                    '</div>' +
                                '</div>';
                            }
                            listEl.innerHTML = fHtml;
                            return;
                        }

                        /* Şarkı Listesi Görünümü: Seçilen Klasör / Tüm Müzikler / Favoriler */
                        var pool = [];
                        if (browsingScope.indexOf('FOLDER:') === 0) {
                            var targetFid = browsingScope.substring(7);
                            pool = tracks.filter(function(t) { return t.folderId === targetFid; });
                        } else if (browsingScope === 'FAVS') {
                            pool = tracks.filter(function(t) { return !!t.fav; });
                        } else {
                            pool = tracks;
                        }

                        if (q) {
                            pool = pool.filter(function(t) {
                                return normTr(t.title).indexOf(q) !== -1 || normTr(t.artist).indexOf(q) !== -1;
                            });
                        }

                        if (pool.length === 0) {
                            listEl.innerHTML = '<div style="padding:20px; text-align:center; color:#94a3b8; font-size:12.5px; font-weight:700;">Şarkı bulunamadı.</div>';
                            return;
                        }

                        var curId = (pState.currentTrack && pState.currentTrack.id) ? pState.currentTrack.id : '';
                        var sHtml = '';
                        var maxItems = Math.min(pool.length, 600);
                        for (var m = 0; m < maxItems; m++) {
                            var t = pool[m];
                            var isCur = (t.id === curId);
                            var effDur = (isCur && pState.durMs > 0) ? pState.durMs : t.durMs;
                            var markerHtml = isCur ? (pState.isPlaying ? '🔊' : '⏸') : (m + 1);
                            sHtml += '<div id="' + (isCur ? 'activeSongRow' : ('sr_' + m)) + '" class="song-row' + (isCur ? ' playing' : '') + '" onclick="onSongClicked(\'' + escJs(t.id) + '\')">' +
                                '<span class="song-marker">' + markerHtml + '</span>' +
                                '<div ' + (isCur ? 'id="activeSongTitleCell" ' : '') + 'class="song-title-cell">' +
                                    '<span class="marquee-static">' + esc(t.title) + '</span>' +
                                '</div>' +
                                '<span id="dur_' + esc(t.id) + '" class="song-dur">' + fmtTime(effDur) + '</span>' +
                            '</div>';
                        }
                        listEl.innerHTML = sHtml;

                        /* Yalnızca çalmakta olan şarkının adı uzunsa kayan yazı uygula */
                        if (curId && pState.currentTrack) {
                            var activeCell = document.getElementById('activeSongTitleCell');
                            if (activeCell) {
                                applySmartMarquee(activeCell, pState.currentTrack.title || '');
                            }
                            if (scrollActiveIntoView) {
                                var activeRow = document.getElementById('activeSongRow');
                                if (activeRow && typeof activeRow.scrollIntoView === 'function') {
                                    try { activeRow.scrollIntoView({ block: 'nearest', behavior: 'smooth' }); } catch (e) { activeRow.scrollIntoView(false); }
                                }
                            }
                        }
                    }

                    window.toggleFoldersView = function() {
                        viewMode = (viewMode === 'folders') ? 'songs' : 'folders';
                        renderList(false);
                    };

                    window.switchView = function(mode) {
                        viewMode = mode;
                        renderList(false);
                    };

                    window.showActiveSongsList = function() {
                        if (pState.activeScope && pState.activeScope.indexOf('FOLDER:') === 0) {
                            browsingScope = pState.activeScope;
                        }
                        viewMode = 'songs';
                        renderList(true);
                    };

                    window.selectAllTracksScope = function() {
                        browsingScope = 'ALL';
                        viewMode = 'songs';
                        renderList(false);
                    };

                    window.selectFavsScope = function() {
                        browsingScope = 'FAVS';
                        viewMode = 'songs';
                        renderList(false);
                    };

                    window.openAndListFolder = function(folderId, startPlayback, shuffle, ev) {
                        if (ev && ev.stopPropagation) ev.stopPropagation();
                        browsingScope = 'FOLDER:' + folderId;
                        viewMode = 'songs';
                        renderList(false);
                        if (startPlayback && window.SenseysMusicBridge) {
                            window.SenseysMusicBridge.playFolderTracks(folderId, '', !!shuffle, true);
                        }
                    };

                    window.onSongClicked = function(trackId) {
                        if (!window.SenseysMusicBridge) return;
                        if (browsingScope.indexOf('FOLDER:') === 0) {
                            window.SenseysMusicBridge.playFolderTracks(browsingScope.substring(7), trackId, false, false);
                        } else if (browsingScope === 'FAVS') {
                            window.SenseysMusicBridge.playFavoriteTracks(trackId);
                        } else {
                            window.SenseysMusicBridge.playAllTracks(trackId, false, false);
                        }
                    };

                    window.togglePlayPause = function() {
                        if (window.SenseysMusicBridge) window.SenseysMusicBridge.togglePlayPauseAction();
                    };

                    window.nextTrack = function() {
                        if (window.SenseysMusicBridge) window.SenseysMusicBridge.nextAction();
                    };

                    window.prevTrack = function() {
                        if (window.SenseysMusicBridge) window.SenseysMusicBridge.prevAction();
                    };

                    window.toggleShuffle = function() {
                        if (window.SenseysMusicBridge) {
                            pState.shuffle = !!window.SenseysMusicBridge.toggleShuffleAction();
                            updatePlayerUi(false);
                        }
                    };

                    window.cycleRepeat = function() {
                        if (window.SenseysMusicBridge) {
                            pState.repeat = window.SenseysMusicBridge.cycleRepeatAction();
                            updatePlayerUi(false);
                        }
                    };

                    window.toggleCurrentFav = function() {
                        if (!pState.currentTrack || !pState.currentTrack.id || !window.SenseysMusicBridge) return;
                        var id = pState.currentTrack.id;
                        var nowFav = !!window.SenseysMusicBridge.toggleFavoriteAction(id);
                        pState.currentTrack.fav = nowFav;
                        for (var i = 0; i < tracks.length; i++) {
                            if (tracks[i].id === id) { tracks[i].fav = nowFav; break; }
                        }
                        updatePlayerUi(false);
                        if (browsingScope === 'FAVS') renderList(false);
                    };

                    window.grantAudioPerm = function() {
                        if (window.SenseysMusicBridge) window.SenseysMusicBridge.requestPermission();
                    };

                    window.pickCustomFolder = function() {
                        if (window.SenseysMusicBridge) window.SenseysMusicBridge.pickFolder();
                    };

                    window.removeSafFolder = function(safUri, ev) {
                        if (ev && ev.stopPropagation) ev.stopPropagation();
                        if (window.SenseysMusicBridge) window.SenseysMusicBridge.removeCustomFolder(safUri);
                    };

                    window.rescanMusic = function() {
                        if (window.SenseysMusicBridge) window.SenseysMusicBridge.loadLibraryAsync(true);
                    };

                    window.openEqualizerPanel = function() {
                        if (window.SenseysMusicBridge) window.SenseysMusicBridge.openEqualizer();
                    };

                    window.clearSearch = function() {
                        var inp = document.getElementById('musicSearchInput');
                        inp.value = '';
                        renderList(false);
                        try { inp.focus(); } catch (e) {}
                        window.__senseysLastInput = inp;
                    };

                    window.startMusicVoice = function() {
                        var inp = document.getElementById('musicSearchInput');
                        try { inp.focus(); } catch (e) {}
                        window.__senseysLastInput = inp;
                        if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.startVoiceSearch === 'function') {
                            window.SenseysMediaBridge.startVoiceSearch('music_search');
                        }
                    };

                    window.__onMusicVoiceSearch = function(spoken) {
                        var inp = document.getElementById('musicSearchInput');
                        if (!inp) return;
                        inp.value = spoken || '';
                        renderList(false);
                    };

                    window.openMusicKeyboard = function(ev) {
                        if (ev && ev.stopPropagation) ev.stopPropagation();
                        var inp = document.getElementById('musicSearchInput');
                        if (inp) {
                            try { inp.focus(); } catch (e) {}
                            window.__senseysLastInput = inp;
                        }
                        if (window.SenseysMusicBridge) window.SenseysMusicBridge.openKeyboard();
                    };

                    window.__onLocalMusicLibraryLoaded = function(rawJson) {
                        try {
                            var data = typeof rawJson === 'string' ? JSON.parse(rawJson) : rawJson;
                            hasPerm = !!(data && data.hasPermission);
                            tracks = (data && data.tracks) ? data.tracks : [];
                            folders = (data && data.folders) ? data.folders : [];
                            if (data && data.state) {
                                pState = data.state;
                            }
                            if (data && data.autoSelectFolderId) {
                                browsingScope = 'FOLDER:' + data.autoSelectFolderId;
                                viewMode = 'songs';
                            } else if (pState && pState.activeScope) {
                                browsingScope = pState.activeScope;
                                viewMode = 'songs';
                            } else if (folders.length > 0 && folders[0].isCustom) {
                                browsingScope = 'FOLDER:' + folders[0].id;
                                viewMode = 'songs';
                            }
                        } catch (e) {}
                        lastRenderedTrackId = (pState.currentTrack && pState.currentTrack.id) ? pState.currentTrack.id : '';
                        updatePlayerUi(true);
                        renderList(true);
                    };

                    window.__onLocalMusicStateUpdated = function(rawJson) {
                        var prevId = lastRenderedTrackId;
                        var prevScope = pState.activeScope;
                        try {
                            var st = typeof rawJson === 'string' ? JSON.parse(rawJson) : rawJson;
                            if (st) pState = st;
                        } catch (e) {}
                        if (pState.activeScope && pState.activeScope !== prevScope) {
                            browsingScope = pState.activeScope;
                            viewMode = 'songs';
                        }
                        var curId = (pState.currentTrack && pState.currentTrack.id) ? pState.currentTrack.id : '';
                        var trackChanged = (curId !== prevId);
                        lastRenderedTrackId = curId;
                        updatePlayerUi(trackChanged);
                        renderList(trackChanged);
                    };

                    window.__onLocalMusicProgress = function(posMs, durMs, isPlaying) {
                        pState.posMs = posMs;
                        pState.durMs = durMs;
                        pState.isPlaying = !!isPlaying;
                        var rVis = document.getElementById('rhythmVis');
                        if (rVis) {
                            rVis.classList.toggle('playing', !!isPlaying);
                        }
                        if (!isUserSeeking) {
                            updateSeekUi(posMs, durMs);
                        }
                        if (durMs > 0 && pState.currentTrack && pState.currentTrack.id) {
                            var durSpan = document.getElementById('dur_' + pState.currentTrack.id);
                            if (durSpan && durSpan.textContent === '--:--') {
                                durSpan.textContent = fmtTime(durMs);
                            }
                        }
                    };

                    var RING_STYLE_NAMES = [
                        "🌀 Klasik Halka",
                        "🪐 Çift Yörünge",
                        "🌊 Akışkan Halo",
                        "✨ Yıldız Halkası",
                        "🔥 Süpernova",
                        "💎 Prizma Vorteks"
                    ];
                    var currentRingStyle = 0;
                    try {
                        var savedRing = parseInt(localStorage.getItem('senseys_music_ring_style') || '0', 10);
                        if (!isNaN(savedRing) && savedRing >= 0 && savedRing < RING_STYLE_NAMES.length) {
                            currentRingStyle = savedRing;
                        }
                    } catch (e) {}
                    var ringPhaseAngle = 0;
                    var lastSpectrumLevels = [];
                    var lastBassPulse = 0;

                    function applyVizStyleUi() {
                        var rVis = document.getElementById('rhythmVis');
                        if (!rVis) return;
                        var isP = !!(pState && pState.isPlaying);
                        rVis.className = 'rhythm-visualizer' + (isP ? ' playing' : '');
                        var badge = document.getElementById('vizModeBadge');
                        if (badge) badge.textContent = RING_STYLE_NAMES[currentRingStyle];
                        drawRingVisualizer(lastSpectrumLevels, lastBassPulse);
                    }

                    window.cycleVisualizerStyle = function() {
                        currentRingStyle = (currentRingStyle + 1) % RING_STYLE_NAMES.length;
                        try { localStorage.setItem('senseys_music_ring_style', String(currentRingStyle)); } catch (e) {}
                        applyVizStyleUi();
                    };

                    function setPlayerFullscreenState(expand) {
                        isPlayerFullscreen = !!expand;
                        var shellEl = document.getElementById('musicShell');
                        if (shellEl) {
                            shellEl.classList.toggle('player-fullscreen-active', isPlayerFullscreen);
                        }
                        var expBtn = document.getElementById('btnPlayerExpand');
                        if (expBtn) {
                            expBtn.textContent = isPlayerFullscreen ? '⤡ Küçült' : '⛶';
                            expBtn.setAttribute('title', isPlayerFullscreen ? 'Küçült (Çift Dokunuş)' : 'Tam Ekran (Çift Dokunuş)');
                        }
                        try {
                            if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.setMusicPlayerFullscreen === 'function') {
                                window.SenseysMediaBridge.setMusicPlayerFullscreen(isPlayerFullscreen);
                            }
                        } catch (e) {}
                        requestAnimationFrame(function() {
                            drawRingVisualizer(lastSpectrumLevels, lastBassPulse);
                            if (pState && pState.currentTrack) {
                                var titleVp = document.getElementById('nowTitleViewport');
                                if (titleVp) applySmartMarquee(titleVp, pState.currentTrack.title || '');
                            }
                        });
                        setTimeout(function() {
                            drawRingVisualizer(lastSpectrumLevels, lastBassPulse);
                            if (!isPlayerFullscreen) renderList(true);
                        }, 65);
                    }

                    window.togglePlayerFullscreen = function() {
                        setPlayerFullscreenState(!isPlayerFullscreen);
                    };

                    window.__exitMusicPlayerFullscreen = function() {
                        setPlayerFullscreenState(false);
                    };

                    window.onExpandBtnClick = function(ev) {
                        if (ev && ev.stopPropagation) ev.stopPropagation();
                        togglePlayerFullscreen();
                    };

                    function getSymmetricBandAmp(lv, index, halfCount) {
                        if (!lv || lv.length === 0) return 0.05;
                        var symIdx = (index < halfCount) ? index : (halfCount * 2 - 1 - index);
                        var bandIdx = Math.min(lv.length - 1, Math.floor(symIdx * lv.length / halfCount));
                        return lv[bandIdx] || 0.04;
                    }

                    function drawRingVisualizer(lv, bassPulse) {
                        var canvas = document.getElementById('ringVizCanvas');
                        if (!canvas) return;
                        var rect = canvas.getBoundingClientRect();
                        var w = Math.max(120, Math.floor(rect.width));
                        var h = Math.max(96, Math.floor(rect.height));
                        var dpr = Math.min(window.devicePixelRatio || 1, 2);
                        if (canvas.width !== Math.floor(w * dpr) || canvas.height !== Math.floor(h * dpr)) {
                            canvas.width = Math.floor(w * dpr);
                            canvas.height = Math.floor(h * dpr);
                        }
                        var ctx = canvas.getContext('2d');
                        if (!ctx) return;
                        ctx.save();
                        ctx.scale(dpr, dpr);
                        ctx.clearRect(0, 0, w, h);

                        var cx = w / 2;
                        var cy = h / 2;
                        var minDim = Math.min(w, h);
                        var pulse = Math.max(0, Math.min(1, Number(bassPulse) || 0));
                        var baseRadius = minDim * 0.30 + pulse * (minDim * 0.048);
                        var maxOuterRadius = minDim * 0.488;
                        var maxRayLen = Math.max(12, maxOuterRadius - baseRadius);

                        if (pState && pState.isPlaying) {
                            ringPhaseAngle = (ringPhaseAngle + 0.011 + pulse * 0.024) % (Math.PI * 2);
                        }

                        if (currentRingStyle === 0) {
                            /* Mod 0: Klasik Neon Halka (Büyütülmüş 52 Radyal Işın) */
                            var innerGrad0 = ctx.createRadialGradient(cx, cy, 2, cx, cy, baseRadius * 1.16);
                            innerGrad0.addColorStop(0, 'rgba(0, 229, 255, ' + (0.16 + pulse * 0.32).toFixed(2) + ')');
                            innerGrad0.addColorStop(0.65, 'rgba(124, 58, 237, ' + (0.14 + pulse * 0.24).toFixed(2) + ')');
                            innerGrad0.addColorStop(1, 'rgba(15, 23, 42, 0)');
                            ctx.fillStyle = innerGrad0;
                            ctx.beginPath();
                            ctx.arc(cx, cy, baseRadius * 1.16, 0, Math.PI * 2);
                            ctx.fill();

                            var rays0 = 52;
                            var half0 = rays0 / 2;
                            ctx.lineCap = 'round';
                            ctx.lineWidth = Math.max(2.2, minDim * 0.025);
                            for (var r0 = 0; r0 < rays0; r0++) {
                                var amp0 = getSymmetricBandAmp(lv, r0, half0);
                                var sym0 = (r0 < half0) ? r0 : (rays0 - 1 - r0);
                                var len0 = (minDim * 0.018) + amp0 * maxRayLen;
                                var ang0 = (r0 / rays0) * Math.PI * 2 - Math.PI / 2 + ringPhaseAngle;
                                var hue0 = (185 + (sym0 / half0) * 155 + pulse * 25) % 360;
                                ctx.strokeStyle = 'hsl(' + Math.round(hue0) + ', 96%, ' + Math.round(56 + amp0 * 18) + '%)';
                                ctx.beginPath();
                                ctx.moveTo(cx + Math.cos(ang0) * baseRadius, cy + Math.sin(ang0) * baseRadius);
                                ctx.lineTo(cx + Math.cos(ang0) * (baseRadius + len0), cy + Math.sin(ang0) * (baseRadius + len0));
                                ctx.stroke();
                            }
                            ctx.beginPath();
                            ctx.arc(cx, cy, baseRadius, 0, Math.PI * 2);
                            ctx.lineWidth = Math.max(2, minDim * 0.014 + pulse * 2);
                            ctx.strokeStyle = 'rgba(216, 180, 254, ' + (0.68 + pulse * 0.32).toFixed(2) + ')';
                            ctx.stroke();

                        } else if (currentRingStyle === 1) {
                            /* Mod 1: Çift Yörünge (İçe ve Dışa Aynalı Simetrik Çift Halka) */
                            var midRadius1 = minDim * 0.335 + pulse * (minDim * 0.03);
                            var outSpan1 = Math.max(10, maxOuterRadius - midRadius1);
                            var inSpan1 = midRadius1 * 0.48;
                            var rays1 = 56;
                            var half1 = rays1 / 2;
                            ctx.lineCap = 'round';
                            ctx.lineWidth = Math.max(2, minDim * 0.021);

                            for (var r1 = 0; r1 < rays1; r1++) {
                                var amp1 = getSymmetricBandAmp(lv, r1, half1);
                                var sym1 = (r1 < half1) ? r1 : (rays1 - 1 - r1);
                                var ang1 = (r1 / rays1) * Math.PI * 2 - Math.PI / 2 - ringPhaseAngle * 0.85;
                                var outLen1 = (minDim * 0.012) + amp1 * outSpan1;
                                var inLen1 = (minDim * 0.01) + amp1 * inSpan1;
                                var cos1 = Math.cos(ang1);
                                var sin1 = Math.sin(ang1);
                                var hue1 = (300 + (sym1 / half1) * 110 + pulse * 30) % 360;
                                ctx.strokeStyle = 'hsla(' + Math.round(hue1) + ', 95%, ' + Math.round(58 + amp1 * 18) + '%, 0.94)';
                                ctx.beginPath();
                                ctx.moveTo(cx + cos1 * (midRadius1 - inLen1), cy + sin1 * (midRadius1 - inLen1));
                                ctx.lineTo(cx + cos1 * (midRadius1 + outLen1), cy + sin1 * (midRadius1 + outLen1));
                                ctx.stroke();
                            }
                            ctx.beginPath();
                            ctx.arc(cx, cy, midRadius1, 0, Math.PI * 2);
                            ctx.lineWidth = Math.max(2, minDim * 0.012);
                            ctx.strokeStyle = 'rgba(56, 189, 248, ' + (0.72 + pulse * 0.28).toFixed(2) + ')';
                            ctx.stroke();

                            ctx.beginPath();
                            ctx.arc(cx, cy, midRadius1 * 0.34 + pulse * (minDim * 0.035), 0, Math.PI * 2);
                            ctx.fillStyle = 'rgba(236, 72, 153, ' + (0.22 + pulse * 0.36).toFixed(2) + ')';
                            ctx.fill();

                        } else if (currentRingStyle === 2) {
                            /* Mod 2: Akışkan Halo (3 Katmanlı Neon Plazma Dalga Halkası) */
                            var pts2 = 64;
                            var half2 = pts2 / 2;
                            var layers = [
                                { color: 'rgba(0, 229, 255, 0.92)', fill: 'rgba(0, 229, 255, 0.10)', scale: 1.0, rot: ringPhaseAngle, width: 0.022 },
                                { color: 'rgba(192, 132, 252, 0.88)', fill: 'rgba(168, 85, 247, 0.10)', scale: 0.86, rot: -ringPhaseAngle * 1.3 + 0.7, width: 0.018 },
                                { color: 'rgba(244, 63, 94, 0.82)', fill: 'rgba(244, 63, 94, 0.08)', scale: 0.72, rot: ringPhaseAngle * 1.6 + 1.4, width: 0.015 }
                            ];
                            for (var li = 0; li < layers.length; li++) {
                                var lay = layers[li];
                                var coords = [];
                                for (var p2 = 0; p2 < pts2; p2++) {
                                    var amp2 = getSymmetricBandAmp(lv, p2, half2);
                                    var ripple = Math.sin(p2 * 0.45 + lay.rot * 3) * (minDim * 0.012 * (0.3 + pulse));
                                    var rad2 = (baseRadius * lay.scale) + amp2 * maxRayLen * lay.scale + ripple;
                                    var ang2 = (p2 / pts2) * Math.PI * 2 - Math.PI / 2 + lay.rot;
                                    coords.push({ x: cx + Math.cos(ang2) * rad2, y: cy + Math.sin(ang2) * rad2 });
                                }
                                ctx.beginPath();
                                var firstMidX = (coords[pts2 - 1].x + coords[0].x) / 2;
                                var firstMidY = (coords[pts2 - 1].y + coords[0].y) / 2;
                                ctx.moveTo(firstMidX, firstMidY);
                                for (var k2 = 0; k2 < pts2; k2++) {
                                    var nxt = coords[(k2 + 1) % pts2];
                                    var mx = (coords[k2].x + nxt.x) / 2;
                                    var my = (coords[k2].y + nxt.y) / 2;
                                    ctx.quadraticCurveTo(coords[k2].x, coords[k2].y, mx, my);
                                }
                                ctx.closePath();
                                ctx.fillStyle = lay.fill;
                                ctx.fill();
                                ctx.lineWidth = Math.max(2, minDim * lay.width);
                                ctx.strokeStyle = lay.color;
                                ctx.stroke();
                            }

                        } else if (currentRingStyle === 3) {
                            /* Mod 3: Yıldız Halkası (Işıltılı İnci Küreler + Yörünge Kıvılcımları) */
                            var dots3 = 40;
                            var half3 = dots3 / 2;
                            ctx.beginPath();
                            ctx.arc(cx, cy, baseRadius * 0.96, 0, Math.PI * 2);
                            ctx.lineWidth = Math.max(1.5, minDim * 0.01);
                            ctx.strokeStyle = 'rgba(250, 204, 21, ' + (0.35 + pulse * 0.4).toFixed(2) + ')';
                            ctx.stroke();

                            for (var d3 = 0; d3 < dots3; d3++) {
                                var amp3 = getSymmetricBandAmp(lv, d3, half3);
                                var sym3 = (d3 < half3) ? d3 : (dots3 - 1 - d3);
                                var ang3 = (d3 / dots3) * Math.PI * 2 - Math.PI / 2 + ringPhaseAngle * 0.9;
                                var dist3 = baseRadius + amp3 * maxRayLen * 0.92;
                                var px3 = cx + Math.cos(ang3) * dist3;
                                var py3 = cy + Math.sin(ang3) * dist3;
                                var orbR = Math.max(2.4, minDim * (0.016 + amp3 * 0.022));
                                var hue3 = (42 + (sym3 / half3) * 260 + pulse * 35) % 360;

                                ctx.beginPath();
                                ctx.moveTo(cx + Math.cos(ang3) * (baseRadius * 0.96), cy + Math.sin(ang3) * (baseRadius * 0.96));
                                ctx.lineTo(px3, py3);
                                ctx.lineWidth = Math.max(1.2, minDim * 0.008);
                                ctx.strokeStyle = 'hsla(' + Math.round(hue3) + ', 95%, 65%, 0.42)';
                                ctx.stroke();

                                ctx.beginPath();
                                ctx.arc(px3, py3, orbR, 0, Math.PI * 2);
                                ctx.fillStyle = 'hsl(' + Math.round(hue3) + ', 98%, ' + Math.round(60 + amp3 * 22) + '%)';
                                ctx.fill();

                                if (amp3 > 0.42) {
                                    var sparkDist = Math.min(maxOuterRadius, dist3 + orbR * 2.1);
                                    ctx.beginPath();
                                    ctx.arc(cx + Math.cos(ang3) * sparkDist, cy + Math.sin(ang3) * sparkDist, orbR * 0.48, 0, Math.PI * 2);
                                    ctx.fillStyle = 'rgba(255, 255, 255, 0.88)';
                                    ctx.fill();
                                }
                            }

                        } else if (currentRingStyle === 4) {
                            /* Mod 4: Süpernova (Kademeli LED Reaktör Halka Blokları) */
                            var segs4 = 32;
                            var half4 = segs4 / 2;
                            var maxTiers = 5;
                            var tierGap = maxRayLen / maxTiers;
                            var segArc = (Math.PI * 2 / segs4) * 0.68;

                            var coreGrad4 = ctx.createRadialGradient(cx, cy, 2, cx, cy, baseRadius * 0.92);
                            coreGrad4.addColorStop(0, 'rgba(251, 146, 60, ' + (0.24 + pulse * 0.42).toFixed(2) + ')');
                            coreGrad4.addColorStop(1, 'rgba(15, 23, 42, 0)');
                            ctx.fillStyle = coreGrad4;
                            ctx.beginPath();
                            ctx.arc(cx, cy, baseRadius * 0.92, 0, Math.PI * 2);
                            ctx.fill();

                            ctx.lineCap = 'butt';
                            ctx.lineWidth = Math.max(2.5, tierGap * 0.66);
                            for (var s4 = 0; s4 < segs4; s4++) {
                                var amp4 = getSymmetricBandAmp(lv, s4, half4);
                                var activeTiers = Math.max(1, Math.min(maxTiers, Math.ceil(amp4 * maxTiers + 0.15)));
                                var aStart = (s4 / segs4) * Math.PI * 2 - Math.PI / 2 + ringPhaseAngle * 0.5;
                                for (var t4 = 0; t4 < activeTiers; t4++) {
                                    var rTier = baseRadius + t4 * tierGap + tierGap * 0.45;
                                    var hue4 = (165 + t4 * 46 + pulse * 20) % 360;
                                    ctx.strokeStyle = 'hsl(' + Math.round(hue4) + ', 96%, ' + Math.round(54 + t4 * 6) + '%)';
                                    ctx.beginPath();
                                    ctx.arc(cx, cy, rTier, aStart, aStart + segArc);
                                    ctx.stroke();
                                }
                            }

                        } else {
                            /* Mod 5: Prizma Vorteks (Kavisli Türbin Kanatları + Dönen İç Çokgen) */
                            var blades5 = 36;
                            var half5 = blades5 / 2;
                            ctx.lineCap = 'round';
                            ctx.lineWidth = Math.max(2.2, minDim * 0.022);
                            for (var b5 = 0; b5 < blades5; b5++) {
                                var amp5 = getSymmetricBandAmp(lv, b5, half5);
                                var sym5 = (b5 < half5) ? b5 : (blades5 - 1 - b5);
                                var a1 = (b5 / blades5) * Math.PI * 2 - Math.PI / 2 + ringPhaseAngle * 1.25;
                                var twist = 0.22 + amp5 * 0.36;
                                var rOut5 = baseRadius + (minDim * 0.02) + amp5 * maxRayLen;
                                var rCtrl5 = baseRadius + (rOut5 - baseRadius) * 0.55;
                                var hue5 = (250 + (sym5 / half5) * 140 + pulse * 35) % 360;
                                ctx.strokeStyle = 'hsl(' + Math.round(hue5) + ', 96%, ' + Math.round(58 + amp5 * 18) + '%)';
                                ctx.beginPath();
                                ctx.moveTo(cx + Math.cos(a1) * baseRadius, cy + Math.sin(a1) * baseRadius);
                                ctx.quadraticCurveTo(
                                    cx + Math.cos(a1 + twist * 0.55) * rCtrl5,
                                    cy + Math.sin(a1 + twist * 0.55) * rCtrl5,
                                    cx + Math.cos(a1 + twist) * rOut5,
                                    cy + Math.sin(a1 + twist) * rOut5
                                );
                                ctx.stroke();
                            }

                            var sides5 = 6;
                            var polyR = baseRadius * (0.76 + pulse * 0.16);
                            ctx.beginPath();
                            for (var v5 = 0; v5 <= sides5; v5++) {
                                var pa5 = (v5 / sides5) * Math.PI * 2 - ringPhaseAngle * 1.8;
                                var vx = cx + Math.cos(pa5) * polyR;
                                var vy = cy + Math.sin(pa5) * polyR;
                                if (v5 === 0) ctx.moveTo(vx, vy); else ctx.lineTo(vx, vy);
                            }
                            ctx.closePath();
                            ctx.lineWidth = Math.max(2, minDim * 0.013);
                            ctx.strokeStyle = 'rgba(105, 240, 174, ' + (0.62 + pulse * 0.38).toFixed(2) + ')';
                            ctx.stroke();
                        }

                        ctx.restore();
                    }

                    window.__onLocalMusicSpectrum = function(levels, bassPulse) {
                        try {
                            var rVis = document.getElementById('rhythmVis');
                            if (!rVis) return;
                            rVis.classList.toggle('playing', !!pState.isPlaying);
                            lastSpectrumLevels = (Array.isArray(levels) && levels.length > 0) ? levels : [];
                            lastBassPulse = Number(bassPulse) || 0;
                            drawRingVisualizer(lastSpectrumLevels, lastBassPulse);
                        } catch (e) {}
                    };
                    applyVizStyleUi();

                    window.__onTrackDurationsResolved = function(rawMapJson) {
                        try {
                            var mapObj = typeof rawMapJson === 'string' ? JSON.parse(rawMapJson) : rawMapJson;
                            if (!mapObj) return;
                            var needsReRender = false;
                            for (var i = 0; i < tracks.length; i++) {
                                var tid = tracks[i].id;
                                var val = mapObj[tid];
                                if (!val) continue;
                                if (typeof val === 'number' && val > 0) {
                                    tracks[i].durMs = val;
                                    var el = document.getElementById('dur_' + tid);
                                    if (el) el.textContent = fmtTime(val);
                                } else if (typeof val === 'object') {
                                    if (val.durMs && val.durMs > 0) {
                                        tracks[i].durMs = val.durMs;
                                        var el = document.getElementById('dur_' + tid);
                                        if (el) el.textContent = fmtTime(val.durMs);
                                    }
                                    if (val.title && val.title !== tracks[i].title) {
                                        tracks[i].title = val.title;
                                        needsReRender = true;
                                    }
                                    if (val.artist && val.artist !== tracks[i].artist) {
                                        tracks[i].artist = val.artist;
                                        needsReRender = true;
                                    }
                                    if (val.album && val.album !== tracks[i].album) {
                                        tracks[i].album = val.album;
                                        needsReRender = true;
                                    }
                                }
                            }
                            if (needsReRender) {
                                try {
                                    tracks.sort(function(a, b) {
                                        return String(a.title || '').localeCompare(String(b.title || ''), 'tr');
                                    });
                                } catch (sortErr) {}
                                renderList(false);
                                if (pState && pState.currentTrack) {
                                    var cur = tracks.find(function(t) { return t.id === pState.currentTrack.id; });
                                    if (cur) {
                                        pState.currentTrack.title = cur.title;
                                        pState.currentTrack.artist = cur.artist;
                                        pState.currentTrack.album = cur.album;
                                        updatePlayerUi(true);
                                    }
                                }
                            }
                        } catch (e) {}
                    };

                    (function initMusicHub() {
                        var slider = document.getElementById('seekSlider');
                        slider.addEventListener('pointerdown', function() { isUserSeeking = true; });
                        slider.addEventListener('touchstart', function() { isUserSeeking = true; }, {passive: true});
                        slider.addEventListener('input', function() {
                            if (pState.durMs > 0) {
                                var target = Math.round((slider.value / 1000) * pState.durMs);
                                document.getElementById('curTimeText').textContent = fmtTime(target);
                            }
                        });
                        function commitSeek() {
                            if (!isUserSeeking) return;
                            isUserSeeking = false;
                            if (pState.durMs > 0 && window.SenseysMusicBridge) {
                                var targetMs = Math.round((slider.value / 1000) * pState.durMs);
                                window.SenseysMusicBridge.seekToAction(targetMs);
                            }
                        }
                        slider.addEventListener('change', commitSeek);
                        slider.addEventListener('pointerup', commitSeek);
                        slider.addEventListener('touchend', commitSeek);

                        var sInp = document.getElementById('musicSearchInput');
                        sInp.addEventListener('focus', function() { window.__senseysLastInput = sInp; });
                        sInp.addEventListener('input', function() { renderList(false); });

                        /* Halka Visualizer: Tek Tık -> Animasyon Değiştir, Çift Tık -> Tam Ekran Player */
                        var rVisEl = document.getElementById('rhythmVis');
                        var visTapTimer = null;
                        var lastVisTapMs = 0;
                        if (rVisEl) {
                            rVisEl.addEventListener('click', function(ev) {
                                if (ev && ev.stopPropagation) ev.stopPropagation();
                                var now = Date.now();
                                if (now - lastVisTapMs < 290) {
                                    if (visTapTimer) {
                                        clearTimeout(visTapTimer);
                                        visTapTimer = null;
                                    }
                                    lastVisTapMs = 0;
                                    togglePlayerFullscreen();
                                } else {
                                    lastVisTapMs = now;
                                    if (visTapTimer) clearTimeout(visTapTimer);
                                    visTapTimer = setTimeout(function() {
                                        visTapTimer = null;
                                        cycleVisualizerStyle();
                                    }, 275);
                                }
                            });
                        }

                        /* Player Kartının Boş/Kapak Alanına Çift Tıklandığında da Tam Ekran Aç/Kapat */
                        var pPaneEl = document.getElementById('playerPane');
                        var lastPaneTapMs = 0;
                        if (pPaneEl) {
                            pPaneEl.addEventListener('click', function(ev) {
                                var tgt = ev ? ev.target : null;
                                if (tgt && tgt.closest && tgt.closest('button, input, a, #rhythmVis')) {
                                    return;
                                }
                                var now = Date.now();
                                if (now - lastPaneTapMs < 300) {
                                    lastPaneTapMs = 0;
                                    togglePlayerFullscreen();
                                } else {
                                    lastPaneTapMs = now;
                                }
                            });
                        }

                        window.addEventListener('resize', function() {
                            updatePlayerUi(true);
                            drawRingVisualizer(lastSpectrumLevels, lastBassPulse);
                            if (pState.currentTrack) {
                                var activeCell = document.getElementById('activeSongTitleCell');
                                if (activeCell) applySmartMarquee(activeCell, pState.currentTrack.title || '');
                            }
                        });

                        if (window.SenseysMusicBridge) {
                            window.SenseysMusicBridge.loadLibraryAsync(false);
                        }
                    })();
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
        RadioPlayerEngine.stop(ctx)
        LocalMusicPlayerManager.stop(ctx)
        AndroidAutoManager.setMediaSessionCallbackListener(null)
        AndroidAutoManager.releaseDrivingMediaSession(ctx)
        mainHandler.removeCallbacks(keepAliveRunnable)
        AndroidAutoManager.removeStateListener(androidAutoStateListener)
        PhoneAppsManager.removeMirrorSessionListener(mirrorAppSessionListener)
        PhoneAppsManager.onMirrorViewClosed(ctx)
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
