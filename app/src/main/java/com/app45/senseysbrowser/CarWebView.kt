package com.app45.senseysbrowser

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView

/**
 * Araç hareket ettiğinde veya Android Auto ana ekranına (navigasyon / yan ekran)
 * dönüldüğünde sistemin pencere görünürlüğünü (`onVisibilityAggregated` / `onWindowVisibilityChanged`)
 * ya da odağını (`onWindowFocusChanged`) değiştirmesi nedeniyle Chromium'un HTML5 video/ses
 * oynatımını durdurmasını engelleyen özel WebView.
 */
class CarWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle
) : WebView(context, attrs, defStyleAttr) {

    /**
     * Ekran yansıtma (Mirror) moduna geçildiğinde veya uygulama tamamen kapatıldığında
     * gerçekten duraklatılabilmesi için kontrol bayrağı.
     */
    var keepMediaAlive: Boolean = true

    override fun onVisibilityAggregated(isVisible: Boolean) {
        if (keepMediaAlive) {
            super.onVisibilityAggregated(true)
        } else {
            super.onVisibilityAggregated(isVisible)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        if (keepMediaAlive) {
            super.onWindowVisibilityChanged(View.VISIBLE)
        } else {
            super.onWindowVisibilityChanged(visibility)
        }
    }

    override fun getWindowVisibility(): Int {
        return if (keepMediaAlive) {
            View.VISIBLE
        } else {
            super.getWindowVisibility()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (keepMediaAlive) {
            super.onWindowFocusChanged(true)
        } else {
            super.onWindowFocusChanged(hasWindowFocus)
        }
    }

    override fun onPause() {
        if (!keepMediaAlive) {
            super.onPause()
        } else {
            // Araç hareket ettiğinde, Android Auto ana ekranına (navigasyona) dönüldüğünde
            // veya park kamerası/sistem bildirimi açıldığında Activity onPause çağrılsa bile
            // WebView medya oynatımını durdurma.
            resumeTimers()
        }
    }

    fun forcePauseForMirroring() {
        super.onPause()
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo?): InputConnection? {
        val ic = super.onCreateInputConnection(outAttrs)
        if (outAttrs != null) {
            // Yatay (yan) ekranda sistem klavyesinin tam ekran "Extract UI" kutusu açıp
            // arka plandaki sayfayı kapatmasını engelle
            outAttrs.imeOptions = outAttrs.imeOptions or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_FULLSCREEN
        }
        return ic
    }
}
