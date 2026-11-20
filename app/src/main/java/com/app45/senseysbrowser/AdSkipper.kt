package com.app45.senseysbrowser

import android.webkit.WebView

/**
 * YouTube (m.youtube.com / www.youtube.com) ve YouTube Music üzerindeki
 * reklamları araç ekranındaki donanım kodeklerini (MediaCodec) bozmadan
 * güvenli şekilde atlayan JavaScript modülü.
 */
object AdSkipper {

    private val AD_SKIPPER_SCRIPT = """
        (function() {
            if (window.__senseysAdSkipperActive) return;
            window.__senseysAdSkipperActive = true;
            window.__senseysMutedByAd = false;

            function isVisible(el) {
                if (!el) return false;
                var style = window.getComputedStyle(el);
                return style && style.display !== 'none' && style.visibility !== 'hidden' && el.offsetWidth > 0 && el.offsetHeight > 0;
            }

            function skipAds() {
                try {
                    // 1. "Reklamı Atla" (Skip Ad) ve overlay kapatma butonlarını bul ve tıkla
                    var skipSelectors = [
                        '.ytp-ad-skip-button',
                        '.ytp-ad-skip-button-modern',
                        '.ytp-skip-ad-button',
                        '.ytm-skip-ad-button',
                        '.ytp-ad-skip-button-slot button',
                        '.ytp-ad-skip-button-container button',
                        '.ytp-ad-overlay-close-button'
                    ];
                    for (var i = 0; i < skipSelectors.length; i++) {
                        var buttons = document.querySelectorAll(skipSelectors[i]);
                        for (var j = 0; j < buttons.length; j++) {
                            var btn = buttons[j];
                            if (isVisible(btn) && typeof btn.click === 'function') {
                                btn.click();
                            }
                        }
                    }

                    // 2. Yalnızca oynatıcı gerçekten reklam modundaysa (ad-showing / ad-interrupting) müdahale et
                    var player = document.querySelector('#movie_player, .html5-video-player');
                    var isAdShowing = player !== null && (
                        player.classList.contains('ad-showing') ||
                        player.classList.contains('ad-interrupting')
                    );

                    var video = document.querySelector('video.html5-main-video') || document.querySelector('video');
                    if (isAdShowing && video) {
                        if (!video.muted) {
                            video.muted = true;
                            window.__senseysMutedByAd = true;
                        }
                        // AAOS donanım MediaCodec'ini çökertmemek için güvenli hız (2.0x)
                        if (video.playbackRate < 2.0) {
                            try { video.playbackRate = 2.0; } catch (e) {}
                        }
                        // Yalnızca reklam akışı başladıktan sonra (currentTime > 0.6s) ileri sar
                        if (isFinite(video.duration) && video.duration > 1.5 && video.duration < 180 &&
                            video.currentTime > 0.6 && video.currentTime < video.duration - 0.4) {
                            try { video.currentTime = video.duration - 0.2; } catch (e) {}
                        }
                    } else if (video) {
                        if (window.__senseysMutedByAd) {
                            video.muted = false;
                            window.__senseysMutedByAd = false;
                        }
                        if (video.playbackRate > 1.25) {
                            try { video.playbackRate = 1.0; } catch (e) {}
                        }
                    }

                    // 3. Oynatıcı dışındaki sayfa içi reklam kartlarını gizle
                    var bannerSelectors = [
                        '#masthead-ad',
                        'ytd-companion-slot-renderer',
                        'ytd-action-companion-ad-renderer',
                        'ytd-display-ad-renderer',
                        'ytd-promoted-sparkles-web-renderer',
                        'ytm-companion-ad-renderer',
                        'ytm-promoted-sparkles-web-renderer',
                        '.ytp-ad-overlay-container'
                    ];
                    for (var k = 0; k < bannerSelectors.length; k++) {
                        var banners = document.querySelectorAll(bannerSelectors[k]);
                        for (var m = 0; m < banners.length; m++) {
                            if (banners[m].style.display !== 'none') {
                                banners[m].style.display = 'none';
                            }
                        }
                    }
                } catch (e) {}
            }

            setInterval(skipAds, 650);
        })();
    """.trimIndent()

    fun inject(webView: WebView?) {
        webView?.evaluateJavascript(AD_SKIPPER_SCRIPT, null)
    }
}
