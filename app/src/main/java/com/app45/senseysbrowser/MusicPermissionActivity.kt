package com.app45.senseysbrowser

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager

/**
 * Android Auto araç ekranından veya uygulama içinden:
 * 1) Müzik ve Ses Dosyaları okuma izni (READ_MEDIA_AUDIO / READ_EXTERNAL_STORAGE),
 * 2) Özel Müzik Klasörü Seçici (ACTION_OPEN_DOCUMENT_TREE)
 * pencerelerini telefonun fiziksel ekranında açan şeffaf yardımcı Activity.
 */
class MusicPermissionActivity : Activity() {

    companion object {
        private const val REQ_AUDIO_PERM = 4521
        private const val REQ_PICK_FOLDER = 4522

        private const val EXTRA_MODE = "helper_mode"
        private const val MODE_AUDIO_PERM = "audio_perm"
        private const val MODE_PICK_FOLDER = "pick_folder"

        fun launchAudioPermissionOnPhone(context: Context) {
            startHelper(context, MODE_AUDIO_PERM)
        }

        fun launchFolderPickerOnPhone(context: Context) {
            startHelper(context, MODE_PICK_FOLDER)
        }

        private fun startHelper(context: Context, mode: String) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, MusicPermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_MODE, mode)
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

        when (intent?.getStringExtra(EXTRA_MODE)) {
            MODE_PICK_FOLDER -> handlePickFolderMode()
            else -> handleAudioPermissionMode()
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
        if (requestCode == REQ_PICK_FOLDER) {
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
        }
        finishQuietly()
    }

    private fun finishQuietly() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
