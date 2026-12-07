package com.duc.mymusic.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Color
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.webkit.WebViewAssetLoader
import com.duc.mymusic.bridge.AndroidAppBridge
import com.duc.mymusic.engine.MusicCoreEngine
import com.duc.mymusic.service.PlaybackService
import com.google.common.util.concurrent.MoreExecutors
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class MainActivity : AppCompatActivity() {

    lateinit var webView: WebView
    lateinit var engine: MusicCoreEngine
    var mediaController: MediaController? = null
    private var pendingCoverTrackId: String = ""
    private var pendingImportCategory: String = "music"
    private var pendingBackupFullMode: Boolean = true
    private val mainHandler = Handler(Looper.getMainLooper())

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {}

    private val audioPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { engine.importFromUri(it, isVideo = false, category = pendingImportCategory) }
    }

    private val videoPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { engine.importFromUri(it, isVideo = true, category = pendingImportCategory) }
    }

    private val coverPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null && pendingCoverTrackId.isNotEmpty()) {
            engine.updateCoverFromUri(pendingCoverTrackId, uri)
            val c = mediaController
            if (c != null && c.currentMediaItem?.mediaId == pendingCoverTrackId) {
                try {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    if (bytes != null) {
                        val idx = c.currentMediaItemIndex
                        val cur = c.currentMediaItem ?: return@registerForActivityResult
                        val updatedMeta = cur.mediaMetadata.buildUpon()
                            .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                            .build()
                        c.replaceMediaItem(idx, cur.buildUpon().setMediaMetadata(updatedMeta).build())
                    }
                } catch (_: Exception) {}
            }
        }
    }

    private val backupSaver = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        uri?.let { engine.createBackupToUri(it, pendingBackupFullMode) }
    }

    private val backupPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { engine.inspectBackupFromUri(it) }
    }

    private val videoPlayerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data ?: return@registerForActivityResult
            val handoffId = data.getStringExtra("handoff_id") ?: return@registerForActivityResult
            val handoffPos = data.getLongExtra("handoff_pos", 0L)
            val track = synchronized(engine) { engine.tracks.find { it.optString("id") == handoffId } } ?: return@registerForActivityResult
            val file = File(track.optString("filePath"))
            if (!file.exists()) return@registerForActivityResult

            val coverFile = File(engine.getCoverDir(), "$handoffId.jpg")
            val metaBuilder = MediaMetadata.Builder()
                .setTitle(track.optString("title"))
                .setDisplayTitle(track.optString("title"))
                .setArtist(track.optString("artist").ifBlank { "My Music" })
                .setAlbumTitle("My Music")
            if (coverFile.exists()) {
                try {
                    metaBuilder.setArtworkData(coverFile.readBytes(), MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                } catch (_: Exception) {}
            }
            val item = MediaItem.Builder()
                .setMediaId(handoffId)
                .setUri(Uri.fromFile(file))
                .setMediaMetadata(metaBuilder.build())
                .build()
            connectPlaybackServiceAndPlay(listOf(item), 0, handoffPos, track.optDouble("playbackSpeed", 1.0).toFloat())
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        engine = MusicCoreEngine(this)
        engine.webViewSearchProvider = { query -> searchYouTubeViaRealWebView(query) }

        webView = WebView(this)
        setContentView(webView)

        val curHour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        applySystemBarColors(curHour in 6..17)
        requestStoragePermissions()
        connectPlaybackService()

        val assetLoader = WebViewAssetLoader.Builder()
            .setDomain("app.local")
            .addPathHandler("/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        webView.addJavascriptInterface(AndroidAppBridge(this, engine), "AndroidApp")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()

                if (url.startsWith("https://app.local/cover/")) {
                    val trackId = url.substringAfter("https://app.local/cover/").substringBefore("?")
                    val coverFile = File(engine.getCoverDir(), "$trackId.jpg")
                    if (coverFile.exists()) {
                        return WebResourceResponse("image/jpeg", "UTF-8", FileInputStream(coverFile))
                    }
                }

                if (url.startsWith("https://app.local/searchThumb/")) {
                    val vidId = url.substringAfter("https://app.local/searchThumb/").substringBefore("?")
                    return try {
                        val conn = URL("https://i.ytimg.com/vi/$vidId/mqdefault.jpg").openConnection()
                        conn.connectTimeout = 5000
                        WebResourceResponse("image/jpeg", "UTF-8", conn.getInputStream())
                    } catch (_: Exception) {
                        null
                    }
                }

                return assetLoader.shouldInterceptRequest(request.url)
            }
        }

        webView.loadUrl("https://app.local/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("if(window.backInApp)window.backInApp();", null)
            }
        })
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun searchYouTubeViaRealWebView(query: String): JSONArray {
        val resultRef = AtomicReference(JSONArray())
        val latch = CountDownLatch(1)
        val encoded = URLEncoder.encode(query, "UTF-8")
        val targetUrl = "https://m.youtube.com/results?search_query=$encoded"

        mainHandler.post {
            val hiddenWv = WebView(applicationContext)
            try {
                CookieManager.getInstance().setAcceptCookie(true)
                hiddenWv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                    cacheMode = WebSettings.LOAD_DEFAULT
                }

                var finished = false
                fun finishAndCleanup(items: JSONArray) {
                    if (finished) return
                    finished = true
                    resultRef.set(items)
                    try {
                        hiddenWv.stopLoading()
                        hiddenWv.destroy()
                    } catch (_: Exception) {}
                    latch.countDown()
                }

                val extractJs = """
                    (function() {
                        try {
                            var out = [];
                            var seen = {};
                            function parseDur(txt) {
                                if (!txt) return 0;
                                var p = txt.trim().split(':').map(function(n){ return parseInt(n, 10) || 0; });
                                if (p.length === 2) return (p[0]*60 + p[1]) * 1000;
                                if (p.length === 3) return (p[0]*3600 + p[1]*60 + p[2]) * 1000;
                                return 0;
                            }
                            function readRuns(obj) {
                                if (!obj) return '';
                                if (obj.simpleText) return obj.simpleText;
                                if (obj.runs) return obj.runs.map(function(r){ return r.text || ''; }).join('');
                                return '';
                            }
                            function walk(node) {
                                if (!node || out.length >= 30) return;
                                if (Array.isArray(node)) {
                                    for (var i = 0; i < node.length; i++) walk(node[i]);
                                    return;
                                }
                                if (typeof node === 'object') {
                                    var vr = node.videoRenderer || node.compactVideoRenderer || node.videoWithContextRenderer;
                                    if (vr && vr.videoId && !seen[vr.videoId]) {
                                        seen[vr.videoId] = true;
                                        var title = readRuns(vr.title || vr.headline) || 'Video YouTube';
                                        var artist = readRuns(vr.ownerText || vr.longBylineText || vr.shortBylineText) || 'YouTube';
                                        var lenTxt = readRuns(vr.lengthText);
                                        var durMs = parseDur(lenTxt);
                                        out.push({
                                            id: vr.videoId,
                                            url: 'https://www.youtube.com/watch?v=' + vr.videoId,
                                            title: title,
                                            artist: artist,
                                            duration: durMs,
                                            downloadable: durMs > 0,
                                            reason: durMs > 0 ? '' : 'Phát trực tiếp'
                                        });
                                    }
                                    var keys = Object.keys(node);
                                    for (var j = 0; j < keys.length; j++) {
                                        var k = keys[j];
                                        if (k !== 'videoRenderer' && k !== 'compactVideoRenderer' && k !== 'videoWithContextRenderer') {
                                            walk(node[k]);
                                        }
                                    }
                                }
                            }
                            if (window.ytInitialData) {
                                walk(window.ytInitialData);
                            }
                            if (out.length === 0) {
                                var links = document.querySelectorAll('a[href*="/watch?v="]');
                                for (var i = 0; i < links.length && out.length < 30; i++) {
                                    var href = links[i].getAttribute('href') || '';
                                    var m = href.match(/[?&]v=([a-zA-Z0-9_-]{11})/);
                                    if (!m) continue;
                                    var vid = m[1];
                                    if (seen[vid]) continue;
                                    var container = links[i].closest('ytm-video-with-context-renderer, ytm-compact-video-renderer, ytd-video-renderer') || links[i].parentElement;
                                    var rawText = (container ? container.innerText : links[i].innerText) || '';
                                    var lines = rawText.split('\n').map(function(s){ return s.trim(); }).filter(Boolean);
                                    var title = '';
                                    var durMs = 0;
                                    for (var l = 0; l < lines.length; l++) {
                                        if (/^\d{1,2}:\d{2}(:\d{2})?$/.test(lines[l])) {
                                            durMs = parseDur(lines[l]);
                                        } else if (!title && lines[l].length > 2) {
                                            title = lines[l];
                                        }
                                    }
                                    if (!title) continue;
                                    seen[vid] = true;
                                    out.push({
                                        id: vid,
                                        url: 'https://www.youtube.com/watch?v=' + vid,
                                        title: title,
                                        artist: lines[1] || 'YouTube',
                                        duration: durMs > 0 ? durMs : 180000,
                                        downloadable: true,
                                        reason: ''
                                    });
                                }
                            }
                            return JSON.stringify(out);
                        } catch (e) {
                            return '[]';
                        }
                    })();
                """.trimIndent()

                var pollAttempts = 0
                fun pollDom() {
                    if (finished) return
                    pollAttempts++
                    hiddenWv.evaluateJavascript(extractJs) { rawJson ->
                        try {
                            val unquoted = if (rawJson != null && rawJson.startsWith("\"") && rawJson.endsWith("\"")) {
                                JSONObject("{\"v\":$rawJson}").getString("v")
                            } else {
                                rawJson ?: "[]"
                            }
                            val arr = JSONArray(unquoted)
                            if (arr.length() > 0) {
                                finishAndCleanup(arr)
                                return@evaluateJavascript
                            }
                        } catch (_: Exception) {}

                        if (pollAttempts < 14) {
                            mainHandler.postDelayed({ pollDom() }, 500)
                        } else {
                            finishAndCleanup(JSONArray())
                        }
                    }
                }

                hiddenWv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        pollDom()
                    }
                }

                hiddenWv.loadUrl(targetUrl)
                mainHandler.postDelayed({ finishAndCleanup(JSONArray()) }, 9000)
            } catch (_: Exception) {
                try { hiddenWv.destroy() } catch (_: Exception) {}
                latch.countDown()
            }
        }

        latch.await(10, TimeUnit.SECONDS)
        return resultRef.get()
    }


    fun applySystemBarColors(isLight: Boolean) {
        runOnUiThread {
            try {
                WindowCompat.setDecorFitsSystemWindows(window, false)
                val bgHex = if (isLight) "#F5F6FB" else "#0A1022"
                val parsed = Color.parseColor(bgHex)
                @Suppress("DEPRECATION")
                window.statusBarColor = parsed
                @Suppress("DEPRECATION")
                window.navigationBarColor = parsed
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isStatusBarContrastEnforced = false
                    window.isNavigationBarContrastEnforced = false
                }
                val controller = WindowInsetsControllerCompat(window, window.decorView)
                controller.isAppearanceLightStatusBars = isLight
                controller.isAppearanceLightNavigationBars = isLight
            } catch (_: Exception) {}
        }
    }

    private fun requestStoragePermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (perms.isNotEmpty()) permissionLauncher.launch(perms.toTypedArray())
    }

    private fun connectPlaybackService() {
        val sessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, sessionToken).buildAsync()
        future.addListener({
            mediaController = future.get()
        }, MoreExecutors.directExecutor())
    }

    fun connectPlaybackServiceAndPlay(items: List<MediaItem>, startIndex: Int, startPos: Long, speed: Float) {
        val sessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, sessionToken).buildAsync()
        future.addListener({
            val c = future.get()
            mediaController = c
            val safeIdx = startIndex.coerceIn(0, items.size - 1)
            c.setMediaItems(items, safeIdx, startPos)
            c.setPlaybackSpeed(speed)
            c.prepare()
            c.play()
        }, MoreExecutors.directExecutor())
    }

    fun openVideoPlayer(paths: ArrayList<String>, titles: ArrayList<String>, ids: ArrayList<String>, index: Int, position: Long) {
        runOnUiThread {
            mediaController?.pause()
            val intent = Intent(this, VideoPlayerActivity::class.java).apply {
                putStringArrayListExtra("paths", paths)
                putStringArrayListExtra("titles", titles)
                putStringArrayListExtra("ids", ids)
                putExtra("index", index)
                putExtra("position", position)
            }
            videoPlayerLauncher.launch(intent)
        }
    }

    fun launchAudioPicker(category: String = "music") = runOnUiThread {
        pendingImportCategory = category
        audioPicker.launch("audio/*")
    }

    fun launchVideoPicker(category: String = "music") = runOnUiThread {
        pendingImportCategory = category
        videoPicker.launch("video/*")
    }

    fun launchCoverPicker(trackId: String) = runOnUiThread {
        pendingCoverTrackId = trackId
        coverPicker.launch("image/*")
    }

    fun launchBackupSaver(fullMode: Boolean) = runOnUiThread {
        pendingBackupFullMode = fullMode
        val dateStr = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
        backupSaver.launch("MyMusic_Backup_$dateStr.zip")
    }

    fun launchBackupPicker() = runOnUiThread {
        backupPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
    }

    fun exitCompletely() {
        mediaController?.stop()
        stopService(Intent(this, PlaybackService::class.java))
        finishAndRemoveTask()
    }
}
