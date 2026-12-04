package com.example.screentranslator

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.RectF
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class TranslatorService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "stop"
        private const val CHANNEL_ID = "translator"
        private const val NOTIF_ID = 1

        /** 화면이 '바뀌었다'고 볼 평균 밝기 차이(0~255) */
        private const val CHANGE_THRESHOLD = 6f

        @Volatile var running = false
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var wm: WindowManager
    private var capturer: ScreenCapturer? = null
    private var screenW = 0
    private var screenH = 0

    private var button: FloatingButton? = null
    private var buttonParams: WindowManager.LayoutParams? = null
    private var mangaView: MangaOverlayView? = null
    private var novelView: NovelPanelView? = null
    private val novelPanelHeight get() = (screenH * 0.5f).toInt()

    private var busy = false
    private var showing = false
    private var autoJob: Job? = null
    private var baseline: FrameSignature? = null
    private var previousTranslation: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (capturer != null) return START_NOT_STICKY

        startForegroundCompat()

        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        if (code != Activity.RESULT_OK || data == null) { stopSelf(); return START_NOT_STICKY }

        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val bounds = if (Build.VERSION.SDK_INT >= 30) wm.maximumWindowMetrics.bounds
        else android.graphics.Rect().also {
            val m = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            it.set(0, 0, m.widthPixels, m.heightPixels)
        }
        screenW = bounds.width(); screenH = bounds.height()

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(code, data)
        if (projection == null) { stopSelf(); return START_NOT_STICKY }
        capturer = ScreenCapturer(projection, screenW, screenH, resources.displayMetrics.densityDpi) {
            scope.launch { stopSelf() }
        }
        running = true
        showFloatingButton()
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "화면 번역", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(
            this, 0, Intent(this, TranslatorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("화면 번역기 실행 중")
            .setContentText("떠 있는 버튼을 눌러 번역하세요")
            .setContentIntent(open)
            .addAction(0, "중지", stop)
            .setOngoing(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        ServiceCompat.startForeground(this, NOTIF_ID, n, type)
    }

    // ---------- 떠 있는 버튼 ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingButton() {
        val size = (52 * resources.displayMetrics.density).toInt()
        val btn = FloatingButton(this)
        val lp = overlayParams(size, size, touchable = true).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenW - size - 16
            y = screenH / 2
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var moved = false; var longFired = false
        val longPress = Runnable { longFired = true; toggleAuto() }

        btn.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y
                    moved = false; longFired = false
                    v.postDelayed(longPress, 600)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) { moved = true; v.removeCallbacks(longPress) }
                    if (moved) {
                        lp.x = startX + dx.toInt(); lp.y = startY + dy.toInt()
                        wm.updateViewLayout(v, lp)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPress)
                    if (e.actionMasked == MotionEvent.ACTION_UP && !moved && !longFired) onButtonClick()
                }
            }
            true
        }
        wm.addView(btn, lp)
        button = btn; buttonParams = lp
    }

    private fun onButtonClick() {
        if (busy) return
        if (showing && button?.auto == false) hideResults()
        else scope.launch { translateNow() }
    }

    private fun toggleAuto() {
        val btn = button ?: return
        btn.auto = !btn.auto
        autoJob?.cancel()
        if (btn.auto) {
            toast("자동 모드 켜짐: 페이지가 바뀌면 번역해요")
            baseline = null
            autoJob = scope.launch { autoLoop() }
        } else {
            toast("자동 모드 꺼짐")
        }
    }

    // ---------- 번역 ----------

    private suspend fun autoLoop() {
        while (scope.isActive) {
            if (!busy) {
                val sig = currentSignature()
                val base = baseline
                if (sig != null && (base == null || sig.diff(base) > CHANGE_THRESHOLD)) {
                    // 스크롤/페이지 넘김이 멈출 때까지 기다림
                    delay(700)
                    val sig2 = currentSignature()
                    if (sig2 != null && sig2.diff(sig) <= CHANGE_THRESHOLD) translateNow()
                    continue
                }
            }
            delay(1000)
        }
    }

    private suspend fun currentSignature(): FrameSignature? = withContext(Dispatchers.Default) {
        val bmp = capturer?.latestBitmap() ?: return@withContext null
        val exclude = if (Prefs.mode(this@TranslatorService) == Prefs.MODE_NOVEL) novelPanelHeight else 0
        FrameSignature.of(bmp, exclude)
    }

    private suspend fun translateNow() {
        if (busy) return
        val cap = capturer ?: return
        val key = Prefs.apiKey(this)
        if (key.isBlank()) { toast("앱에서 API 키를 먼저 입력하세요"); return }
        val mode = Prefs.mode(this)
        val lang = Prefs.targetLang(this)
        val client = ClaudeClient(key, Prefs.model(this))

        busy = true
        button?.state = FloatingButton.State.WORKING
        try {
            // 내 오버레이가 캡처에 찍히지 않도록 잠시 숨김
            hideResults(updateBaseline = false)
            button?.visibility = View.INVISIBLE
            delay(300)
            val bmp = withContext(Dispatchers.Default) { cap.latestBitmap() }
            button?.visibility = View.VISIBLE
            if (bmp == null) { toast("화면을 캡처하지 못했어요"); return }

            val (jpeg, sentW, sentH) = withContext(Dispatchers.Default) { ScreenCapturer.encode(bmp) }

            if (mode == Prefs.MODE_NOVEL) {
                val text = withContext(Dispatchers.IO) { client.translateNovel(jpeg, lang, previousTranslation) }
                if (text.isNotBlank()) { showNovel(text); previousTranslation = text }
            } else {
                val bubbles = withContext(Dispatchers.IO) {
                    client.translateManga(jpeg, sentW, sentH, lang, previousTranslation)
                }
                val sx = screenW.toFloat() / sentW
                val sy = screenH.toFloat() / sentH
                val mapped = bubbles.map {
                    Bubble(RectF(it.box.left * sx, it.box.top * sy, it.box.right * sx, it.box.bottom * sy), it.text)
                }
                if (mapped.isEmpty()) {
                    if (button?.auto != true) toast("번역할 글자가 없어요")
                } else {
                    showManga(mapped)
                    previousTranslation = mapped.joinToString("\n") { it.text }
                }
            }
        } catch (e: Exception) {
            toast(e.message ?: "번역 실패")
        } finally {
            button?.visibility = View.VISIBLE
            button?.state = FloatingButton.State.IDLE
            busy = false
        }
        // 번역 결과가 떠 있는 현재 화면을 '기준 화면'으로 저장 → 바뀔 때만 다시 번역
        delay(400)
        baseline = currentSignature()
    }

    private fun showManga(bubbles: List<Bubble>) {
        val v = mangaView ?: MangaOverlayView(this).also { view ->
            val lp = overlayParams(screenW, screenH, touchable = false).apply {
                gravity = Gravity.TOP or Gravity.START
                // Android 12+: 투명도 0.8 이하여야 아래 앱으로 터치가 전달됨
                alpha = 0.8f
            }
            wm.addView(view, lp)
            mangaView = view
            bringButtonToFront()
        }
        v.setBubbles(bubbles, screenW, screenH)
        v.visibility = View.VISIBLE
        showing = true
    }

    private fun showNovel(text: String) {
        val v = novelView ?: NovelPanelView(this) { hideResults() }.also { view ->
            val lp = overlayParams(WindowManager.LayoutParams.MATCH_PARENT, novelPanelHeight, touchable = true).apply {
                gravity = Gravity.BOTTOM
            }
            wm.addView(view, lp)
            novelView = view
            bringButtonToFront()
        }
        v.setText(text)
        v.visibility = View.VISIBLE
        showing = true
    }

    private fun hideResults(updateBaseline: Boolean = true) {
        mangaView?.visibility = View.GONE
        novelView?.visibility = View.GONE
        showing = false
        if (updateBaseline) scope.launch { delay(400); baseline = currentSignature() }
    }

    private fun bringButtonToFront() {
        val b = button ?: return
        val lp = buttonParams ?: return
        wm.removeView(b)
        wm.addView(b, lp)
    }

    private fun overlayParams(w: Int, h: Int, touchable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun toast(msg: String) {
        scope.launch { Toast.makeText(this@TranslatorService, msg, Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroy() {
        running = false
        autoJob?.cancel()
        if (::wm.isInitialized) {
            listOfNotNull<View>(button, mangaView, novelView).forEach { runCatching { wm.removeView(it) } }
        }
        capturer?.release()
        capturer = null
        scope.cancel()
        super.onDestroy()
    }
}
