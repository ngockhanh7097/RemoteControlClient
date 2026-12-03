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
        val webServersJson: String,
        val statusMsg: String
    )

    private var dbRef: DatabaseReference? = null
    private var commandListener: ChildEventListener? = null
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var videoCapturer: VideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var eglBase: EglBase? = null
    private var cachedIceResult: IceConfigResult? = null

    private var resultCode: Int = Activity.RESULT_CANCELED
    private var resultData: Intent? = null
    private var deviceId: String = ""
    private var deviceName: String = ""
    private var secretToken: String = ""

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

            startForeground(101, buildNotification("Sẵn sàng ($deviceName)"))
            isRunning = true
            connectFirebase()
        }

        return START_STICKY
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
        val stunObj = JSONObject()
        stunObj.put("urls", "stun:stun.l.google.com:19302")
        webIceArray.put(stunObj)

        var statusMsg = "Chưa lấy được TURN"
        var turnCount = 0

        try {
            val url = URL("https://rtc.live.cloudflare.com/v1/turn/keys/$CF_TURN_TOKEN_ID/credentials/generate-ice-servers")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Authorization", "Bearer $CF_TURN_API_TOKEN")
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
            }

            OutputStreamWriter(conn.outputStream).use { writer ->
                writer.write("""{"ttl": 86400}""")
                writer.flush()
            }

            val code = conn.responseCode
            if (code in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)
                val iceArray = json.optJSONArray("iceServers") ?: JSONArray()

                for (i in 0 until iceArray.length()) {
                    val item = iceArray.getJSONObject(i)
                    val username = item.optString("username", "")
                    val credential = item.optString("credential", "")
                    val urlsField = item.opt("urls")

                    val cleanWebUrls = JSONArray()

                    if (urlsField is JSONArray) {
                        for (j in 0 until urlsField.length()) {
                            val singleUrl = urlsField.getString(j)
                            // Bỏ qua turns:5349 để tránh lỗi TLS trên Android WebRTC SDK cũ
                            if (!singleUrl.startsWith("turns:")) {
                                val builder = PeerConnection.IceServer.builder(singleUrl)
                                if (username.isNotEmpty()) builder.setUsername(username)
                                if (credential.isNotEmpty()) builder.setPassword(credential)
                                rtcIceServers.add(builder.createIceServer())
                                cleanWebUrls.put(singleUrl)
                                if (singleUrl.startsWith("turn:")) turnCount++
                            }
                        }
                    } else if (urlsField is String) {
                        if (!urlsField.startsWith("turns:")) {
                            val builder = PeerConnection.IceServer.builder(urlsField)
                            if (username.isNotEmpty()) builder.setUsername(username)
                            if (credential.isNotEmpty()) builder.setPassword(credential)
                            rtcIceServers.add(builder.createIceServer())
                            cleanWebUrls.put(urlsField)
                            if (urlsField.startsWith("turn:")) turnCount++
                        }
                    }

                    if (cleanWebUrls.length() > 0) {
                        val webObj = JSONObject()
                        webObj.put("urls", cleanWebUrls)
                        if (username.isNotEmpty()) webObj.put("username", username)
                        if (credential.isNotEmpty()) webObj.put("credential", credential)
                        webIceArray.put(webObj)
                    }
                }
                statusMsg = "OK ($turnCount TURN)"
            } else {
                val errBody = try { conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "" } catch (_: Exception) { "" }
                statusMsg = "Lỗi CF HTTP $code: $errBody"
            }
            conn.disconnect()
        } catch (e: Exception) {
            statusMsg = "Lỗi mạng CF: ${e.message}"
        }

        val result = IceConfigResult(rtcIceServers, webIceArray.toString(), statusMsg)
        cachedIceResult = result
        return result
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

        dbRef?.child("name")?.setValue(deviceName)
        dbRef?.child("online")?.setValue(true)
        dbRef?.child("online")?.onDisconnect()?.setValue(false)

        commandListener = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) {
                val type = snapshot.child("type").getValue(String::class.java) ?: ""
                when (type) {
                    "request_turn" -> {
                        updateNotification("1/4 Đang xin khóa Cloudflare...")
                        networkExecutor.execute {
                            val iceResult = fetchCloudflareIceServers()
                            val payload = mapOf(
                                "type" to "turn_ready",
                                "iceServersJson" to iceResult.webServersJson,
                                "turnStatus" to iceResult.statusMsg
                            )
                            dbRef?.child("to_web")?.push()?.setValue(payload)
                            updateNotification("2/4 ${iceResult.statusMsg}")
                        }
                    }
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
                            peerConnection?.addIceCandidate(IceCandidate(sdpMid, sdpMLineIndex, candidate))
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

        when (action) {
            "WAKE_UP" -> wakeUpScreen()
            "LOCK_SCREEN" -> accService?.lockDeviceScreen()
            "BACK" -> accService?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            "HOME" -> accService?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
            "RECENTS" -> accService?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)
            "TAP" -> {
                val x = snapshot.child("x").getValue(Double::class.java)?.toFloat() ?: 0.5f
                val y = snapshot.child("y").getValue(Double::class.java)?.toFloat() ?: 0.5f
                val dur = snapshot.child("duration").getValue(Long::class.java) ?: 60L
                accService?.performTap(x, y, dur)
            }
            "SWIPE" -> {
                val x1 = snapshot.child("startX").getValue(Double::class.java)?.toFloat() ?: 0.5f
                val y1 = snapshot.child("startY").getValue(Double::class.java)?.toFloat() ?: 0.8f
                val x2 = snapshot.child("endX").getValue(Double::class.java)?.toFloat() ?: 0.5f
                val y2 = snapshot.child("endY").getValue(Double::class.java)?.toFloat() ?: 0.2f
                val dur = snapshot.child("duration").getValue(Long::class.java) ?: 250L
                accService?.performSwipe(x1, y1, x2, y2, dur)
            }
            "INPUT_TEXT" -> {
                val text = snapshot.child("text").getValue(String::class.java) ?: ""
                accService?.inputText(text)
            }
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
        if (resultData == null) {
            updateNotification("Lỗi: Mất quyền quay màn hình!")
            return
        }

        networkExecutor.execute {
            val iceResult = cachedIceResult ?: fetchCloudflareIceServers()

            mainHandler.post {
                try {
                    updateNotification("3/4 Mở luồng (${iceResult.statusMsg})...")

                    val rtcConfig = PeerConnection.RTCConfiguration(iceResult.rtcServers).apply {
                        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                        tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
                        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                    }

                    peerConnection = peerConnectionFactory?.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
                        override fun onIceCandidate(candidate: IceCandidate?) {
                            if (candidate != null) {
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
                            updateNotification("4/4 WebRTC: ${state?.name} (${iceResult.statusMsg})")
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
                    }, remoteDesc)

                } catch (e: Exception) {
                    updateNotification("Lỗi Video: ${e.message}")
                }
            }
        }
    }

    private fun stopScreenStreaming() {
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
        stopScreenStreaming()
        commandListener?.let { dbRef?.child("to_phone")?.removeEventListener(it) }
        dbRef?.child("online")?.setValue(false)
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
