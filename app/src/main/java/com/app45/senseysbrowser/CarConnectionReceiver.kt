package com.app45.senseysbrowser

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.concurrent.Executors

/**
 * Arabaya binildiğinde uygulama kapalı olsa bile sistemin gönderdiği
 * Bluetooth bağlantı yayınını (ACL_CONNECTED / ACL_DISCONNECTED) yakalar;
 * Android Auto projeksiyonu veya Araç Bluetooth ses bağlantısı algılandığında
 * sesli karşılama mesajını tetikler.
 */
class CarConnectionReceiver : BroadcastReceiver() {

    companion object {
        private val bgExecutor = Executors.newSingleThreadExecutor()
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        val action = intent?.action ?: return

        when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                if (!WelcomeVoiceManager.isEnabled(ctx)) return

                val device: BluetoothDevice? = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                } catch (_: Exception) {
                    null
                }

                val pendingResult = goAsync()
                WelcomeVoiceManager.prewarmTts(ctx)

                bgExecutor.execute {
                    try {
                        val mode = WelcomeVoiceManager.getTriggerMode(ctx)
                        var triggered = false

                        // 1) "Araç Bluetooth / Android Auto" modu seçiliyse ve bağlanan cihaz araç ses sistemiyse
                        if (mode == WelcomeVoiceManager.MODE_BT_OR_CAR &&
                            WelcomeVoiceManager.isCarBluetoothDevice(ctx, device)
                        ) {
                            WelcomeVoiceManager.onCarConnectedOrOpened(ctx, source = "bt_car_device")
                            triggered = true
                        }

                        // 2) Kablosuz / Kablolu Android Auto genelde Bluetooth'tan 1.5 - 5 sn sonra Car Mode açar
                        if (!triggered) {
                            val checkDelays = longArrayOf(1500L, 2000L, 2000L)
                            for (waitMs in checkDelays) {
                                Thread.sleep(waitMs)
                                if (WelcomeVoiceManager.isInCarEnvironment(ctx)) {
                                    WelcomeVoiceManager.onCarConnectedOrOpened(ctx, source = "bt_then_aa")
                                    triggered = true
                                    break
                                }
                                if (mode == WelcomeVoiceManager.MODE_BT_OR_CAR &&
                                    WelcomeVoiceManager.isCarBluetoothDevice(ctx, device)
                                ) {
                                    WelcomeVoiceManager.onCarConnectedOrOpened(ctx, source = "bt_car_delayed")
                                    triggered = true
                                    break
                                }
                            }
                        }

                        // Seslendirme başladıysa cümlenin çıkması için kısa süre süreci canlı tut (toplam < 8 sn)
                        if (triggered) {
                            Thread.sleep(2000L)
                        }
                    } catch (_: Throwable) {
                    } finally {
                        try {
                            pendingResult.finish()
                        } catch (_: Throwable) {
                        }
                    }
                }
            }

            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                val pendingResult = goAsync()
                bgExecutor.execute {
                    try {
                        Thread.sleep(2000L)
                        WelcomeVoiceManager.onCarDisconnected(ctx)
                    } catch (_: Throwable) {
                    } finally {
                        try {
                            pendingResult.finish()
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        }
    }
}
