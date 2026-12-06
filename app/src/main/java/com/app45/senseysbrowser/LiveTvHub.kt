package com.app45.senseysbrowser

/**
 * Canlı TV & IPTV Merkezi (Xtream Codes + M3U + TS/HLS Çift Motorlu Video Oynatıcı).
 *
 * Özellikler:
 * 1. Hazır Entegre Kategorili Kanal Listesi + M3U / Xtream Codes Desteği:
 *    - Android Native IPTV Köprüsü (`SenseysIptvBridge`) üzerinden CORS / HTTP engeline
 *      takılmadan özel M3U veya Xtream listeleri yüklenebilir.
 * 2. Çift Motorlu Canlı Yayın Oynatıcı (`mpegts.js` + `hls.js` + Yerel Akış Proxy'si):
 *    - `output=ts` (`.ts` MPEG-TS) yayınlarını `mpegts.js` ve yerel proxy (`127.0.0.1:4548`) ile oynatır.
 *    - `.m3u8` (HLS) yayınlarını `hls.js` ile oynatır.
 */
object LiveTvHub {

    fun buildLiveTvHtml(): String {
        val defaultUserIptv = IptvBridge.DEFAULT_USER_IPTV_URL
        return """
            <!DOCTYPE html>
            <html lang="tr">
            <head>
                <meta charset="UTF-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                <title>Canlı TV &amp; IPTV — Sensey's Auto Browser</title>
                <script src="https://cdn.jsdelivr.net/npm/hls.js@1.5.15/dist/hls.min.js" async></script>
                <script src="https://cdn.jsdelivr.net/npm/mpegts.js@1.7.3/dist/mpegts.js" async></script>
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
                        background: #0b0e14;
                        color: #ffffff;
                        font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                        overflow: hidden;
                    }
                    .iptv-shell {
                        display: flex;
                        flex-direction: column;
                        width: 100%;
                        height: 100%;
                    }
                    .iptv-topbar {
                        height: 56px;
                        background: #0e131f;
                        border-bottom: 1px solid rgba(255, 255, 255, 0.1);
                        padding: 0 12px;
                        display: flex;
                        flex-direction: row;
                        align-items: center;
                        gap: 8px;
                        flex-shrink: 0;
                        z-index: 25;
                    }
                    .iptv-header-row {
                        display: flex;
                        align-items: center;
                        gap: 8px;
                        flex-wrap: nowrap;
                        width: 100%;
                        min-width: 0;
                    }
                    .nav-icon-btn {
                        width: 40px;
                        height: 40px;
                        border-radius: 12px;
                        border: 1px solid rgba(255, 255, 255, 0.15);
                        background: rgba(255, 255, 255, 0.1);
                        color: #ffffff;
                        font-size: 17px;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        cursor: pointer;
                        flex-shrink: 0;
                    }
                    .nav-icon-btn:active {
                        transform: scale(0.95);
                        background: rgba(255, 255, 255, 0.2);
                    }
                    /* Açılır Ana Mod Seçici: Hazır TV / IPTV'm / Favoriler */
                    .mode-dropdown-wrap {
                        position: relative;
                        flex-shrink: 0;
                    }
                    .mode-dropdown-trigger {
                        height: 38px;
                        padding: 0 11px;
                        border-radius: 11px;
                        border: 1px solid rgba(255, 255, 255, 0.18);
                        background: linear-gradient(135deg, #00b0ff, #0069c0);
                        color: #ffffff;
                        font-size: 12px;
                        font-weight: 800;
                        display: inline-flex;
                        align-items: center;
                        gap: 6px;
                        cursor: pointer;
                        white-space: nowrap;
                        box-shadow: 0 2px 10px rgba(0, 176, 255, 0.3);
                    }
                    .mode-dropdown-trigger.iptv-mode {
                        background: linear-gradient(135deg, #8e24aa, #4a148c);
                        border-color: rgba(234, 128, 252, 0.45);
                        box-shadow: 0 2px 10px rgba(142, 36, 170, 0.45);
                    }
                    .mode-dropdown-trigger.fav-mode {
                        background: linear-gradient(135deg, #f59e0b, #b45309);
                        border-color: rgba(253, 224, 71, 0.45);
                        box-shadow: 0 2px 10px rgba(245, 158, 11, 0.4);
                    }
                    .mode-dropdown-trigger .m-cnt {
                        font-size: 11px;
                        padding: 1px 6px;
                        border-radius: 999px;
                        background: rgba(0, 0, 0, 0.3);
                        color: #ffffff;
                    }
                    .mode-dropdown-trigger .m-caret {
                        font-size: 10px;
                        opacity: 0.85;
                    }
                    .mode-dropdown-menu {
                        display: none;
                        position: absolute;
                        top: calc(100% + 6px);
                        left: 0;
                        min-width: 195px;
                        background: #131926;
                        border: 1px solid rgba(255, 255, 255, 0.18);
                        border-radius: 13px;
                        padding: 6px;
                        box-shadow: 0 12px 28px rgba(0, 0, 0, 0.65);
                        z-index: 60;
                        flex-direction: column;
                        gap: 4px;
                    }
                    .mode-dropdown-menu.open {
                        display: flex;
                    }
                    .mode-menu-item {
                        height: 38px;
                        padding: 0 11px;
                        border-radius: 9px;
                        border: none;
                        background: transparent;
                        color: #cbd5e1;
                        font-size: 12px;
                        font-weight: 800;
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 8px;
                        cursor: pointer;
                        text-align: left;
                    }
                    .mode-menu-item:active {
                        background: rgba(255, 255, 255, 0.08);
                    }
                    .mode-menu-item.active {
                        background: rgba(0, 176, 255, 0.2);
                        color: #38bdf8;
                    }
                    .mode-menu-item .m-cnt {
                        font-size: 11px;
                        padding: 2px 7px;
                        border-radius: 999px;
                        background: rgba(255, 255, 255, 0.08);
                        color: #e2e8f0;
                    }

                    .iptv-search {
                        width: 125px;
                        min-width: 95px;
                        height: 38px;
                        border-radius: 11px;
                        border: 1px solid rgba(255, 255, 255, 0.15);
                        background: #141926;
                        color: #ffffff;
                        padding: 0 10px;
                        font-size: 12px;
                        font-weight: 600;
                        outline: none;
                        flex-shrink: 0;
                        transition: width 0.2s ease, border-color 0.15s ease;
                    }
                    .iptv-search:focus {
                        width: 175px;
                        border-color: #00e5ff;
                    }
                    .top-btn {
                        height: 38px;
                        padding: 0 11px;
                        border-radius: 11px;
                        border: 1px solid rgba(255, 255, 255, 0.16);
                        background: rgba(255, 255, 255, 0.07);
                        color: #f1f5f9;
                        font-weight: 800;
                        font-size: 12px;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        gap: 5px;
                        cursor: pointer;
                        white-space: nowrap;
                        flex-shrink: 0;
                    }
                    .top-btn.m3u-btn {
                        background: linear-gradient(135deg, #7b1fa2, #4a148c);
                        border-color: rgba(206, 147, 216, 0.45);
                        color: #ffffff;
                    }
                    .top-btn.icon-only {
                        width: 40px;
                        height: 40px;
                        padding: 0;
                        font-size: 18px;
                    }
                    .top-btn.cat-grid-btn {
                        width: 38px;
                        height: 38px;
                        padding: 0;
                        font-size: 15px;
                        background: rgba(56, 189, 248, 0.14);
                        border-color: rgba(56, 189, 248, 0.35);
                        color: #7dd3fc;
                    }
                    .top-btn:active {
                        transform: scale(0.96);
                    }

                    /* Tek Satır Büyük Kategori Butonları (Üst Barda Yatay Kaydırılabilir) */
                    .cats-bar {
                        flex: 1;
                        min-width: 0;
                        display: flex;
                        align-items: center;
                        gap: 7px;
                        overflow-x: auto;
                        scrollbar-width: none;
                        padding: 2px 2px;
                    }
                    .cats-bar::-webkit-scrollbar {
                        display: none;
                    }
                    .cat-chip {
                        height: 40px;
                        padding: 0 14px;
                        border-radius: 12px;
                        background: rgba(255, 255, 255, 0.07);
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        color: #e2e8f0;
                        font-size: 13px;
                        font-weight: 800;
                        white-space: nowrap;
                        cursor: pointer;
                        display: inline-flex;
                        align-items: center;
                        gap: 6px;
                        flex-shrink: 0;
                    }
                    .cat-chip .cnt {
                        font-size: 11px;
                        padding: 2px 7px;
                        border-radius: 999px;
                        background: rgba(0, 0, 0, 0.38);
                        color: #cbd5e1;
                    }
                    .cat-chip.iptv-tab {
                        border-color: rgba(206, 147, 216, 0.35);
                        background: rgba(123, 31, 162, 0.16);
                        color: #f3e5f5;
                    }
                    .cat-chip.iptv-tab.active {
                        background: linear-gradient(135deg, #8e24aa, #4a148c);
                        color: #ffffff;
                        border-color: #ea80fc;
                        box-shadow: 0 3px 10px rgba(142, 36, 170, 0.4);
                    }
                    .cat-chip.active {
                        background: linear-gradient(135deg, #00b0ff, #0069c0);
                        color: #ffffff;
                        border-color: rgba(128, 216, 255, 0.65);
                        box-shadow: 0 3px 10px rgba(0, 176, 255, 0.3);
                    }
                    .cat-chip.active .cnt {
                        background: rgba(255, 255, 255, 0.22);
                        color: #ffffff;
                    }

                    /* Ana Gövde */
                    .iptv-body {
                        flex: 1;
                        display: flex;
                        flex-direction: row;
                        min-height: 0;
                        overflow: hidden;
                    }

                    /* Video Oynatıcı Bölümü */
                    .player-pane {
                        width: 50%;
                        min-width: 240px;
                        background: #05070b;
                        border-right: 1px solid rgba(255, 255, 255, 0.09);
                        display: flex;
                        flex-direction: column;
                        justify-content: space-between;
                        position: relative;
                    }
                    .video-stage {
                        flex: 1;
                        width: 100%;
                        min-height: 140px;
                        position: relative;
                        background: #000000;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        overflow: hidden;
                    }
                    video#tvVideo {
                        position: absolute;
                        inset: 0;
                        width: 100%;
                        height: 100%;
                        object-fit: fill;
                        background: #000000;
                    }
                    .video-overlay-msg {
                        position: absolute;
                        inset: 0;
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        justify-content: center;
                        gap: 10px;
                        padding: 16px;
                        text-align: center;
                        background: rgba(8, 11, 18, 0.82);
                        z-index: 5;
                        pointer-events: auto;
                    }
                    .video-overlay-msg.hidden {
                        display: none;
                    }
                    .ov-icon {
                        font-size: 34px;
                    }
                    .ov-title {
                        font-size: 15px;
                        font-weight: 800;
                        color: #ffffff;
                    }
                    .ov-sub {
                        font-size: 12px;
                        color: #94a3b8;
                        max-width: 320px;
                        line-height: 1.4;
                    }
                    .ov-actions {
                        display: flex;
                        gap: 8px;
                        flex-wrap: wrap;
                        justify-content: center;
                        margin-top: 4px;
                    }
                    .ov-btn {
                        padding: 8px 14px;
                        border-radius: 10px;
                        border: 1px solid rgba(255, 255, 255, 0.2);
                        background: linear-gradient(135deg, #00b0ff, #0069c0);
                        color: #fff;
                        font-size: 12px;
                        font-weight: 800;
                        cursor: pointer;
                    }
                    .ov-btn.secondary {
                        background: rgba(255, 255, 255, 0.1);
                    }

                    /* Oynatıcı Alt Bilgi ve Kontrol Çubuğu */
                    .player-info-bar {
                        background: #111520;
                        border-top: 1px solid rgba(255, 255, 255, 0.08);
                        padding: 10px 12px;
                        display: flex;
                        flex-direction: column;
                        gap: 8px;
                    }
                    .ch-now-row {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 8px;
                    }
                    .ch-now-left {
                        display: flex;
                        align-items: center;
                        gap: 10px;
                        min-width: 0;
                        flex: 1;
                    }
                    .ch-now-badge {
                        width: 40px;
                        height: 40px;
                        border-radius: 11px;
                        background: linear-gradient(135deg, #00897b, #004d40);
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-weight: 900;
                        font-size: 13px;
                        color: #fff;
                        flex-shrink: 0;
                    }
                    .ch-now-meta {
                        display: flex;
                        flex-direction: column;
                        gap: 2px;
                        min-width: 0;
                    }
                    .ch-now-name {
                        font-size: 15px;
                        font-weight: 800;
                        color: #ffffff;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .ch-now-cat {
                        font-size: 11px;
                        color: #94a3b8;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .status-pill {
                        font-size: 10px;
                        font-weight: 800;
                        padding: 3px 8px;
                        border-radius: 999px;
                        background: rgba(255, 255, 255, 0.08);
                        color: #cbd5e1;
                        flex-shrink: 0;
                    }
                    .status-pill.live {
                        background: rgba(0, 230, 118, 0.2);
                        color: #69f0ae;
                        border: 1px solid rgba(0, 230, 118, 0.4);
                    }
                    .status-pill.loading {
                        background: rgba(255, 171, 0, 0.2);
                        color: #ffd740;
                        border: 1px solid rgba(255, 171, 0, 0.4);
                    }
                    .ch-now-right {
                        display: flex;
                        align-items: center;
                        gap: 6px;
                        flex-shrink: 0;
                    }
                    .mini-action-btn {
                        height: 30px;
                        padding: 0 9px;
                        border-radius: 8px;
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        background: rgba(255, 255, 255, 0.07);
                        color: #cbd5e1;
                        font-size: 11px;
                        font-weight: 800;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        gap: 4px;
                        cursor: pointer;
                    }
                    .mini-action-btn.fav-on {
                        color: #ffd54f;
                        border-color: rgba(255, 213, 79, 0.5);
                        background: rgba(255, 213, 79, 0.16);
                    }
                    .player-btn-row {
                        display: grid;
                        grid-template-columns: repeat(4, 1fr);
                        gap: 8px;
                    }
                    .p-btn {
                        height: 42px;
                        padding: 0 10px;
                        border-radius: 11px;
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        background: rgba(255, 255, 255, 0.08);
                        color: #ffffff;
                        font-size: 13px;
                        font-weight: 800;
                        display: inline-flex;
                        align-items: center;
                        justify-content: center;
                        gap: 5px;
                        cursor: pointer;
                        white-space: nowrap;
                    }
                    .p-btn:active {
                        transform: scale(0.96);
                        background: rgba(255, 255, 255, 0.16);
                    }
                    .p-btn.primary {
                        background: linear-gradient(135deg, #00b0ff, #0069c0);
                        border-color: rgba(128, 216, 255, 0.5);
                    }
                    .p-btn.fullscreen-btn {
                        background: linear-gradient(135deg, #00897b, #004d40);
                        border-color: rgba(100, 255, 218, 0.4);
                    }

                    /* Sağ Bölüm: Üstten Aşağı A-Z Sıralı Kanal Listesi */
                    .channels-pane {
                        flex: 1;
                        min-width: 0;
                        height: 100%;
                        display: flex;
                        flex-direction: column;
                        background: #080b12;
                    }
                    .channels-header-bar {
                        padding: 8px 14px;
                        background: #0c101b;
                        border-bottom: 1px solid rgba(255, 255, 255, 0.06);
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        font-size: 11px;
                        font-weight: 800;
                        color: #cbd5e1;
                        text-transform: uppercase;
                        letter-spacing: 0.5px;
                        flex-shrink: 0;
                    }
                    .channels-scroll-area {
                        flex: 1;
                        overflow-y: auto;
                        padding: 10px 12px 24px 12px;
                    }
                    .channels-grid {
                        display: flex;
                        flex-direction: column;
                        gap: 8px;
                    }
                    /* Sıralı Basit Liste Görünümü */
                    .channels-grid.list-view {
                        display: flex;
                        flex-direction: column;
                        gap: 6px;
                    }
                    .channels-grid.list-view .ch-card {
                        padding: 9px 12px;
                        border-radius: 11px;
                        gap: 10px;
                    }
                    .channels-grid.list-view .ch-num {
                        min-width: 28px;
                        font-size: 12px;
                        color: #94a3b8;
                        text-align: right;
                        padding-right: 4px;
                    }
                    .channels-grid.list-view .ch-logo {
                        width: 34px;
                        height: 34px;
                        border-radius: 9px;
                        font-size: 11px;
                    }
                    .channels-grid.list-view .ch-meta {
                        flex-direction: row;
                        align-items: center;
                        justify-content: space-between;
                        gap: 10px;
                    }
                    .channels-grid.list-view .ch-name {
                        font-size: 14px;
                        flex: 1;
                    }
                    .channels-grid.list-view .ch-group {
                        font-size: 11px;
                        padding: 3px 8px;
                        border-radius: 6px;
                        background: rgba(56, 189, 248, 0.12);
                        color: #7dd3fc;
                        flex-shrink: 0;
                    }
                    .ch-card {
                        display: flex;
                        align-items: center;
                        gap: 10px;
                        padding: 11px;
                        border-radius: 14px;
                        background: rgba(255, 255, 255, 0.05);
                        border: 1px solid rgba(255, 255, 255, 0.09);
                        cursor: pointer;
                        transition: transform 0.1s ease, background 0.15s ease, border-color 0.15s ease;
                    }
                    .ch-card:active {
                        transform: scale(0.97);
                    }
                    .ch-card.active {
                        background: linear-gradient(135deg, rgba(0, 176, 255, 0.24), rgba(0, 137, 123, 0.2));
                        border-color: #00e5ff;
                        box-shadow: 0 4px 14px rgba(0, 229, 255, 0.18);
                    }
                    .ch-num {
                        font-size: 11px;
                        font-weight: 800;
                        color: #64748b;
                        min-width: 20px;
                        text-align: center;
                    }
                    .ch-logo {
                        width: 42px;
                        height: 42px;
                        border-radius: 11px;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-weight: 900;
                        font-size: 12px;
                        color: #ffffff;
                        flex-shrink: 0;
                        overflow: hidden;
                        position: relative;
                    }
                    .ch-logo img {
                        width: 100%;
                        height: 100%;
                        object-fit: contain;
                        background: rgba(0, 0, 0, 0.35);
                        padding: 3px;
                    }
                    .ch-meta {
                        display: flex;
                        flex-direction: column;
                        gap: 2px;
                        min-width: 0;
                        flex: 1;
                    }
                    .ch-name {
                        font-size: 13px;
                        font-weight: 800;
                        color: #f8fafc;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .ch-group {
                        font-size: 10px;
                        font-weight: 700;
                        color: #38bdf8;
                        white-space: nowrap;
                        overflow: hidden;
                        text-overflow: ellipsis;
                    }
                    .ch-fav {
                        width: 32px;
                        height: 32px;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        font-size: 16px;
                        color: rgba(255, 255, 255, 0.25);
                        flex-shrink: 0;
                    }
                    .ch-fav.active {
                        color: #ffd54f;
                    }
                    .load-more-btn {
                        grid-column: 1 / -1;
                        margin-top: 8px;
                        padding: 13px;
                        border-radius: 12px;
                        border: 1px solid rgba(0, 229, 255, 0.35);
                        background: rgba(0, 176, 255, 0.15);
                        color: #e0f2fe;
                        font-weight: 800;
                        font-size: 13px;
                        text-align: center;
                        cursor: pointer;
                    }
                    .iptv-cat-header {
                        grid-column: 1 / -1;
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        margin-top: 8px;
                        margin-bottom: 2px;
                        padding: 9px 12px;
                        border-radius: 10px;
                        background: linear-gradient(90deg, rgba(124, 58, 237, 0.28), rgba(14, 165, 233, 0.16));
                        border-left: 4px solid #38bdf8;
                        border-top: 1px solid rgba(56, 189, 248, 0.25);
                        border-right: 1px solid rgba(56, 189, 248, 0.15);
                        border-bottom: 1px solid rgba(56, 189, 248, 0.15);
                        color: #f0f9ff;
                        font-size: 13px;
                        font-weight: 800;
                        letter-spacing: 0.2px;
                    }
                    .iptv-cat-header:first-child {
                        margin-top: 0;
                    }
                    .iptv-cat-header-cnt {
                        font-size: 11px;
                        font-weight: 700;
                        color: #7dd3fc;
                        background: rgba(15, 23, 42, 0.55);
                        padding: 2px 8px;
                        border-radius: 999px;
                    }

                    /* Sekmeli IPTV / M3U Yükleme ve Yönetim Modalı */
                    .m3u-modal {
                        display: none;
                        position: fixed;
                        inset: 0;
                        background: rgba(5, 8, 14, 0.86);
                        z-index: 100;
                        align-items: center;
                        justify-content: center;
                        padding: 14px;
                    }
                    .m3u-modal.active {
                        display: flex;
                    }
                    .m3u-dialog {
                        width: 100%;
                        max-width: 660px;
                        max-height: 90vh;
                        overflow-y: auto;
                        background: #151b29;
                        border: 1px solid rgba(255, 255, 255, 0.16);
                        border-radius: 18px;
                        padding: 16px;
                        display: flex;
                        flex-direction: column;
                        gap: 12px;
                        box-shadow: 0 16px 40px rgba(0, 0, 0, 0.65);
                    }
                    .m3u-dialog-header {
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        border-bottom: 1px solid rgba(255, 255, 255, 0.1);
                        padding-bottom: 10px;
                    }
                    .m3u-dialog-title {
                        font-size: 16px;
                        font-weight: 800;
                        color: #00e5ff;
                    }
                    .m3u-tabs {
                        display: grid;
                        grid-template-columns: repeat(3, 1fr);
                        gap: 8px;
                        background: #0b0f18;
                        padding: 4px;
                        border-radius: 12px;
                        border: 1px solid rgba(255, 255, 255, 0.1);
                    }
                    .m3u-tab-btn {
                        height: 40px;
                        border-radius: 9px;
                        border: none;
                        background: transparent;
                        color: #94a3b8;
                        font-size: 12px;
                        font-weight: 800;
                        cursor: pointer;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        gap: 5px;
                    }
                    .m3u-tab-btn.active {
                        background: linear-gradient(135deg, #7b1fa2, #4a148c);
                        color: #ffffff;
                        box-shadow: 0 2px 8px rgba(123, 31, 162, 0.45);
                    }
                    .m3u-tab-pane {
                        display: none;
                        flex-direction: column;
                        gap: 10px;
                    }
                    .m3u-tab-pane.active {
                        display: flex;
                    }
                    .m3u-section {
                        background: rgba(255, 255, 255, 0.04);
                        border: 1px solid rgba(255, 255, 255, 0.08);
                        border-radius: 14px;
                        padding: 14px;
                        display: flex;
                        flex-direction: column;
                        gap: 10px;
                    }
                    .m3u-section h4 {
                        font-size: 13px;
                        font-weight: 800;
                        color: #e2e8f0;
                    }
                    .m3u-section p {
                        font-size: 12px;
                        color: #94a3b8;
                        line-height: 1.4;
                    }
                    .m3u-row {
                        display: flex;
                        gap: 8px;
                        flex-wrap: wrap;
                    }
                    .m3u-input, .m3u-select, .m3u-textarea {
                        flex: 1;
                        min-width: 160px;
                        border-radius: 10px;
                        border: 1px solid rgba(255, 255, 255, 0.18);
                        background: #0e131f;
                        color: #ffffff;
                        padding: 10px 12px;
                        font-size: 13px;
                        outline: none;
                    }
                    .m3u-textarea {
                        width: 100%;
                        min-height: 90px;
                        font-family: monospace;
                        font-size: 12px;
                        resize: vertical;
                    }
                    .preset-grid {
                        display: grid;
                        grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
                        gap: 8px;
                    }
                    .preset-btn {
                        padding: 12px;
                        border-radius: 12px;
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        background: rgba(0, 176, 255, 0.12);
                        color: #e0f2fe;
                        font-size: 13px;
                        font-weight: 800;
                        text-align: left;
                        cursor: pointer;
                        display: flex;
                        flex-direction: column;
                        gap: 4px;
                    }
                    .preset-btn span {
                        font-size: 11px;
                        font-weight: 600;
                        color: #94a3b8;
                    }
                    .preset-btn:active {
                        transform: scale(0.98);
                    }
                    .m3u-status {
                        font-size: 12px;
                        font-weight: 700;
                        color: #69f0ae;
                        min-height: 18px;
                    }

                    /* Tüm Kategoriler Izgara (Grid) Seçim Modalı */
                    .cats-grid-list {
                        display: grid;
                        grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
                        gap: 8px;
                        max-height: 62vh;
                        overflow-y: auto;
                        padding: 2px;
                    }
                    .cat-grid-card {
                        padding: 12px 11px;
                        border-radius: 12px;
                        border: 1px solid rgba(255, 255, 255, 0.14);
                        background: rgba(255, 255, 255, 0.06);
                        color: #e2e8f0;
                        font-size: 13px;
                        font-weight: 800;
                        display: flex;
                        align-items: center;
                        justify-content: space-between;
                        gap: 6px;
                        cursor: pointer;
                    }
                    .cat-grid-card:active {
                        transform: scale(0.97);
                    }
                    .cat-grid-card.active {
                        background: linear-gradient(135deg, #00b0ff, #0069c0);
                        border-color: #80d8ff;
                        color: #ffffff;
                    }
                    .cat-grid-card.iptv-tab.active {
                        background: linear-gradient(135deg, #8e24aa, #4a148c);
                        border-color: #ea80fc;
                    }
                    .cat-grid-card .cnt {
                        font-size: 11px;
                        padding: 2px 7px;
                        border-radius: 999px;
                        background: rgba(0, 0, 0, 0.35);
                        color: #cbd5e1;
                        flex-shrink: 0;
                    }

                    /* Tam Ekran Video Modu ve Sol Üst Kırmızı X Butonu Çakışma Koruması */
                    html.senseys-native-fs .iptv-header-row {
                        padding-left: 205px !important;
                    }
                    html.senseys-native-fs .m3u-modal {
                        padding-top: 56px !important;
                    }
                    .iptv-shell.video-expanded .iptv-topbar,
                    .iptv-shell.video-expanded .channels-pane {
                        display: none !important;
                    }
                    .iptv-shell.video-expanded .iptv-body,
                    .iptv-shell.video-expanded .player-pane {
                        position: fixed !important;
                        inset: 0 !important;
                        width: 100vw !important;
                        height: 100vh !important;
                        min-width: 100vw !important;
                        min-height: 100vh !important;
                        border: none !important;
                        z-index: 80 !important;
                        background: #000000 !important;
                    }
                    .iptv-shell.video-expanded .video-stage {
                        position: fixed !important;
                        inset: 0 !important;
                        width: 100vw !important;
                        height: 100vh !important;
                        min-height: 100vh !important;
                        z-index: 81 !important;
                    }
                    .iptv-shell.video-expanded video#tvVideo {
                        position: fixed !important;
                        inset: 0 !important;
                        width: 100vw !important;
                        height: 100vh !important;
                        max-width: 100vw !important;
                        max-height: 100vh !important;
                    }
                    .iptv-shell.video-expanded .player-info-bar {
                        position: fixed !important;
                        left: 14px !important;
                        right: 14px !important;
                        bottom: 12px !important;
                        z-index: 92 !important;
                        background: rgba(12, 16, 27, 0.88) !important;
                        border: 1px solid rgba(255, 255, 255, 0.16) !important;
                        border-radius: 16px !important;
                        box-shadow: 0 12px 32px rgba(0, 0, 0, 0.65) !important;
                        transition: opacity 0.25s ease, transform 0.25s ease;
                    }
                    .iptv-shell.video-expanded.controls-hidden .player-info-bar {
                        opacity: 0 !important;
                        pointer-events: none !important;
                        transform: translateY(18px);
                    }

                    /* Yalnızca dik (portrait) telefon ekranlarında alt-üst dizilime geç; yatay araç ekranlarında yan yana kal! */
                    @media (max-width: 640px) and (orientation: portrait) {
                        .iptv-body {
                            flex-direction: column;
                        }
                        .player-pane {
                            width: 100%;
                            min-width: 0;
                            height: 44%;
                            min-height: 210px;
                            border-right: none;
                            border-bottom: 1px solid rgba(255, 255, 255, 0.1);
                        }
                        .channels-grid {
                            grid-template-columns: repeat(2, minmax(0, 1fr));
                        }
                    }
                </style>
            </head>
            <body>
                <div id="iptvShell" class="iptv-shell">
                    <!-- ÜST BAR: Tek Satırda Menü/Ana Ekran + Arama + Açılır Mod Seçici + Geniş Kategoriler + Ayarlar -->
                    <div class="iptv-topbar">
                        <div class="iptv-header-row">
                            <button class="nav-icon-btn" onclick="location.href='senseys://settings'" title="Tüm Ayarlar ve Kontrol Merkezi">⚙️</button>
                            <button class="nav-icon-btn" onclick="location.href='senseys://home'" title="Ana Ekran">🏠</button>

                            <input id="channelSearch" class="iptv-search" type="search" placeholder="🔍 Ara..." oninput="onSearchChanged()" />

                            <div class="mode-dropdown-wrap" id="modeDropdownWrap">
                                <button id="modeDropdownTrigger" class="mode-dropdown-trigger" onclick="toggleModeDropdown(event)">
                                    <span id="modeCurrentLabel">📺 Hazır TV</span>
                                    <span id="modeCurrentCount" class="m-cnt">0</span>
                                    <span class="m-caret">▾</span>
                                </button>
                                <div id="modeDropdownMenu" class="mode-dropdown-menu">
                                    <button id="modeBtnBuiltIn" class="mode-menu-item active" onclick="switchMainMode('BUILTIN')">
                                        <span>📺 Hazır TV</span>
                                        <span id="cntBuiltIn" class="m-cnt">0</span>
                                    </button>
                                    <button id="modeBtnIptv" class="mode-menu-item" onclick="switchMainMode('IPTV')">
                                        <span>📡 IPTV'm</span>
                                        <span id="cntIptv" class="m-cnt">0</span>
                                    </button>
                                    <button id="modeBtnFav" class="mode-menu-item" onclick="switchMainMode('FAV')">
                                        <span>⭐ Favorilerim</span>
                                        <span id="cntFav" class="m-cnt">0</span>
                                    </button>
                                </div>
                            </div>

                            <div id="catsBar" class="cats-bar"></div>

                            <button id="btnAllCatsGrid" class="top-btn cat-grid-btn" onclick="openCatsGridModal()" title="Tüm Kategorileri Izgarada Gör">⊞</button>
                            <button class="top-btn m3u-btn icon-only" onclick="openM3uModal()" title="IPTV &amp; M3U Kanal Ayarları">⚙️</button>
                        </div>
                    </div>

                    <!-- Gövde: Solda Oynatıcı + Sağda A-Z Kanal Listesi -->
                    <div class="iptv-body">
                        <div class="player-pane">
                            <div class="video-stage" onclick="onVideoStageTapped(event)">
                                <video id="tvVideo" playsinline webkit-playsinline></video>
                                <div id="videoOverlay" class="video-overlay-msg">
                                    <div id="ovIcon" class="ov-icon">📺</div>
                                    <div id="ovTitle" class="ov-title">Kanal Seçin</div>
                                    <div id="ovSub" class="ov-sub">Sağdaki A → Z sıralı listeden bir kanala dokunduğunuzda canlı yayın burada başlar.</div>
                                    <div class="ov-actions">
                                        <button class="ov-btn" onclick="switchStreamSource()">🔄 Alternatif Kaynak</button>
                                        <button class="ov-btn secondary" onclick="openCurrentWebFallback()">🌐 Web / YouTube</button>
                                    </div>
                                </div>
                            </div>

                            <div class="player-info-bar">
                                <div class="ch-now-row">
                                    <div class="ch-now-left">
                                        <div id="nowBadge" class="ch-now-badge">TV</div>
                                        <div class="ch-now-meta">
                                            <div id="nowName" class="ch-now-name">Kanal Seçilmedi</div>
                                            <div id="nowCat" class="ch-now-cat">Canlı Yayın</div>
                                        </div>
                                    </div>
                                    <div class="ch-now-right">
                                        <button id="btnTvFitMode" class="mini-action-btn" onclick="cycleTvFitMode()" title="Ekran Doldurma Oranı">↔ Tam Doldur</button>
                                        <button id="btnSourceSwitch" class="mini-action-btn" onclick="switchStreamSource()" title="Alternatif Yayın Kaynağı">🔄 1/1</button>
                                        <button id="btnFavCurrent" class="mini-action-btn" onclick="toggleCurrentFav()" title="Favorilere Ekle">★</button>
                                        <span id="statusPill" class="status-pill">HAZIR</span>
                                    </div>
                                </div>

                                <div class="player-btn-row">
                                    <button class="p-btn" onclick="prevChannel()">⏮ Önceki</button>
                                    <button id="btnPlayToggle" class="p-btn primary" onclick="toggleVideoPlay()">▶ Oynat</button>
                                    <button class="p-btn" onclick="nextChannel()">⏭ Sonraki</button>
                                    <button id="btnExpandVideo" class="p-btn fullscreen-btn" onclick="toggleExpandedVideo()">⛶ Tam Ekran</button>
                                </div>
                            </div>
                        </div>

                        <div class="channels-pane">
                            <div class="channels-header-bar">
                                <span id="listSectionTitle">📺 Kanal Listesi (A → Z Sıralı)</span>
                                <span style="color:#38bdf8;">A → Z</span>
                            </div>
                            <div class="channels-scroll-area">
                                <div id="channelsGrid" class="channels-grid list-view"></div>
                            </div>
                        </div>
                    </div>
                </div>

                <!-- Sekmeli IPTV / M3U Ekleme ve Yönetim Modalı -->
                <div id="m3uModal" class="m3u-modal" onclick="if(event.target===this)closeM3uModal()">
                    <div class="m3u-dialog">
                        <div class="m3u-dialog-header">
                            <div class="m3u-dialog-title">⚙️ IPTV &amp; M3U Kanal Yöneticisi</div>
                            <button class="p-btn" style="height:36px;padding:0 14px;" onclick="closeM3uModal()">✕ Kapat</button>
                        </div>

                        <div class="m3u-tabs">
                            <button id="tabBtnUrl" class="m3u-tab-btn active" onclick="switchM3uTab('url')">🔗 Link / URL Ekle</button>
                            <button id="tabBtnRaw" class="m3u-tab-btn" onclick="switchM3uTab('raw')">📋 Metin / Dosya</button>
                            <button id="tabBtnPresets" class="m3u-tab-btn" onclick="switchM3uTab('presets')">⚡ Hazır Paketler</button>
                        </div>

                        <div id="m3uStatusText" class="m3u-status"></div>

                        <!-- SEKME 1: Link / URL Ekle -->
                        <div id="tabPaneUrl" class="m3u-tab-pane active">
                            <div class="m3u-section">
                                <h4>🔗 Özel IPTV / M3U Linki Yükle</h4>
                                <p>M3U veya Xtream Codes (<code>output=ts</code> / <code>output=m3u8</code>) adresinizi yapıştırıp yükleyin:</p>
                                <div class="m3u-row">
                                    <input id="m3uUrlInput" class="m3u-input" type="url" value="" placeholder="http://.../get.php?username=...&amp;password=...&amp;output=ts" />
                                    <button class="top-btn m3u-btn" onclick="importFromM3uUrl()">📥 Kanalları Yükle</button>
                                </div>
                                <div class="m3u-row" style="margin-top:4px;">
                                    <button class="top-btn" onclick="syncUserIptvServer(true)">🔄 Kayıtlı IPTV'yi Yenile</button>
                                    <button class="top-btn" style="background:rgba(211,47,47,0.22);border-color:rgba(239,83,80,0.45);color:#ffcdd2;" onclick="clearImportedM3u()">🗑️ Eklenen IPTV'leri Temizle</button>
                                </div>
                            </div>
                        </div>

                        <!-- SEKME 2: Metin Yapıştır veya Dosya Seç -->
                        <div id="tabPaneRaw" class="m3u-tab-pane">
                            <div class="m3u-section">
                                <h4>📋 #EXTM3U Metni Yapıştır veya Dosya Seç</h4>
                                <div class="m3u-row">
                                    <input id="m3uFileInput" type="file" accept=".m3u,.m3u8,.txt" style="font-size:12px; color:#cbd5e1;" onchange="importFromM3uFile(this)" />
                                </div>
                                <textarea id="m3uRawInput" class="m3u-textarea" placeholder="#EXTM3U&#10;#EXTINF:-1 group-title=&quot;TR: Spor&quot;,beIN Sports 1&#10;http://..."></textarea>
                                <div class="m3u-row">
                                    <button class="top-btn m3u-btn" onclick="importFromRawM3u()">📥 Yapıştırılan Kanalları Ekle</button>
                                </div>
                            </div>

                            <div class="m3u-section">
                                <h4>➕ Tek Kanal Ekle</h4>
                                <div class="m3u-row">
                                    <input id="singleChName" class="m3u-input" type="text" placeholder="Kanal Adı" />
                                    <input id="singleChCat" class="m3u-input" type="text" placeholder="Grup Adı (Örn: Spor)" value="Özel IPTV" />
                                </div>
                                <div class="m3u-row">
                                    <input id="singleChUrl" class="m3u-input" type="url" placeholder="Yayın URL (.ts / .m3u8)" />
                                    <button class="top-btn" onclick="addSingleCustomChannel()">➕ Ekle</button>
                                </div>
                            </div>
                        </div>

                        <!-- SEKME 3: Hazır Paketler -->
                        <div id="tabPanePresets" class="m3u-tab-pane">
                            <div class="m3u-section">
                                <h4>⚡ Açık Kaynaklı Hazır IPTV Paketleri</h4>
                                <p>Tek dokunuşla açık kaynaklı (iptv-org) yayın paketlerini IPTV listenize ekleyebilirsiniz:</p>
                                <div class="preset-grid">
                                    <button class="preset-btn" onclick="loadNativeIptv('https://iptv-org.github.io/iptv/countries/tr.m3u', 'Türkiye Açık IPTV')">
                                        🇹🇷 Türkiye Açık Kanallar
                                        <span>Ulusal, Haber, Spor &amp; Yerel</span>
                                    </button>
                                    <button class="preset-btn" onclick="loadNativeIptv('https://iptv-org.github.io/iptv/categories/sports.m3u', 'Dünya Spor IPTV')">
                                        ⚽ Spor Kanalları Paketi
                                        <span>Uluslararası açık spor yayınları</span>
                                    </button>
                                    <button class="preset-btn" onclick="loadNativeIptv('https://iptv-org.github.io/iptv/categories/movies.m3u', 'Sinema IPTV')">
                                        🎬 Sinema &amp; Film Paketi
                                        <span>Açık film ve dizi kanalları</span>
                                    </button>
                                </div>
                            </div>
                        </div>
                    </div>
                </div>

                <!-- Tüm Kategoriler Izgara (Grid) Seçim Modalı -->
                <div id="catsGridModal" class="m3u-modal" onclick="if(event.target===this)closeCatsGridModal()">
                    <div class="m3u-dialog" style="max-width:580px;">
                        <div class="m3u-dialog-header">
                            <div id="catsGridTitle" class="m3u-dialog-title">⊞ Tüm Kategoriler</div>
                            <button class="p-btn" style="height:36px;padding:0 14px;" onclick="closeCatsGridModal()">✕ Kapat</button>
                        </div>
                        <div id="catsGridBody" class="cats-grid-list"></div>
                    </div>
                </div>

                <script>
                    var DEFAULT_USER_IPTV_URL = '$defaultUserIptv';

                    var CATEGORY_META = {
                        'all':         { label: '🔥 Hazır Kanallar',  order: 1 },
                        'IPTV_CUSTOM': { label: '📡 IPTV Kanallarım', order: 2 },
                        'fav':         { label: '⭐ Favoriler',       order: 3 },
                        'ULUSAL':      { label: '📺 Ulusal',          order: 4 },
                        'HABER':       { label: '📰 Haber',           order: 5 },
                        'SPOR':        { label: '⚽ Spor',            order: 6 },
                        'BELGESEL':    { label: '🦁 Belgesel',        order: 7 },
                        'SİNEMA':      { label: '🎬 Sinema',          order: 8 },
                        'MÜZİK':       { label: '🎵 Müzik',           order: 9 },
                        'ÇOCUK':       { label: '🧸 Çocuk',           order: 10 }
                    };

                    var BUILTIN_CHANNELS = [
                        // ==================== ULUSAL ====================
                        {
                            id: 'trt1',
                            name: 'TRT 1 HD',
                            cat: 'ULUSAL',
                            badge: 'TRT1',
                            color: 'linear-gradient(135deg, #d32f2f, #7f0000)',
                            streams: [
                                'https://tv-trt1.medya.trt.com.tr/master.m3u8',
                                'https://trtcanlitv-lh.akamaihd.net/i/TRT1HD_1@181842/master.m3u8'
                            ],
                            webUrl: 'https://www.tabii.com/tr/watch/live/trt1'
                        },
                        {
                            id: 'atv',
                            name: 'ATV HD',
                            cat: 'ULUSAL',
                            badge: 'ATV',
                            color: 'linear-gradient(135deg, #e65100, #bf360c)',
                            streams: [
                                'https://trkvz-live.ercdn.net/atvhd/atvhd.m3u8',
                                'https://rnttwmjcin.turknet.ercdn.net/lcpmvefbyo/atv/atv.m3u8'
                            ],
                            webUrl: 'https://www.atv.com.tr/canli-yayin'
                        },
                        {
                            id: 'kanald',
                            name: 'Kanal D HD',
                            cat: 'ULUSAL',
                            badge: 'KD',
                            color: 'linear-gradient(135deg, #0288d1, #01579b)',
                            streams: [
                                'https://demiroren-live.daioncdn.net/kanald/kanald.m3u8'
                            ],
                            webUrl: 'https://www.kanald.com.tr/canli-yayin'
                        },
                        {
                            id: 'showtv',
                            name: 'Show TV HD',
                            cat: 'ULUSAL',
                            badge: 'SHOW',
                            color: 'linear-gradient(135deg, #f57c00, #e65100)',
                            streams: [
                                'https://ciner-live.daioncdn.net/showtv/showtv.m3u8'
                            ],
                            webUrl: 'https://www.showtv.com.tr/canli-yayin'
                        },
                        {
                            id: 'startv',
                            name: 'Star TV HD',
                            cat: 'ULUSAL',
                            badge: 'STAR',
                            color: 'linear-gradient(135deg, #c2185b, #880e4f)',
                            streams: [
                                'https://dogus-live.daioncdn.net/startv/startv.m3u8'
                            ],
                            webUrl: 'https://www.startv.com.tr/canli-yayin'
                        },
                        {
                            id: 'nowtv',
                            name: 'NOW TV (FOX) HD',
                            cat: 'ULUSAL',
                            badge: 'NOW',
                            color: 'linear-gradient(135deg, #d84315, #bf360c)',
                            streams: [
                                'https://nowtv-live.ercdn.net/nowtv/nowtv.m3u8'
                            ],
                            webUrl: 'https://www.nowtv.com.tr/canli-yayin'
                        },
                        {
                            id: 'tv8',
                            name: 'TV8 HD',
                            cat: 'ULUSAL',
                            badge: 'TV8',
                            color: 'linear-gradient(135deg, #455a64, #263238)',
                            streams: [
                                'https://tv8-live.daioncdn.net/tv8/tv8.m3u8'
                            ],
                            webUrl: 'https://www.tv8.com.tr/canli-yayin'
                        },
                        {
                            id: 'kanal7',
                            name: 'Kanal 7 HD',
                            cat: 'ULUSAL',
                            badge: 'K7',
                            color: 'linear-gradient(135deg, #1976d2, #0d47a1)',
                            streams: [
                                'https://kanal7-live.daioncdn.net/kanal7/kanal7.m3u8'
                            ],
                            webUrl: 'https://www.izle7.com/canli-yayin'
                        },
                        {
                            id: 'beyaztv',
                            name: 'Beyaz TV HD',
                            cat: 'ULUSAL',
                            badge: 'BYZ',
                            color: 'linear-gradient(135deg, #546e7a, #37474f)',
                            streams: [
                                'https://beyaztv-live.daioncdn.net/beyaztv/beyaztv.m3u8'
                            ],
                            webUrl: 'https://www.beyaztv.com.tr/canli-yayin/'
                        },
                        {
                            id: 'teve2',
                            name: 'Teve2 HD',
                            cat: 'ULUSAL',
                            badge: 'TV2',
                            color: 'linear-gradient(135deg, #ad1457, #6a1b9a)',
                            streams: [
                                'https://demiroren-live.daioncdn.net/teve2/teve2.m3u8'
                            ],
                            webUrl: 'https://www.teve2.com.tr/canli-yayin'
                        },
                        {
                            id: 'tv85',
                            name: 'TV8,5 HD',
                            cat: 'ULUSAL',
                            badge: '8.5',
                            color: 'linear-gradient(135deg, #00838f, #004d40)',
                            streams: [
                                'https://tv8-live.daioncdn.net/tv8bucuk/tv8bucuk.m3u8'
                            ],
                            webUrl: 'https://www.tv8bucuk.com/tv8-5-canli-yayin'
                        },
                        {
                            id: '360tv',
                            name: '360 TV HD',
                            cat: 'ULUSAL',
                            badge: '360',
                            color: 'linear-gradient(135deg, #7b1fa2, #4a148c)',
                            streams: [
                                'https://turkmedya-live.ercdn.net/tv360/tv360.m3u8'
                            ],
                            webUrl: 'https://www.tv360.com.tr/canli-yayin'
                        },
                        {
                            id: 'a2tv',
                            name: 'a2 TV HD',
                            cat: 'ULUSAL',
                            badge: 'a2',
                            color: 'linear-gradient(135deg, #ef6c00, #e65100)',
                            streams: [
                                'https://trkvz-live.ercdn.net/a2tv/a2tv.m3u8'
                            ],
                            webUrl: 'https://www.atv.com.tr/a2tv/canli-yayin'
                        },

                        // ==================== HABER ====================
                        {
                            id: 'trthaber',
                            name: 'TRT Haber HD',
                            cat: 'HABER',
                            badge: 'TRTH',
                            color: 'linear-gradient(135deg, #b71c1c, #7f0000)',
                            streams: [
                                'https://tv-trthaber.medya.trt.com.tr/master.m3u8',
                                'https://trtcanlitv-lh.akamaihd.net/i/TRTHABERHD_1@181942/master.m3u8'
                            ],
                            webUrl: 'https://www.trthaber.com/canli-yayin-izle.html'
                        },
                        {
                            id: 'ntv',
                            name: 'NTV HD',
                            cat: 'HABER',
                            badge: 'NTV',
                            color: 'linear-gradient(135deg, #1565c0, #0d47a1)',
                            streams: [
                                'https://dogus-live.daioncdn.net/ntv/ntv.m3u8'
                            ],
                            webUrl: 'https://www.ntv.com.tr/canli-yayin/ntv'
                        },
                        {
                            id: 'haberturk',
                            name: 'Habertürk TV HD',
                            cat: 'HABER',
                            badge: 'HT',
                            color: 'linear-gradient(135deg, #d32f2f, #9a0007)',
                            streams: [
                                'https://ciner-live.daioncdn.net/haberturktv/haberturktv.m3u8'
                            ],
                            webUrl: 'https://www.haberturk.com/canliyayin'
                        },
                        {
                            id: 'cnnturk',
                            name: 'CNN Türk HD',
                            cat: 'HABER',
                            badge: 'CNN',
                            color: 'linear-gradient(135deg, #c62828, #8e0000)',
                            streams: [
                                'https://demiroren-live.daioncdn.net/cnnturk/cnnturk.m3u8'
                            ],
                            webUrl: 'https://www.cnnturk.com/canli-yayin'
                        },
                        {
                            id: 'sozcutv',
                            name: 'Sözcü TV (SZC) HD',
                            cat: 'HABER',
                            badge: 'SZC',
                            color: 'linear-gradient(135deg, #d32f2f, #b71c1c)',
                            streams: [
                                'https://sozcutv-live.daioncdn.net/sozcutv/sozcutv.m3u8'
                            ],
                            webUrl: 'https://m.youtube.com/results?search_query=s%C3%B6zc%C3%BC+tv+canl%C4%B1+yay%C4%B1n'
                        },
                        {
                            id: 'halktv',
                            name: 'Halk TV HD',
                            cat: 'HABER',
                            badge: 'HALK',
                            color: 'linear-gradient(135deg, #0277bd, #01579b)',
                            streams: [
                                'https://halktv-live.daioncdn.net/halktv/halktv.m3u8'
                            ],
                            webUrl: 'https://halktv.com.tr/canli-yayin'
                        },
                        {
                            id: 'ahaber',
                            name: 'A Haber HD',
                            cat: 'HABER',
                            badge: 'AHBR',
                            color: 'linear-gradient(135deg, #b71c1c, #4a0000)',
                            streams: [
                                'https://trkvz-live.ercdn.net/ahaberhd/ahaberhd.m3u8'
                            ],
                            webUrl: 'https://www.ahaber.com.tr/video/canli-yayin'
                        },
                        {
                            id: 'haberglobal',
                            name: 'Haber Global HD',
                            cat: 'HABER',
                            badge: 'GLBL',
                            color: 'linear-gradient(135deg, #283593, #1a237e)',
                            streams: [
                                'https://haberglobal-live.daioncdn.net/haberglobal/haberglobal.m3u8'
                            ],
                            webUrl: 'https://haberglobal.com.tr/canli-yayin'
                        },
                        {
                            id: 'tgrthaber',
                            name: 'TGRT Haber HD',
                            cat: 'HABER',
                            badge: 'TGRT',
                            color: 'linear-gradient(135deg, #1976d2, #004ba0)',
                            streams: [
                                'https://tgrthaber-live.daioncdn.net/tgrthaber/tgrthaber.m3u8'
                            ],
                            webUrl: 'https://www.tgrthaber.com/canli-yayin'
                        },
                        {
                            id: 'tv100',
                            name: 'TV100 HD',
                            cat: 'HABER',
                            badge: '100',
                            color: 'linear-gradient(135deg, #c62828, #680909)',
                            streams: [
                                'https://tv100-live.daioncdn.net/tv100/tv100.m3u8'
                            ],
                            webUrl: 'https://www.tv100.com/canli-yayin'
                        },
                        {
                            id: 'bloomberght',
                            name: 'Bloomberg HT HD',
                            cat: 'HABER',
                            badge: 'BHT',
                            color: 'linear-gradient(135deg, #3949ab, #1a237e)',
                            streams: [
                                'https://ciner-live.daioncdn.net/bloomberght/bloomberght.m3u8'
                            ],
                            webUrl: 'https://www.bloomberght.com/tv'
                        },
                        {
                            id: 'cnbce',
                            name: 'CNBC-e HD',
                            cat: 'HABER',
                            badge: 'CNBC',
                            color: 'linear-gradient(135deg, #00695c, #004d40)',
                            streams: [
                                'https://cnbce-live.daioncdn.net/cnbce/cnbce.m3u8'
                            ],
                            webUrl: 'https://www.cnbce.com/canli-yayin'
                        },

                        // ==================== SPOR ====================
                        {
                            id: 'trtspor',
                            name: 'TRT Spor HD',
                            cat: 'SPOR',
                            badge: 'TRTS',
                            color: 'linear-gradient(135deg, #2e7d32, #1b5e20)',
                            streams: [
                                'https://tv-trtspor1.medya.trt.com.tr/master.m3u8',
                                'https://trtcanlitv-lh.akamaihd.net/i/TRTSPOR1_1@182042/master.m3u8'
                            ],
                            webUrl: 'https://www.trtspor.com.tr/canli-yayin-izle/trt-spor'
                        },
                        {
                            id: 'trtsporyildiz',
                            name: 'TRT Spor Yıldız HD',
                            cat: 'SPOR',
                            badge: 'TRTY',
                            color: 'linear-gradient(135deg, #388e3c, #1b5e20)',
                            streams: [
                                'https://tv-trtspor2.medya.trt.com.tr/master.m3u8'
                            ],
                            webUrl: 'https://www.trtspor.com.tr/canli-yayin-izle/trt-spor-yildiz'
                        },
                        {
                            id: 'aspor',
                            name: 'A Spor HD',
                            cat: 'SPOR',
                            badge: 'ASPR',
                            color: 'linear-gradient(135deg, #1b5e20, #004d40)',
                            streams: [
                                'https://trkvz-live.ercdn.net/asporhd/asporhd.m3u8'
                            ],
                            webUrl: 'https://www.aspor.com.tr/webtv/canli-yayin'
                        },
                        {
                            id: 'htspor',
                            name: 'HT Spor HD',
                            cat: 'SPOR',
                            badge: 'HTS',
                            color: 'linear-gradient(135deg, #43a047, #1b5e20)',
                            streams: [
                                'https://ciner-live.daioncdn.net/htspor/htspor.m3u8'
                            ],
                            webUrl: 'https://www.htspor.com/canli-yayin'
                        },
                        {
                            id: 'beinsportshaber',
                            name: 'beIN SPORTS HABER HD',
                            cat: 'SPOR',
                            badge: 'beIN',
                            color: 'linear-gradient(135deg, #6a1b9a, #311b92)',
                            streams: [
                                'https://beinsportshaber-live.daioncdn.net/beinsportshaber/beinsportshaber.m3u8'
                            ],
                            webUrl: 'https://m.youtube.com/results?search_query=bein+sports+haber+canl%C4%B1+yay%C4%B1n'
                        },
                        {
                            id: 'fbtv',
                            name: 'FB TV (Fenerbahçe TV)',
                            cat: 'SPOR',
                            badge: 'FBTV',
                            color: 'linear-gradient(135deg, #1565c0, #fbc02d)',
                            streams: [
                                'https://fbtv-live.daioncdn.net/fbtv/fbtv.m3u8'
                            ],
                            webUrl: 'https://www.fenerbahce.org/fbtv'
                        },
                        {
                            id: 'sportstv',
                            name: 'Sports TV HD',
                            cat: 'SPOR',
                            badge: 'SPTV',
                            color: 'linear-gradient(135deg, #00897b, #004d40)',
                            streams: [
                                'https://sportstv-live.daioncdn.net/sportstv/sportstv.m3u8'
                            ],
                            webUrl: 'https://www.sportstv.com.tr/canli-yayin/'
                        },

                        // ==================== BELGESEL ====================
                        {
                            id: 'trtbelgesel',
                            name: 'TRT Belgesel HD',
                            cat: 'BELGESEL',
                            badge: 'TRTB',
                            color: 'linear-gradient(135deg, #ff8f00, #e65100)',
                            streams: [
                                'https://tv-trtbelgesel.medya.trt.com.tr/master.m3u8',
                                'https://trtcanlitv-lh.akamaihd.net/i/TRTBELGESEL_1@182145/master.m3u8'
                            ],
                            webUrl: 'https://www.tabii.com/tr/watch/live/trtbelgesel'
                        },
                        {
                            id: 'dmax',
                            name: 'DMAX Türkiye HD',
                            cat: 'BELGESEL',
                            badge: 'DMAX',
                            color: 'linear-gradient(135deg, #ef6c00, #bf360c)',
                            streams: [
                                'https://dogus-live.daioncdn.net/dmax/dmax.m3u8'
                            ],
                            webUrl: 'https://www.dmax.com.tr/canli-izle'
                        },
                        {
                            id: 'tlc',
                            name: 'TLC Türkiye HD',
                            cat: 'BELGESEL',
                            badge: 'TLC',
                            color: 'linear-gradient(135deg, #d81b60, #880e4f)',
                            streams: [
                                'https://dogus-live.daioncdn.net/tlc/tlc.m3u8'
                            ],
                            webUrl: 'https://www.tlctv.com.tr/canli-izle'
                        },

                        // ==================== SİNEMA & KÜLTÜR ====================
                        {
                            id: 'trt2',
                            name: 'TRT 2 Kültür Sanat HD',
                            cat: 'SİNEMA',
                            badge: 'TRT2',
                            color: 'linear-gradient(135deg, #8e24aa, #4a148c)',
                            streams: [
                                'https://tv-trt2.medya.trt.com.tr/master.m3u8'
                            ],
                            webUrl: 'https://www.tabii.com/tr/watch/live/trt2'
                        },

                        // ==================== MÜZİK ====================
                        {
                            id: 'trtmuzik',
                            name: 'TRT Müzik HD',
                            cat: 'MÜZİK',
                            badge: 'TRTM',
                            color: 'linear-gradient(135deg, #ad1457, #4a148c)',
                            streams: [
                                'https://tv-trtmuzik.medya.trt.com.tr/master.m3u8'
                            ],
                            webUrl: 'https://www.tabii.com/tr/watch/live/trtmuzik'
                        },
                        {
                            id: 'kralpoptv',
                            name: 'Kral Pop TV HD',
                            cat: 'MÜZİK',
                            badge: 'KPOP',
                            color: 'linear-gradient(135deg, #d84315, #b71c1c)',
                            streams: [
                                'https://dogus-live.daioncdn.net/kralpoptv/kralpoptv.m3u8'
                            ],
                            webUrl: 'https://www.kralmuzik.com.tr/tv/kral-pop-tv'
                        },
                        {
                            id: 'powerturktv',
                            name: 'PowerTürk TV HD',
                            cat: 'MÜZİK',
                            badge: 'PTV',
                            color: 'linear-gradient(135deg, #c62828, #880e4f)',
                            streams: [
                                'https://livetv.powerapp.com.tr/powerturkTV/powerturkhd.smil/playlist.m3u8'
                            ],
                            webUrl: 'https://www.powerapp.com.tr/tvs/powerturktv/'
                        },

                        // ==================== ÇOCUK ====================
                        {
                            id: 'trtcocuk',
                            name: 'TRT Çocuk HD',
                            cat: 'ÇOCUK',
                            badge: 'ÇCK',
                            color: 'linear-gradient(135deg, #43a047, #1b5e20)',
                            streams: [
                                'https://tv-trtcocuk.medya.trt.com.tr/master.m3u8'
                            ],
                            webUrl: 'https://www.trtcocuk.net.tr/canli-yayin'
                        },
                        {
                            id: 'minikago',
                            name: 'Minika GO HD',
                            cat: 'ÇOCUK',
                            badge: 'MGO',
                            color: 'linear-gradient(135deg, #039be5, #01579b)',
                            streams: [
                                'https://trkvz-live.ercdn.net/minikago/minikago.m3u8'
                            ],
                            webUrl: 'https://www.minika.com.tr/minika-go-canli-yayin'
                        }
                    ];

                    var defaultChannels = [];
                    var iptvChannels = [];
                    var iptvChannelNameMap = {};
                    var channels = [];
                    var filteredChannels = [];
                    var renderLimit = 500;
                    var favorites = {};
                    var currentCategory = 'all';
                    var currentIptvSubGroup = 'ALL_IPTV';
                    var viewMode = 'list'; // Her zaman üstten aşağı dikey liste
                    var sortOrder = 'az';  // Her zaman A-Z harf sırasına göre
                    var currentChannel = null;
                    var currentStreamIdx = 0;
                    var hlsPlayer = null;
                    var mpegtsPlayer = null;
                    var streamTimeout = null;
                    var pendingNativeLabel = 'IPTV Listesi';
                    var videoEl = document.getElementById('tvVideo');

                    function cleanIptvGroupName(rawGroup) {
                        var g = String(rawGroup || '').trim();
                        if (!g) return 'IPTV Genel';
                        return g.length > 36 ? g.substring(0, 36) : g;
                    }

                    function getIptvGroupIcon(grpName) {
                        var low = String(grpName || '').toLowerCase();
                        if (low.indexOf('spor') !== -1 || low.indexOf('bein') !== -1 || low.indexOf('sport') !== -1) return '⚽';
                        if (low.indexOf('ulusal') !== -1) return '📺';
                        if (low.indexOf('haber') !== -1 || low.indexOf('news') !== -1) return '📰';
                        if (low.indexOf('belgesel') !== -1 || low.indexOf('docu') !== -1) return '🦁';
                        if (low.indexOf('müzik') !== -1 || low.indexOf('muzik') !== -1 || low.indexOf('music') !== -1) return '🎵';
                        if (low.indexOf('yaşam') !== -1 || low.indexOf('yasam') !== -1 || low.indexOf('life') !== -1) return '🌿';
                        if (low.indexOf('çocuk') !== -1 || low.indexOf('cocuk') !== -1 || low.indexOf('kids') !== -1) return '🧸';
                        if (low.indexOf('sinema') !== -1 || low.indexOf('film') !== -1 || low.indexOf('movie') !== -1) return '🎬';
                        return '📡';
                    }

                    function normalizeKey(name, group) {
                        return String(group || '').toLowerCase().trim() + '|' + String(name || '').toLowerCase().trim();
                    }

                    function sortableName(name) {
                        return String(name || '').trim();
                    }

                    function sortChannelArrayByName(arr, dir) {
                        var mult = (dir === 'za') ? -1 : 1;
                        arr.sort(function(a, b) {
                            var na = sortableName(a.name);
                            var nb = sortableName(b.name);
                            return mult * na.localeCompare(nb, 'tr', { numeric: true, sensitivity: 'base' });
                        });
                    }

                    function syncCombinedChannels() {
                        sortChannelArrayByName(iptvChannels, sortOrder);
                        channels = defaultChannels.concat(iptvChannels);
                    }

                    function purgeOldPrivateIptvStorage() {
                        try {
                            if (!localStorage.getItem('senseys_iptv_purge_v4')) {
                                localStorage.removeItem('senseys_iptv_custom_channels');
                                localStorage.setItem('senseys_iptv_purge_v4', 'true');
                            }
                        } catch (e) {}
                    }

                    function loadState() {
                        purgeOldPrivateIptvStorage();
                        try {
                            favorites = JSON.parse(localStorage.getItem('senseys_iptv_favs') || '{}') || {};
                        } catch (e) { favorites = {}; }

                        viewMode = 'list';
                        sortOrder = 'az';

                        defaultChannels = BUILTIN_CHANNELS.map(function(c) {
                            return {
                                id: c.id,
                                name: c.name,
                                cat: c.cat,
                                iptvGroup: '',
                                isCustomIptv: false,
                                badge: c.badge,
                                logo: c.logo || '',
                                color: c.color,
                                streams: (c.streams || []).slice(),
                                webUrl: c.webUrl || ''
                            };
                        });

                        iptvChannels = [];
                        iptvChannelNameMap = {};

                        var imported = [];
                        try {
                            imported = JSON.parse(localStorage.getItem('senseys_iptv_custom_channels') || '[]') || [];
                        } catch (e) { imported = []; }

                        for (var i = 0; i < imported.length; i++) {
                            addOrMergeIptvChannel(imported[i]);
                        }
                        syncCombinedChannels();
                        applyToolbarUiState();
                    }

                    function addOrMergeIptvChannel(newCh) {
                        if (!newCh || !newCh.name) return;
                        var groupLabel = cleanIptvGroupName(newCh.iptvGroup || newCh.rawGroup || newCh.cat || 'IPTV Genel');
                        var item = {
                            id: newCh.id || ('iptv_' + Date.now() + '_' + iptvChannels.length),
                            name: String(newCh.name).trim(),
                            cat: 'IPTV_CUSTOM',
                            iptvGroup: groupLabel,
                            isCustomIptv: true,
                            badge: newCh.badge || String(newCh.name).trim().substring(0, 4).toUpperCase(),
                            logo: newCh.logo || '',
                            color: newCh.color || 'linear-gradient(135deg, #4a148c, #1e3a8a)',
                            streams: (newCh.streams || []).slice(),
                            webUrl: newCh.webUrl || ('https://m.youtube.com/results?search_query=' + encodeURIComponent(String(newCh.name).trim() + ' canlı yayın'))
                        };

                        var k = normalizeKey(item.name, item.iptvGroup);
                        var existing = k ? iptvChannelNameMap[k] : null;
                        if (existing) {
                            for (var s = 0; s < item.streams.length; s++) {
                                var u = item.streams[s];
                                if (u && existing.streams.indexOf(u) === -1) {
                                    existing.streams.push(u);
                                }
                            }
                            if (!existing.logo && item.logo) {
                                existing.logo = item.logo;
                            }
                            if (item.iptvGroup && item.iptvGroup !== 'IPTV Genel') {
                                existing.iptvGroup = item.iptvGroup;
                            }
                            return;
                        }
                        iptvChannels.push(item);
                        if (k) {
                            iptvChannelNameMap[k] = item;
                        }
                    }

                    function saveFavorites() {
                        try {
                            localStorage.setItem('senseys_iptv_favs', JSON.stringify(favorites));
                        } catch (e) {}
                    }

                    function saveCustomChannelsSnapshot() {
                        try {
                            // localStorage kotasını aşmamak için ilk 1000 özel IPTV kanalını önbellekte tut
                            var customOnly = iptvChannels.slice(0, 1000);
                            localStorage.setItem('senseys_iptv_custom_channels', JSON.stringify(customOnly));
                        } catch (e) {}
                    }

                    function toggleViewMode() {
                        viewMode = (viewMode === 'list') ? 'grid' : 'list';
                        try {
                            localStorage.setItem('senseys_iptv_view_mode', viewMode);
                        } catch (e) {}
                        applyToolbarUiState();
                        renderChannels();
                    }

                    function toggleSortOrder() {
                        sortOrder = (sortOrder === 'az') ? 'za' : 'az';
                        try {
                            localStorage.setItem('senseys_iptv_sort_order', sortOrder);
                        } catch (e) {}
                        syncCombinedChannels();
                        applyToolbarUiState();
                        renderChannels();
                    }

                    function applyToolbarUiState() {
                        var gridEl = document.getElementById('channelsGrid');
                        var btnView = document.getElementById('btnViewToggle');
                        var btnSort = document.getElementById('btnSortOrder');

                        if (gridEl) {
                            gridEl.classList.toggle('list-view', viewMode === 'list');
                        }
                        if (btnView) {
                            btnView.textContent = (viewMode === 'list') ? '☰ Liste' : '⊞ Izgara';
                        }
                        if (btnSort) {
                            btnSort.textContent = (sortOrder === 'za') ? '🔤 Z-A' : '🔤 A-Z';
                        }
                    }

                    function getOrderedIptvGroups() {
                        var groupCounts = {};
                        var groupOrder = [];
                        for (var i = 0; i < iptvChannels.length; i++) {
                            var g = iptvChannels[i].iptvGroup || 'IPTV Genel';
                            if (!groupCounts[g]) {
                                groupCounts[g] = 0;
                                groupOrder.push(g);
                            }
                            groupCounts[g]++;
                        }
                        return { order: groupOrder, counts: groupCounts };
                    }

                    function toggleModeDropdown(ev) {
                        if (ev) ev.stopPropagation();
                        var menu = document.getElementById('modeDropdownMenu');
                        if (menu) menu.classList.toggle('open');
                    }

                    function closeModeDropdown() {
                        var menu = document.getElementById('modeDropdownMenu');
                        if (menu) menu.classList.remove('open');
                    }

                    document.addEventListener('click', function(ev) {
                        var wrap = document.getElementById('modeDropdownWrap');
                        if (wrap && !wrap.contains(ev.target)) {
                            closeModeDropdown();
                        }
                    });

                    function openCatsGridModal() {
                        document.getElementById('catsGridModal').classList.add('active');
                    }

                    function closeCatsGridModal() {
                        document.getElementById('catsGridModal').classList.remove('active');
                    }

                    function switchMainMode(mode) {
                        closeModeDropdown();
                        if (mode === 'IPTV') {
                            currentCategory = 'IPTV_CUSTOM';
                            currentIptvSubGroup = 'ALL_IPTV';
                        } else if (mode === 'FAV') {
                            currentCategory = 'fav';
                        } else {
                            currentCategory = 'all';
                            currentIptvSubGroup = 'ALL_IPTV';
                        }
                        renderLimit = 500;
                        applyToolbarUiState();
                        renderCategories();
                        renderChannels();
                    }

                    function renderCategories() {
                        var counts = {
                            'all': defaultChannels.length,
                            'IPTV_CUSTOM': iptvChannels.length,
                            'fav': 0
                        };
                        for (var i = 0; i < defaultChannels.length; i++) {
                            var dc = defaultChannels[i];
                            if (favorites[dc.id]) counts['fav'] = (counts['fav'] || 0) + 1;
                            counts[dc.cat] = (counts[dc.cat] || 0) + 1;
                        }
                        for (var m = 0; m < iptvChannels.length; m++) {
                            if (favorites[iptvChannels[m].id]) counts['fav'] = (counts['fav'] || 0) + 1;
                        }

                        // Açılır mod seçiciyi ve sayaçları güncelle
                        var btnBuiltIn = document.getElementById('modeBtnBuiltIn');
                        var btnIptv = document.getElementById('modeBtnIptv');
                        var btnFav = document.getElementById('modeBtnFav');
                        var triggerBtn = document.getElementById('modeDropdownTrigger');
                        var curLabelEl = document.getElementById('modeCurrentLabel');
                        var curCountEl = document.getElementById('modeCurrentCount');
                        var btnAllCatsGrid = document.getElementById('btnAllCatsGrid');

                        var isIptvMode = (currentCategory === 'IPTV_CUSTOM');
                        var isFavMode = (currentCategory === 'fav');
                        var isBuiltInMode = (!isIptvMode && !isFavMode);

                        if (btnBuiltIn) btnBuiltIn.classList.toggle('active', isBuiltInMode);
                        if (btnIptv) btnIptv.classList.toggle('active', isIptvMode);
                        if (btnFav) btnFav.classList.toggle('active', isFavMode);

                        if (triggerBtn) {
                            triggerBtn.classList.toggle('iptv-mode', isIptvMode);
                            triggerBtn.classList.toggle('fav-mode', isFavMode);
                        }
                        if (curLabelEl) {
                            curLabelEl.textContent = isIptvMode ? "📡 IPTV'm" : (isFavMode ? '⭐ Favoriler' : '📺 Hazır TV');
                        }
                        if (curCountEl) {
                            curCountEl.textContent = isIptvMode ? counts['IPTV_CUSTOM'] : (isFavMode ? counts['fav'] : counts['all']);
                        }

                        var cntBuiltInEl = document.getElementById('cntBuiltIn');
                        var cntIptvEl = document.getElementById('cntIptv');
                        var cntFavEl = document.getElementById('cntFav');
                        if (cntBuiltInEl) cntBuiltInEl.textContent = counts['all'];
                        if (cntIptvEl) cntIptvEl.textContent = counts['IPTV_CUSTOM'];
                        if (cntFavEl) cntFavEl.textContent = counts['fav'];

                        var catsBarEl = document.getElementById('catsBar');
                        var catsGridBodyEl = document.getElementById('catsGridBody');
                        var catsGridTitleEl = document.getElementById('catsGridTitle');
                        if (!catsBarEl) return;

                        var html = '';
                        var gridHtml = '';
                        if (isIptvMode) {
                            if (btnAllCatsGrid) btnAllCatsGrid.style.display = 'inline-flex';
                            if (catsGridTitleEl) catsGridTitleEl.textContent = '⊞ IPTV Kategorileri';
                            // SADECE IPTV Kategorileri (Hazır TV kategorileri ile karışmaz)
                            var iptvGroupsMeta = getOrderedIptvGroups();
                            html += '<div class="cat-chip iptv-tab ' + (currentIptvSubGroup === 'ALL_IPTV' ? 'active' : '') + '" onclick="selectIptvCategoryChip(\'ALL_IPTV\')">' +
                                '📡 Tümü <span class="cnt">' + counts['IPTV_CUSTOM'] + '</span>' +
                            '</div>';
                            gridHtml += '<div class="cat-grid-card iptv-tab ' + (currentIptvSubGroup === 'ALL_IPTV' ? 'active' : '') + '" onclick="selectIptvCategoryChip(\'ALL_IPTV\');closeCatsGridModal();">' +
                                '<span>📡 Tüm Kategoriler</span><span class="cnt">' + counts['IPTV_CUSTOM'] + '</span>' +
                            '</div>';
                            for (var gIdx = 0; gIdx < iptvGroupsMeta.order.length; gIdx++) {
                                var grpName = iptvGroupsMeta.order[gIdx];
                                var grpCnt = iptvGroupsMeta.counts[grpName] || 0;
                                var grpIcon = getIptvGroupIcon(grpName);
                                var isGrpActive = (currentIptvSubGroup === grpName);
                                html += '<div class="cat-chip iptv-tab ' + (isGrpActive ? 'active' : '') + '" onclick="selectIptvCategoryChip(\'' + escapeAttr(grpName) + '\')">' +
                                    grpIcon + ' ' + escapeHtml(grpName) + ' <span class="cnt">' + grpCnt + '</span>' +
                                '</div>';
                                gridHtml += '<div class="cat-grid-card iptv-tab ' + (isGrpActive ? 'active' : '') + '" onclick="selectIptvCategoryChip(\'' + escapeAttr(grpName) + '\');closeCatsGridModal();">' +
                                    '<span>' + grpIcon + ' ' + escapeHtml(grpName) + '</span><span class="cnt">' + grpCnt + '</span>' +
                                '</div>';
                            }
                            catsBarEl.style.display = 'flex';
                        } else if (isFavMode) {
                            // Favoriler modunda ekstra kalabalık kategori satırını gizle
                            catsBarEl.style.display = 'none';
                            if (btnAllCatsGrid) btnAllCatsGrid.style.display = 'none';
                        } else {
                            if (btnAllCatsGrid) btnAllCatsGrid.style.display = 'inline-flex';
                            if (catsGridTitleEl) catsGridTitleEl.textContent = '⊞ Hazır TV Kategorileri';
                            // SADECE Hazır TV Kategorileri
                            html += '<div class="cat-chip ' + (currentCategory === 'all' ? 'active' : '') + '" onclick="selectCategory(\'all\')">' +
                                '🔥 Tümü <span class="cnt">' + counts['all'] + '</span>' +
                            '</div>';
                            gridHtml += '<div class="cat-grid-card ' + (currentCategory === 'all' ? 'active' : '') + '" onclick="selectCategory(\'all\');closeCatsGridModal();">' +
                                '<span>🔥 Tümü</span><span class="cnt">' + counts['all'] + '</span>' +
                            '</div>';
                            var defaultCatKeys = ['ULUSAL', 'HABER', 'SPOR', 'BELGESEL', 'SİNEMA', 'MÜZİK', 'ÇOCUK'];
                            for (var j = 0; j < defaultCatKeys.length; j++) {
                                var key = defaultCatKeys[j];
                                var cnt = counts[key] || 0;
                                if (cnt === 0) continue;
                                var label = CATEGORY_META[key] ? CATEGORY_META[key].label : ('📺 ' + key);
                                var activeCls = (currentCategory === key) ? 'active' : '';
                                html += '<div class="cat-chip ' + activeCls + '" onclick="selectCategory(\'' + escapeAttr(key) + '\')">' +
                                    escapeHtml(label) + ' <span class="cnt">' + cnt + '</span>' +
                                '</div>';
                                gridHtml += '<div class="cat-grid-card ' + activeCls + '" onclick="selectCategory(\'' + escapeAttr(key) + '\');closeCatsGridModal();">' +
                                    '<span>' + escapeHtml(label) + '</span><span class="cnt">' + cnt + '</span>' +
                                '</div>';
                            }
                            catsBarEl.style.display = 'flex';
                        }

                        catsBarEl.innerHTML = html;
                        if (catsGridBodyEl) catsGridBodyEl.innerHTML = gridHtml;
                    }

                    function selectIptvCategoryChip(grp) {
                        currentCategory = 'IPTV_CUSTOM';
                        currentIptvSubGroup = grp || 'ALL_IPTV';
                        renderLimit = 500;
                        applyToolbarUiState();
                        renderCategories();
                        renderChannels();
                    }

                    function selectIptvSubGroup(grp) {
                        currentCategory = 'IPTV_CUSTOM';
                        currentIptvSubGroup = grp || 'ALL_IPTV';
                        renderLimit = 500;
                        renderCategories();
                        renderChannels();
                    }

                    function selectCategory(cat) {
                        currentCategory = cat;
                        if (cat !== 'IPTV_CUSTOM') {
                            currentIptvSubGroup = 'ALL_IPTV';
                        }
                        renderLimit = 500;
                        applyToolbarUiState();
                        renderCategories();
                        renderChannels();
                    }

                    function onSearchChanged() {
                        renderLimit = 500;
                        renderChannels();
                    }

                    function showMoreChannels() {
                        renderLimit += 300;
                        renderChannels();
                    }

                    function buildChannelCardHtml(ch, numIndex) {
                        var isCurrent = currentChannel && currentChannel.id === ch.id;
                        var isFav = !!favorites[ch.id];
                        var logoInner = ch.logo
                            ? '<img loading="lazy" src="' + escapeAttr(ch.logo) + '" onerror="this.style.display=\'none\';this.parentNode.textContent=\'' + escapeAttr(ch.badge || 'TV') + '\';" />'
                            : escapeHtml(ch.badge || 'TV');
                        var groupDisplay = ch.isCustomIptv ? (getIptvGroupIcon(ch.iptvGroup) + ' ' + (ch.iptvGroup || 'IPTV')) : ch.cat;

                        return '<div class="ch-card ' + (isCurrent ? 'active' : '') + '" onclick="playChannelById(\'' + escapeAttr(ch.id) + '\')">' +
                            '<div class="ch-num">' + numIndex + '</div>' +
                            '<div class="ch-logo" style="background:' + (ch.color || '#1e293b') + ';">' + logoInner + '</div>' +
                            '<div class="ch-meta">' +
                                '<div class="ch-name">' + escapeHtml(ch.name) + '</div>' +
                                '<div class="ch-group">' + escapeHtml(groupDisplay) + ' • ' + (ch.streams && ch.streams.length > 0 ? (ch.streams.length + ' Kaynak') : 'Web') + '</div>' +
                            '</div>' +
                            '<div class="ch-fav ' + (isFav ? 'active' : '') + '" onclick="event.stopPropagation();toggleFav(\'' + escapeAttr(ch.id) + '\')">★</div>' +
                        '</div>';
                    }

                    function renderChannels() {
                        var grid = document.getElementById('channelsGrid');
                        var sectionTitleEl = document.getElementById('listSectionTitle');
                        var q = (document.getElementById('channelSearch').value || '').trim().toLowerCase();

                        // Hangi kaynak listesinin gösterileceğini belirle:
                        // - 'IPTV_CUSTOM' seçiliyse SADECE IPTV adresi/dosyası ile eklenen kanallar
                        // - 'fav' seçiliyse favori kanallar
                        // - Diğer tüm sekmelerde ('all', 'ULUSAL', 'HABER', 'SPOR' vb.) SADECE varsayılan (default) kanallar
                        var sourceList;
                        if (currentCategory === 'IPTV_CUSTOM') {
                            sourceList = iptvChannels.slice();
                        } else if (currentCategory === 'fav') {
                            sourceList = channels.slice();
                        } else {
                            sourceList = defaultChannels.slice();
                        }

                        sortChannelArrayByName(sourceList, sortOrder);

                        filteredChannels = sourceList.filter(function(ch) {
                            if (currentCategory === 'fav' && !favorites[ch.id]) return false;
                            if (currentCategory === 'IPTV_CUSTOM') {
                                if (!ch.isCustomIptv) return false;
                                if (currentIptvSubGroup !== 'ALL_IPTV' && ch.iptvGroup !== currentIptvSubGroup) return false;
                            } else if (currentCategory !== 'all' && currentCategory !== 'fav') {
                                if (ch.isCustomIptv || ch.cat !== currentCategory) return false;
                            } else if (currentCategory === 'all') {
                                if (ch.isCustomIptv) return false;
                            }
                            if (q) {
                                var hay = (ch.name + ' ' + (ch.iptvGroup || ch.cat)).toLowerCase();
                                return hay.indexOf(q) !== -1;
                            }
                            return true;
                        });

                        if (sectionTitleEl) {
                            var baseLabel = CATEGORY_META[currentCategory] ? CATEGORY_META[currentCategory].label : currentCategory;
                            var subText = (currentCategory === 'IPTV_CUSTOM' && currentIptvSubGroup !== 'ALL_IPTV') ? (' • ' + getIptvGroupIcon(currentIptvSubGroup) + ' ' + currentIptvSubGroup) : '';
                            sectionTitleEl.textContent = baseLabel + subText + ' (' + filteredChannels.length + ' Kanal • ' + (sortOrder === 'za' ? 'Z-A' : 'A-Z') + ')';
                        }

                        if (filteredChannels.length === 0) {
                            var emptyText = (currentCategory === 'IPTV_CUSTOM' && iptvChannels.length === 0)
                                ? 'Henüz IPTV adresi veya M3U dosyası ile eklenmiş kanal bulunmuyor.<br/>Aşağıdaki butondan M3U / Xtream IPTV adresinizi veya #EXTM3U metninizi ekleyebilirsiniz.'
                                : 'Bu kategoride veya aramada kanal bulunamadı.';
                            grid.innerHTML = '<div style="grid-column:1/-1;text-align:center;padding:32px 14px;color:#94a3b8;font-size:13px;">' +
                                emptyText + '<br/><br/>' +
                                '<button class="top-btn m3u-btn" onclick="openM3uModal()">📥 IPTV / M3U Ekle</button>' +
                            '</div>';
                            return;
                        }

                        var html = '';
                        // IPTV Kanallarım -> Tüm IPTV Kategorileri seçiliyse kanalları kendi kategori başlıkları altında gruplayarak ve her kategoriyi kendi içinde isme göre A-Z / Z-A sıralayarak göster
                        var iptvGroupsMeta = getOrderedIptvGroups();
                        if (currentCategory === 'IPTV_CUSTOM' && currentIptvSubGroup === 'ALL_IPTV' && iptvGroupsMeta.order.length > 1) {
                            var renderedTotal = 0;
                            for (var gIdx = 0; gIdx < iptvGroupsMeta.order.length; gIdx++) {
                                var grpTitle = iptvGroupsMeta.order[gIdx];
                                var grpChannels = [];
                                for (var cIdx = 0; cIdx < filteredChannels.length; cIdx++) {
                                    if ((filteredChannels[cIdx].iptvGroup || 'IPTV Genel') === grpTitle) {
                                        grpChannels.push(filteredChannels[cIdx]);
                                    }
                                }
                                if (grpChannels.length === 0) continue;
                                sortChannelArrayByName(grpChannels, sortOrder);
                                var grpIcon = getIptvGroupIcon(grpTitle);
                                html += '<div class="iptv-cat-header" onclick="selectIptvSubGroup(\'' + escapeAttr(grpTitle) + '\')" style="cursor:pointer;">' +
                                    '<span>' + grpIcon + ' ' + escapeHtml(grpTitle) + '</span>' +
                                    '<span class="iptv-cat-header-cnt">' + grpChannels.length + ' Kanal • ' + (sortOrder === 'za' ? 'Z-A' : 'A-Z') + '</span>' +
                                '</div>';
                                for (var mIdx = 0; mIdx < grpChannels.length; mIdx++) {
                                    if (renderedTotal >= renderLimit) break;
                                    renderedTotal++;
                                    html += buildChannelCardHtml(grpChannels[mIdx], mIdx + 1);
                                }
                                if (renderedTotal >= renderLimit) break;
                            }
                            if (filteredChannels.length > renderedTotal) {
                                var rem = filteredChannels.length - renderedTotal;
                                html += '<div class="load-more-btn" onclick="showMoreChannels()">➕ Daha Fazla Kanal Göster (' + rem + ' kanal daha var)</div>';
                            }
                        } else {
                            var countToRender = Math.min(filteredChannels.length, renderLimit);
                            for (var i = 0; i < countToRender; i++) {
                                html += buildChannelCardHtml(filteredChannels[i], i + 1);
                            }
                            if (filteredChannels.length > countToRender) {
                                var remaining = filteredChannels.length - countToRender;
                                html += '<div class="load-more-btn" onclick="showMoreChannels()">➕ Daha Fazla Kanal Göster (' + remaining + ' kanal daha var)</div>';
                            }
                        }

                        grid.innerHTML = html;
                    }

                    function findChannelById(id) {
                        for (var i = 0; i < channels.length; i++) {
                            if (channels[i].id === id) return channels[i];
                        }
                        return null;
                    }

                    function playChannelById(id) {
                        var ch = findChannelById(id);
                        if (!ch) return;
                        currentChannel = ch;
                        currentStreamIdx = 0;
                        try {
                            localStorage.setItem('senseys_iptv_last_id', ch.id);
                        } catch (e) {}
                        renderChannels();
                        startChannelStream(ch, 0);
                    }

                    function destroyPlayers() {
                        if (streamTimeout) {
                            clearTimeout(streamTimeout);
                            streamTimeout = null;
                        }
                        if (mpegtsPlayer) {
                            try {
                                mpegtsPlayer.pause();
                                mpegtsPlayer.unload();
                                mpegtsPlayer.detachMediaElement();
                                mpegtsPlayer.destroy();
                            } catch (e) {}
                            mpegtsPlayer = null;
                        }
                        if (hlsPlayer) {
                            try { hlsPlayer.destroy(); } catch (e) {}
                            hlsPlayer = null;
                        }
                    }

                    function updatePlayerBarUI(statusState, statusText) {
                        if (currentChannel) {
                            var badgeEl = document.getElementById('nowBadge');
                            badgeEl.textContent = currentChannel.badge || 'TV';
                            badgeEl.style.background = currentChannel.color || 'linear-gradient(135deg, #00897b, #004d40)';
                            document.getElementById('nowName').textContent = currentChannel.name;
                            var totalSrc = (currentChannel.streams ? currentChannel.streams.length : 0);
                            var catDisplay = currentChannel.isCustomIptv ? ('📡 ' + (currentChannel.iptvGroup || 'IPTV')) : currentChannel.cat;
                            document.getElementById('nowCat').textContent = catDisplay;
                            var srcBtn = document.getElementById('btnSourceSwitch');
                            if (srcBtn) {
                                srcBtn.textContent = '🔄 ' + (totalSrc > 0 ? ((currentStreamIdx + 1) + '/' + totalSrc) : 'Web');
                            }
                            var favBtn = document.getElementById('btnFavCurrent');
                            if (favBtn) {
                                if (favorites[currentChannel.id]) {
                                    favBtn.classList.add('fav-on');
                                } else {
                                    favBtn.classList.remove('fav-on');
                                }
                            }
                        }

                        var pill = document.getElementById('statusPill');
                        pill.className = 'status-pill';
                        if (statusState === 'live') {
                            pill.classList.add('live');
                            pill.textContent = statusText || '● CANLI';
                            document.getElementById('btnPlayToggle').textContent = '⏸ Durdur';
                        } else if (statusState === 'loading') {
                            pill.classList.add('loading');
                            pill.textContent = statusText || 'BAĞLANIYOR...';
                        } else {
                            pill.textContent = statusText || 'HAZIR';
                            document.getElementById('btnPlayToggle').textContent = '▶ Oynat';
                        }
                    }

                    function showOverlayMessage(show, icon, title, sub) {
                        var ov = document.getElementById('videoOverlay');
                        if (!show) {
                            ov.classList.add('hidden');
                            return;
                        }
                        ov.classList.remove('hidden');
                        if (icon) document.getElementById('ovIcon').textContent = icon;
                        if (title) document.getElementById('ovTitle').textContent = title;
                        if (sub) document.getElementById('ovSub').textContent = sub;
                    }

                    function isTsStreamUrl(url) {
                        var lower = String(url || '').toLowerCase();
                        if (lower.indexOf('.m3u8') !== -1) return false;
                        if (lower.indexOf('.ts') !== -1 || lower.indexOf('output=ts') !== -1) return true;
                        // Xtream Codes uzantısız canlı yayın URL'si: /live/user/pass/12345 veya /user/pass/12345
                        if (lower.indexOf('127.0.0.1:4548/stream') !== -1 && lower.indexOf('%2em3u8') === -1 && lower.indexOf('.m3u8') === -1) {
                            return true;
                        }
                        return false;
                    }

                    function startChannelStream(ch, idx) {
                        destroyPlayers();
                        var list = ch.streams || [];
                        if (list.length === 0 || idx >= list.length) {
                            updatePlayerBarUI('ready', 'YEDEK KAYNAK');
                            showOverlayMessage(
                                true,
                                '📡',
                                ch.name + ' — Tüm Akış Kaynakları Denendi',
                                '🔄 Alternatif Kaynak Dene butonuna basarak tekrar deneyebilir veya 🌐 Web / YouTube Yayını Açabilirsiniz.'
                            );
                            return;
                        }

                        currentStreamIdx = idx;
                        var streamUrl = list[idx];
                        updatePlayerBarUI('loading', 'BAĞLANIYOR (' + (idx + 1) + '/' + list.length + ')...');
                        showOverlayMessage(false);

                        streamTimeout = setTimeout(function() {
                            if (currentChannel && currentChannel.id === ch.id && videoEl.paused) {
                                startChannelStream(ch, idx + 1);
                            }
                        }, 9000);

                        var useMpegTs = isTsStreamUrl(streamUrl) && window.mpegts && window.mpegts.isSupported();
                        var isM3u8 = streamUrl.toLowerCase().indexOf('.m3u8') !== -1 || streamUrl.toLowerCase().indexOf('%2em3u8') !== -1;

                        if (useMpegTs) {
                            try {
                                mpegtsPlayer = window.mpegts.createPlayer({
                                    type: 'mse',
                                    isLive: true,
                                    url: streamUrl
                                }, {
                                    enableWorker: true,
                                    enableStashBuffer: false,
                                    stashInitialSize: 128
                                });
                                mpegtsPlayer.attachMediaElement(videoEl);
                                mpegtsPlayer.load();
                                videoEl.__senseysUserPaused = false;
                                var pTs = mpegtsPlayer.play();
                                if (pTs && typeof pTs.catch === 'function') {
                                    pTs.catch(function() {});
                                }
                                mpegtsPlayer.on(window.mpegts.Events.ERROR, function() {
                                    if (currentChannel && currentChannel.id === ch.id) {
                                        startChannelStream(ch, idx + 1);
                                    }
                                });
                                return;
                            } catch (e) {}
                        }

                        if (isM3u8 && window.Hls && window.Hls.isSupported()) {
                            hlsPlayer = new window.Hls({
                                enableWorker: true,
                                lowLatencyMode: true
                            });
                            hlsPlayer.loadSource(streamUrl);
                            hlsPlayer.attachMedia(videoEl);
                            hlsPlayer.on(window.Hls.Events.MANIFEST_PARSED, function() {
                                videoEl.__senseysUserPaused = false;
                                var p = videoEl.play();
                                if (p && typeof p.catch === 'function') {
                                    p.catch(function() {
                                        startChannelStream(ch, idx + 1);
                                    });
                                }
                            });
                            hlsPlayer.on(window.Hls.Events.ERROR, function(ev, data) {
                                if (data && data.fatal) {
                                    startChannelStream(ch, idx + 1);
                                }
                            });
                        } else {
                            videoEl.src = streamUrl;
                            videoEl.load();
                            videoEl.__senseysUserPaused = false;
                            var playPromise = videoEl.play();
                            if (playPromise && typeof playPromise.catch === 'function') {
                                playPromise.catch(function() {
                                    startChannelStream(ch, idx + 1);
                                });
                            }
                        }
                    }

                    function switchStreamSource() {
                        if (!currentChannel) return;
                        var list = currentChannel.streams || [];
                        if (list.length === 0) {
                            openCurrentWebFallback();
                            return;
                        }
                        var nextIdx = (currentStreamIdx + 1) % list.length;
                        startChannelStream(currentChannel, nextIdx);
                    }

                    function openCurrentWebFallback() {
                        if (!currentChannel) return;
                        var target = currentChannel.webUrl || ('https://m.youtube.com/results?search_query=' + encodeURIComponent(currentChannel.name + ' canlı yayın izle'));
                        window.location.href = target;
                    }

                    function toggleVideoPlay() {
                        if (!currentChannel) {
                            if (filteredChannels.length > 0) {
                                playChannelById(filteredChannels[0].id);
                            }
                            return;
                        }
                        if (!videoEl.paused) {
                            videoEl.__senseysUserPaused = true;
                            videoEl.pause();
                            updatePlayerBarUI('ready', 'DURAKLATILDI');
                            if (window.SenseysMediaBridge && currentChannel) {
                                window.SenseysMediaBridge.updateMediaState(currentChannel.name, 'Duraklatıldı', 'Canlı TV & IPTV', false);
                            }
                        } else {
                            videoEl.__senseysUserPaused = false;
                            startChannelStream(currentChannel, currentStreamIdx);
                        }
                    }

                    window.__senseysTvToggle = function(play) {
                        if (play) {
                            if (videoEl.paused) toggleVideoPlay();
                        } else {
                            if (!videoEl.paused) toggleVideoPlay();
                        }
                    };

                    function nextChannel() {
                        var list = filteredChannels.length > 0 ? filteredChannels : channels;
                        if (list.length === 0) return;
                        if (!currentChannel) {
                            playChannelById(list[0].id);
                            return;
                        }
                        var idx = 0;
                        for (var i = 0; i < list.length; i++) {
                            if (list[i].id === currentChannel.id) { idx = i; break; }
                        }
                        playChannelById(list[(idx + 1) % list.length].id);
                    }

                    function prevChannel() {
                        var list = filteredChannels.length > 0 ? filteredChannels : channels;
                        if (list.length === 0) return;
                        if (!currentChannel) {
                            playChannelById(list[0].id);
                            return;
                        }
                        var idx = 0;
                        for (var i = 0; i < list.length; i++) {
                            if (list[i].id === currentChannel.id) { idx = i; break; }
                        }
                        playChannelById(list[(idx - 1 + list.length) % list.length].id);
                    }

                    function toggleFav(id) {
                        if (favorites[id]) {
                            delete favorites[id];
                        } else {
                            favorites[id] = true;
                        }
                        saveFavorites();
                        renderCategories();
                        renderChannels();
                        updatePlayerBarUI();
                    }

                    function toggleCurrentFav() {
                        if (!currentChannel) return;
                        toggleFav(currentChannel.id);
                    }

                    var fsControlsHideTimer = null;

                    function scheduleHideExpandedControls() {
                        if (fsControlsHideTimer) clearTimeout(fsControlsHideTimer);
                        var shell = document.getElementById('iptvShell');
                        if (!shell || !shell.classList.contains('video-expanded')) return;
                        fsControlsHideTimer = setTimeout(function() {
                            if (shell.classList.contains('video-expanded')) {
                                shell.classList.add('controls-hidden');
                            }
                        }, 3500);
                    }

                    function toggleExpandedVideo() {
                        var shell = document.getElementById('iptvShell');
                        var btn = document.getElementById('btnExpandVideo');
                        var expanded = shell.classList.toggle('video-expanded');
                        shell.classList.remove('controls-hidden');
                        btn.textContent = expanded ? '✕ Liste' : '⛶ Tam Ekran';
                        if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.setImmersiveFullscreen === 'function') {
                            window.SenseysMediaBridge.setImmersiveFullscreen(expanded);
                        }
                        if (expanded) {
                            scheduleHideExpandedControls();
                        } else if (fsControlsHideTimer) {
                            clearTimeout(fsControlsHideTimer);
                            fsControlsHideTimer = null;
                        }
                    }

                    function onVideoStageTapped(e) {
                        if (e && e.target && e.target.closest && e.target.closest('.ov-actions')) return;
                        var shell = document.getElementById('iptvShell');
                        if (!shell) return;
                        if (!shell.classList.contains('video-expanded')) {
                            if (currentChannel) {
                                toggleExpandedVideo();
                            }
                        } else {
                            var nowHidden = shell.classList.toggle('controls-hidden');
                            if (!nowHidden) {
                                scheduleHideExpandedControls();
                            } else if (fsControlsHideTimer) {
                                clearTimeout(fsControlsHideTimer);
                            }
                        }
                    }

                    function applyTvFitMode(mode) {
                        var fit = (mode === 'cover' || mode === 'contain' || mode === 'fill') ? mode : 'fill';
                        var v = document.getElementById('tvVideo');
                        if (v) {
                            v.style.setProperty('object-fit', fit, 'important');
                        }
                        var b = document.getElementById('btnTvFitMode');
                        if (b) {
                            b.textContent = fit === 'fill' ? '↔ Tam Doldur' : (fit === 'cover' ? '🔍 Yakınlaştır' : '📐 Oranlı');
                        }
                    }

                    function cycleTvFitMode() {
                        if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.cycleVideoFitMode === 'function') {
                            var next = window.SenseysMediaBridge.cycleVideoFitMode();
                            applyTvFitMode(next);
                        } else {
                            var v = document.getElementById('tvVideo');
                            var cur = (v && v.style.objectFit) || 'fill';
                            var nextLocal = cur === 'fill' ? 'cover' : (cur === 'cover' ? 'contain' : 'fill');
                            applyTvFitMode(nextLocal);
                        }
                        scheduleHideExpandedControls();
                    }

                    window.__onNativeTvFitModeChanged = function(mode) {
                        applyTvFitMode(mode);
                    };

                    try {
                        if (window.SenseysMediaBridge && typeof window.SenseysMediaBridge.getVideoFitMode === 'function') {
                            applyTvFitMode(window.SenseysMediaBridge.getVideoFitMode());
                        } else {
                            applyTvFitMode('fill');
                        }
                    } catch (e) {}

                    function switchM3uTab(tab) {
                        var tabs = ['url', 'raw', 'presets'];
                        var btnMap = { 'url': 'tabBtnUrl', 'raw': 'tabBtnRaw', 'presets': 'tabBtnPresets' };
                        var paneMap = { 'url': 'tabPaneUrl', 'raw': 'tabPaneRaw', 'presets': 'tabPanePresets' };
                        for (var i = 0; i < tabs.length; i++) {
                            var k = tabs[i];
                            var b = document.getElementById(btnMap[k]);
                            var p = document.getElementById(paneMap[k]);
                            if (b) b.classList.toggle('active', k === tab);
                            if (p) p.classList.toggle('active', k === tab);
                        }
                    }

                    function openM3uModal() {
                        try {
                            var savedUrl = localStorage.getItem('senseys_iptv_saved_url') || DEFAULT_USER_IPTV_URL || '';
                            var urlEl = document.getElementById('m3uUrlInput');
                            if (urlEl && !urlEl.value && savedUrl) {
                                urlEl.value = savedUrl;
                            }
                        } catch (e) {}
                        document.getElementById('m3uModal').classList.add('active');
                    }

                    function closeM3uModal() {
                        document.getElementById('m3uModal').classList.remove('active');
                    }

                    function setM3uStatus(msg, isError) {
                        var el = document.getElementById('m3uStatusText');
                        el.style.color = isError ? '#ff8a80' : '#69f0ae';
                        el.textContent = msg;
                    }

                    /**
                     * Android Native IPTV Köprüsü (`window.SenseysIptvBridge`) üzerinden
                     * Xtream Codes / M3U listesini CORS ve HTTP engeli olmadan çeker.
                     */
                    function loadNativeIptv(url, label) {
                        pendingNativeLabel = label || 'IPTV Listesi';
                        setM3uStatus('⏳ ' + pendingNativeLabel + ' Android Native Köprüsü ile indiriliyor...', false);
                        updatePlayerBarUI('loading', 'IPTV YÜKLENİYOR...');

                        if (window.SenseysIptvBridge && typeof window.SenseysIptvBridge.fetchIptvPlaylist === 'function') {
                            window.SenseysIptvBridge.fetchIptvPlaylist(url);
                        } else {
                            // Yedek JS fetch
                            fetch(url)
                                .then(function(r) { return r.text(); })
                                .then(function(txt) {
                                    var items = parseM3uContent(txt, 'ULUSAL');
                                    integrateParsedChannels(items, pendingNativeLabel);
                                })
                                .catch(function() {
                                    setM3uStatus('❌ Sunucuya bağlanılamadı.', true);
                                });
                        }
                    }

                    window.__onNativeIptvLoaded = function(jsonString) {
                        try {
                            var data = JSON.parse(jsonString);
                            if (!data || !data.ok) {
                                setM3uStatus('⚠️ ' + ((data && data.error) || 'IPTV listesi alınamadı.'), true);
                                updatePlayerBarUI('ready', 'HAZIR');
                                return;
                            }
                            var arr = data.channels || [];
                            var converted = [];
                            for (var i = 0; i < arr.length; i++) {
                                var item = arr[i];
                                var cleanTitle = String(item.name || 'Kanal').trim();
                                var grp = cleanIptvGroupName(item.rawGroup || pendingNativeLabel || 'IPTV Genel');
                                converted.push({
                                    id: item.id || ('ntv_' + i),
                                    name: cleanTitle,
                                    cat: 'IPTV_CUSTOM',
                                    iptvGroup: grp,
                                    isCustomIptv: true,
                                    badge: cleanTitle.substring(0, 4).toUpperCase(),
                                    logo: item.logo || '',
                                    color: 'linear-gradient(135deg, #4a148c, #1e3a8a)',
                                    streams: item.streams || [],
                                    webUrl: 'https://m.youtube.com/results?search_query=' + encodeURIComponent(cleanTitle + ' canlı yayın')
                                });
                            }
                            integrateParsedChannels(converted, pendingNativeLabel);
                        } catch (e) {
                            setM3uStatus('⚠️ IPTV verisi işlenirken hata oluştu.', true);
                        }
                    };

                    function integrateParsedChannels(items, label) {
                        if (!items || items.length === 0) {
                            setM3uStatus('⚠️ Listede geçerli kanal bulunamadı.', true);
                            updatePlayerBarUI('ready', 'HAZIR');
                            return;
                        }
                        // Tam bir M3U listesi yüklendiğinde önceki kategorisiz önbelleği temizleyip yeni kategorili listeyi esas al
                        if (items.length >= 10) {
                            iptvChannels = [];
                            iptvChannelNameMap = {};
                        }
                        for (var i = 0; i < items.length; i++) {
                            addOrMergeIptvChannel(items[i]);
                        }
                        syncCombinedChannels();
                        saveCustomChannelsSnapshot();
                        currentCategory = 'IPTV_CUSTOM';
                        currentIptvSubGroup = 'ALL_IPTV';
                        applyToolbarUiState();
                        renderCategories();
                        renderChannels();
                        var grpMeta = getOrderedIptvGroups();
                        updatePlayerBarUI('ready', iptvChannels.length + ' IPTV KANALI (' + grpMeta.order.length + ' KATEGORİ)');
                        setM3uStatus('✅ ' + (label || 'IPTV') + ' yüklendi! (' + items.length + ' kanal, ' + grpMeta.order.length + ' kategori başlığına eklendi ve A-Z sıralandı)', false);
                        closeM3uModal();
                    }

                    function parseM3uContent(m3uText, defaultCategory) {
                        var lines = String(m3uText || '').split(/\r?\n/);
                        var parsed = [];
                        var pendingMeta = null;

                        for (var i = 0; i < lines.length; i++) {
                            var line = lines[i].replace(/^\uFEFF/, '').trim();
                            if (!line) continue;

                            if (line.toUpperCase().indexOf('#EXTINF') === 0) {
                                var groupMatch = line.match(/group-title="([^"]*)"/i);
                                var logoMatch = line.match(/tvg-logo="([^"]*)"/i);
                                var nameMatch = line.match(/tvg-name="([^"]*)"/i);
                                var commaIdx = line.lastIndexOf(',');
                                var afterComma = commaIdx !== -1 ? line.substring(commaIdx + 1).trim() : '';
                                var chTitle = afterComma || (nameMatch ? nameMatch[1].trim() : 'IPTV Kanalı');
                                var rawGroup = (groupMatch && groupMatch[1].trim()) ? groupMatch[1].trim() : (defaultCategory || 'IPTV Genel');
                                pendingMeta = {
                                    name: chTitle || 'IPTV Kanalı',
                                    iptvGroup: cleanIptvGroupName(rawGroup),
                                    logo: logoMatch ? logoMatch[1] : ''
                                };
                            } else if (line.toUpperCase().indexOf('#EXTGRP:') === 0) {
                                var grpVal = line.substring(8).trim();
                                if (grpVal && pendingMeta) {
                                    pendingMeta.iptvGroup = cleanIptvGroupName(grpVal);
                                }
                            } else if (line.charAt(0) !== '#') {
                                if (line.indexOf('http://') === 0 || line.indexOf('https://') === 0) {
                                    var meta = pendingMeta || {
                                        name: 'IPTV Kanal ' + (parsed.length + 1),
                                        iptvGroup: cleanIptvGroupName(defaultCategory || 'IPTV Genel'),
                                        logo: ''
                                    };
                                    var cleanTitle = meta.name.trim() || 'IPTV Kanal';
                                    var streamList = [];
                                    if (window.SenseysIptvBridge && typeof window.SenseysIptvBridge.getProxyStreamUrl === 'function') {
                                        streamList.push(window.SenseysIptvBridge.getProxyStreamUrl(line));
                                        var lowerLine = line.split('?')[0].toLowerCase();
                                        if (lowerLine.slice(-3) === '.ts') {
                                            streamList.push(window.SenseysIptvBridge.getProxyStreamUrl(line.slice(0, -3) + '.m3u8'));
                                        } else if (lowerLine.slice(-5) !== '.m3u8') {
                                            streamList.push(window.SenseysIptvBridge.getProxyStreamUrl(line + '.m3u8'));
                                        }
                                    }
                                    streamList.push(line);

                                    parsed.push({
                                        id: 'm3u_' + Date.now() + '_' + parsed.length,
                                        name: cleanTitle,
                                        cat: 'IPTV_CUSTOM',
                                        iptvGroup: meta.iptvGroup,
                                        isCustomIptv: true,
                                        badge: cleanTitle.substring(0, 4).toUpperCase(),
                                        logo: meta.logo,
                                        color: 'linear-gradient(135deg, #4a148c, #1e3a8a)',
                                        streams: streamList,
                                        webUrl: 'https://m.youtube.com/results?search_query=' + encodeURIComponent(cleanTitle + ' canlı yayın')
                                    });
                                }
                                pendingMeta = null;
                            }
                        }
                        return parsed;
                    }

                    function importFromM3uUrl() {
                        var url = (document.getElementById('m3uUrlInput').value || '').trim();
                        if (!url) {
                            setM3uStatus('⚠️ Lütfen geçerli bir IPTV / M3U URL adresi girin.', true);
                            return;
                        }
                        try {
                            localStorage.setItem('senseys_iptv_saved_url', url);
                        } catch (e) {}
                        loadNativeIptv(url, 'Özel IPTV Sunucusu');
                    }

                    function syncUserIptvServer(forceReload) {
                        var targetUrl = DEFAULT_USER_IPTV_URL;
                        try {
                            var savedUrl = localStorage.getItem('senseys_iptv_saved_url');
                            if (savedUrl) targetUrl = savedUrl;
                        } catch (e) {}
                        if (!targetUrl) {
                            if (forceReload) {
                                openM3uModal();
                                setM3uStatus('ℹ️ Henüz bir IPTV / M3U adresi tanımlanmadı. Lütfen bir URL girin.', false);
                            }
                            return;
                        }
                        loadNativeIptv(targetUrl, 'Özel IPTV Sunucusu');
                    }

                    function importFromRawM3u() {
                        var raw = (document.getElementById('m3uRawInput').value || '').trim();
                        if (!raw) {
                            setM3uStatus('⚠️ Lütfen #EXTM3U içeriğini yapıştırın.', true);
                            return;
                        }
                        var items = parseM3uContent(raw, 'IPTV Genel');
                        document.getElementById('m3uRawInput').value = '';
                        integrateParsedChannels(items, 'Yapıştırılan M3U');
                    }

                    function importFromM3uFile(inputEl) {
                        if (!inputEl.files || !inputEl.files[0]) return;
                        var file = inputEl.files[0];
                        var reader = new FileReader();
                        reader.onload = function(e) {
                            var content = e.target.result || '';
                            var items = parseM3uContent(content, 'IPTV Genel');
                            integrateParsedChannels(items, file.name);
                        };
                        reader.readAsText(file);
                    }

                    function addSingleCustomChannel() {
                        var name = (document.getElementById('singleChName').value || '').trim();
                        var grp = cleanIptvGroupName((document.getElementById('singleChCat').value || '').trim() || 'Özel IPTV');
                        var url = (document.getElementById('singleChUrl').value || '').trim();
                        if (!name || !url) {
                            setM3uStatus('⚠️ Kanal adı ve yayın URL adresi zorunludur.', true);
                            return;
                        }
                        var streamList = [];
                        if (window.SenseysIptvBridge && typeof window.SenseysIptvBridge.getProxyStreamUrl === 'function') {
                            streamList.push(window.SenseysIptvBridge.getProxyStreamUrl(url));
                        }
                        streamList.push(url);

                        var item = {
                            id: 'custom_ch_' + Date.now(),
                            name: name,
                            cat: 'IPTV_CUSTOM',
                            iptvGroup: grp,
                            isCustomIptv: true,
                            badge: name.substring(0, 4).toUpperCase(),
                            color: 'linear-gradient(135deg, #4a148c, #1e3a8a)',
                            streams: streamList,
                            webUrl: url
                        };
                        addOrMergeIptvChannel(item);
                        syncCombinedChannels();
                        saveCustomChannelsSnapshot();
                        document.getElementById('singleChName').value = '';
                        document.getElementById('singleChUrl').value = '';
                        currentCategory = 'IPTV_CUSTOM';
                        currentIptvSubGroup = 'ALL_IPTV';
                        applyToolbarUiState();
                        renderCategories();
                        renderChannels();
                        closeM3uModal();
                        playChannelById(item.id);
                    }

                    function clearImportedM3u() {
                        try {
                            localStorage.removeItem('senseys_iptv_custom_channels');
                            localStorage.removeItem('senseys_iptv_saved_url');
                            localStorage.removeItem('senseys_iptv_last_id');
                        } catch (e) {}
                        loadState();
                        currentCategory = 'all';
                        currentIptvSubGroup = 'ALL_IPTV';
                        applyToolbarUiState();
                        renderCategories();
                        renderChannels();
                        setM3uStatus('✅ Eklenen tüm IPTV kanalları temizlendi, hazır kanallara dönüldü.', false);
                    }

                    function escapeHtml(str) {
                        return String(str || '')
                            .replace(/&/g, '&amp;')
                            .replace(/</g, '&lt;')
                            .replace(/>/g, '&gt;')
                            .replace(/"/g, '&quot;');
                    }

                    function escapeAttr(str) {
                        return String(str || '').replace(/'/g, "\\'").replace(/"/g, '&quot;');
                    }

                    videoEl.addEventListener('playing', function() {
                        if (streamTimeout) {
                            clearTimeout(streamTimeout);
                            streamTimeout = null;
                        }
                        showOverlayMessage(false);
                        updatePlayerBarUI('live', '● CANLI YAYIN');
                        if (window.SenseysMediaBridge && currentChannel) {
                            window.SenseysMediaBridge.updateMediaState(currentChannel.name, (currentChannel.cat || 'Canlı TV'), 'Canlı TV & IPTV', true);
                        }
                    });

                    videoEl.addEventListener('waiting', function() {
                        updatePlayerBarUI('loading', 'ÖNBELLEĞE ALINIYOR...');
                    });

                    videoEl.addEventListener('error', function() {
                        if (currentChannel) {
                            startChannelStream(currentChannel, currentStreamIdx + 1);
                        }
                    });

                    loadState();
                    if (iptvChannels.length > 0) {
                        currentCategory = 'IPTV_CUSTOM';
                        currentIptvSubGroup = 'ALL_IPTV';
                        applyToolbarUiState();
                    }
                    renderCategories();
                    renderChannels();

                    // Açılışta sadece henüz önbellekte IPTV kanalı yoksa kayıtlı IPTV adresini senkronize et
                    // (Böylece sunucunun anti-flood koruması tetiklenmez)
                    if (iptvChannels.length === 0) {
                        if (DEFAULT_USER_IPTV_URL) {
                            syncUserIptvServer(false);
                        } else {
                            try {
                                if (localStorage.getItem('senseys_iptv_saved_url')) {
                                    syncUserIptvServer(false);
                                }
                            } catch (e) {}
                        }
                    }

                    try {
                        if (window.__senseysPendingTvChannelId) {
                            var pendingId = window.__senseysPendingTvChannelId;
                            window.__senseysPendingTvChannelId = '';
                            var targetCh = findChannelById(pendingId);
                            if (targetCh) {
                                playChannelById(targetCh.id);
                            }
                        } else if (window.__senseysPendingTvQuery) {
                            var pendingQ = String(window.__senseysPendingTvQuery || '').toLowerCase().trim();
                            window.__senseysPendingTvQuery = '';
                            var foundByQ = null;
                            for (var qIdx = 0; qIdx < channels.length; qIdx++) {
                                var cName = String(channels[qIdx].name || '').toLowerCase();
                                if (cName.indexOf(pendingQ) !== -1 || pendingQ.indexOf(cName.replace(' hd', '')) !== -1) {
                                    foundByQ = channels[qIdx];
                                    break;
                                }
                            }
                            if (foundByQ) {
                                playChannelById(foundByQ.id);
                            }
                        } else {
                            var lastChId = localStorage.getItem('senseys_iptv_last_id') || 'trt1';
                            var startCh = findChannelById(lastChId) || channels[0];
                            if (startCh) {
                                currentChannel = startCh;
                                updatePlayerBarUI('ready', 'HAZIR');
                                renderChannels();
                                if (window.SenseysMediaBridge) {
                                    window.SenseysMediaBridge.updateMediaState(startCh.name, (startCh.cat || 'Canlı TV'), 'Canlı TV & IPTV', false);
                                }
                            }
                        }
                    } catch (e) {}
                </script>
            </body>
            </html>
        """.trimIndent()
    }
}
