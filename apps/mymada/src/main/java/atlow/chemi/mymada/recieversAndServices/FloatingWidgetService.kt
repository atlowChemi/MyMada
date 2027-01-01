package atlow.chemi.mymada.recieversAndServices

import android.animation.ValueAnimator
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.net.toUri
import atlow.chemi.mymada.MokedPage
import atlow.chemi.mymada.R
import atlow.chemi.mymada.calls.AlertAction
import atlow.chemi.mymada.calls.AlertSurface
import atlow.chemi.mymada.calls.CallAlertAnalytics
import atlow.chemi.mymada.calls.CallAlertPlayback
import atlow.chemi.mymada.calls.CallAlertReport
import atlow.chemi.mymada.calls.PlaybackResult
import atlow.chemi.mymada.calls.PresentationResult
import atlow.chemi.mymada.calls.callAlertAudioAttributes
import atlow.chemi.mymada.calls.callAlertTimeoutMillis
import atlow.chemi.mymada.calls.callAlertVibrationPattern
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import atlow.chemi.mymada.calls.OverlayComposition
import atlow.chemi.mymada.calls.OverlayContent
import atlow.chemi.mymada.calls.OverlayRemoval

/** Native/RN installed overlay identity. One owned alert, window pair and timer at a time. */
class FloatingWidgetService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val screen = Point()
    private lateinit var windows: WindowManager
    private var vibrator: Vibrator? = null
    private var widget: View? = null
    private var removal: View? = null
    private var playback: CallAlertPlayback? = null
    private var animation: ValueAnimator? = null
    private var left = true
    private var composition: OverlayComposition? = null
    private var expanded by mutableStateOf(false)
    private var removalSize by mutableIntStateOf(60)

    override fun onCreate() {
        super.onCreate()
        windows = getSystemService(WindowManager::class.java)
        vibrator = getSystemService(Vibrator::class.java)
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        cleanup()
        // A redelivered start restores an alert that was already counted.
        val report = CallAlertReport(AlertSurface.OVERLAY, intent?.takeIf { flags and START_FLAG_REDELIVERY == 0 }
            ?.let(CallAlertAnalytics::surfacePath), sink = CallAlertAnalytics.sink(this))
        if (intent?.extras == null || !Settings.canDrawOverlays(this)) {
            report.presented(PresentationResult.BLOCKED)
            stopSelf(); return START_NOT_STICKY
        }
        windows.defaultDisplay.getSize(screen)
        try {
            val owner = OverlayComposition().also { composition = it }
            expanded = false
            removalSize = 60
            removal = owner.view(this, R.id.remove_relativelayout) { OverlayRemoval(removalSize) }.apply {
                // This directionless target must measure its wrap-content children from the left.
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                val inset = (10 * resources.displayMetrics.density).toInt()
                setPadding(inset, inset, inset, inset)
                visibility = View.GONE
                windows.addView(this, params(Gravity.TOP or Gravity.END, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS))
            }
            fun expand() {
                expanded = true
                report.action(AlertAction.EXPAND)
            }
            fun close() {
                report.action(AlertAction.CLOSE)
                stopSelf()
            }
            widget = owner.view(this, R.id.root_container) {
                OverlayContent(expanded, ::expand, { expanded = false }, ::close, {
                    startActivity(Intent(this, MokedPage::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    report.action(AlertAction.DICTATION)
                    stopSelf()
                }, { dragging(it, ::close) })
            }.apply {
                windows.addView(this, params(Gravity.TOP or Gravity.LEFT, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE).apply { y = 100 })
                setOnClickListener { expand() }
            }
            report.presented(PresentationResult.ATTACHED)
        } catch (error: RuntimeException) {
            // The user may revoke overlay access between the check and WindowManager.addView.
            Log.w("FloatingWidgetService", "Cannot attach overlay", error)
            report.presented(PresentationResult.FAILED)
            cleanup(); stopSelf(); return START_NOT_STICKY
        }
        val loop = intent.getBooleanExtra("loop", false)
        if (intent.getBooleanExtra("vib", true)) vibrator?.vibrate(callAlertVibrationPattern(), if (loop) 0 else -1, callAlertAudioAttributes())
        val uri = intent.getStringExtra("uri").takeIf { intent.getBooleanExtra("sou", true) }
        if (uri == null) report.playback(PlaybackResult.OFF)
        else playback = CallAlertPlayback(this, report::playback).also { it.play(uri.toUri(), loop) }
        if (intent.getBooleanExtra("ShabbatM", false)) {
            val timeout = callAlertTimeoutMillis(intent.getStringExtra("timeK"))
            handler.postDelayed({ report.action(AlertAction.TIMEOUT); cleanup(); stopSelf() }, timeout)
        }
        return START_REDELIVER_INTENT
    }

    private fun params(gravity: Int, flags: Int) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        if (android.os.Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
        flags, PixelFormat.TRANSLUCENT).apply { this.gravity = gravity }

    private fun cleanup() {
        handler.removeCallbacksAndMessages(null)
        animation?.cancel(); animation = null
        vibrator?.cancel()
        playback?.stop(); playback = null
        for (view in listOfNotNull(widget, removal)) {
            if (view.isAttachedToWindow) windows.removeView(view)
        }
        widget = null; removal = null
        composition?.close(); composition = null
    }
    override fun onDestroy() { cleanup(); super.onDestroy() }

    private fun dragging(root: View, close: () -> Unit) {
        var startX = 0f; var startY = 0f; var initialX = 0; var initialY = 0
        var started = 0L; var longPress = false; var overRemoval = false
        val target = requireNotNull(removal)
        val baseWidth = (60 * resources.displayMetrics.density).toInt()
        val baseHeight = baseWidth
        val targetWidth = baseWidth + target.paddingLeft + target.paddingRight
        val targetHeight = baseHeight + target.paddingTop + target.paddingBottom
        fun sizeRemoval(highlighted: Boolean) {
            val width = if (highlighted) (baseWidth * 1.5).toInt() else baseWidth
            val height = if (highlighted) (baseHeight * 1.5).toInt() else baseHeight
            removalSize = if (highlighted) 90 else 60
            val position = target.layoutParams as WindowManager.LayoutParams
            position.x = (screen.x - width) / 2
            position.y = screen.y - (if (highlighted) height else targetHeight) - statusBarHeight()
            update(target, position)
        }
        val showRemoval = Runnable { longPress = true; removal?.visibility = View.VISIBLE }
        root.setOnTouchListener { view, event ->
            val floating = widget ?: return@setOnTouchListener false
            if (removal == null) return@setOnTouchListener false
            val position = floating.layoutParams as WindowManager.LayoutParams
            val removePosition = target.layoutParams as WindowManager.LayoutParams
            val centerX = screen.x / 2
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sizeRemoval(false)
                    animation?.cancel()
                    startX = event.rawX; startY = event.rawY
                    initialX = position.x; initialY = position.y
                    started = SystemClock.uptimeMillis(); longPress = false; overRemoval = false
                    handler.postDelayed(showRemoval, 600)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    overRemoval = longPress && abs(event.rawX - centerX) <= baseWidth * 1.5 && event.rawY >= screen.y - baseHeight * 1.5
                    // Resize the real WRAP_CONTENT window: scaling its child clips the enlarged ring.
                    sizeRemoval(overRemoval)
                    // Native entry placement uses the unexpanded target's measured bounds. Keep it
                    // stable on subsequent MOVE events rather than feeding enlarged dimensions back in.
                    position.x = if (overRemoval) removePosition.x + abs(targetWidth - floating.width) / 2
                        else initialX + (event.rawX - startX).toInt()
                    position.y = if (overRemoval) removePosition.y + abs(targetHeight - floating.height) / 2
                        else initialY + (event.rawY - startY).toInt()
                    update(floating, position)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(showRemoval)
                    target.visibility = View.GONE
                    sizeRemoval(false)
                    if (event.actionMasked == MotionEvent.ACTION_UP && overRemoval) close()
                    else {
                        if (event.actionMasked == MotionEvent.ACTION_UP && abs(event.rawX - startX) < 20 && abs(event.rawY - startY) < 20 &&
                            SystemClock.uptimeMillis() - started < 300) view.performClick()
                        position.y = position.y.coerceIn(0, (screen.y - floating.height - statusBarHeight()).coerceAtLeast(0))
                        snap(event.rawX.toInt())
                    }
                    longPress = false; overRemoval = false
                    true
                }
                else -> false
            }
        }
    }
    private fun update(view: View, position: WindowManager.LayoutParams) {
        if (!view.isAttachedToWindow) return
        try { windows.updateViewLayout(view, position) }
        catch (error: RuntimeException) { Log.w("FloatingWidgetService", "Overlay detached", error); stopSelf() }
    }
    private fun snap(x: Int) {
        val floating = widget ?: return
        val position = floating.layoutParams as WindowManager.LayoutParams
        left = x <= screen.x / 2
        animation?.cancel()
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 500
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val fraction = it.animatedValue as Float
                val step = fraction * 100
                val bounce = ((if (left) screen.x - x else x) * exp(-0.055 * step) * cos(0.08 * step)).toInt()
                position.x = if (fraction == 1f) { if (left) 0 else screen.x - floating.width }
                    else if (left) -bounce else screen.x + bounce - floating.width
                update(floating, position)
            }
            start()
        }
    }
    private fun statusBarHeight() = kotlin.math.ceil(25 * resources.displayMetrics.density.toDouble()).toInt()
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        windows.defaultDisplay.getSize(screen)
        val floating = widget ?: return
        val position = floating.layoutParams as WindowManager.LayoutParams
        position.y = position.y.coerceIn(0, (screen.y - floating.height - statusBarHeight()).coerceAtLeast(0))
        position.x = if (left) 0 else (screen.x - floating.width).coerceAtLeast(0)
        update(floating, position)
    }
}
