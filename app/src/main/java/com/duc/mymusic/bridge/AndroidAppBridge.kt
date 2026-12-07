package com.duc.mymusic.bridge

import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.duc.mymusic.engine.MusicCoreEngine
import com.duc.mymusic.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AndroidAppBridge(
    private val activity: MainActivity,
    private val engine: MusicCoreEngine
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var sleepEndTimeMs: Long = 0L
    private var sleepAfterTrack: Boolean = false
    private var sleepFadeEnabled: Boolean = true

    @JavascriptInterface
    fun invoke(action: String, argsJson: String): String {
        return try {
            val args = if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
            when (action) {
                "state" -> buildStateJson()
                "play" -> handlePlay(args)
                "control" -> handleControl(args)
                "videoPlay" -> handleVideoPlay(args)
                "favorite" -> handleFavorite(args)
                "edit" -> handleEdit(args)
                "category" -> handleCategory(args)
                "playbackSpeed" -> handlePlaybackSpeed(args)
                "trash" -> handleTrash(args)
                "restore" -> handleRestore(args)
                "restoreTracks" -> handleRestoreBatch(args)
                "emptyTrash" -> handleEmptyTrash()
                "bulkTracks" -> handleBulkTracks(args)
                "newPlaylist" -> handleNewPlaylist(args)
                "deletePlaylist" -> handleDeletePlaylist(args)
                "playlistTrack" -> handlePlaylistTrack(args)
                "import" -> { activity.launchAudioPicker(args.optString("category", "music")); ok() }
                "importVideo" -> { activity.launchVideoPicker(args.optString("category", "music")); ok() }
                "cover" -> { activity.launchCoverPicker(args.optString("id")); ok() }
                "export" -> handleExport(args)
                "paste" -> ok().put("text", runOnMainSync { engine.getClipboardText() })
                "suggestionsRequest" -> { engine.requestSearchSuggestions(args.optString("query")); ok() }
                "suggestionsState" -> engine.getSearchSuggestionsState()
                "suggestionsClear" -> { engine.clearSearchSuggestions(); ok() }
                "youtubeSearch" -> { engine.searchYouTube(args.optString("query")); ok() }
                "youtubeSearchState" -> engine.getYouTubeSearchState(args.optInt("after", -1))
                "youtubeSearchClear" -> { engine.clearYouTubeSearch(); ok() }
                "searchHistory" -> buildSearchHistoryJson()
                "searchHistoryRestore" -> JSONObject().put("ok", engine.restoreSearchHistory(args.optString("key")))
                "searchHistoryClear" -> {
                    synchronized(engine) { engine.searchHistoryEntries.clear() }
                    engine.cachedSearchResults.clear()
                    engine.saveDb()
                    ok()
                }
                "download" -> {
                    engine.downloadFromYouTube(
                        args.optString("url"),
                        args.optString("mediaType", "audio"),
                        args.optInt("height", 720),
                        args.optString("category", "music")
                    )
                    ok()
                }
                "retry" -> { engine.retryJob(args.optString("id")); ok() }
                "downloadBatch" -> handleDownloadBatch(args)
                "clearJobHistory" -> {
                    synchronized(engine) {
                        engine.jobs.removeAll { it.optString("status") in listOf("done", "error", "cancelled") }
                    }
                    engine.revision.incrementAndGet()
                    ok()
                }
                "lyricsState" -> engine.getLyricsState(args.optString("id"))
                "lyricsLookup" -> {
                    engine.lookupLyricsOnline(
                        args.optString("id"),
                        args.optString("title"),
                        args.optString("artist"),
                        args.optBoolean("search", false)
                    )
                    ok()
                }
                "lyricsPick" -> {
                    val picked = engine.pickLyricsResult(args.optString("id"), args.optInt("index", 0))
                    JSONObject().put("ok", picked)
                }
                "lyricsPaste" -> {
                    engine.saveLyricsForTrack(args.optString("id"), args.optString("lrc"), "Nhập thủ công")
                    ok()
                }
                "deleteLyrics" -> {
                    val id = args.optString("id")
                    engine.lyricsCache.remove(id)
                    File(engine.getCoverDir(), "lyrics_$id.json").delete()
                    ok()
                }
                "lyricsOffset" -> {
                    val id = args.optString("id")
                    val cur = engine.getLyricsState(id)
                    cur.put("offset", args.optInt("offset", 0))
                    engine.lyricsCache[id] = cur
                    File(engine.getCoverDir(), "lyrics_$id.json").writeText(cur.toString())
                    ok()
                }
                "backupState" -> engine.getBackupState()
                "backupCreate" -> { activity.launchBackupSaver(args.optBoolean("full", true)); ok() }
                "backupInspect" -> { activity.launchBackupPicker(); ok() }
                "backupRestore" -> { engine.executeBackupRestore(); ok() }
                "backupCancel" -> { engine.cancelBackup(); ok() }
                "wave" -> { engine.generateWaveformPeaks(args.optString("track")); ok() }
                "preview" -> handlePlay(args)
                "trim" -> {
                    engine.trimAudioTrack(
                        args.optString("track"),
                        args.optLong("start", 0L),
                        args.optLong("end", 0L),
                        args.optString("title")
                    )
                    ok()
                }
                "sleep" -> handleSleep(args)
                "settings" -> handleSettings(args)
                "background" -> { activity.moveTaskToBack(true); ok() }
                "exitApp" -> { activity.exitCompletely(); ok() }
                else -> ok()
            }.toString()
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Lỗi xử lý").toString()
        }
    }

    private fun ok() = JSONObject().put("ok", true)

    private fun buildSearchHistoryJson(): JSONObject {
        val prefs = activity.getSharedPreferences("my_music_v2_db", 0)
        val arr = JSONArray()
        synchronized(engine) { engine.searchHistoryEntries.forEach { arr.put(it) } }
        return JSONObject().apply {
            put("ok", true)
            put("enabled", prefs.getBoolean("saveSearchHistory", true))
            put("entries", arr)
        }
    }

    private fun buildStateJson(): JSONObject {
        val prefs = activity.getSharedPreferences("my_music_v2_db", 0)
        val playerObj = runOnMainSync {
            val c = activity.mediaController
            val curMediaId = c?.currentMediaItem?.mediaId ?: ""
            val isPlaying = c?.isPlaying ?: false
            val pos = c?.currentPosition ?: 0L
            val dur = c?.duration?.coerceAtLeast(0L) ?: 0L
            val shuffle = c?.shuffleModeEnabled ?: false
            val speed = c?.playbackParameters?.speed?.toDouble() ?: 1.0
            val repeatMode = when (c?.repeatMode) {
                Player.REPEAT_MODE_ALL -> 1
                Player.REPEAT_MODE_ONE -> 2
                else -> 0
            }

            if (curMediaId.isNotEmpty() && pos > 0) {
                synchronized(engine) {
                    engine.tracks.find { it.optString("id") == curMediaId }?.apply {
                        put("resumePosition", pos)
                        put("listenedAt", System.currentTimeMillis())
                    }
                }
                prefs.edit().putString("lastId", curMediaId).putLong("lastPosition", pos).apply()
            }

            if (sleepEndTimeMs > 0) {
                val rem = sleepEndTimeMs - System.currentTimeMillis()
                if (rem <= 0L) {
                    sleepEndTimeMs = 0L
                    c?.volume = 1.0f
                    c?.pause()
                } else if (sleepFadeEnabled && rem <= 30_000L) {
                    c?.volume = (rem / 30_000f).coerceIn(0.05f, 1.0f)
                }
            }

            JSONObject().apply {
                put("id", curMediaId)
                put("playing", isPlaying)
                put("position", pos)
                put("duration", dur)
                put("shuffle", shuffle)
                put("repeatMode", repeatMode)
                put("speed", speed)
                put("sleep", if (sleepEndTimeMs > 0) (sleepEndTimeMs - System.currentTimeMillis()).coerceAtLeast(0L) else 0L)
                put("sleepEnd", sleepAfterTrack)
            }
        }

        val tArr = JSONArray()
        val pArr = JSONArray()
        val jArr = JSONArray()
        synchronized(engine) {
            engine.tracks.forEach { tArr.put(it) }
            engine.playlists.forEach { pArr.put(it) }
            engine.jobs.forEach { jArr.put(it) }
        }

        return JSONObject().apply {
            put("ok", true)
            put("revision", engine.revision.get())
            put("version", com.duc.mymusic.BuildConfig.APP_VERSION_NAME)
            put("tracks", tArr)
            put("playlists", pArr)
            put("jobs", jArr)
            put("player", playerObj)
            put("theme", prefs.getString("theme", "auto"))
            put("librarySort", prefs.getString("librarySort", "titleAsc"))
            put("saveSearchHistory", prefs.getBoolean("saveSearchHistory", true))
            put("wifiOnly", prefs.getBoolean("wifiOnly", false))
            put("reduce", prefs.getBoolean("reduce", false))
            put("network", engine.getNetworkType())
            put("lastId", prefs.getString("lastId", ""))
            put("lastPosition", prefs.getLong("lastPosition", 0L))
        }
    }

    private fun handlePlay(args: JSONObject): JSONObject {
        val idsArr = args.optJSONArray("ids") ?: return ok()
        val startIndex = args.optInt("index", 0)
        val startPos = args.optLong("position", 0L)

        val mediaItems = mutableListOf<MediaItem>()
        var targetSpeed = 1.0f
        var resolvedStartIndex = 0

        synchronized(engine) {
            for (i in 0 until idsArr.length()) {
                val id = idsArr.optString(i)
                val t = engine.tracks.find { it.optString("id") == id } ?: continue
                var file = File(t.optString("filePath"))
                if (!file.exists()) {
                    val alt = File(engine.getMediaDir(), file.name)
                    if (alt.exists()) {
                        file = alt
                        t.put("filePath", alt.absolutePath)
                    } else continue
                }

                if (i == startIndex) {
                    resolvedStartIndex = mediaItems.size
                    targetSpeed = t.optDouble("playbackSpeed", 1.0).toFloat()
                }

                val coverFile = File(engine.getCoverDir(), "$id.jpg")
                val titleStr = t.optString("title")
                val artistStr = t.optString("artist").ifBlank { "My Music" }
                val metaBuilder = MediaMetadata.Builder()
                    .setTitle(titleStr)
                    .setDisplayTitle(titleStr)
                    .setArtist(artistStr)
                    .setAlbumTitle("My Music")
                    .setAlbumArtist(artistStr)
                    .setIsPlayable(true)
                if (coverFile.exists()) {
                    try {
                        val artBytes = coverFile.readBytes()
                        metaBuilder.setArtworkData(artBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                    } catch (_: Exception) {}
                    metaBuilder.setArtworkUri(Uri.fromFile(coverFile))
                }

                mediaItems.add(
                    MediaItem.Builder()
                        .setMediaId(id)
                        .setUri(Uri.fromFile(file))
                        .setMediaMetadata(metaBuilder.build())
                        .build()
                )
            }
        }

        if (mediaItems.isEmpty()) return JSONObject().put("ok", false).put("error", "Không tìm thấy tệp nhạc trên bộ nhớ.")

        mainHandler.post {
            val c = activity.mediaController
            if (c == null) {
                activity.connectPlaybackServiceAndPlay(mediaItems, resolvedStartIndex, startPos, targetSpeed)
                return@post
            }
            val safeIdx = resolvedStartIndex.coerceIn(0, mediaItems.size - 1)
            c.setMediaItems(mediaItems, safeIdx, startPos)
            c.setPlaybackSpeed(targetSpeed)
            c.prepare()
            c.play()
            activity.getSharedPreferences("my_music_v2_db", 0).edit()
                .putString("lastId", mediaItems[safeIdx].mediaId)
                .apply()
        }
        return ok()
    }

    private fun handleControl(args: JSONObject): JSONObject {
        val act = args.optString("action")
        mainHandler.post {
            val c = activity.mediaController ?: return@post
            when (act) {
                "toggle" -> if (c.isPlaying) c.pause() else c.play()
                "next" -> if (c.hasNextMediaItem()) c.seekToNextMediaItem()
                "prev" -> if (c.currentPosition > 3000) c.seekTo(0) else if (c.hasPreviousMediaItem()) c.seekToPreviousMediaItem()
                "seek" -> c.seekTo(args.optLong("position", 0L))
                "skipBack" -> c.seekTo((c.currentPosition - 15_000L).coerceAtLeast(0L))
                "skipForward" -> c.seekTo((c.currentPosition + 15_000L).coerceAtMost(c.duration.coerceAtLeast(0L)))
                "shuffle" -> c.shuffleModeEnabled = !c.shuffleModeEnabled
                "repeat" -> {
                    c.repeatMode = when (c.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                }
            }
        }
        return ok()
    }

    private fun handleDownloadBatch(args: JSONObject): JSONObject {
        val items = args.optJSONArray("items") ?: return ok().put("accepted", 0)
        val mediaType = args.optString("mediaType", "audio")
        val height = args.optInt("height", 720)
        val category = args.optString("category", "music")
        for (i in 0 until items.length()) {
            val url = items.optString(i)
            if (url.isNotEmpty()) engine.downloadFromYouTube(url, mediaType, height, category)
        }
        return ok().put("accepted", items.length()).put("skipped", 0)
    }

    private fun handleVideoPlay(args: JSONObject): JSONObject {
        val id = args.optString("id")
        val pos = args.optLong("position", 0L)
        val idsArr = args.optJSONArray("ids")
        val paths = ArrayList<String>()
        val titles = ArrayList<String>()
        val ids = ArrayList<String>()
        var startIdx = 0

        synchronized(engine) {
            val targetIds = mutableListOf<String>()
            if (idsArr != null && idsArr.length() > 0) {
                for (i in 0 until idsArr.length()) targetIds.add(idsArr.optString(i))
            } else {
                targetIds.add(id)
            }

            for (vidId in targetIds) {
                val t = engine.tracks.find { it.optString("id") == vidId } ?: continue
                val f = File(t.optString("filePath"))
                if (f.exists()) {
                    if (vidId == id) startIdx = paths.size
                    paths.add(f.absolutePath)
                    titles.add(t.optString("title"))
                    ids.add(vidId)
                }
            }
        }
        if (paths.isEmpty()) return JSONObject().put("ok", false).put("error", "Không tìm thấy tệp video.")
        activity.openVideoPlayer(paths, titles, ids, startIdx, pos)
        return ok()
    }

    private fun handleFavorite(args: JSONObject): JSONObject {
        val id = args.optString("id")
        synchronized(engine) {
            engine.tracks.find { it.optString("id") == id }?.let {
                it.put("favorite", !it.optBoolean("favorite", false))
            }
        }
        engine.saveDb()
        return ok()
    }

    private fun handleEdit(args: JSONObject): JSONObject {
        val id = args.optString("id")
        synchronized(engine) {
            engine.tracks.find { it.optString("id") == id }?.apply {
                put("title", args.optString("title").ifBlank { optString("title") })
                put("artist", args.optString("artist").ifBlank { optString("artist") })
            }
        }
        engine.saveDb()
        return ok()
    }

    private fun handleCategory(args: JSONObject): JSONObject {
        val id = args.optString("id")
        val cat = args.optString("category", "music")
        synchronized(engine) {
            engine.tracks.find { it.optString("id") == id }?.put("category", cat)
        }
        engine.saveDb()
        return ok()
    }

    private fun handlePlaybackSpeed(args: JSONObject): JSONObject {
        val id = args.optString("id")
        val spd = args.optDouble("speed", 1.0)
        synchronized(engine) {
            engine.tracks.find { it.optString("id") == id }?.put("playbackSpeed", spd)
        }
        engine.saveDb()
        mainHandler.post {
            val c = activity.mediaController ?: return@post
            if (c.currentMediaItem?.mediaId == id) {
                c.setPlaybackSpeed(spd.toFloat())
            }
        }
        return ok()
    }

    private fun handleTrash(args: JSONObject): JSONObject {
        val id = args.optString("id")
        synchronized(engine) {
            engine.tracks.find { it.optString("id") == id }?.put("deleted", System.currentTimeMillis() + 7L * 86400_000L)
        }
        engine.saveDb()
        return ok()
    }

    private fun handleRestore(args: JSONObject): JSONObject {
        val id = args.optString("id")
        synchronized(engine) {
            engine.tracks.find { it.optString("id") == id }?.put("deleted", 0L)
        }
        engine.saveDb()
        return ok()
    }

    private fun handleRestoreBatch(args: JSONObject): JSONObject {
        var count = 0
        val all = args.optBoolean("all", false)
        val ids = args.optJSONArray("ids")
        val idSet = mutableSetOf<String>()
        if (ids != null) for (i in 0 until ids.length()) idSet.add(ids.optString(i))

        synchronized(engine) {
            engine.tracks.forEach {
                if (it.optLong("deleted", 0L) > 0L && (all || idSet.contains(it.optString("id")))) {
                    it.put("deleted", 0L)
                    count++
                }
            }
        }
        engine.saveDb()
        return ok().put("count", count)
    }

    private fun handleEmptyTrash(): JSONObject {
        synchronized(engine) {
            val iter = engine.tracks.iterator()
            while (iter.hasNext()) {
                val t = iter.next()
                if (t.optLong("deleted", 0L) > 0L) {
                    File(t.optString("filePath")).delete()
                    iter.remove()
                }
            }
        }
        engine.saveDb()
        return ok()
    }

    private fun handleBulkTracks(args: JSONObject): JSONObject {
        val op = args.optString("operation")
        val plId = args.optString("playlist")
        val ids = args.optJSONArray("ids") ?: return ok()
        var added = 0
        var skipped = 0
        synchronized(engine) {
            for (i in 0 until ids.length()) {
                val id = ids.optString(i)
                val t = engine.tracks.find { it.optString("id") == id } ?: continue
                if (op == "trash") {
                    t.put("deleted", System.currentTimeMillis() + 7L * 86400_000L)
                } else if (op == "playlist") {
                    val arr = t.optJSONArray("playlists") ?: JSONArray().also { t.put("playlists", it) }
                    var exists = false
                    for (j in 0 until arr.length()) if (arr.optString(j) == plId) exists = true
                    if (exists) skipped++ else {
                        arr.put(plId)
                        added++
                    }
                }
            }
        }
        engine.saveDb()
        return ok().put("count", added).put("skipped", skipped).put("total", ids.length())
    }

    private fun handleNewPlaylist(args: JSONObject): JSONObject {
        val name = args.optString("name").trim()
        val group = args.optString("group", "audio")
        if (name.isEmpty()) return JSONObject().put("ok", false).put("error", "Nhập tên playlist.")
        val id = UUID.randomUUID().toString().take(8)
        synchronized(engine) {
            engine.playlists.add(JSONObject().put("id", id).put("name", name).put("group", group))
        }
        engine.saveDb()
        return ok().put("id", id)
    }

    private fun handleDeletePlaylist(args: JSONObject): JSONObject {
        val id = args.optString("id")
        synchronized(engine) {
            engine.playlists.removeAll { it.optString("id") == id }
            engine.tracks.forEach { t ->
                val arr = t.optJSONArray("playlists")
                if (arr != null) {
                    val next = JSONArray()
                    for (i in 0 until arr.length()) {
                        if (arr.optString(i) != id) next.put(arr.optString(i))
                    }
                    t.put("playlists", next)
                }
            }
        }
        engine.saveDb()
        return ok()
    }

    private fun handlePlaylistTrack(args: JSONObject): JSONObject {
        val id = args.optString("id")
        val plId = args.optString("playlist")
        synchronized(engine) {
            val t = engine.tracks.find { it.optString("id") == id } ?: return@synchronized
            val arr = t.optJSONArray("playlists") ?: JSONArray().also { t.put("playlists", it) }
            val next = JSONArray()
            var removed = false
            for (i in 0 until arr.length()) {
                if (arr.optString(i) == plId) removed = true else next.put(arr.optString(i))
            }
            if (!removed) next.put(plId)
            t.put("playlists", next)
        }
        engine.saveDb()
        return ok()
    }

    private fun handleExport(args: JSONObject): JSONObject {
        val id = args.optString("id")
        val t = synchronized(engine) { engine.tracks.find { it.optString("id") == id } } ?: return ok()
        mainHandler.post {
            try {
                val file = File(t.optString("filePath"))
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = if (t.optString("mediaType") == "video") "video/*" else "audio/*"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                activity.startActivity(Intent.createChooser(share, "Lưu / Chia sẻ ${t.optString("title")}"))
            } catch (_: Exception) {}
        }
        return ok()
    }

    private fun handleSleep(args: JSONObject): JSONObject {
        val mins = args.optInt("minutes", 0)
        val end = args.optBoolean("end", false)
        sleepFadeEnabled = args.optBoolean("fade", true)
        sleepAfterTrack = end
        sleepEndTimeMs = if (mins > 0) System.currentTimeMillis() + mins * 60_000L else 0L
        mainHandler.post { activity.mediaController?.volume = 1.0f }
        return ok()
    }

    private fun handleSettings(args: JSONObject): JSONObject {
        val ed = activity.getSharedPreferences("my_music_v2_db", 0).edit()
        if (args.has("theme")) {
            val th = args.optString("theme")
            ed.putString("theme", th)
            val hr = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            val light = th == "light" || (th == "auto" && hr in 6..17)
            activity.applySystemBarColors(light)
        }
        if (args.has("librarySort")) ed.putString("librarySort", args.optString("librarySort"))
        if (args.has("saveSearchHistory")) ed.putBoolean("saveSearchHistory", args.optBoolean("saveSearchHistory"))
        if (args.has("wifiOnly")) ed.putBoolean("wifiOnly", args.optBoolean("wifiOnly"))
        if (args.has("reduce")) ed.putBoolean("reduce", args.optBoolean("reduce"))
        ed.apply()
        engine.revision.incrementAndGet()
        return ok()
    }

    private fun <T> runOnMainSync(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val latch = CountDownLatch(1)
        var result: T? = null
        mainHandler.post {
            result = block()
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
}
