package com.duc.mymusic.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.Locale
import kotlin.math.abs

class VideoPlayerActivity : AppCompatActivity() {

    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var overlayContainer: FrameLayout
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var centerControls: LinearLayout
    private lateinit var titleText: TextView
    private lateinit var timeText: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPauseBtn: ImageButton
    private lateinit var speedBtn: TextView
    private lateinit var gestureHud: TextView
    private lateinit var unlockBtn: ImageButton

    private val handler = Handler(Looper.getMainLooper())
    private var videoPaths: ArrayList<String> = arrayListOf()
    private var videoTitles: ArrayList<String> = arrayListOf()
    private var videoIds: ArrayList<String> = arrayListOf()
    private var currentIndex: Int = 0
    private var isLocked: Boolean = false
    private var isFullscreen: Boolean = false
    private var currentSpeed: Float = 1.0f
    private var isSpeedBoosting: Boolean = false
    private var controlsVisible: Boolean = true
    private var isSeekingUser: Boolean = false

    private val hideControlsRunnable = Runnable { setControlsVisible(false) }
    private val progressRunnable = object : Runnable {
        override fun run() {
            updateProgressUi()
            handler.postDelayed(this, 250)
        }
    }

    @OptIn(UnstableApi::class)
    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        videoPaths = intent.getStringArrayListExtra("paths") ?: arrayListOf()
        videoTitles = intent.getStringArrayListExtra("titles") ?: arrayListOf()
        videoIds = intent.getStringArrayListExtra("ids") ?: arrayListOf()
        currentIndex = intent.getIntExtra("index", 0).coerceIn(0, (videoPaths.size - 1).coerceAtLeast(0))
        val startPos = intent.getLongExtra("position", 0L)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        player = ExoPlayer.Builder(this).build()
        playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            this.player = this@VideoPlayerActivity.player
        }
        root.addView(playerView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        overlayContainer = FrameLayout(this)
        root.addView(overlayContainer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        buildOverlayUi()
        setContentView(root)

        if (videoPaths.isNotEmpty()) {
            val items = videoPaths.mapIndexed { idx, p ->
                MediaItem.Builder()
                    .setMediaId(videoIds.getOrElse(idx) { idx.toString() })
                    .setUri(Uri.fromFile(File(p)))
                    .build()
            }
            player.setMediaItems(items, currentIndex, startPos)
            player.prepare()
            player.play()
            titleText.text = videoTitles.getOrElse(currentIndex) { "Video" }
        }

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playPauseBtn.setImageResource(
                    if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                )
                if (isPlaying) scheduleHideControls()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val idx = player.currentMediaItemIndex
                if (idx in videoTitles.indices) {
                    currentIndex = idx
                    titleText.text = videoTitles[idx]
                }
            }
        })

        setupGestures(root)
        handler.post(progressRunnable)
        scheduleHideControls()
    }

    private fun buildOverlayUi() {
        val dp = resources.displayMetrics.density

        // Top Bar
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xCC000000.toInt(), 0x00000000)
            )
        }

        val backBtn = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_revert)
            setColorFilter(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener { finish() }
        }
        topBar.addView(backBtn)

        titleText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)
        }
        topBar.addView(titleText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        speedBtn = TextView(this).apply {
            text = "1.0×"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(0x44FFFFFF)
                cornerRadius = 16 * dp
            }
            setOnClickListener {
                val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                val nextIdx = (speeds.indexOfFirst { abs(it - currentSpeed) < 0.05f } + 1) % speeds.size
                currentSpeed = speeds[nextIdx]
                player.setPlaybackSpeed(currentSpeed)
                text = String.format(Locale.US, "%.2g×", currentSpeed)
                showHud("Tốc độ: $text")
                scheduleHideControls()
            }
        }
        topBar.addView(speedBtn)

        val bgAudioBtn = TextView(this).apply {
            text = "Nghe nền"
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(0x55FF536F)
                cornerRadius = 16 * dp
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = (8 * dp).toInt()
            }
            layoutParams = lp
            setOnClickListener {
                val id = videoIds.getOrNull(currentIndex)
                val pos = player.currentPosition
                if (id != null) {
                    val data = Intent().apply {
                        putExtra("handoff_id", id)
                        putExtra("handoff_pos", pos)
                    }
                    setResult(RESULT_OK, data)
                }
                finish()
            }
        }
        topBar.addView(bgAudioBtn)

        overlayContainer.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // Center Controls (Prev, Play/Pause, Next)
        centerControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val prevBtn = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_media_previous)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x66000000)
            }
            setPadding((14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt())
            setOnClickListener {
                if (player.currentPosition > 3000) player.seekTo(0)
                else if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem()
                scheduleHideControls()
            }
        }

        playPauseBtn = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_media_pause)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x88000000.toInt())
            }
            setPadding((20 * dp).toInt(), (20 * dp).toInt(), (20 * dp).toInt(), (20 * dp).toInt())
            val lp = LinearLayout.LayoutParams((68 * dp).toInt(), (68 * dp).toInt()).apply {
                marginStart = (28 * dp).toInt()
                marginEnd = (28 * dp).toInt()
            }
            layoutParams = lp
            setOnClickListener {
                if (player.isPlaying) player.pause() else player.play()
                scheduleHideControls()
            }
        }

        val nextBtn = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_media_next)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x66000000)
            }
            setPadding((14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt())
            setOnClickListener {
                if (player.hasNextMediaItem()) player.seekToNextMediaItem()
                scheduleHideControls()
            }
        }

        centerControls.addView(prevBtn, LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt()))
        centerControls.addView(playPauseBtn)
        centerControls.addView(nextBtn, LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt()))

        overlayContainer.addView(centerControls, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))

        // Bottom Bar (Time, SeekBar, Lock, Fullscreen)
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xCC000000.toInt(), 0x00000000)
            )
        }

        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        timeText = TextView(this).apply {
            text = "0:00 / 0:00"
            setTextColor(Color.WHITE)
            textSize = 12f
        }
        bottomRow.addView(timeText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val lockBtn = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_lock_idle_lock)
            setColorFilter(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            setOnClickListener {
                isLocked = true
                setControlsVisible(false)
                unlockBtn.visibility = View.VISIBLE
                showHud("Đã khóa màn hình cảm ứng")
            }
        }
        bottomRow.addView(lockBtn)

        val fsBtn = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_crop)
            setColorFilter(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            setOnClickListener {
                isFullscreen = !isFullscreen
                requestedOrientation = if (isFullscreen) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
                scheduleHideControls()
            }
        }
        bottomRow.addView(fsBtn)
        bottomBar.addView(bottomRow)

        seekBar = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = player.duration.coerceAtLeast(1L)
                        val target = (dur * progress) / 1000L
                        timeText.text = "${formatTime(target)} / ${formatTime(dur)}"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    isSeekingUser = true
                    handler.removeCallbacks(hideControlsRunnable)
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeekingUser = false
                    val dur = player.duration.coerceAtLeast(1L)
                    player.seekTo((dur * (sb?.progress ?: 0)) / 1000L)
                    scheduleHideControls()
                }
            })
        }
        bottomBar.addView(seekBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        overlayContainer.addView(bottomBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ))

        // Unlock floating button when locked
        unlockBtn = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_lock_lock)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x99000000.toInt())
            }
            setPadding((14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt())
            visibility = View.GONE
            setOnClickListener {
                isLocked = false
                visibility = View.GONE
                setControlsVisible(true)
                showHud("Đã mở khóa cảm ứng")
            }
        }
        val unlockLp = FrameLayout.LayoutParams((52 * dp).toInt(), (52 * dp).toInt(), Gravity.TOP or Gravity.START).apply {
            topMargin = (20 * dp).toInt()
            marginStart = (20 * dp).toInt()
        }
        overlayContainer.addView(unlockBtn, unlockLp)

        // Center HUD for gestures (2x speed, +10s/-10s, Brightness, Volume)
        gestureHud = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(0xAA000000.toInt())
                cornerRadius = 22 * dp
            }
            visibility = View.GONE
        }
        val hudLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = (64 * dp).toInt()
        }
        overlayContainer.addView(gestureHud, hudLp)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures(target: View) {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        var startY = 0f
        var startVol = 0
        var startBrightness = 0.5f
        var verticalMode = 0 // 0=none, 1=brightness(left), 2=volume(right)

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isLocked) {
                    unlockBtn.visibility = if (unlockBtn.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    return true
                }
                setControlsVisible(!controlsVisible)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (isLocked) return true
                val half = target.width / 2f
                if (e.x < half) {
                    player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L))
                    showHud("↶ Lùi 10 giây")
                } else {
                    val dur = player.duration.coerceAtLeast(0L)
                    player.seekTo((player.currentPosition + 10_000L).coerceAtMost(dur))
                    showHud("Tiến 10 giây ↷")
                }
                updateProgressUi()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (isLocked || !player.isPlaying) return
                isSpeedBoosting = true
                player.setPlaybackSpeed(2.0f)
                showHud("Tốc độ 2.0× ⏩", autoHide = false)
            }
        })

        target.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            if (isLocked) return@setOnTouchListener true

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = event.y
                    startVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val lp = window.attributes
                    startBrightness = if (lp.screenBrightness >= 0f) lp.screenBrightness else 0.5f
                    verticalMode = 0
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = startY - event.y
                    if (verticalMode == 0 && abs(dy) > 36f && !isSpeedBoosting) {
                        verticalMode = if (event.x < target.width / 2f) 1 else 2
                    }
                    if (verticalMode == 1) {
                        val delta = dy / (target.height * 0.65f)
                        val newB = (startBrightness + delta).coerceIn(0.02f, 1.0f)
                        val lp = window.attributes
                        lp.screenBrightness = newB
                        window.attributes = lp
                        showHud("Độ sáng: ${(newB * 100).toInt()}%")
                    } else if (verticalMode == 2) {
                        val delta = dy / (target.height * 0.65f)
                        val newV = (startVol + (delta * maxVol).toInt()).coerceIn(0, maxVol)
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newV, 0)
                        val pct = ((newV.toFloat() / maxVol) * 100).toInt()
                        showHud("Âm lượng: $pct%")
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isSpeedBoosting) {
                        isSpeedBoosting = false
                        player.setPlaybackSpeed(currentSpeed)
                        gestureHud.visibility = View.GONE
                    }
                    verticalMode = 0
                }
            }
            true
        }
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        val vis = if (visible && !isLocked) View.VISIBLE else View.GONE
        topBar.visibility = vis
        centerControls.visibility = vis
        bottomBar.visibility = vis
        if (visible && !isLocked) scheduleHideControls()
    }

    private fun scheduleHideControls() {
        handler.removeCallbacks(hideControlsRunnable)
        if (player.isPlaying) {
            handler.postDelayed(hideControlsRunnable, 3200)
        }
    }

    private val hideHudRunnable = Runnable { gestureHud.visibility = View.GONE }
    private fun showHud(text: String, autoHide: Boolean = true) {
        gestureHud.text = text
        gestureHud.visibility = View.VISIBLE
        handler.removeCallbacks(hideHudRunnable)
        if (autoHide) handler.postDelayed(hideHudRunnable, 1100)
    }

    private fun updateProgressUi() {
        if (isSeekingUser) return
        val dur = player.duration.coerceAtLeast(0L)
        val pos = player.currentPosition.coerceAtLeast(0L)
        if (dur > 0) {
            seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
            timeText.text = "${formatTime(pos)} / ${formatTime(dur)}"
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = ms / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        player.release()
        super.onDestroy()
    }
}
