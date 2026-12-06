package app.vex.pet

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.PixelFormat
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** The floating squid. Draws over other apps once the user grants "Display over other apps". */
class OverlayService : Service() {
    companion object {
        const val ACTION_ZERO_G = "app.vex.pet.ZERO_G"
        const val ACTION_LAND = "app.vex.pet.LAND"
        const val ACTION_POSE = "app.vex.pet.POSE"
        const val ACTION_STOP = "app.vex.pet.STOP"
        const val EXTRA_POSE = "pose"
        private const val CHANNEL = "vex_overlay"
        private const val AUTO_ZERO_G_GAP = 30 * 60_000L

        fun canDraw(c: Context) = Settings.canDrawOverlays(c)
        fun send(c: Context, action: String? = null, pose: String? = null) {
            if (!canDraw(c)) return
            val i = Intent(c, OverlayService::class.java).setAction(action)
            if (pose != null) i.putExtra(EXTRA_POSE, pose)
            c.startForegroundService(i)
        }
        fun stop(c: Context) { c.stopService(Intent(c, OverlayService::class.java)) }
        @Volatile var running = false; private set
        /** True while the care screen is in front; the floating squid steps aside. */
        @Volatile var appInFront = false
    }

    private lateinit var wm: WindowManager
    private lateinit var view: ImageView
    private lateinit var lp: WindowManager.LayoutParams
    private lateinit var sprites: Sprites
    private val handler = Handler(Looper.getMainLooper())
    private val drift = Drift()
    private var sizePx = 0
    private var frame = 0
    private var lastTick = 0L
    private var lastFrameAt = 0L
    private var facingRight = true
    private var oneShotPose: String? = null
    private var oneShotUntil = 0L
    private var lastAutoZeroG = 0L
    private var baseY = 0
    private val app get() = VexApp.of(this)
    private val onChange = { refreshLook() }
    private val powerReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
            handler.removeCallbacks(ticker)
            handler.post(ticker)
        }
    }


    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        startInForeground()
        sprites = Sprites(assets) { VexApp.of(this).skinFrames }
        wm = getSystemService(WindowManager::class.java)
        sizePx = (96 * resources.displayMetrics.density).toInt()
        val prefs = getSharedPreferences("overlay", MODE_PRIVATE)
        lp = WindowManager.LayoutParams(
            sizePx, sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x", 40); y = prefs.getInt("y", 300)
        }
        baseY = lp.y
        view = ImageView(this).apply {
            contentDescription = getString(R.string.overlay_desc)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        attachTouch()
        clampToScreen()
        wm.addView(view, lp)
        app.addListener(onChange)
        refreshLook()
        lastTick = SystemClock.uptimeMillis()
        handler.post(ticker)
        val f = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_SCREEN_ON)
            addAction(android.content.Intent.ACTION_SCREEN_OFF)
            addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(powerReceiver, f, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(powerReceiver, f)
    }


    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_overlay), NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val hide = PendingIntent.getService(this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_vex)
            .setContentTitle(getString(R.string.overlay_notif_title))
            .setContentText(getString(R.string.overlay_notif_text))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.hide), hide).build())
            .setOngoing(true)
            .build()
        if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(7, n)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_ZERO_G -> startZeroG()
            ACTION_LAND -> drift.land()
            ACTION_POSE -> intent.getStringExtra(EXTRA_POSE)?.let { showPose(it) }
        }
        return START_STICKY
    }

    private fun startZeroG() {
        if (app.store.state.sleeping) return
        lastAutoZeroG = SystemClock.uptimeMillis()
        drift.start(SystemClock.uptimeMillis(), lp.x.toFloat(), lp.y.toFloat())
    }

    private fun showPose(p: String) { oneShotPose = p; oneShotUntil = SystemClock.uptimeMillis() + 1800; frame = 0 }

    private fun refreshLook() {
        val s = app.store.state
        view.colorFilter = if (s.withered) ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0.25f) }) else null
        if (s.sleeping && drift.active) drift.land()
    }

    private fun bounds(): Pair<Int, Int> {
        val b = wm.currentWindowMetrics.bounds
        return (b.width() - sizePx).coerceAtLeast(0) to (b.height() - sizePx).coerceAtLeast(0)
    }

    private fun clampToScreen() {
        val (w, h) = bounds()
        lp.x = lp.x.coerceIn(0, w); lp.y = lp.y.coerceIn(0, h); baseY = baseY.coerceIn(0, h)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Fold/unfold changes the display; keep him on screen.
        clampToScreen()
        if (::view.isInitialized && view.isAttachedToWindow) wm.updateViewLayout(view, lp)
    }

    private val ticker = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val pm = getSystemService(PowerManager::class.java)
            val interactive = pm.isInteractive
            val hidden = appInFront
            val saver = pm.isPowerSaveMode
            if (!hidden && interactive) tick(now)
            else {
                app.core.noteOverlaySkip(hidden, !interactive)
                lastTick = now
            }
            lastTick = now
            val delay = when {
                hidden || !interactive -> 15_000L   // no 25fps work while invisible or the screen is off
                saver -> 160L                       // ~6 fps in system battery saver
                else -> 40L
            }
            // v1.5.1: screen off means no timer at all. The power receiver restarts the ticker on SCREEN_ON.
            if (!interactive) return
            handler.postDelayed(this, delay)
        }
    }

    private fun tick(now: Long) {
        val dt = (now - lastTick).coerceIn(0, 100)
        val s = app.store.state
        val (w, h) = bounds()
        var pose: String
        if (drift.active) {
            drift.step(now, dt, w.toFloat(), h.toFloat())
            if (abs(drift.vx) > 0.2f) facingRight = drift.vx > 0
            lp.x = drift.x.toInt(); lp.y = drift.y.toInt()
            if (!drift.active) baseY = lp.y
            pose = "float"
        } else {
            pose = when {
                s.sleeping -> "sleep"
                s.hunger < 25 -> "hungry"
                else -> "hover"
            }
            if (!dragging) {
                val bob = if (s.sleeping) 0.0 else sin(now / 520.0) * 6 * resources.displayMetrics.density
                lp.y = (baseY + bob).toInt().coerceIn(0, h)
            }
            if (!s.sleeping && !dragging && now - lastAutoZeroG > AUTO_ZERO_G_GAP && Random.nextInt(60_000) < dt) {
                startZeroG()
            }
        }
        oneShotPose?.let { if (now < oneShotUntil) pose = it else oneShotPose = null }
        if (now - lastFrameAt >= 110) {
            val frames = sprites.frames(s.stage, pose, facingRight)
            if (frames.isNotEmpty()) view.setImageBitmap(frames[frame % frames.size])
            frame++; lastFrameAt = now
        }
        val vis = if (appInFront) android.view.View.INVISIBLE else android.view.View.VISIBLE
        if (view.visibility != vis) view.visibility = vis
        if (view.isAttachedToWindow) wm.updateViewLayout(view, lp)
    }

    private var dragging = false

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTouch() {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var downAt = 0L; var moved = false
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; downAt = SystemClock.uptimeMillis(); moved = false
                    if (drift.active) drift.land()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) { moved = true; dragging = true }
                    if (moved) {
                        val (w, h) = bounds()
                        lp.x = (startX + dx).toInt().coerceIn(0, w); lp.y = (startY + dy).toInt().coerceIn(0, h)
                        baseY = lp.y; facingRight = dx >= 0
                        wm.updateViewLayout(view, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    if (moved) {
                        getSharedPreferences("overlay", MODE_PRIVATE).edit().putInt("x", lp.x).putInt("y", lp.y).apply()
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                        val long = SystemClock.uptimeMillis() - downAt > ViewConfiguration.getLongPressTimeout()
                        view.performClick()
                        if (long) startActivity(Intent(this@OverlayService, QuickCaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else openApp(talk = false)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun openApp(talk: Boolean) {
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_TALK, talk)
        startActivity(i)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(powerReceiver) }

        running = false
        handler.removeCallbacksAndMessages(null)
        app.removeListener(onChange)
        if (::view.isInitialized && view.isAttachedToWindow) wm.removeView(view)
        sprites.clear()
        super.onDestroy()
    }
}
