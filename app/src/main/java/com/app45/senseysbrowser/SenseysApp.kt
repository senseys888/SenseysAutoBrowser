package com.app45.senseysbrowser

import android.app.Application
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * Uygulama süreci hayattayken araç moduna giriş/çıkış (ENTER_CAR_MODE / EXIT_CAR_MODE),
 * Android Auto bağlantı durumu (androidx.car.app.connection), USB kablo bağlantısı ve
 * yerleşik araç ekranı (AAOS) uyanma olaylarını dinleyerek sesli karşılamayı tetikler.
 */
class SenseysApp : Application() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val carCheckExecutor = Executors.newSingleThreadExecutor()

    private val carLifecycleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val ctx = context?.applicationContext ?: return
            when (intent?.action) {
                UiModeManager.ACTION_ENTER_CAR_MODE -> {
                    WelcomeVoiceManager.onCarConnectedOrOpened(ctx, source = "enter_car_mode")
                }
                UiModeManager.ACTION_EXIT_CAR_MODE -> {
                    mainHandler.postDelayed({
                        carCheckExecutor.execute {
                            WelcomeVoiceManager.onCarDisconnected(ctx)
                        }
                    }, 1500L)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    WelcomeVoiceManager.onDeviceScreenOff(ctx)
                }
                Intent.ACTION_SCREEN_ON -> {
                    WelcomeVoiceManager.onDeviceScreenOn(ctx)
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    // Kablolu Android Auto takıldığında 2 ve 4.5 sn sonra arka planda araç modunu kontrol et
                    mainHandler.postDelayed({
                        carCheckExecutor.execute {
                            if (WelcomeVoiceManager.isInCarEnvironment(ctx)) {
                                WelcomeVoiceManager.onCarConnectedOrOpened(ctx, source = "usb_car_connect")
                            }
                        }
                    }, 2000L)
                    mainHandler.postDelayed({
                        carCheckExecutor.execute {
                            if (WelcomeVoiceManager.isInCarEnvironment(ctx)) {
                                WelcomeVoiceManager.onCarConnectedOrOpened(ctx, source = "usb_car_connect_late")
                            }
                        }
                    }, 4500L)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()

        try {
            val filter = IntentFilter().apply {
                addAction(UiModeManager.ACTION_ENTER_CAR_MODE)
                addAction(UiModeManager.ACTION_EXIT_CAR_MODE)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_POWER_CONNECTED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(carLifecycleReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(carLifecycleReceiver, filter)
            }
        } catch (_: Exception) {
        }

        // Android Auto (Gearhead) CarConnection ContentProvider gözlemcisi
        try {
            val carConnUri = Uri.parse("content://androidx.car.app.connection")
            contentResolver.registerContentObserver(
                carConnUri,
                true,
                object : ContentObserver(mainHandler) {
                    override fun onChange(selfChange: Boolean) {
                        super.onChange(selfChange)
                        carCheckExecutor.execute {
                            if (WelcomeVoiceManager.isInCarEnvironment(this@SenseysApp)) {
                                WelcomeVoiceManager.onCarConnectedOrOpened(
                                    this@SenseysApp,
                                    source = "car_connection_observer"
                                )
                            } else {
                                WelcomeVoiceManager.onCarDisconnected(this@SenseysApp)
                            }
                        }
                    }
                }
            )
        } catch (_: Throwable) {
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        RamMemoryManager.onSystemTrimMemory(this, null, level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        RamMemoryManager.onSystemTrimMemory(
            this,
            null,
            android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        )
    }
}
