package com.app45.senseysbrowser

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Surface
import android.view.WindowManager
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Hem Telefon ➔ Araç (Renault OpenR Link / AAOS) kablosuz ekran aktarımını (TCP/UDP üzerinden),
 * hem de Android Auto doğrudan Surface yansıtmasını yöneten servis.
 *
 * - Araçta (Alıcı Modu): Aracın kendi ekranını paylaşmaz; 4545 portundan telefonun ekran akışını
 *   dinler ve gelen kareleri doğrudan araç ekranındaki ImageView üzerine çizer.
 * - Telefonda (Verici Modu): Telefonun ekranını MediaProjection ile yakalar, aynı Wi-Fi / Hotspot
 *   ağındaki aracı otomatik bulur ve görüntüyü canlı olarak araca gönderir.
 */
class ScreenMirrorService : Service() {

    companion object {
        private const val CHANNEL_ID = "senseys_mirror_channel"
        private const val NOTIFICATION_ID = 4501
        private const val VIRTUAL_DISPLAY_NAME = "SenseysAutoMirrorDisplay"

        const val STREAM_PORT = 4545
        const val DISCOVERY_PORT = 4546
        private const val MAGIC_PING = "SNSYPING"
        private const val MAGIC_PONG = "SNSYPONG"
        private const val MAGIC_STREAM = "SNSYSTRM"

        const val ACTION_START_CAPTURE = "com.app45.senseysbrowser.ACTION_START_CAPTURE"
        const val ACTION_STOP_CAPTURE = "com.app45.senseysbrowser.ACTION_STOP_CAPTURE"

        private var savedResultCode: Int = 0
        private var savedResultData: Intent? = null
        private var mediaProjection: MediaProjection? = null
        private var virtualDisplay: VirtualDisplay? = null
        private var imageReader: ImageReader? = null
        private var activeSurface: Surface? = null
        private var activeWidth: Int = 0
        private var activeHeight: Int = 0

        private val mainHandler = Handler(Looper.getMainLooper())
        private val listeners = CopyOnWriteArraySet<() -> Unit>()
        private var frameListener: ((Bitmap) -> Unit)? = null

        @Volatile
        private var lastCapturedPhoneWidth: Int = 1080

        @Volatile
        private var lastCapturedPhoneHeight: Int = 2400

        fun getPhoneRealDimensions(): Pair<Int, Int> = lastCapturedPhoneWidth to lastCapturedPhoneHeight

        // Araç (Alıcı / Receiver) durumu
        private val isReceiverRunning = AtomicBoolean(false)
        private val isPhoneConnectedToCar = AtomicBoolean(false)
        private var connectedPhoneAddress: String? = null
        private var receiverServerSocket: ServerSocket? = null
        private var receiverUdpSocket: DatagramSocket? = null
        private var activeStreamClientSocket: Socket? = null
        private var activeStreamOutput: DataOutputStream? = null
        private val remoteCmdExecutor = Executors.newSingleThreadExecutor()

        // Telefon (Verici / Sender) durumu
        private val isSenderRunning = AtomicBoolean(false)
        private val isSenderConnectedToCar = AtomicBoolean(false)
        private var targetCarIpOverride: String? = null
        private var connectedCarAddress: String? = null
        private val latestJpegFrame = AtomicReference<ByteArray?>(null)

        /**
         * Cihazın araç multimedya sistemi (Android Automotive OS / Renault OpenR Link)
         * olup olmadığını tespit eder.
         */
        fun isCarDevice(context: Context): Boolean {
            return try {
                val pm = context.packageManager
                if (pm.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) {
                    return true
                }
                val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
                if (uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_CAR) {
                    return true
                }
                val model = "${Build.MANUFACTURER} ${Build.MODEL} ${Build.PRODUCT}".lowercase()
                model.contains("automotive") || model.contains("openr") || model.contains("renault") || model.contains("ivi")
            } catch (_: Exception) {
                false
            }
        }

        fun hasPermission(): Boolean {
            return mediaProjection != null || (savedResultCode == Activity.RESULT_OK && savedResultData != null)
        }

        fun isPhoneStreamReceiving(): Boolean {
            return isPhoneConnectedToCar.get()
        }

        fun isPhoneSenderActive(): Boolean {
            return isSenderRunning.get()
        }

        fun isPhoneSenderConnected(): Boolean {
            return isSenderConnectedToCar.get()
        }

        fun getConnectedCarIp(): String? = connectedCarAddress

        fun getConnectedPhoneIp(): String? = connectedPhoneAddress

        fun setTargetCarIp(ip: String?) {
            val cleaned = ip?.trim()?.takeIf { it.isNotEmpty() }
            targetCarIpOverride = cleaned
        }

        fun setFrameListener(listener: ((Bitmap) -> Unit)?) {
            frameListener = listener
        }

        fun addStateListener(listener: () -> Unit) {
            listeners.add(listener)
        }

        fun removeStateListener(listener: () -> Unit) {
            listeners.remove(listener)
        }

        private fun notifyListeners() {
            mainHandler.post {
                for (listener in listeners) {
                    listener.invoke()
                }
            }
        }

        /**
         * Cihazın yerel Wi-Fi / Hotspot IPv4 adreslerini döndürür.
         */
        fun getLocalIpAddresses(): List<String> {
            val result = mutableListOf<String>()
            try {
                val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
                for (ni in interfaces) {
                    if (!ni.isUp || ni.isLoopback) continue
                    val addrs = Collections.list(ni.inetAddresses)
                    for (addr in addrs) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (!ip.startsWith("169.254.")) {
                                result.add(ip)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return result.distinct()
        }

        /**
         * ARAÇ TARAFI (ALICI):
         * Araç ekranında "📱 Ekran Yansıt" butonuna basıldığında çağrılır.
         * Aracın kendi ekranını paylaşmaz; telefondan gelecek ekran akışını dinler.
         */
        fun startCarReceiver() {
            if (isReceiverRunning.getAndSet(true)) {
                notifyListeners()
                return
            }

            // 1. UDP Otomatik Keşif Sunucusu (Telefonun aracı IP yazmadan bulması için)
            Thread {
                try {
                    val udpSocket = DatagramSocket(null).apply {
                        reuseAddress = true
                        broadcast = true
                        bind(InetSocketAddress(DISCOVERY_PORT))
                    }
                    receiverUdpSocket = udpSocket
                    val buf = ByteArray(256)
                    while (isReceiverRunning.get() && !udpSocket.isClosed) {
                        val packet = DatagramPacket(buf, buf.size)
                        udpSocket.receive(packet)
                        val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        if (msg.startsWith("SENSEYS_DISCOVER")) {
                            val replyBytes = "SENSEYS_CAR:$STREAM_PORT".toByteArray(Charsets.UTF_8)
                            val reply = DatagramPacket(
                                replyBytes,
                                replyBytes.size,
                                packet.address,
                                packet.port
                            )
                            udpSocket.send(reply)
                        }
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }

            // 2. Periyodik UDP Duyurusu (Hotspot / Wi-Fi ağında ben buradayım yayını)
            Thread {
                var broadcastSocket: DatagramSocket? = null
                try {
                    broadcastSocket = DatagramSocket().apply { broadcast = true }
                    val announceBytes = "SENSEYS_CAR:$STREAM_PORT".toByteArray(Charsets.UTF_8)
                    while (isReceiverRunning.get()) {
                        try {
                            val targets = mutableSetOf("255.255.255.255")
                            for (ip in getLocalIpAddresses()) {
                                val parts = ip.split(".")
                                if (parts.size == 4) {
                                    targets.add("${parts[0]}.${parts[1]}.${parts[2]}.255")
                                }
                            }
                            for (target in targets) {
                                val addr = InetAddress.getByName(target)
                                broadcastSocket.send(
                                    DatagramPacket(announceBytes, announceBytes.size, addr, DISCOVERY_PORT)
                                )
                            }
                        } catch (_: Exception) {
                        }
                        Thread.sleep(1200L)
                    }
                } catch (_: Exception) {
                } finally {
                    try { broadcastSocket?.close() } catch (_: Exception) {}
                }
            }.apply { isDaemon = true; start() }

            // 3. TCP Görüntü Akışı Sunucusu (Port 4545)
            Thread {
                try {
                    val server = ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(STREAM_PORT))
                    }
                    receiverServerSocket = server
                    while (isReceiverRunning.get() && !server.isClosed) {
                        val client = server.accept()
                        handleIncomingCarClient(client)
                    }
                } catch (_: Exception) {
                } finally {
                    isPhoneConnectedToCar.set(false)
                    notifyListeners()
                }
            }.apply { isDaemon = true; start() }

            notifyListeners()
        }

        private fun handleIncomingCarClient(client: Socket) {
            Thread {
                var isStreamClient = false
                try {
                    client.tcpNoDelay = true
                    client.soTimeout = 8000
                    val input = DataInputStream(BufferedInputStream(client.getInputStream(), 65536))
                    val output = DataOutputStream(BufferedOutputStream(client.getOutputStream()))

                    val magicBytes = ByteArray(8)
                    input.readFully(magicBytes)
                    val magic = String(magicBytes, Charsets.UTF_8)

                    if (magic == MAGIC_PING) {
                        // Telefonun alt ağ taraması (Ping kontrolü)
                        output.write(MAGIC_PONG.toByteArray(Charsets.UTF_8))
                        output.flush()
                        client.close()
                        return@Thread
                    }

                    if (magic != MAGIC_STREAM) {
                        client.close()
                        return@Thread
                    }

                    // Gerçek telefon ekran akışı başladı!
                    isStreamClient = true
                    try { activeStreamClientSocket?.close() } catch (_: Exception) {}
                    activeStreamClientSocket = client
                    activeStreamOutput = output
                    connectedPhoneAddress = client.inetAddress?.hostAddress
                    isPhoneConnectedToCar.set(true)
                    notifyListeners()

                    while (isReceiverRunning.get() && !client.isClosed) {
                        val packetTypeOrLen = input.readInt()
                        if (packetTypeOrLen == -1001) {
                            // Telefon gerçek ekran çözünürlüğü bildirimi
                            val pw = input.readInt()
                            val ph = input.readInt()
                            if (pw > 0 && ph > 0) {
                                lastCapturedPhoneWidth = pw
                                lastCapturedPhoneHeight = ph
                            }
                            continue
                        }
                        val length = packetTypeOrLen
                        if (length <= 0 || length > 5_000_000) break
                        val frameBytes = ByteArray(length)
                        input.readFully(frameBytes)

                        val bmp = BitmapFactory.decodeByteArray(frameBytes, 0, frameBytes.size)
                        if (bmp != null) {
                            mainHandler.post {
                                frameListener?.invoke(bmp)
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    try { client.close() } catch (_: Exception) {}
                    if (isStreamClient && activeStreamClientSocket == client) {
                        activeStreamClientSocket = null
                        activeStreamOutput = null
                        connectedPhoneAddress = null
                        isPhoneConnectedToCar.set(false)
                        notifyListeners()
                    }
                }
            }.apply { isDaemon = true; start() }
        }

        fun stopCarReceiver() {
            isReceiverRunning.set(false)
            isPhoneConnectedToCar.set(false)
            connectedPhoneAddress = null
            try { activeStreamClientSocket?.close() } catch (_: Exception) {}
            activeStreamClientSocket = null
            try { receiverServerSocket?.close() } catch (_: Exception) {}
            receiverServerSocket = null
            try { receiverUdpSocket?.close() } catch (_: Exception) {}
            receiverUdpSocket = null
            notifyListeners()
        }

        fun sendRemoteControlCommand(cmdLine: String) {
            val out = activeStreamOutput ?: return
            remoteCmdExecutor.execute {
                try {
                    synchronized(out) {
                        val bytes = (cmdLine.trim() + "\n").toByteArray(Charsets.UTF_8)
                        out.writeInt(bytes.size)
                        out.write(bytes)
                        out.flush()
                    }
                } catch (_: Exception) {
                }
            }
        }

        fun ensureCaptureStarted(context: Context) {
            val appCtx = context.applicationContext
            if (mediaProjection != null && virtualDisplay != null) {
                notifyListeners()
                return
            }
            if (hasPermission()) {
                val serviceIntent = Intent(appCtx, ScreenMirrorService::class.java).apply {
                    action = ACTION_START_CAPTURE
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(serviceIntent)
                } else {
                    appCtx.startService(serviceIntent)
                }
            }
        }

        fun isLocalMirrorReady(): Boolean {
            return mediaProjection != null
        }

        /**
         * TELEFON TARAFI (VERİCİ):
         * MainActivity'den alınan MediaProjection iznini kaydeder ve Foreground Service'i başlatır.
         */
        fun onPermissionGranted(context: Context, resultCode: Int, data: Intent) {
            savedResultCode = resultCode
            savedResultData = Intent(data)

            val serviceIntent = Intent(context.applicationContext, ScreenMirrorService::class.java).apply {
                action = ACTION_START_CAPTURE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.applicationContext.startForegroundService(serviceIntent)
            } else {
                context.applicationContext.startService(serviceIntent)
            }
        }

        fun stopPhoneSender(context: Context) {
            try {
                val appCtx = context.applicationContext
                if (mediaProjection != null || isSenderRunning.get()) {
                    appCtx.stopService(Intent(appCtx, ScreenMirrorService::class.java))
                }
            } catch (_: Throwable) {
            }
        }

        /**
         * Doğrudan Android Auto SurfaceView kullanıldığında çağrılır.
         */
        fun attachSurface(context: Context, surface: Surface, width: Int, height: Int) {
            if (!surface.isValid) return
            activeSurface = surface
            activeWidth = width
            activeHeight = height

            if (mediaProjection == null && hasPermission()) {
                val serviceIntent = Intent(context.applicationContext, ScreenMirrorService::class.java).apply {
                    action = ACTION_START_CAPTURE
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(serviceIntent)
                } else {
                    context.applicationContext.startService(serviceIntent)
                }
                return
            }

            startOrUpdateCapturePipeline(context.applicationContext)
        }

        fun detachSurface(surface: Surface? = null) {
            if (surface == null || activeSurface == surface) {
                activeSurface = null
            }
        }

        private fun startOrUpdateCapturePipeline(context: Context) {
            val projection = mediaProjection ?: return
            val metrics = getPhoneDisplayMetrics(context)

            // Gecikmesiz, akıcı yansıtma için optimal çözünürlük (uzun kenar ~960px)
            val rawW = metrics.widthPixels.coerceAtLeast(480)
            val rawH = metrics.heightPixels.coerceAtLeast(480)
            lastCapturedPhoneWidth = rawW
            lastCapturedPhoneHeight = rawH
            val maxDim = maxOf(rawW, rawH)
            val scale = if (maxDim > 960) 960f / maxDim.toFloat() else 1f
            val captureWidth = ((rawW * scale).toInt() / 2 * 2).coerceAtLeast(320)
            val captureHeight = ((rawH * scale).toInt() / 2 * 2).coerceAtLeast(320)
            val densityDpi = metrics.densityDpi.coerceAtLeast(160)

            try {
                virtualDisplay?.release()
            } catch (_: Exception) {
            }
            virtualDisplay = null

            try {
                imageReader?.close()
            } catch (_: Exception) {
            }
            imageReader = null

            val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
            imageReader = reader

            reader.setOnImageAvailableListener({ ir ->
                val image = try {
                    ir.acquireLatestImage()
                } catch (_: Exception) {
                    null
                } ?: return@setOnImageAvailableListener

                try {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * captureWidth

                    val paddedWidth = captureWidth + rowPadding / pixelStride
                    val tempBitmap = Bitmap.createBitmap(paddedWidth, captureHeight, Bitmap.Config.ARGB_8888)
                    tempBitmap.copyPixelsFromBuffer(buffer)

                    val finalBitmap = if (paddedWidth != captureWidth) {
                        Bitmap.createBitmap(tempBitmap, 0, 0, captureWidth, captureHeight).also {
                            tempBitmap.recycle()
                        }
                    } else {
                        tempBitmap
                    }

                    // 1) Kablosuz AAOS bağlıysa JPEG kareyi de hazırla
                    if (isSenderConnectedToCar.get()) {
                        val baos = ByteArrayOutputStream(40960)
                        finalBitmap.compress(Bitmap.CompressFormat.JPEG, 72, baos)
                        latestJpegFrame.set(baos.toByteArray())
                    }

                    // 2) Android Auto (aynı cihaz içindeki CarBrowserActivity) dinleyicisine doğrudan Bitmap ilet!
                    val localListener = frameListener
                    if (localListener != null && !isPhoneConnectedToCar.get()) {
                        localListener.invoke(finalBitmap)
                    } else {
                        finalBitmap.recycle()
                    }
                } catch (_: Exception) {
                } finally {
                    try { image.close() } catch (_: Exception) {}
                }
            }, mainHandler)

            try {
                virtualDisplay = projection.createVirtualDisplay(
                    VIRTUAL_DISPLAY_NAME,
                    captureWidth,
                    captureHeight,
                    densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    mainHandler
                )
            } catch (_: Exception) {
            }

            startPhoneSenderLoop(context)
        }

        private fun startPhoneSenderLoop(context: Context) {
            if (isSenderRunning.getAndSet(true)) return

            Thread {
                var lastWidth = 0
                var lastHeight = 0

                while (isSenderRunning.get() && mediaProjection != null) {
                    val carIp = targetCarIpOverride ?: discoverCarOnNetwork()
                    if (carIp == null) {
                        isSenderConnectedToCar.set(false)
                        connectedCarAddress = null
                        notifyListeners()
                        Thread.sleep(1000L)
                        continue
                    }

                    var socket: Socket? = null
                    try {
                        socket = Socket()
                        socket.tcpNoDelay = true
                        socket.soTimeout = 5000
                        socket.connect(InetSocketAddress(carIp, STREAM_PORT), 2500)

                        val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 65536))
                        val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 4096))
                        out.write(MAGIC_STREAM.toByteArray(Charsets.UTF_8))
                        out.flush()

                        // Araçtan gelen dokunma / tuş / uygulama başlatma komutlarını dinle
                        val activeSockRef = socket
                        Thread {
                            try {
                                while (isSenderRunning.get() && !activeSockRef.isClosed) {
                                    val cmdLen = inp.readInt()
                                    if (cmdLen <= 0 || cmdLen > 4096) break
                                    val cmdBytes = ByteArray(cmdLen)
                                    inp.readFully(cmdBytes)
                                    val cmdStr = String(cmdBytes, Charsets.UTF_8).trim()
                                    handleIncomingRemoteCommandFromCar(context, cmdStr)
                                }
                            } catch (_: Exception) {
                            }
                        }.apply { isDaemon = true; start() }

                        connectedCarAddress = carIp
                        isSenderConnectedToCar.set(true)
                        notifyListeners()

                        var lastSentFrame: ByteArray? = null
                        var lastSendTime = 0L
                        var lastReportedW = 0
                        var lastReportedH = 0

                        while (isSenderRunning.get() && mediaProjection != null && !socket.isClosed) {
                            // Telefon ekran yönü değiştiyse (Dikey <-> Yatay) yakalama boyutunu güncelle
                            val metrics = getPhoneDisplayMetrics(context)
                            if (lastWidth != 0 && (metrics.widthPixels != lastWidth || metrics.heightPixels != lastHeight)) {
                                lastWidth = metrics.widthPixels
                                lastHeight = metrics.heightPixels
                                mainHandler.post { startOrUpdateCapturePipeline(context) }
                            } else if (lastWidth == 0) {
                                lastWidth = metrics.widthPixels
                                lastHeight = metrics.heightPixels
                            }

                            if (lastWidth != lastReportedW || lastHeight != lastReportedH) {
                                lastReportedW = lastWidth
                                lastReportedH = lastHeight
                                out.writeInt(-1001)
                                out.writeInt(lastWidth)
                                out.writeInt(lastHeight)
                            }

                            val frame = latestJpegFrame.get()
                            val now = System.currentTimeMillis()
                            if (frame != null && (frame !== lastSentFrame || now - lastSendTime > 400L)) {
                                lastSentFrame = frame
                                lastSendTime = now
                                out.writeInt(frame.size)
                                out.write(frame)
                                out.flush()
                            }
                            Thread.sleep(38L) // ~25 FPS akıcı aktarım
                        }
                    } catch (_: Exception) {
                    } finally {
                        try { socket?.close() } catch (_: Exception) {}
                        isSenderConnectedToCar.set(false)
                        connectedCarAddress = null
                        notifyListeners()
                    }
                    Thread.sleep(800L)
                }

                isSenderRunning.set(false)
                isSenderConnectedToCar.set(false)
                notifyListeners()
            }.apply { isDaemon = true; start() }
        }

        /**
         * Aynı Wi-Fi / Hotspot ağındaki aracı önce UDP broadcast ile,
         * bulunamazsa tüm yerel alt ağı (Subnet) 4545 portundan paralel tarayarak otomatik bulur.
         */
        private fun discoverCarOnNetwork(): String? {
            // 1. Hızlı UDP Keşif
            var udp: DatagramSocket? = null
            try {
                udp = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 700
                }
                val reqBytes = "SENSEYS_DISCOVER".toByteArray(Charsets.UTF_8)
                val broadcastTargets = mutableSetOf("255.255.255.255")
                val localIps = getLocalIpAddresses()
                for (ip in localIps) {
                    val parts = ip.split(".")
                    if (parts.size == 4) {
                        broadcastTargets.add("${parts[0]}.${parts[1]}.${parts[2]}.255")
                    }
                }
                for (target in broadcastTargets) {
                    try {
                        udp.send(DatagramPacket(reqBytes, reqBytes.size, InetAddress.getByName(target), DISCOVERY_PORT))
                    } catch (_: Exception) {
                    }
                }

                val buf = ByteArray(128)
                val packet = DatagramPacket(buf, buf.size)
                udp.receive(packet)
                val resp = String(packet.data, 0, packet.length, Charsets.UTF_8)
                if (resp.startsWith("SENSEYS_CAR")) {
                    val foundIp = packet.address?.hostAddress
                    if (!foundIp.isNullOrBlank()) return foundIp
                }
            } catch (_: Exception) {
            } finally {
                try { udp?.close() } catch (_: Exception) {}
            }

            // 2. Hotspot / Alt Ağ Paralel TCP Port 4545 Taraması (UDP engellense bile 1.5 saniyede bulur)
            val localIps = getLocalIpAddresses()
            val candidateIps = mutableListOf<String>()
            for (myIp in localIps) {
                val parts = myIp.split(".")
                if (parts.size == 4) {
                    val prefix = "${parts[0]}.${parts[1]}.${parts[2]}."
                    val myHost = parts[3].toIntOrNull() ?: -1
                    // Önce Hotspot gateway (.1, .43.1 vb.) ve yakın IP'leri dene
                    for (host in 1..254) {
                        if (host != myHost) {
                            candidateIps.add("$prefix$host")
                        }
                    }
                }
            }

            if (candidateIps.isEmpty()) return null

            val foundCarIp = AtomicReference<String?>(null)
            val pool = Executors.newFixedThreadPool(32)
            try {
                val futures = candidateIps.map { ip ->
                    pool.submit {
                        if (foundCarIp.get() != null) return@submit
                        if (probeCarTcp(ip)) {
                            foundCarIp.compareAndSet(null, ip)
                        }
                    }
                }
                for (f in futures) {
                    if (foundCarIp.get() != null) break
                    try { f.get() } catch (_: Exception) {}
                }
            } catch (_: Exception) {
            } finally {
                pool.shutdownNow()
            }

            return foundCarIp.get()
        }

        private fun probeCarTcp(ip: String): Boolean {
            var s: Socket? = null
            return try {
                s = Socket()
                s.soTimeout = 300
                s.connect(InetSocketAddress(ip, STREAM_PORT), 280)
                val out = DataOutputStream(s.getOutputStream())
                val inp = DataInputStream(s.getInputStream())
                out.write(MAGIC_PING.toByteArray(Charsets.UTF_8))
                out.flush()
                val reply = ByteArray(8)
                inp.readFully(reply)
                String(reply, Charsets.UTF_8) == MAGIC_PONG
            } catch (_: Exception) {
                false
            } finally {
                try { s?.close() } catch (_: Exception) {}
            }
        }

        private fun handleIncomingRemoteCommandFromCar(context: Context, cmdLine: String) {
            val parts = cmdLine.split(' ').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return
            when (parts[0]) {
                "TAP" -> {
                    val x = parts.getOrNull(1)?.toIntOrNull() ?: return
                    val y = parts.getOrNull(2)?.toIntOrNull() ?: return
                    val dur = parts.getOrNull(3)?.toLongOrNull() ?: 55L
                    PhoneAppsManager.injectTap(context, x, y, dur)
                }
                "SWIPE" -> {
                    val x1 = parts.getOrNull(1)?.toIntOrNull() ?: return
                    val y1 = parts.getOrNull(2)?.toIntOrNull() ?: return
                    val x2 = parts.getOrNull(3)?.toIntOrNull() ?: return
                    val y2 = parts.getOrNull(4)?.toIntOrNull() ?: return
                    val dur = parts.getOrNull(5)?.toLongOrNull() ?: 220L
                    PhoneAppsManager.injectSwipe(context, x1, y1, x2, y2, dur)
                }
                "KEY" -> {
                    val action = parts.getOrNull(1) ?: return
                    PhoneAppsManager.injectGlobalAction(context, action)
                }
                "LAUNCH" -> {
                    val pkg = parts.getOrNull(1) ?: return
                    PhoneAppsManager.startPackageOnDefaultDisplay(context, pkg)
                }
            }
        }

        @Suppress("DEPRECATION")
        private fun getPhoneDisplayMetrics(context: Context): DisplayMetrics {
            val metrics = DisplayMetrics()
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm != null) {
                wm.defaultDisplay?.getRealMetrics(metrics)
            } else {
                metrics.setTo(context.resources.displayMetrics)
            }
            return metrics
        }
    }

    private val displayChangeListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != android.view.Display.DEFAULT_DISPLAY || mediaProjection == null) return
            val metrics = getPhoneDisplayMetrics(applicationContext)
            if (metrics.widthPixels != lastCapturedPhoneWidth || metrics.heightPixels != lastCapturedPhoneHeight) {
                mainHandler.post {
                    if (mediaProjection != null) {
                        startOrUpdateCapturePipeline(applicationContext)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        try {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.registerDisplayListener(displayChangeListener, mainHandler)
        } catch (_: Exception) {
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_CAPTURE -> {
                stopProjectionInternal()
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                    } else {
                        @Suppress("DEPRECATION")
                        stopForeground(true)
                    }
                } catch (_: Throwable) {
                }
                stopSelf()
                notifyListeners()
                return START_NOT_STICKY
            }
            else -> {
                if (!hasPermission()) {
                    stopProjectionInternal()
                    stopSelf()
                    notifyListeners()
                    return START_NOT_STICKY
                }
                try {
                    startMirrorForegroundNotification()
                    initMediaProjectionIfNeeded()
                    if (mediaProjection == null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                        } else {
                            @Suppress("DEPRECATION")
                            stopForeground(true)
                        }
                        stopSelf()
                        notifyListeners()
                        return START_NOT_STICKY
                    }
                    startOrUpdateCapturePipeline(applicationContext)
                    notifyListeners()
                } catch (_: Throwable) {
                    stopProjectionInternal()
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                        } else {
                            @Suppress("DEPRECATION")
                            stopForeground(true)
                        }
                    } catch (_: Throwable) {
                    }
                    stopSelf()
                    notifyListeners()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startMirrorForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Ekran Yansıtma Servisi",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }

        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Sensey's Auto Browser")
                .setContentText("Telefon ekranı araç ekranına yansıtılıyor")
                .setSmallIcon(R.mipmap.ic_launcher)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Sensey's Auto Browser")
                .setContentText("Telefon ekranı araç ekranına yansıtılıyor")
                .setSmallIcon(R.mipmap.ic_launcher)
                .setOngoing(true)
                .build()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun initMediaProjectionIfNeeded() {
        if (mediaProjection != null) return
        val data = savedResultData ?: return
        if (savedResultCode != Activity.RESULT_OK) return

        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager ?: return
        try {
            val projection = mpManager.getMediaProjection(savedResultCode, Intent(data))
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopProjectionInternal()
                    notifyListeners()
                }
            }, mainHandler)
            mediaProjection = projection
        } catch (_: Exception) {
        }
    }

    private fun stopProjectionInternal() {
        isSenderRunning.set(false)
        isSenderConnectedToCar.set(false)
        connectedCarAddress = null
        latestJpegFrame.set(null)

        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null

        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null
        savedResultData = null
        savedResultCode = 0
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopProjectionInternal()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {
        }
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        try {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.unregisterDisplayListener(displayChangeListener)
        } catch (_: Exception) {
        }
        PhoneAppsManager.onMirrorViewClosed(applicationContext)
        stopProjectionInternal()
        super.onDestroy()
    }
}
