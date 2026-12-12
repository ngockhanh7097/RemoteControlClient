package com.shop.remotecontrol

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.database.*
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.*
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class RemoteControlService : Service() {

    companion object {
        var isRunning = false
        const val CHANNEL_ID = "RemoteControlChannel"
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"

        private const val CF_TURN_TOKEN_ID = "6e9d5b5cb508a8d99b5f74705f3ae87d"
        private const val CF_TURN_API_TOKEN = "c59dd979a4d692bda6f78e85c77037275922a1abcff19f428948050abc2303b6"
    }

    class IceConfigResult(
        val rtcServers: ArrayList<PeerConnection.IceServer>,
        val webServersJson: String
    )

    private var dbRef: DatabaseReference? = null
    private var connectedRef: DatabaseReference? = null
    private var connectionListener: ValueEventListener? = null
    private var commandListener: ChildEventListener? = null
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var lastTurnFetchTime: Long = 0L

    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var videoCapturer: VideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var eglBase: EglBase? = null

    private val pendingRemoteCandidates = ArrayList<IceCandidate>()
    private var isRemoteDescSet = false
    private var sharedIceResult: IceConfigResult? = null

    private var resultCode: Int = Activity.RESULT_CANCELED
    private var resultData: Intent? = null
    private var deviceId: String = ""
    private var deviceName: String = ""
    private var secretToken: String = ""

    // Nhịp giữ kết nối và làm mới trạng thái mỗi 5 phút
    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            if (isRunning) {
                try {
                    FirebaseDatabase.getInstance("https://app-shop-weplay-default-rtdb.asia-southeast1.firebasedatabase.app").goOnline()
                    dbRef?.child("last_seen")?.setValue(ServerValue.TIMESTAMP)
                    dbRef?.child("online")?.setValue(true)
                } catch (_: Exception) {}
                mainHandler.postDelayed(this, 5 * 60 * 1000L)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        initWebRTC()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_START && !isRunning) {
            resultCode = intent.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED)
            resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra("DATA", Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra("DATA")
            }
            deviceId = intent.getStringExtra("DEVICE_ID") ?: "Android_Device"
            deviceName = intent.getStringExtra("DEVICE_NAME") ?: deviceId
            secretToken = intent.getStringExtra("TOKEN") ?: ""

            // Tự động bật hộp thoại xin quyền Shizuku nếu chạy trên Android 6 (API < 24)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                ShizukuShellHelper.requestPermissionIfNeeded()
            }

            acquireCpuWakeLock()
            startForeground(101, buildNotification("Sẵn sàng ($deviceName)"))
            isRunning = true
            connectFirebase()
            mainHandler.postDelayed(heartbeatRunnable, 5 * 60 * 1000L)
        }

        return START_STICKY
    }

    private fun acquireCpuWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RemoteControl:CpuKeepAlive")
            cpuWakeLock?.setReferenceCounted(false)
            cpuWakeLock?.acquire()
        } catch (_: Exception) {}
    }

    private fun releaseCpuWakeLock() {
        try {
            if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release()
        } catch (_: Exception) {}
    }

    private fun updateNotification(msg: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(101, buildNotification(msg))
    }

    private fun getProportionalCaptureSize(): IntArray {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        var realW = 1080
        var realH = 2400
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            realW = bounds.width()
            realH = bounds.height()
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            realW = metrics.widthPixels
            realH = metrics.heightPixels
        }

        val targetW = 540
        val rawTargetH = (targetW.toFloat() * realH / realW).toInt()
        val targetH = if (rawTargetH % 2 == 0) rawTargetH else rawTargetH + 1
        return intArrayOf(targetW, targetH)
    }

    private fun fetchCloudflareIceServers(): IceConfigResult {
        val rtcIceServers = ArrayList<PeerConnection.IceServer>()
        rtcIceServers.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())

        val webIceArray = JSONArray()

        try {
            val url = URL("https://rtc.live.cloudflare.com/v1/turn/keys/$CF_TURN_TOKEN_ID/credentials/generate-ice-servers")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Authorization", "Bearer $CF_TURN_API_TOKEN")
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 6000
                readTimeout = 6000
                doOutput = true
            }

            OutputStreamWriter(conn.outputStream).use { writer ->
                writer.write("""{"ttl": 86400}""")
                writer.flush()
            }

            if (conn.responseCode in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val iceArray = json.optJSONArray("iceServers") ?: JSONArray()

                for (i in 0 until iceArray.length()) {
                    val item = iceArray.getJSONObject(i)
                    val username = item.optString("username", "")
                    val credential = item.optString("credential", "")
                    val urlsField = item.opt("urls")

                    if (urlsField is JSONArray) {
                        for (j in 0 until urlsField.length()) {
                            val singleUrl = urlsField.getString(j)
                            if (!singleUrl.startsWith("turns:")) {
                                val builder = PeerConnection.IceServer.builder(singleUrl)
                                if (username.isNotEmpty()) builder.setUsername(username)
                                if (credential.isNotEmpty()) builder.setPassword(credential)
                                rtcIceServers.add(builder.createIceServer())
                            }
                        }
                    } else if (urlsField is String) {
                        if (!urlsField.startsWith("turns:")) {
                            val builder = PeerConnection.IceServer.builder(urlsField)
                            if (username.isNotEmpty()) builder.setUsername(username)
                            if (credential.isNotEmpty()) builder.setPassword(credential)
                            rtcIceServers.add(builder.createIceServer())
                        }
                    }
                    webIceArray.put(item)
                }
                lastTurnFetchTime = System.currentTimeMillis()
            }
            conn.disconnect()
        } catch (_: Exception) {}

        val res = IceConfigResult(rtcIceServers, webIceArray.toString())
        sharedIceResult = res
        return res
    }

    private fun refreshTurnIfNeeded(force: Boolean = false) {
        val expired = (System.currentTimeMillis() - lastTurnFetchTime) > 12 * 60 * 60 * 1000L
        if (force || sharedIceResult == null || expired) {
            networkExecutor.execute {
                val iceResult = fetchCloudflareIceServers()
                dbRef?.child("shared_ice_json")?.setValue(iceResult.webServersJson)
            }
        }
    }

    private fun connectFirebase() {
        if (FirebaseApp.getApps(this).isEmpty()) {
            val options = FirebaseOptions.Builder()
                .setApiKey("AIzaSyDJb55QFkChNZSyLu6r9L1v55tcYExpAA4")
                .setApplicationId("1:121734500242:android:9100c6e8416f3aba303b4b")
                .setDatabaseUrl("https://app-shop-weplay-default-rtdb.asia-southeast1.firebasedatabase.app")
                .setProjectId("app-shop-weplay")
                .build()
            FirebaseApp.initializeApp(this, options)
        }

        val database = FirebaseDatabase.getInstance("https://app-shop-weplay-default-rtdb.asia-southeast1.firebasedatabase.app")
        dbRef = database.getReference("remote_control/$secretToken/devices/$deviceId")
        connectedRef = database.getReference(".info/connected")

        // Tự động phục hồi trạng thái Online ngay khi rớt mạng/ngủ sâu và kết nối lại
        connectionListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val connected = snapshot.getValue(Boolean::class.java) ?: false
                if (connected && isRunning) {
                    dbRef?.child("name")?.setValue(deviceName)
                    dbRef?.child("online")?.onDisconnect()?.setValue(false)
                    dbRef?.child("online")?.setValue(true)
                    refreshTurnIfNeeded(false)
                    updateNotification("Đang hoạt động ($deviceName)")
                } else if (isRunning) {
                    updateNotification("Đang nối lại mạng ($deviceName)...")
                }
            }
            override fun onCancelled(error: DatabaseError) {}
        }
        connectedRef?.addValueEventListener(connectionListener!!)

        commandListener = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) {
                val type = snapshot.child("type").getValue(String::class.java) ?: ""
                when (type) {
                    "refresh_turn" -> refreshTurnIfNeeded(true)
                    "webrtc_offer" -> {
                        val sdpStr = snapshot.child("sdp").child("sdp").getValue(String::class.java)
                        if (sdpStr != null) startScreenStreaming(sdpStr)
                    }
                    "ice_candidate" -> {
                        val candMap = snapshot.child("candidate")
                        val sdpMid = candMap.child("sdpMid").getValue(String::class.java)
                        val sdpMLineIndex = candMap.child("sdpMLineIndex").getValue(Int::class.java) ?: 0
                        val candidate = candMap.child("candidate").getValue(String::class.java)
                        if (sdpMid != null && candidate != null) {
                            val iceCand = IceCandidate(sdpMid, sdpMLineIndex, candidate)
                            mainHandler.post {
                                if (isRemoteDescSet && peerConnection != null) {
                                    peerConnection?.addIceCandidate(iceCand)
                                } else {
                                    pendingRemoteCandidates.add(iceCand)
                                }
                            }
                        }
                    }
                    "stop_stream" -> stopScreenStreaming()
                    "command" -> handleActionCommand(snapshot)
                }
                snapshot.ref.removeValue()
            }

            override fun onChildChanged(s: DataSnapshot, p: String?) {}
            override fun onChildRemoved(s: DataSnapshot) {}
            override fun onChildMoved(s: DataSnapshot, p: String?) {}
            override fun onCancelled(e: DatabaseError) {}
        }

        dbRef?.child("to_phone")?.addChildEventListener(commandListener!!)
    }

    private fun handleActionCommand(snapshot: DataSnapshot) {
        val action = snapshot.child("action").getValue(String::class.java) ?: return
        val accService = RemoteAccessibilityService.instance
        val isAndroid6 = Build.VERSION.SDK_INT < Build.VERSION_CODES.N

        var ok = false
        when (action) {
            "WAKE_UP" -> {
                if (isAndroid6) ok = ShizukuShellHelper.wakeUpScreen()
                wakeUpScreen()
            }
            "LOCK_SCREEN" -> {
                if (isAndroid6) ok = ShizukuShellHelper.lockScreen()
                else accService?.lockDeviceScreen()
            }
            "BACK" -> {
                if (isAndroid6) ok = ShizukuShellHelper.pressBack()
                else accService?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            }
            "HOME" -> {
                if (isAndroid6) ok = ShizukuShellHelper.pressHome()
                else accService?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
            }
            "RECENTS" -> {
                if (isAndroid6) ok = ShizukuShellHelper.pressRecents()
                else accService?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)
            }
            "TAP" -> {
                val x = snapshot.child("x").getValue(Double::class.java)?.toFloat() ?: 0.5f
                val y = snapshot.child("y").getValue(Double::class.java)?.toFloat() ?: 0.5f
                val dur = snapshot.child("duration").getValue(Long::class.java) ?: 60L
                if (isAndroid6) ok = ShizukuShellHelper.performTap(this, x, y)
                else accService?.performTap(x, y, dur)
            }
            "SWIPE" -> {
                val x1 = snapshot.child("startX").getValue(Double::class.java)?.toFloat() ?: 0.5f
                val y1 = snapshot.child("startY").getValue(Double::class.java)?.toFloat() ?: 0.8f
                val x2 = snapshot.child("endX").getValue(Double::class.java)?.toFloat() ?: 0.5f
                val y2 = snapshot.child("endY").getValue(Double::class.java)?.toFloat() ?: 0.2f
                val dur = snapshot.child("duration").getValue(Long::class.java) ?: 250L
                if (isAndroid6) ok = ShizukuShellHelper.performSwipe(this, x1, y1, x2, y2, dur)
                else accService?.performSwipe(x1, y1, x2, y2, dur)
            }
            "INPUT_TEXT" -> {
                val text = snapshot.child("text").getValue(String::class.java) ?: ""
                if (isAndroid6) {
                    ok = ShizukuShellHelper.inputText(text)
                } else {
                    accService?.inputText(text)
                }
            }
        }

        if (isAndroid6) {
            updateNotification("[$action] ${ShizukuShellHelper.lastError}")
        }
    }

    @Suppress("DEPRECATION")
    private fun wakeUpScreen() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "RemoteControl:WakeUpTag"
        )
        wakeLock.acquire(5000L)
    }

    private fun initWebRTC() {
        eglBase = EglBase.create()
        val initOptions = PeerConnectionFactory.InitializationOptions.builder(this)
            .setEnableInternalTracer(false)
            .createInitializationOptions()
        PeerConnectionFactory.initialize(initOptions)

        val encoderFactory = DefaultVideoEncoderFactory(eglBase!!.eglBaseContext, true, false)
        val decoderFactory = DefaultVideoDecoderFactory(eglBase!!.eglBaseContext)
        peerConnectionFactory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
    }

    private fun startScreenStreaming(offerSdp: String) {
        stopScreenStreaming()
        isRemoteDescSet = false
        pendingRemoteCandidates.clear()

        if (resultData == null) {
            updateNotification("Lỗi: Mất quyền quay màn hình!")
            return
        }

        updateNotification("Đang kết nối hình ảnh...")

        networkExecutor.execute {
            val expired = (System.currentTimeMillis() - lastTurnFetchTime) > 12 * 60 * 60 * 1000L
            val iceResult = if (sharedIceResult == null || expired) fetchCloudflareIceServers() else sharedIceResult!!

            mainHandler.post {
                try {
                    val rtcConfig = PeerConnection.RTCConfiguration(iceResult.rtcServers).apply {
                        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                        tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
                        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                    }

                    peerConnection = peerConnectionFactory?.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
                        override fun onIceCandidate(candidate: IceCandidate?) {
                            if (candidate != null && !candidate.sdp.contains(" 2400:") && !candidate.sdp.contains(" 2606:") && !candidate.sdp.contains(" 2001:")) {
                                val map = mapOf(
                                    "type" to "ice_candidate",
                                    "candidate" to mapOf(
                                        "sdpMid" to candidate.sdpMid,
                                        "sdpMLineIndex" to candidate.sdpMLineIndex,
                                        "candidate" to candidate.sdp
                                    )
                                )
                                dbRef?.child("to_web")?.push()?.setValue(map)
                            }
                        }
                        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                            updateNotification("WebRTC: ${state?.name}")
                        }
                        override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
                        override fun onIceConnectionReceivingChange(p0: Boolean) {}
                        override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
                        override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
                        override fun onAddStream(p0: MediaStream?) {}
                        override fun onRemoveStream(p0: MediaStream?) {}
                        override fun onDataChannel(p0: DataChannel?) {}
                        override fun onRenegotiationNeeded() {}
                    })

                    val clonedData = Intent(resultData)
                    videoCapturer = ScreenCapturerAndroid(clonedData, object : MediaProjection.Callback() {
                        override fun onStop() {
                            stopScreenStreaming()
                        }
                    })

                    val capSize = getProportionalCaptureSize()
                    surfaceTextureHelper = SurfaceTextureHelper.create("CaptureThread", eglBase!!.eglBaseContext)
                    videoSource = peerConnectionFactory?.createVideoSource(videoCapturer!!.isScreencast)
                    videoCapturer?.initialize(surfaceTextureHelper, this@RemoteControlService, videoSource!!.capturerObserver)
                    videoCapturer?.startCapture(capSize[0], capSize[1], 15)

                    val videoTrack = peerConnectionFactory?.createVideoTrack("SCREEN_TRACK", videoSource)
                    videoTrack?.setEnabled(true)
                    peerConnection?.addTrack(videoTrack, listOf("SCREEN_STREAM"))

                    val remoteDesc = SessionDescription(SessionDescription.Type.OFFER, offerSdp)
                    peerConnection?.setRemoteDescription(object : SimpleSdpObserver() {
                        override fun onSetSuccess() {
                            mainHandler.post {
                                isRemoteDescSet = true
                                for (cand in pendingRemoteCandidates) {
                                    peerConnection?.addIceCandidate(cand)
                                }
                                pendingRemoteCandidates.clear()

                                peerConnection?.createAnswer(object : SimpleSdpObserver() {
                                    override fun onCreateSuccess(answerSdp: SessionDescription?) {
                                        if (answerSdp != null) {
                                            peerConnection?.setLocalDescription(SimpleSdpObserver(), answerSdp)
                                            val payload = mapOf(
                                                "type" to "webrtc_answer",
                                                "sdp" to mapOf("type" to "answer", "sdp" to answerSdp.description)
                                            )
                                            dbRef?.child("to_web")?.push()?.setValue(payload)
                                        }
                                    }
                                }, MediaConstraints())
                            }
                        }
                    }, remoteDesc)

                } catch (e: Exception) {
                    updateNotification("Lỗi Video: ${e.message}")
                }
            }
        }
    }

    private fun stopScreenStreaming() {
        isRemoteDescSet = false
        pendingRemoteCandidates.clear()
        try {
            videoCapturer?.stopCapture()
            videoCapturer?.dispose()
            videoSource?.dispose()
            surfaceTextureHelper?.dispose()
            peerConnection?.close()
        } catch (_: Exception) {}
        videoCapturer = null
        peerConnection = null
    }

    private fun stopEverything() {
        isRunning = false
        mainHandler.removeCallbacks(heartbeatRunnable)
        stopScreenStreaming()
        connectionListener?.let { connectedRef?.removeEventListener(it) }
        commandListener?.let { dbRef?.child("to_phone")?.removeEventListener(it) }
        dbRef?.child("online")?.setValue(false)
        releaseCpuWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isRunning) stopEverything()
        networkExecutor.shutdownNow()
        eglBase?.release()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Remote Control Service", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, RemoteControlService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Điều khiển từ xa ($deviceName)")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Tắt ngay", stopPending)
            .build()
    }

    open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(p0: String?) {}
        override fun onSetFailure(p0: String?) {}
    }
}
