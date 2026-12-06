package com.app45.senseysbrowser

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager

/**
 * Android Auto araç ekranından veya uygulama içinden:
 * 1) Tek seferlik MediaProjection (Ekran Yakalama) onayı,
 * 2) Müzik ve Ses Dosyaları okuma izni (READ_MEDIA_AUDIO / READ_EXTERNAL_STORAGE),
 * 3) Özel Müzik Klasörü Seçici (ACTION_OPEN_DOCUMENT_TREE)
 * pencerelerini telefonun fiziksel ekranında açan şeffaf yardımcı Activity.
 */
class MirrorPermissionActivity : Activity() {

    companion object {
        private const val REQ_CAPTURE = 4520
        private const val REQ_AUDIO_PERM = 4521
        private const val REQ_PICK_FOLDER = 4522

        private const val EXTRA_MODE = "helper_mode"
        private const val MODE_MIRROR = "mirror"
        private const val MODE_AUDIO_PERM = "audio_perm"
        private const val MODE_PICK_FOLDER = "pick_folder"
        private const val EXTRA_TARGET_PKG = "target_pkg"

        fun launchOnPhoneDisplay(context: Context, targetPackage: String? = null) {
            startHelper(context, MODE_MIRROR, targetPackage)
        }

        fun launchAudioPermissionOnPhone(context: Context) {
            startHelper(context, MODE_AUDIO_PERM, null)
        }

        fun launchFolderPickerOnPhone(context: Context) {
            startHelper(context, MODE_PICK_FOLDER, null)
        }

        private fun startHelper(context: Context, mode: String, targetPackage: String?) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, MirrorPermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_MODE, mode)
                if (!targetPackage.isNullOrBlank()) {
                    putExtra(EXTRA_TARGET_PKG, targetPackage)
                }
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val opts = android.app.ActivityOptions.makeBasic()
                        .setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY)
                    appCtx.startActivity(intent, opts.toBundle())
                } else {
                    appCtx.startActivity(intent)
                }
            } catch (_: Exception) {
                try {
                    appCtx.startActivity(intent)
                } catch (_: Exception) {
                }
            }
        }
    }

    private var pendingTargetPackage: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            } else {
                @Suppress("DEPRECATION")
                window.addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                )
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Exception) {
        }

        val mode = intent?.getStringExtra(EXTRA_MODE) ?: MODE_MIRROR
        pendingTargetPackage = intent?.getStringExtra(EXTRA_TARGET_PKG)

        when (mode) {
            MODE_AUDIO_PERM -> handleAudioPermissionMode()
            MODE_PICK_FOLDER -> handlePickFolderMode()
            else -> handleMirrorPermissionMode()
        }
    }

    private fun handleMirrorPermissionMode() {
        if (ScreenMirrorService.hasPermission()) {
            PhoneAppsManager.onMirrorPermissionGranted(this, pendingTargetPackage)
            finishQuietly()
            return
        }
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mpManager == null) {
            finishQuietly()
            return
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(mpManager.createScreenCaptureIntent(), REQ_CAPTURE)
        } catch (_: Exception) {
            finishQuietly()
        }
    }

    private fun handleAudioPermissionMode() {
        if (LocalMusicPlayerManager.hasAudioPermission(this)) {
            LocalMusicPlayerManager.onPermissionOrFolderChanged(this)
            finishQuietly()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
            try {
                requestPermissions(arrayOf(perm), REQ_AUDIO_PERM)
            } catch (_: Exception) {
                finishQuietly()
            }
        } else {
            finishQuietly()
        }
    }

    private fun handlePickFolderMode() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PICK_FOLDER)
        } catch (_: Exception) {
            finishQuietly()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_AUDIO_PERM) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted) {
                LocalMusicPlayerManager.onPermissionOrFolderChanged(this)
            }
            finishQuietly()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_CAPTURE -> {
                if (resultCode == RESULT_OK && data != null) {
                    ScreenMirrorService.onPermissionGranted(this, resultCode, data)
                    PhoneAppsManager.onMirrorPermissionGranted(this, pendingTargetPackage)
                }
                finishQuietly()
            }
            REQ_PICK_FOLDER -> {
                val treeUri = data?.data
                if (resultCode == RESULT_OK && treeUri != null) {
                    try {
                        contentResolver.takePersistableUriPermission(
                            treeUri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (_: Exception) {
                    }
                    LocalMusicPlayerManager.addCustomSafFolder(this, treeUri)
                }
                finishQuietly()
            }
            else -> finishQuietly()
        }
    }

    private fun finishQuietly() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
