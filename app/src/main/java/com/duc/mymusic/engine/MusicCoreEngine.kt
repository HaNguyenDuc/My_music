package com.duc.mymusic.engine

import android.content.ClipboardManager
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class MusicCoreEngine(private val context: Context) {

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpDownloader.instance.sharedClient
    private val prefs = context.getSharedPreferences("my_music_v2_db", Context.MODE_PRIVATE)

    val tracks = mutableListOf<JSONObject>()
    val playlists = mutableListOf<JSONObject>()
    val jobs = mutableListOf<JSONObject>()
    val lyricsCache = ConcurrentHashMap<String, JSONObject>()
    val lastLyricsSearchResults = ConcurrentHashMap<String, JSONArray>()
    val searchHistoryEntries = mutableListOf<JSONObject>()
    val cachedSearchResults = ConcurrentHashMap<String, JSONObject>()

    @Volatile
    var webViewSearchProvider: ((String) -> JSONArray)? = null

    val revision = AtomicInteger(1)
    private val ytSearchRevision = AtomicInteger(1)
    private var ytSearchGeneration = 1
    private var ytSearchState = JSONObject().apply {
        put("status", "idle")
        put("revision", 1)
        put("generation", 1)
        put("items", JSONArray())
    }

    @Volatile
    private var suggestionsStateObj = JSONObject().apply {
        put("ok", true)
        put("query", "")
        put("status", "idle")
        put("items", JSONArray())
    }

    init {
        try {
            NewPipe.init(OkHttpDownloader.instance, Localization("vi", "VN"))
        } catch (_: Exception) {}
        loadDb()
        scanDeviceAudioIfEmpty()
    }

    fun getMediaDir(): File {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "MyMusicVault")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getCoverDir(): File {
        val dir = File(context.filesDir, "covers")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    @Synchronized
    private fun loadDb() {
        val tracksRaw = prefs.getString("tracks", "[]") ?: "[]"
        val plRaw = prefs.getString("playlists", "[]") ?: "[]"
        val histRaw = prefs.getString("searchHistory", "[]") ?: "[]"

        tracks.clear()
        val tArr = JSONArray(tracksRaw)
        for (i in 0 until tArr.length()) {
            val item = tArr.getJSONObject(i)
            val id = item.optString("id")
            var filePath = item.optString("filePath")
            var fileObj = if (filePath.isNotEmpty()) File(filePath) else null

            if (fileObj == null || !fileObj.exists()) {
                val found = findMediaFileByIdOrName(id, filePath)
                if (found != null) {
                    fileObj = found
                    filePath = found.absolutePath
                    item.put("filePath", filePath)
                }
            }

            if (fileObj != null && fileObj.exists() && fileObj.length() > 0L) {
                if (File(getCoverDir(), "$id.jpg").exists()) {
                    item.put("cover", true)
                }
                if (!item.has("category")) item.put("category", "music")
                tracks.add(item)
            }
        }

        playlists.clear()
        val pArr = JSONArray(plRaw)
        for (i in 0 until pArr.length()) playlists.add(pArr.getJSONObject(i))

        searchHistoryEntries.clear()
        val hArr = JSONArray(histRaw)
        for (i in 0 until hArr.length()) {
            val hObj = hArr.getJSONObject(i)
            searchHistoryEntries.add(hObj)
            val k = hObj.optString("key")
            val cachedJson = hObj.optJSONObject("cachedState")
            if (k.isNotEmpty() && cachedJson != null && (cachedJson.optJSONArray("items")?.length() ?: 0) > 0) {
                cachedSearchResults[k] = JSONObject(cachedJson.toString()).put("cached", true)
            }
        }
    }

    private fun findMediaFileByIdOrName(id: String, oldPath: String): File? {
        val mediaDir = getMediaDir()
        val oldName = if (oldPath.isNotEmpty()) File(oldPath).name else ""
        if (oldName.isNotEmpty()) {
            val exact = File(mediaDir, oldName)
            if (exact.exists() && exact.length() > 0L) return exact
        }
        if (id.isNotEmpty()) {
            mediaDir.listFiles()?.firstOrNull { f ->
                f.isFile && f.length() > 0L && (f.nameWithoutExtension == id || f.name.startsWith(id))
            }?.let { return it }
        }
        return null
    }

    @Synchronized
    fun saveDb() {
        val tArr = JSONArray()
        tracks.forEach { tArr.put(it) }
        val pArr = JSONArray()
        playlists.forEach { pArr.put(it) }
        val hArr = JSONArray()
        searchHistoryEntries.forEach { hArr.put(it) }

        prefs.edit()
            .putString("tracks", tArr.toString())
            .putString("playlists", pArr.toString())
            .putString("searchHistory", hArr.toString())
            .apply()
        revision.incrementAndGet()
    }

    private fun scanDeviceAudioIfEmpty() {
        if (tracks.isNotEmpty()) return
        scope.launch {
            try {
                val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                val projection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATA,
                    MediaStore.Audio.Media.SIZE
                )
                val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 15000"
                context.contentResolver.query(collection, projection, selection, null, "${MediaStore.Audio.Media.DATE_ADDED} DESC")?.use { c ->
                    val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val dataCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                    var count = 0
                    while (c.moveToNext() && count < 100) {
                        val path = c.getString(dataCol) ?: continue
                        val file = File(path)
                        if (!file.exists()) continue
                        val id = UUID.randomUUID().toString().replace("-", "").take(12)
                        val hasCover = extractEmbeddedCover(file, id)
                        val obj = JSONObject().apply {
                            put("id", id)
                            put("title", c.getString(titleCol) ?: file.nameWithoutExtension)
                            put("artist", c.getString(artistCol) ?: "Trên điện thoại")
                            put("duration", c.getLong(durCol))
                            put("bytes", c.getLong(sizeCol))
                            put("filePath", path)
                            put("mediaType", "audio")
                            put("category", "music")
                            put("favorite", false)
                            put("deleted", 0L)
                            put("cover", hasCover)
                            put("coverVersion", 1)
                            put("playbackSpeed", 1.0)
                            put("resumePosition", 0L)
                            put("created", System.currentTimeMillis() - count * 1000L)
                            put("playlists", JSONArray())
                        }
                        synchronized(this@MusicCoreEngine) { tracks.add(obj) }
                        val lrcFile = File(path.substringBeforeLast(".") + ".lrc")
                        if (lrcFile.exists()) {
                            saveLyricsForTrack(id, lrcFile.readText(Charsets.UTF_8), "Tệp .lrc nội bộ")
                        }
                        count++
                    }
                    saveDb()
                }
            } catch (_: Exception) {}
        }
    }

    fun extractEmbeddedCover(mediaFile: File, trackId: String): Boolean {
        return try {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(mediaFile.absolutePath)
            val pic = retriever.embeddedPicture
            retriever.release()
            if (pic != null) {
                File(getCoverDir(), "$trackId.jpg").writeBytes(pic)
                true
            } else false
        } catch (_: Exception) {
            false
        }
    }

    fun importFromUri(uri: Uri, isVideo: Boolean, category: String = "music") {
        scope.launch {
            val jobId = UUID.randomUUID().toString().take(8)
            addOrUpdateJob(jobId, "importing", "Đang nhập tệp từ điện thoại...", 30)
            try {
                var displayName = "Track_${System.currentTimeMillis()}"
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) displayName = cursor.getString(idx) ?: displayName
                    }
                }
                val ext = displayName.substringAfterLast(".", if (isVideo) "mp4" else "mp3")
                val id = UUID.randomUUID().toString().replace("-", "").take(12)
                val destFile = File(getMediaDir(), "$id.$ext")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { output -> input.copyTo(output) }
                }

                val retriever = MediaMetadataRetriever()
                retriever.setDataSource(destFile.absolutePath)
                val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "Trên điện thoại"
                val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: displayName.substringBeforeLast(".")
                retriever.release()

                val hasCover = extractEmbeddedCover(destFile, id)
                val track = JSONObject().apply {
                    put("id", id)
                    put("title", title)
                    put("artist", artist)
                    put("duration", dur)
                    put("bytes", destFile.length())
                    put("filePath", destFile.absolutePath)
                    put("mediaType", if (isVideo) "video" else "audio")
                    put("category", category)
                    put("favorite", false)
                    put("deleted", 0L)
                    put("cover", hasCover)
                    put("coverVersion", 1)
                    put("playbackSpeed", 1.0)
                    put("resumePosition", 0L)
                    put("created", System.currentTimeMillis())
                    put("playlists", JSONArray())
                }
                synchronized(this@MusicCoreEngine) { tracks.add(0, track) }
                saveDb()
                addOrUpdateJob(jobId, "done", "Đã nhập: $title", 100)
            } catch (e: Exception) {
                addOrUpdateJob(jobId, "error", "Lỗi nhập tệp: ${e.message}", 0)
            }
        }
    }

    fun updateCoverFromUri(trackId: String, uri: Uri) {
        scope.launch {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@launch
                File(getCoverDir(), "$trackId.jpg").writeBytes(bytes)
                synchronized(this@MusicCoreEngine) {
                    tracks.find { it.optString("id") == trackId }?.apply {
                        put("cover", true)
                        put("coverVersion", optInt("coverVersion", 1) + 1)
                    }
                }
                saveDb()
            } catch (_: Exception) {}
        }
    }

    // --- GỢI Ý TÌM KIẾM YOUTUBE THỜI GIAN THỰC ---
    fun requestSearchSuggestions(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) {
            clearSearchSuggestions()
            return
        }
        suggestionsStateObj = JSONObject().apply {
            put("ok", true)
            put("query", clean)
            put("status", "loading")
            put("items", JSONArray())
        }
        scope.launch {
            try {
                val encoded = URLEncoder.encode(clean, "UTF-8")
                val url = "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&hl=vi&gl=VN&q=$encoded"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string() ?: "[]"
                    val outer = JSONArray(body)
                    val list = if (outer.length() >= 2) outer.getJSONArray(1) else JSONArray()
                    suggestionsStateObj = JSONObject().apply {
                        put("ok", true)
                        put("query", clean)
                        put("status", "done")
                        put("items", list)
                    }
                }
            } catch (_: Exception) {
                suggestionsStateObj = JSONObject().apply {
                    put("ok", true)
                    put("query", clean)
                    put("status", "error")
                    put("items", JSONArray())
                }
            }
        }
    }

    fun getSearchSuggestionsState(): JSONObject = JSONObject(suggestionsStateObj.toString()).put("ok", true)

    fun clearSearchSuggestions() {
        suggestionsStateObj = JSONObject().apply {
            put("ok", true)
            put("query", "")
            put("status", "idle")
            put("items", JSONArray())
        }
    }

    @Volatile
    private var cachedVisitorData: String = ""

    private fun fetchLiveVisitorData(): String {
        if (cachedVisitorData.isNotEmpty()) return cachedVisitorData
        return try {
            val req = Request.Builder()
                .url("https://www.youtube.com/sw.js_data")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string() ?: ""
                val cleaned = if (raw.startsWith(")]}'")) raw.substring(4).trim() else raw.trim()
                val regex = Regex("\"(Cg[a-zA-Z0-9_%-]{10,})\"")
                val match = regex.find(cleaned)
                val vd = match?.groupValues?.getOrNull(1) ?: ""
                if (vd.isNotEmpty()) cachedVisitorData = vd
                vd
            }
        } catch (_: Exception) {
            ""
        }
    }

    fun searchYouTube(query: String) {
        val cleanQuery = query.trim().replace(Regex("\\s+"), " ")
        ytSearchGeneration++
        val gen = ytSearchGeneration
        ytSearchState = JSONObject().apply {
            put("status", "loading")
            put("query", cleanQuery)
            put("generation", gen)
            put("revision", ytSearchRevision.incrementAndGet())
            put("items", JSONArray())
        }
        scope.launch {
            if (getNetworkType() == "none") {
                ytSearchState = JSONObject().apply {
                    put("status", "error")
                    put("query", cleanQuery)
                    put("generation", gen)
                    put("revision", ytSearchRevision.incrementAndGet())
                    put("error", "Không có kết nối mạng (Wi-Fi / 4G). Kiểm tra lại mạng nhé.")
                    put("items", JSONArray())
                }
                return@launch
            }

            val errors = mutableListOf<String>()
            var finalItems = JSONArray()

            // Tầng 0 (Ưu tiên số 1): Tìm kiếm trực tiếp qua Android System WebView thật của máy (m.youtube.com)
            try {
                val provider = webViewSearchProvider
                if (provider != null) {
                    finalItems = provider(cleanQuery)
                }
            } catch (e: Exception) {
                errors.add("WebView:${e.javaClass.simpleName}(${e.message?.take(45)})")
            }

            // Tầng 1 (Dự phòng 1): NewPipeExtractor
            if (finalItems.length() == 0) {
                try {
                    finalItems = searchViaNewPipeSafe(cleanQuery)
                } catch (e: Exception) {
                    errors.add("T1:${e.javaClass.simpleName}(${e.message?.take(45)})")
                }
            }

            // Tầng 2: InnerTube API (WEB & WEB_REMIX) kèm visitorData động lấy trực tiếp từ YouTube
            if (finalItems.length() == 0) {
                try {
                    finalItems = searchViaInnerTubeWithVisitor(cleanQuery, "WEB")
                    if (finalItems.length() == 0) {
                        finalItems = searchViaInnerTubeWithVisitor(cleanQuery, "WEB_REMIX")
                    }
                } catch (e: Exception) {
                    errors.add("T2:${e.javaClass.simpleName}(${e.message?.take(45)})")
                }
            }

            // Tầng 3: Bóc tách cân bằng ngoặc JSON ytInitialData từ trang tìm kiếm YouTube
            if (finalItems.length() == 0) {
                try {
                    finalItems = searchViaYouTubeHtml(cleanQuery)
                } catch (e: Exception) {
                    errors.add("T3:${e.javaClass.simpleName}(${e.message?.take(45)})")
                }
            }

            if (finalItems.length() > 0) {
                val resultState = JSONObject().apply {
                    put("status", "done")
                    put("query", cleanQuery)
                    put("generation", gen)
                    put("revision", ytSearchRevision.incrementAndGet())
                    put("items", finalItems)
                    put("more", false)
                }
                ytSearchState = resultState

                if (prefs.getBoolean("saveSearchHistory", true)) {
                    val key = UUID.randomUUID().toString().take(8)
                    cachedSearchResults[key] = JSONObject(resultState.toString()).put("cached", true)
                    synchronized(this@MusicCoreEngine) {
                        searchHistoryEntries.removeAll { it.optString("query").equals(cleanQuery, ignoreCase = true) }
                        val compactItems = JSONArray()
                        for (idx in 0 until minOf(finalItems.length(), 15)) {
                            compactItems.put(finalItems.getJSONObject(idx))
                        }
                        val compactState = JSONObject().apply {
                            put("status", "done")
                            put("query", cleanQuery)
                            put("items", compactItems)
                            put("more", false)
                            put("cached", true)
                        }
                        searchHistoryEntries.add(0, JSONObject().apply {
                            put("key", key)
                            put("query", cleanQuery)
                            put("count", finalItems.length())
                            put("saved", System.currentTimeMillis())
                            put("cachedState", compactState)
                        })
                        while (searchHistoryEntries.size > 20) searchHistoryEntries.removeAt(searchHistoryEntries.size - 1)
                    }
                    saveDb()
                }
            } else {
                val diag = if (errors.isNotEmpty()) " [${errors.joinToString(" | ")}]" else " [0 kết quả]"
                ytSearchState = JSONObject().apply {
                    put("status", "error")
                    put("query", cleanQuery)
                    put("generation", gen)
                    put("revision", ytSearchRevision.incrementAndGet())
                    put("error", "Không tìm thấy \"$cleanQuery\"$diag")
                    put("items", JSONArray())
                }
            }
        }
    }

    private fun searchViaInnerTubeWithVisitor(query: String, clientName: String): JSONArray {
        val arr = JSONArray()
        val visitorData = fetchLiveVisitorData()
        val isMusic = clientName == "WEB_REMIX"
        val clientVer = if (isMusic) "1.20250201.01.00" else "2.20250201.01.00"
        val host = if (isMusic) "https://music.youtube.com/youtubei/v1/search?prettyPrint=false" else "https://www.youtube.com/youtubei/v1/search?prettyPrint=false"

        val clientObj = JSONObject().apply {
            put("clientName", clientName)
            put("clientVersion", clientVer)
            put("hl", "vi")
            put("gl", "VN")
            if (visitorData.isNotEmpty()) put("visitorData", visitorData)
        }
        val payload = JSONObject().apply {
            put("context", JSONObject().put("client", clientObj))
            put("query", query)
        }

        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val reqBuilder = Request.Builder()
            .url(host)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
            .header("Origin", if (isMusic) "https://music.youtube.com" else "https://www.youtube.com")
            .header("Content-Type", "application/json")
            .post(body)

        if (visitorData.isNotEmpty()) {
            reqBuilder.header("X-Goog-Visitor-Id", visitorData)
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
            val raw = resp.body?.string() ?: throw Exception("Body rỗng")
            val root = JSONObject(raw)
            collectVideosRecursive(root, arr, mutableSetOf())
        }
        return arr
    }

    private fun searchViaNewPipeSafe(query: String): JSONArray {
        val arr = JSONArray()
        val service = ServiceList.YouTube
        val extractor = service.getSearchExtractor(query)
        extractor.fetchPage()
        for (item in extractor.initialPage.items) {
            try {
                if (item is StreamInfoItem) {
                    val url = item.url ?: continue
                    val vidId = extractYoutubeId(url)
                    val durSec = item.duration
                    arr.put(JSONObject().apply {
                        put("id", vidId)
                        put("url", url)
                        put("title", item.name ?: "Video YouTube")
                        put("artist", item.uploaderName ?: "YouTube")
                        put("duration", if (durSec > 0) durSec * 1000L else 0L)
                        put("downloadable", durSec > 0)
                        put("reason", if (durSec <= 0) "Phát trực tiếp" else "")
                    })
                }
            } catch (_: Exception) {}
        }
        return arr
    }

    private fun searchViaYouTubeHtml(query: String): JSONArray {
        val arr = JSONArray()
        val encoded = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://www.youtube.com/results?search_query=$encoded")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
            .header("Accept-Language", "vi-VN,vi;q=0.9,en-US;q=0.8")
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
            val html = resp.body?.string() ?: throw Exception("HTML rỗng")
            val marker = "var ytInitialData = "
            val idx = html.indexOf(marker)
            if (idx < 0) throw Exception("No ytInitialData")
            val jsonStr = extractBalancedJsonObject(html, idx + marker.length)
                ?: throw Exception("Unbalanced ytInitialData")
            val root = JSONObject(jsonStr)
            collectVideosRecursive(root, arr, mutableSetOf())
        }
        return arr
    }

    private fun extractBalancedJsonObject(text: String, startFrom: Int): String? {
        val openIdx = text.indexOf('{', startFrom)
        if (openIdx < 0) return null
        var depth = 0
        var inString = false
        var escape = false
        for (i in openIdx until text.length) {
            val c = text[i]
            if (escape) {
                escape = false
                continue
            }
            if (c == '\\') {
                escape = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == '{') depth++
                else if (c == '}') {
                    depth--
                    if (depth == 0) return text.substring(openIdx, i + 1)
                }
            }
        }
        return null
    }

    private fun collectVideosRecursive(node: Any?, out: JSONArray, seenIds: MutableSet<String>) {
        if (out.length() >= 30 || node == null) return
        when (node) {
            is JSONObject -> {
                val vr = node.optJSONObject("videoRenderer") ?: node.optJSONObject("compactVideoRenderer")
                if (vr != null) {
                    val vidId = vr.optString("videoId")
                    if (vidId.isNotEmpty() && seenIds.add(vidId)) {
                        val title = extractRunsText(vr.optJSONObject("title"))
                            .ifBlank { vr.optJSONObject("title")?.optString("simpleText") ?: "" }
                            .ifBlank { "Video YouTube" }
                        val artist = extractRunsText(vr.optJSONObject("ownerText"))
                            .ifBlank { extractRunsText(vr.optJSONObject("longBylineText")) }
                            .ifBlank { extractRunsText(vr.optJSONObject("shortBylineText")) }
                            .ifBlank { "YouTube" }
                        val lenText = vr.optJSONObject("lengthText")?.optString("simpleText")
                            ?: extractRunsText(vr.optJSONObject("lengthText"))
                        val durMs = parseDurationTextToMs(lenText)

                        out.put(JSONObject().apply {
                            put("id", vidId)
                            put("url", "https://www.youtube.com/watch?v=$vidId")
                            put("title", title)
                            put("artist", artist)
                            put("duration", durMs)
                            put("downloadable", durMs > 0L)
                            put("reason", if (durMs <= 0L) "Phát trực tiếp" else "")
                        })
                    }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k != "videoRenderer" && k != "compactVideoRenderer") {
                        collectVideosRecursive(node.opt(k), out, seenIds)
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    collectVideosRecursive(node.opt(i), out, seenIds)
                }
            }
        }
    }

    private fun extractRunsText(obj: JSONObject?): String {
        val runs = obj?.optJSONArray("runs") ?: return ""
        return buildString {
            for (i in 0 until runs.length()) {
                append(runs.optJSONObject(i)?.optString("text") ?: "")
            }
        }
    }

    private fun parseDurationTextToMs(text: String): Long {
        if (text.isBlank()) return 0L
        val parts = text.trim().split(":").mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60L + parts[1]) * 1000L
            3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
            else -> 0L
        }
    }

    fun restoreSearchHistory(key: String): Boolean {
        val cached = cachedSearchResults[key]
        if (cached != null && (cached.optJSONArray("items")?.length() ?: 0) > 0) {
            ytSearchGeneration++
            ytSearchState = JSONObject(cached.toString()).apply {
                put("status", "done")
                put("generation", ytSearchGeneration)
                put("revision", ytSearchRevision.incrementAndGet())
            }
            return true
        }
        val entry = synchronized(this) { searchHistoryEntries.find { it.optString("key") == key } }
        val entryCached = entry?.optJSONObject("cachedState")
        if (entryCached != null && (entryCached.optJSONArray("items")?.length() ?: 0) > 0) {
            cachedSearchResults[key] = JSONObject(entryCached.toString()).put("cached", true)
            ytSearchGeneration++
            ytSearchState = JSONObject(entryCached.toString()).apply {
                put("status", "done")
                put("generation", ytSearchGeneration)
                put("revision", ytSearchRevision.incrementAndGet())
            }
            return true
        }
        val q = entry?.optString("query")?.trim() ?: ""
        if (q.isNotEmpty()) {
            searchYouTube(q)
            return true
        }
        return false
    }

    fun clearYouTubeSearch() {
        ytSearchGeneration++
        ytSearchState = JSONObject().apply {
            put("status", "idle")
            put("query", "")
            put("generation", ytSearchGeneration)
            put("revision", ytSearchRevision.incrementAndGet())
            put("items", JSONArray())
        }
    }

    fun getYouTubeSearchState(afterRev: Int): JSONObject {
        val curRev = ytSearchState.optInt("revision", 0)
        if (curRev == afterRev) {
            return JSONObject().put("ok", true).put("unchanged", true)
        }
        return JSONObject(ytSearchState.toString()).put("ok", true)
    }

    // --- TẢI TỐC ĐỘ CAO (ĐA LUỒNG CHUNKED RANGE 4x) & BÓC TÁCH ÂM THANH TRỰC TIẾP ---
    private suspend fun downloadStreamFast(streamUrl: String, destFile: File, jobId: String, title: String) {
        val headReq = Request.Builder()
            .url(streamUrl)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            .header("Range", "bytes=0-0")
            .build()

        var totalBytes = -1L
        var supportsRange = false
        httpClient.newCall(headReq).execute().use { resp ->
            if (resp.code == 206) {
                supportsRange = true
                val contentRange = resp.header("Content-Range") ?: ""
                totalBytes = contentRange.substringAfterLast("/").toLongOrNull() ?: -1L
            } else if (resp.isSuccessful) {
                totalBytes = resp.body?.contentLength() ?: -1L
            }
        }

        if (supportsRange && totalBytes > 1024 * 1024L) {
            // Chia làm 4 luồng tải song song (1MB mỗi phân đoạn) để vượt giới hạn bóp băng thông YouTube trên Wi-Fi & 4G/5G
            RandomAccessFile(destFile, "rw").use { raf -> raf.setLength(totalBytes) }
            val downloadedAtomic = AtomicLong(0L)
            val chunkSize = 1024 * 1024L // 1MB per chunk
            val ranges = mutableListOf<Pair<Long, Long>>()
            var start = 0L
            while (start < totalBytes) {
                val end = minOf(start + chunkSize - 1, totalBytes - 1)
                ranges.add(start to end)
                start = end + 1
            }

            // Chạy tối đa 4 luồng song song
            val workers = 4
            val chunkQueues = Array(workers) { mutableListOf<Pair<Long, Long>>() }
            ranges.forEachIndexed { idx, pair -> chunkQueues[idx % workers].add(pair) }

            chunkQueues.map { queue ->
                scope.async(Dispatchers.IO) {
                    for ((s, e) in queue) {
                        val rangeReq = Request.Builder()
                            .url(streamUrl)
                            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                            .header("Range", "bytes=$s-$e")
                            .build()
                        httpClient.newCall(rangeReq).execute().use { r ->
                            if (!r.isSuccessful && r.code != 206) throw Exception("HTTP ${r.code}")
                            val bytes = r.body?.bytes() ?: throw Exception("Luồng trống")
                            RandomAccessFile(destFile, "rw").use { raf ->
                                raf.seek(s)
                                raf.write(bytes)
                            }
                            val cur = downloadedAtomic.addAndGet(bytes.size.toLong())
                            val pct = 30 + ((cur * 60) / totalBytes).toInt().coerceIn(0, 60)
                            addOrUpdateJob(jobId, "downloading", "Đang tải tốc độ cao: $title ($pct%)", pct)
                        }
                    }
                }
            }.awaitAll()
        } else {
            // Tải đơn luồng với buffer 64KB
            val req = Request.Builder()
                .url(streamUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
                val len = resp.body?.contentLength() ?: -1L
                resp.body?.byteStream()?.use { input ->
                    FileOutputStream(destFile).use { output ->
                        val buf = ByteArray(65536)
                        var read: Int
                        var downloaded = 0L
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                            downloaded += read
                            if (len > 0) {
                                val pct = 30 + ((downloaded * 60) / len).toInt().coerceIn(0, 60)
                                addOrUpdateJob(jobId, "downloading", "Đang tải: $title ($pct%)", pct)
                            }
                        }
                    }
                }
            }
        }
    }

    fun downloadFromYouTube(url: String, mediaType: String, height: Int, category: String = "music") {
        val jobId = UUID.randomUUID().toString().take(8)
        addOrUpdateJob(jobId, "extracting", "Đang kết nối luồng tốc độ cao...", 10, url = url, mediaType = mediaType, height = height, category = category)
        scope.launch {
            try {
                val info = StreamInfo.getInfo(ServiceList.YouTube, url)
                val title = info.name ?: "YouTube_Track"
                val artist = info.uploaderName ?: "YouTube"
                val durMs = info.duration * 1000L
                val id = UUID.randomUUID().toString().replace("-", "").take(12)

                addOrUpdateJob(jobId, "downloading", "Đang tải: $title", 30, title = title, url = url, mediaType = mediaType, height = height, category = category)

                val streamUrl: String
                val ext: String
                if (mediaType == "video") {
                    val bestVid = info.videoStreams
                        .filter { it.format?.suffix == "mp4" }
                        .minByOrNull { kotlin.math.abs(it.height - height) }
                        ?: info.videoStreams.firstOrNull()
                        ?: throw Exception("Không tìm thấy luồng video MP4")
                    streamUrl = bestVid.content
                    ext = "mp4"
                } else {
                    // Bóc tách trực tiếp luồng âm thanh gốc (M4A/AAC bitrate cao nhất) -> nhanh gấp 10 lần so với tải video rồi convert
                    val bestAud = info.audioStreams
                        .filter { it.format?.suffix == "m4a" }
                        .maxByOrNull { it.averageBitrate }
                        ?: info.audioStreams.maxByOrNull { it.averageBitrate }
                        ?: throw Exception("Không tìm thấy luồng âm thanh")
                    streamUrl = bestAud.content
                    ext = bestAud.format?.suffix ?: "m4a"
                }

                val destFile = File(getMediaDir(), "$id.$ext")
                downloadStreamFast(streamUrl, destFile, jobId, title)

                var hasCover = false
                val thumbUrl = info.thumbnails.maxByOrNull { it.width }?.url
                if (!thumbUrl.isNullOrEmpty()) {
                    try {
                        httpClient.newCall(Request.Builder().url(thumbUrl).build()).execute().use { r ->
                            if (r.isSuccessful) {
                                r.body?.bytes()?.let {
                                    File(getCoverDir(), "$id.jpg").writeBytes(it)
                                    hasCover = true
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }

                val track = JSONObject().apply {
                    put("id", id)
                    put("title", title)
                    put("artist", artist)
                    put("duration", durMs)
                    put("bytes", destFile.length())
                    put("filePath", destFile.absolutePath)
                    put("mediaType", mediaType)
                    put("category", category)
                    put("height", height)
                    put("favorite", false)
                    put("deleted", 0L)
                    put("cover", hasCover)
                    put("coverVersion", 1)
                    put("playbackSpeed", 1.0)
                    put("resumePosition", 0L)
                    put("created", System.currentTimeMillis())
                    put("playlists", JSONArray())
                }
                synchronized(this@MusicCoreEngine) { tracks.add(0, track) }
                saveDb()
                addOrUpdateJob(jobId, "done", "Đã lưu xong: $title", 100, title = title, url = url)
            } catch (e: Exception) {
                addOrUpdateJob(jobId, "error", "Lỗi tải: ${e.message}", 0, url = url, mediaType = mediaType, height = height, category = category)
            }
        }
    }

    fun retryJob(jobId: String) {
        val job = synchronized(this) { jobs.find { it.optString("id") == jobId } } ?: return
        val url = job.optString("url")
        if (url.isEmpty()) return
        val mediaType = job.optString("mediaType", "audio")
        val height = job.optInt("height", 720)
        val category = job.optString("category", "music")
        synchronized(this) { jobs.removeAll { it.optString("id") == jobId } }
        downloadFromYouTube(url, mediaType, height, category)
    }

    fun getLyricsState(trackId: String): JSONObject {
        lyricsCache[trackId]?.let { return it }
        val file = File(getCoverDir(), "lyrics_$trackId.json")
        if (file.exists()) {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            lyricsCache[trackId] = obj
            return obj
        }
        return JSONObject().put("ok", true).put("synced", "").put("plain", "").put("offset", 0)
    }

    fun saveLyricsForTrack(trackId: String, syncedOrPlain: String, source: String) {
        val isSynced = syncedOrPlain.contains("[0")
        val obj = JSONObject().apply {
            put("ok", true)
            put("synced", if (isSynced) syncedOrPlain else "")
            put("plain", if (!isSynced) syncedOrPlain else "")
            put("source", source)
            put("offset", getLyricsState(trackId).optInt("offset", 0))
        }
        lyricsCache[trackId] = obj
        File(getCoverDir(), "lyrics_$trackId.json").writeText(obj.toString(), Charsets.UTF_8)
        revision.incrementAndGet()
    }

    fun lookupLyricsOnline(trackId: String, title: String, artist: String, searchList: Boolean) {
        val loading = JSONObject().put("ok", true).put("status", "loading")
        lyricsCache[trackId] = loading
        scope.launch {
            try {
                val qTitle = URLEncoder.encode(title.trim(), "UTF-8")
                val qArtist = URLEncoder.encode(artist.trim(), "UTF-8")
                val apiUrl = if (searchList) {
                    "https://lrclib.net/api/search?track_name=$qTitle&artist_name=$qArtist"
                } else {
                    "https://lrclib.net/api/search?q=${URLEncoder.encode("$title $artist".trim(), "UTF-8")}"
                }
                val req = Request.Builder()
                    .url(apiUrl)
                    .header("User-Agent", "MyMusicAndroid/2.1")
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string() ?: "[]"
                    val arr = JSONArray(body)
                    if (arr.length() == 0) {
                        lyricsCache[trackId] = JSONObject().put("ok", true).put("error", "Không tìm thấy lời trên LRCLIB.")
                        return@use
                    }
                    if (searchList) {
                        lastLyricsSearchResults[trackId] = arr
                        val rows = JSONArray()
                        for (i in 0 until minOf(arr.length(), 15)) {
                            val item = arr.getJSONObject(i)
                            rows.put(JSONObject().apply {
                                put("index", i)
                                put("title", item.optString("trackName"))
                                put("artist", item.optString("artistName"))
                                put("duration", (item.optDouble("duration", 0.0) * 1000).toLong())
                                put("synced", item.optString("syncedLyrics").isNotEmpty())
                            })
                        }
                        lyricsCache[trackId] = JSONObject().put("ok", true).put("results", rows)
                    } else {
                        val first = arr.getJSONObject(0)
                        val synced = first.optString("syncedLyrics")
                        val plain = first.optString("plainLyrics")
                        saveLyricsForTrack(trackId, synced.ifEmpty { plain }, "LRCLIB")
                    }
                }
            } catch (e: Exception) {
                lyricsCache[trackId] = JSONObject().put("ok", true).put("error", "Lỗi tìm lời: ${e.message}")
            }
        }
    }

    fun pickLyricsResult(trackId: String, index: Int): Boolean {
        val arr = lastLyricsSearchResults[trackId] ?: return false
        if (index !in 0 until arr.length()) return false
        val item = arr.getJSONObject(index)
        val synced = item.optString("syncedLyrics")
        val plain = item.optString("plainLyrics")
        saveLyricsForTrack(trackId, synced.ifEmpty { plain }, "LRCLIB")
        return true
    }

    // --- HỆ THỐNG SAO LƯU & KHÔI PHỤC ZIP ---
    private var backupStateObj = JSONObject().apply {
        put("ok", true)
        put("phase", "idle")
        put("busy", false)
        put("message", "Chưa có tác vụ đang chạy.")
    }
    private var pendingRestoreZipUri: Uri? = null

    fun getBackupState(): JSONObject = JSONObject(backupStateObj.toString()).put("ok", true)

    fun cancelBackup() {
        pendingRestoreZipUri = null
        backupStateObj = JSONObject().apply {
            put("ok", true)
            put("phase", "idle")
            put("busy", false)
            put("message", "Đã hủy tác vụ.")
        }
    }

    fun createBackupToUri(destUri: Uri, fullMode: Boolean) {
        backupStateObj = JSONObject().apply {
            put("ok", true)
            put("phase", "creating")
            put("busy", true)
            put("message", "Đang đóng gói bản sao lưu ZIP...")
        }
        scope.launch {
            try {
                var totalBytes = 0L
                context.contentResolver.openOutputStream(destUri)?.use { os ->
                    ZipOutputStream(BufferedOutputStream(os)).use { zos ->
                        val manifest = JSONObject().apply {
                            put("version", 2)
                            put("mode", if (fullMode) "full" else "metadata")
                            put("createdAt", System.currentTimeMillis())
                            synchronized(this@MusicCoreEngine) {
                                val tArr = JSONArray()
                                tracks.filter { it.optLong("deleted", 0L) == 0L }.forEach { tArr.put(it) }
                                val pArr = JSONArray()
                                playlists.forEach { pArr.put(it) }
                                put("tracks", tArr)
                                put("playlists", pArr)
                            }
                        }
                        val manifestBytes = manifest.toString(2).toByteArray(Charsets.UTF_8)
                        zos.putNextEntry(ZipEntry("manifest.json"))
                        zos.write(manifestBytes)
                        zos.closeEntry()
                        totalBytes += manifestBytes.size

                        getCoverDir().listFiles()?.forEach { f ->
                            if (f.isFile) {
                                zos.putNextEntry(ZipEntry("meta/${f.name}"))
                                f.inputStream().use { it.copyTo(zos) }
                                zos.closeEntry()
                                totalBytes += f.length()
                            }
                        }

                        if (fullMode) {
                            val activeTracks = synchronized(this@MusicCoreEngine) {
                                tracks.filter { it.optLong("deleted", 0L) == 0L }.map { it.optString("filePath") }
                            }
                            for (path in activeTracks) {
                                val f = File(path)
                                if (f.exists() && f.isFile) {
                                    zos.putNextEntry(ZipEntry("media/${f.name}"))
                                    f.inputStream().use { it.copyTo(zos) }
                                    zos.closeEntry()
                                    totalBytes += f.length()
                                    backupStateObj.put("bytes", totalBytes)
                                }
                            }
                        }
                    }
                }
                backupStateObj = JSONObject().apply {
                    put("ok", true)
                    put("phase", "done")
                    put("busy", false)
                    put("bytes", totalBytes)
                    put("message", "Đã tạo bản sao lưu thành công!")
                }
            } catch (e: Exception) {
                backupStateObj = JSONObject().apply {
                    put("ok", true)
                    put("phase", "error")
                    put("busy", false)
                    put("message", "Lỗi tạo sao lưu: ${e.message}")
                }
            }
        }
    }

    fun inspectBackupFromUri(zipUri: Uri) {
        pendingRestoreZipUri = zipUri
        backupStateObj = JSONObject().apply {
            put("ok", true)
            put("phase", "inspecting")
            put("busy", true)
            put("message", "Đang kiểm tra tệp sao lưu ZIP...")
        }
        scope.launch {
            try {
                var manifestJson: JSONObject? = null
                var zipBytes = 0L
                context.contentResolver.openInputStream(zipUri)?.use { input ->
                    ZipInputStream(BufferedInputStream(input)).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (entry.name.endsWith("manifest.json")) {
                                val text = zis.bufferedReader(Charsets.UTF_8).readText()
                                manifestJson = JSONObject(text)
                            } else {
                                zipBytes += entry.size.coerceAtLeast(0L)
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                }
                val m = manifestJson ?: throw Exception("Tệp ZIP không phải bản sao lưu hợp lệ của My Music.")
                val count = m.optJSONArray("tracks")?.length() ?: 0
                val mode = m.optString("mode", "full")

                backupStateObj = JSONObject().apply {
                    put("ok", true)
                    put("phase", "preview")
                    put("busy", false)
                    put("mode", mode)
                    put("count", count)
                    put("bytes", zipBytes)
                    put("message", "Sẵn sàng khôi phục $count mục từ bản sao lưu.")
                }
            } catch (e: Exception) {
                pendingRestoreZipUri = null
                backupStateObj = JSONObject().apply {
                    put("ok", true)
                    put("phase", "error")
                    put("busy", false)
                    put("message", "Lỗi đọc file ZIP: ${e.message}")
                }
            }
        }
    }

    fun executeBackupRestore() {
        val zipUri = pendingRestoreZipUri ?: return
        backupStateObj = JSONObject().apply {
            put("ok", true)
            put("phase", "restoring")
            put("busy", true)
            put("message", "Đang khôi phục nhạc và hình ảnh...")
        }
        scope.launch {
            try {
                var manifestJson: JSONObject? = null
                context.contentResolver.openInputStream(zipUri)?.use { input ->
                    ZipInputStream(BufferedInputStream(input)).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) {
                                val entryName = entry.name
                                val baseName = File(entryName).name
                                val ext = baseName.substringAfterLast(".", "").lowercase()

                                when {
                                    entryName.endsWith("manifest.json") -> {
                                        manifestJson = JSONObject(zis.bufferedReader(Charsets.UTF_8).readText())
                                    }
                                    ext in listOf("jpg", "jpeg", "png", "webp") -> {
                                        val idOnly = baseName.substringBeforeLast(".")
                                        val outFile = File(getCoverDir(), "$idOnly.jpg")
                                        FileOutputStream(outFile).use { zis.copyTo(it) }
                                    }
                                    baseName.startsWith("lyrics_") && ext == "json" -> {
                                        val outFile = File(getCoverDir(), baseName)
                                        FileOutputStream(outFile).use { zis.copyTo(it) }
                                    }
                                    ext in listOf("mp3", "m4a", "mp4", "flac", "wav", "ogg", "webm", "opus", "aac") -> {
                                        val outFile = File(getMediaDir(), baseName)
                                        FileOutputStream(outFile).use { zis.copyTo(it) }
                                    }
                                }
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                }

                val m = manifestJson ?: throw Exception("Thiếu dữ liệu manifest.json")
                val inTracks = m.optJSONArray("tracks") ?: JSONArray()
                val inPlaylists = m.optJSONArray("playlists") ?: JSONArray()
                var restoredCount = 0

                synchronized(this@MusicCoreEngine) {
                    val existingPlIds = playlists.map { it.optString("id") }.toMutableSet()
                    for (i in 0 until inPlaylists.length()) {
                        val pl = inPlaylists.getJSONObject(i)
                        if (existingPlIds.add(pl.optString("id"))) {
                            playlists.add(pl)
                        }
                    }

                    val existingTrackIds = tracks.map { it.optString("id") }.toMutableSet()
                    for (i in 0 until inTracks.length()) {
                        val t = inTracks.getJSONObject(i)
                        val id = t.optString("id")
                        val oldPath = t.optString("filePath")

                        val finalFile = findMediaFileByIdOrName(id, oldPath)
                            ?: if (oldPath.isNotEmpty() && File(oldPath).exists()) File(oldPath) else null

                        if (finalFile != null && finalFile.exists() && finalFile.length() > 0L) {
                            val coverFile = File(getCoverDir(), "$id.jpg")
                            val hasCover = coverFile.exists() || extractEmbeddedCover(finalFile, id)

                            val existing = tracks.find { it.optString("id") == id }
                            if (existing != null) {
                                existing.put("filePath", finalFile.absolutePath)
                                existing.put("deleted", 0L)
                                existing.put("cover", hasCover)
                                existing.put("coverVersion", existing.optInt("coverVersion", 1) + 1)
                            } else {
                                t.put("filePath", finalFile.absolutePath)
                                t.put("deleted", 0L)
                                t.put("cover", hasCover)
                                t.put("coverVersion", t.optInt("coverVersion", 1) + 1)
                                if (!t.has("category")) t.put("category", "music")
                                tracks.add(t)
                                existingTrackIds.add(id)
                                restoredCount++
                            }
                        }
                    }
                }
                saveDb()
                pendingRestoreZipUri = null
                backupStateObj = JSONObject().apply {
                    put("ok", true)
                    put("phase", "done")
                    put("busy", false)
                    put("message", "Đã khôi phục thành công $restoredCount mục (kèm nhạc & hình ảnh) vào thư viện!")
                }
            } catch (e: Exception) {
                backupStateObj = JSONObject().apply {
                    put("ok", true)
                    put("phase", "error")
                    put("busy", false)
                    put("message", "Lỗi khôi phục: ${e.message}")
                }
            }
        }
    }


    // --- STUDIO MINI: ĐỌC DẠNG SÓNG & CẮT ÂM THANH TỐC ĐỘ CAO ---
    fun generateWaveformPeaks(trackId: String) {
        scope.launch {
            try {
                val track = synchronized(this@MusicCoreEngine) { tracks.find { it.optString("id") == trackId } } ?: return@launch
                val file = File(track.optString("filePath"))
                if (!file.exists()) return@launch
                val size = file.length().coerceAtLeast(1L)
                val peaks = JSONArray()
                val sampleCount = 100
                val step = (size / sampleCount).coerceAtLeast(1L)
                java.io.RandomAccessFile(file, "r").use { raf ->
                    val buf = ByteArray(256)
                    for (i in 0 until sampleCount) {
                        val pos = (i * step).coerceAtMost(size - 1)
                        raf.seek(pos)
                        val read = raf.read(buf)
                        var maxAmp = 250
                        for (b in 0 until read) {
                            val v = kotlin.math.abs(buf[b].toInt()) * 7
                            if (v > maxAmp) maxAmp = v.coerceAtMost(980)
                        }
                        peaks.put(maxAmp)
                    }
                }
                synchronized(this@MusicCoreEngine) {
                    track.put("peaks", peaks)
                    track.put("wave", 1)
                }
                revision.incrementAndGet()
            } catch (_: Exception) {}
        }
    }

    fun trimAudioTrack(trackId: String, startMs: Long, endMs: Long, newTitle: String) {
        val jobId = UUID.randomUUID().toString().take(8)
        addOrUpdateJob(jobId, "converting", "Đang cắt âm thanh...", 25, title = newTitle)
        scope.launch {
            try {
                val srcTrack = synchronized(this@MusicCoreEngine) { tracks.find { it.optString("id") == trackId } }
                    ?: throw Exception("Không tìm thấy bài gốc")
                val srcFile = File(srcTrack.optString("filePath"))
                if (!srcFile.exists()) throw Exception("Tệp gốc không tồn tại")

                val newId = UUID.randomUUID().toString().replace("-", "").take(12)
                val ext = srcFile.extension.ifBlank { "m4a" }
                val outExt = if (ext in listOf("m4a", "mp4", "aac")) "m4a" else ext
                val destFile = File(getMediaDir(), "$newId.$outExt")

                val extractor = android.media.MediaExtractor()
                extractor.setDataSource(srcFile.absolutePath)
                var audioTrackIdx = -1
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(android.media.MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        audioTrackIdx = i
                        break
                    }
                }
                if (audioTrackIdx < 0) {
                    extractor.release()
                    throw Exception("Không tìm thấy luồng âm thanh trong tệp")
                }

                extractor.selectTrack(audioTrackIdx)
                val format = extractor.getTrackFormat(audioTrackIdx)
                val muxer = android.media.MediaMuxer(destFile.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val writeTrackIdx = muxer.addTrack(format)
                muxer.start()

                val startUs = startMs * 1000L
                val endUs = endMs * 1000L
                extractor.seekTo(startUs, android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC)

                val maxBufSize = if (format.containsKey(android.media.MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    format.getInteger(android.media.MediaFormat.KEY_MAX_INPUT_SIZE)
                } else 256 * 1024
                val buffer = java.nio.ByteBuffer.allocate(maxBufSize)
                val bufferInfo = android.media.MediaCodec.BufferInfo()

                while (true) {
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    val sampleTime = extractor.sampleTime
                    if (sampleTime > endUs) break
                    if (sampleTime >= startUs) {
                        bufferInfo.offset = 0
                        bufferInfo.size = sampleSize
                        bufferInfo.presentationTimeUs = sampleTime - startUs
                        bufferInfo.flags = extractor.sampleFlags
                        muxer.writeSampleData(writeTrackIdx, buffer, bufferInfo)
                    }
                    extractor.advance()
                }

                muxer.stop()
                muxer.release()
                extractor.release()

                val oldCover = File(getCoverDir(), "$trackId.jpg")
                var hasCover = false
                if (oldCover.exists()) {
                    oldCover.copyTo(File(getCoverDir(), "$newId.jpg"), overwrite = true)
                    hasCover = true
                }

                val trimmedObj = JSONObject().apply {
                    put("id", newId)
                    put("title", newTitle.ifBlank { srcTrack.optString("title") + " (đã cắt)" })
                    put("artist", srcTrack.optString("artist"))
                    put("duration", (endMs - startMs).coerceAtLeast(500L))
                    put("bytes", destFile.length())
                    put("filePath", destFile.absolutePath)
                    put("mediaType", "audio")
                    put("category", srcTrack.optString("category", "music"))
                    put("favorite", false)
                    put("deleted", 0L)
                    put("cover", hasCover)
                    put("coverVersion", 1)
                    put("playbackSpeed", 1.0)
                    put("resumePosition", 0L)
                    put("created", System.currentTimeMillis())
                    put("playlists", JSONArray())
                }
                synchronized(this@MusicCoreEngine) { tracks.add(0, trimmedObj) }
                saveDb()
                addOrUpdateJob(jobId, "done", "Đã cắt xong: ${trimmedObj.optString("title")}", 100, title = trimmedObj.optString("title"))
            } catch (e: Exception) {
                addOrUpdateJob(jobId, "error", "Lỗi cắt âm thanh: ${e.message}", 0)
            }
        }
    }

    @Synchronized
    private fun addOrUpdateJob(
        id: String,
        status: String,
        message: String,
        progress: Int,
        title: String = "",
        url: String = "",
        mediaType: String = "audio",
        height: Int = 720,
        category: String = "music"
    ) {
        val existing = jobs.find { it.optString("id") == id }
        if (existing != null) {
            existing.put("status", status)
            existing.put("message", message)
            existing.put("progress", progress)
            if (title.isNotEmpty()) existing.put("title", title)
            if (url.isNotEmpty()) existing.put("url", url)
        } else {
            jobs.add(JSONObject().apply {
                put("id", id)
                put("status", status)
                put("message", message)
                put("progress", progress)
                if (title.isNotEmpty()) put("title", title)
                if (url.isNotEmpty()) put("url", url)
                put("mediaType", mediaType)
                put("height", height)
                put("category", category)
            })
        }
        revision.incrementAndGet()
    }

    fun getNetworkType(): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return "none"
        val caps = cm.getNetworkCapabilities(net) ?: return "none"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
            else -> "wifi"
        }
    }

    fun getClipboardText(): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: ""
    }

    private fun extractYoutubeId(url: String): String {
        val idxV = url.indexOf("v=")
        if (idxV >= 0 && idxV + 13 <= url.length) return url.substring(idxV + 2, idxV + 13)
        val idxBe = url.indexOf("youtu.be/")
        if (idxBe >= 0 && idxBe + 20 <= url.length) return url.substring(idxBe + 9, idxBe + 20)
        return url.hashCode().toString()
    }
}
