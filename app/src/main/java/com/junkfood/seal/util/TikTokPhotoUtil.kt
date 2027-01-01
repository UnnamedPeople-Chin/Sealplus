package com.junkfood.seal.util

import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.os.PowerManager
import android.util.Log
import androidx.annotation.CheckResult
import com.junkfood.seal.App
import com.junkfood.seal.R
import com.junkfood.seal.database.objects.DownloadedVideoInfo
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
data class TikTokPhotoPost(
    val id: String,
    val canonicalUrl: String,
    val title: String,
    val author: String,
    val images: List<String>,
    val musicUrl: String? = null,
    val musicTitle: String? = null,
    val musicDurationSeconds: Int? = null,
)

@Serializable
private data class TikWmResponse(
    val code: Int = -1,
    val msg: String = "",
    val data: TikWmData? = null,
)

@Serializable
private data class TikWmData(
    val id: String? = null,
    val title: String? = null,
    val music: String? = null,
    @SerialName("music_info") val musicInfo: TikWmMusicInfo? = null,
    val images: List<String> = emptyList(),
    val author: TikWmAuthor? = null,
)

@Serializable
private data class TikWmAuthor(
    @SerialName("unique_id") val uniqueId: String? = null,
    val nickname: String? = null,
)

@Serializable
private data class TikWmMusicInfo(
    val title: String? = null,
    val play: String? = null,
    val duration: Int? = null,
)

object TikTokPhotoUtil {
    private const val TAG = "TikTokPhotoUtil"
    private const val TIKWM_BASE_URL = "https://www.tikwm.com"
    private const val FFMPEG_SLIDESHOW_FPS = 5
    private const val FFMPEG_SINGLE_SLIDE_CAP_BUFFER_SECONDS = 1.0
    private const val FFMPEG_STALL_TIMEOUT_MS = 45_000L
    private const val FFMPEG_MIN_WALL_TIMEOUT_MS = 180_000L
    private const val FFMPEG_MAX_WALL_TIMEOUT_MS = 900_000L
    private const val PROGRESS_NOTIFY_MIN_INTERVAL_MS = 400L

    private val activeTasks = ConcurrentHashMap<String, Job>()

    fun cancelTask(taskId: String): Boolean {
        val job = activeTasks.remove(taskId) ?: return false
        job.cancel(CancellationException("TikTok task cancelled by user"))
        return true
    }
    private const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val TIKTOK_HOST_REGEX =
        Regex("""^(?:(?:www|m|vm|vt)\.)?tiktok\.com$""", RegexOption.IGNORE_CASE)

    private val TIKTOK_PATH_SHORTLINK_HOSTS =
        setOf("tiktok.com", "www.tiktok.com", "m.tiktok.com")

    private val TIKTOK_SHORT_HOSTS = setOf("vt.tiktok.com", "vm.tiktok.com")

    private val TIKTOK_PHOTO_PATH_REGEX =
        Regex("""^/(?:@([^/]+)/)?photo/(\d+)(?:/.*)?$""")

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun isTikTokPhotoUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (!TIKTOK_HOST_REGEX.matches(host)) return false
        val path = uri.path ?: return false
        return TIKTOK_PHOTO_PATH_REGEX.matches(path)
    }

    fun isPotentialTikTokShortlink(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host in TIKTOK_SHORT_HOSTS ||
            (host in TIKTOK_PATH_SHORTLINK_HOSTS && uri.path?.startsWith("/t/") == true)
    }

    fun isTikTokPhotoOrShortlink(url: String): Boolean =
        isTikTokPhotoUrl(url) || isPotentialTikTokShortlink(url)

    fun canonicalizeTikTokPhotoUrl(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (!TIKTOK_HOST_REGEX.matches(host)) return null
        val path = uri.path ?: return null
        val match = TIKTOK_PHOTO_PATH_REGEX.matchEntire(path) ?: return null
        val user = match.groupValues[1].trim()
        val photoId = match.groupValues[2].trim()
        if (photoId.isEmpty()) return null
        return if (user.isNotEmpty()) {
            "https://www.tiktok.com/@$user/photo/$photoId"
        } else {
            "https://www.tiktok.com/photo/$photoId"
        }
    }

    private fun extractPhotoIdFromUrl(url: String): String? {
        val path = runCatching { URI(url.trim()).path }.getOrNull() ?: return null
        return TIKTOK_PHOTO_PATH_REGEX.matchEntire(path)?.groupValues?.getOrNull(2)?.takeIf {
            it.isNotEmpty()
        }
    }

    /**
     * Resolves a TikTok `/photo/` or shortlink URL into `(resolvedUrl, canonicalPhotoUrl)`. When the
     * target turns out to be a standard video post rather than a photo slideshow,
     * `canonicalPhotoUrl` is `null` so callers can fall back cleanly to yt-dlp.
     */
    fun resolveTikTokUrl(rawUrl: String): Pair<String, String?> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return rawUrl to null
        if (isTikTokPhotoUrl(trimmed)) {
            val canonical = canonicalizeTikTokPhotoUrl(trimmed)
            return (canonical ?: trimmed) to canonical
        }
        if (isPotentialTikTokShortlink(trimmed)) {
            val resolved = DownloadUtil.normalizeInputUrl(trimmed)
            return resolved to canonicalizeTikTokPhotoUrl(resolved)
        }
        return rawUrl to null
    }

    fun resolveTikTokPhotoUrl(rawUrl: String): String? = resolveTikTokUrl(rawUrl).second

    internal fun sanitizeMediaUrl(
        raw: String?,
        baseHost: String = TIKWM_BASE_URL,
    ): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val normalized =
            if (trimmed.startsWith("/") && !trimmed.startsWith("//")) {
                "${baseHost.trimEnd('/')}$trimmed"
            } else {
                trimmed
            }
        val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        return normalized
    }

    internal fun parseTikWmResponse(jsonText: String, fallbackUrl: String): Result<TikTokPhotoPost> =
        runCatching {
            val response = json.decodeFromString<TikWmResponse>(jsonText)
            if (response.code != 0) {
                throw IOException(
                    response.msg.ifBlank { "TikTok photo API error (code ${response.code})" }
                )
            }
            val data = response.data ?: throw IOException("TikTok photo API returned empty data")
            val images = data.images.mapNotNull { sanitizeMediaUrl(it) }
            if (images.isEmpty()) {
                throw IOException("No photos found in this TikTok post")
            }
            val postId =
                data.id?.trim()?.takeIf { it.isNotEmpty() }
                    ?: extractPhotoIdFromUrl(fallbackUrl)
                    ?: "tiktok"
            val canonicalUrl = canonicalizeTikTokPhotoUrl(fallbackUrl) ?: fallbackUrl
            val author =
                data.author?.uniqueId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: data.author?.nickname?.trim()?.takeIf { it.isNotEmpty() }
                    ?: ""
            val title = data.title?.trim().orEmpty()
            val musicUrl =
                sanitizeMediaUrl(data.musicInfo?.play) ?: sanitizeMediaUrl(data.music)
            val musicTitle = data.musicInfo?.title?.trim()?.takeIf { it.isNotEmpty() }
            val musicDurationSeconds = data.musicInfo?.duration?.takeIf { it > 0 }
            TikTokPhotoPost(
                id = postId,
                canonicalUrl = canonicalUrl,
                title = title,
                author = author,
                images = images,
                musicUrl = musicUrl,
                musicTitle = musicTitle,
                musicDurationSeconds = musicDurationSeconds,
            )
        }

    internal fun detectImageExtension(contentType: String?, bytes: ByteArray): String {
        val type = contentType?.lowercase(Locale.ROOT).orEmpty()
        when {
            "webp" in type -> return "webp"
            "png" in type -> return "png"
            "jpeg" in type || "jpg" in type -> return "jpg"
        }
        if (
            bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
        ) {
            return "jpg"
        }
        if (
            bytes.size >= 4 &&
                bytes[0] == 0x89.toByte() &&
                bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte()
        ) {
            return "png"
        }
        if (
            bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() &&
                bytes[11] == 'P'.code.toByte()
        ) {
            return "webp"
        }
        return "jpg"
    }

    internal fun detectAudioExtension(contentType: String?, url: String): String {
        val type = contentType?.lowercase(Locale.ROOT).orEmpty()
        when {
            "mp4" in type || "m4a" in type || "aac" in type -> return "m4a"
            "ogg" in type || "opus" in type -> return "ogg"
            "mpeg" in type || "mp3" in type -> return "mp3"
        }
        val ext =
            url.substringBefore('?')
                .substringBefore('#')
                .substringAfterLast('.', "")
                .lowercase(Locale.ROOT)
        return if (ext in setOf("mp3", "m4a", "ogg", "opus", "aac")) ext else "mp3"
    }

    private fun buildSafeFilePrefix(rawBase: String, fallback: String, postId: String): String {
        val safeBase =
            FileUtil.sanitizeFileName(rawBase)
                .take(80)
                .trimEnd('.', ' ')
                .ifBlank { fallback }
        val safeId = FileUtil.sanitizeFileName(postId.ifBlank { "tiktok" })
        return "$safeBase [$safeId]"
    }

    internal fun buildSlideFileName(
        post: TikTokPhotoPost,
        slideIndexZeroBased: Int,
        extension: String,
    ): String {
        val rawBase = post.title.ifBlank { post.author.ifBlank { "tiktok_photo" } }
        val prefix = buildSafeFilePrefix(rawBase, "tiktok_photo", post.id)
        val slideSuffix =
            if (post.images.size > 1) {
                " (${(slideIndexZeroBased + 1).toString().padStart(2, '0')})"
            } else {
                ""
            }
        val cleanExt = extension.trimStart('.').ifBlank { "jpg" }
        return "$prefix$slideSuffix.$cleanExt"
    }

    internal fun buildAudioFileName(post: TikTokPhotoPost, extension: String): String {
        val rawBase =
            post.title.ifBlank { post.musicTitle ?: post.author.ifBlank { "tiktok_audio" } }
        val prefix = buildSafeFilePrefix(rawBase, "tiktok_audio", post.id)
        val cleanExt = extension.trimStart('.').ifBlank { "mp3" }
        return "$prefix.$cleanExt"
    }

    internal fun buildVideoFileName(post: TikTokPhotoPost): String {
        val rawBase = post.title.ifBlank { post.author.ifBlank { "tiktok_video" } }
        val prefix = buildSafeFilePrefix(rawBase, "tiktok_video", post.id)
        return "$prefix.mp4"
    }

    internal fun computeCanvasSize(
        firstWidth: Int,
        firstHeight: Int,
        maxShortSide: Int = 1080,
        maxLongSide: Int = 1920,
    ): Pair<Int, Int> {
        if (firstWidth <= 0 || firstHeight <= 0) return maxShortSide to maxLongSide
        val (maxW, maxH) =
            if (firstHeight >= firstWidth) {
                maxShortSide to maxLongSide
            } else {
                maxLongSide to maxShortSide
            }
        val scale = minOf(1.0, maxW.toDouble() / firstWidth, maxH.toDouble() / firstHeight)
        val evenW = (((firstWidth * scale).toInt()) / 2 * 2).coerceAtLeast(2)
        val evenH = (((firstHeight * scale).toInt()) / 2 * 2).coerceAtLeast(2)
        return evenW to evenH
    }

    internal fun computeSlideDurationSeconds(
        slideCount: Int,
        audioDurationSeconds: Double?,
    ): Double {
        if (slideCount <= 0) return 3.0
        val validAudio = audioDurationSeconds?.takeIf { it > 0.5 }
        return if (slideCount == 1) {
            validAudio?.coerceAtLeast(1.0) ?: 5.0
        } else {
            validAudio?.div(slideCount)?.coerceAtLeast(1.5) ?: 3.0
        }
    }

    private fun formatFfmpegSeconds(seconds: Double): String =
        String.format(Locale.US, "%.3f", seconds)

    internal fun buildConcatManifest(slideFiles: List<File>, perSlideSeconds: Double): String {
        if (slideFiles.isEmpty()) return ""
        val durStr = formatFfmpegSeconds(perSlideSeconds)
        return buildString {
            for (file in slideFiles) {
                val escapedName = file.name.replace("'", "'\\''")
                append("file '").append(escapedName).append("'\n")
                append("duration ").append(durStr).append('\n')
            }
            val lastEscapedName = slideFiles.last().name.replace("'", "'\\''")
            append("file '").append(lastEscapedName).append("'\n")
        }
    }

    internal fun parseFfmpegProgressMicros(line: String): Long? {
        val trimmed = line.trim()
        val rawValue =
            when {
                trimmed.startsWith("out_time_us=") -> trimmed.removePrefix("out_time_us=")
                trimmed.startsWith("out_time_ms=") -> trimmed.removePrefix("out_time_ms=")
                else -> return null
            }
        return rawValue.trim().toLongOrNull()?.takeIf { it >= 0L }
    }

    internal fun computeMergeProgressPercent(
        encodedMicros: Long,
        expectedDurationSeconds: Double,
    ): Int {
        if (expectedDurationSeconds <= 0.0 || encodedMicros <= 0L) return 65
        val ratio = (encodedMicros / (expectedDurationSeconds * 1_000_000.0)).coerceIn(0.0, 1.0)
        return (65 + (ratio * 34.0).toInt()).coerceIn(65, 99)
    }

    private fun isFfmpegProgressLine(line: String): Boolean {
        val eq = line.indexOf('=')
        if (eq <= 0) return false
        val key = line.substring(0, eq).trim()
        return key in
            setOf(
                "frame",
                "fps",
                "bitrate",
                "total_size",
                "out_time_us",
                "out_time_ms",
                "out_time",
                "dup_frames",
                "drop_frames",
                "speed",
                "progress",
            ) || key.startsWith("stream_")
    }

    internal fun buildFfmpegSlideshowCommand(
        ffmpegPath: String,
        slideFiles: List<File>,
        concatFile: File?,
        audioFile: File?,
        audioDurationSeconds: Double?,
        perSlideSeconds: Double,
        outputFile: File,
    ): List<String> {
        require(slideFiles.isNotEmpty()) { "slideFiles must not be empty" }
        val args =
            mutableListOf(
                ffmpegPath,
                "-nostdin",
                "-y",
                "-hide_banner",
                "-loglevel",
                "error",
                "-progress",
                "pipe:1",
                "-nostats",
            )
        val videoEncodeArgs =
            listOf(
                "-vf",
                "fps=$FFMPEG_SLIDESHOW_FPS,format=yuv420p",
                "-c:v",
                "libx264",
                "-preset",
                "ultrafast",
                "-tune",
                "stillimage",
                "-crf",
                "23",
                "-pix_fmt",
                "yuv420p",
            )
        val audioEncodeArgs = listOf("-c:a", "aac", "-b:a", "160k", "-ar", "44100", "-ac", "2")

        if (slideFiles.size == 1) {
            args.addAll(listOf("-loop", "1", "-framerate", "1"))
            if (audioFile == null) {
                args.addAll(listOf("-t", formatFfmpegSeconds(perSlideSeconds)))
            }
            args.addAll(listOf("-i", slideFiles[0].absolutePath))
            if (audioFile != null) {
                args.addAll(listOf("-i", audioFile.absolutePath))
            }
            args.addAll(listOf("-map", "0:v:0"))
            if (audioFile != null) {
                args.addAll(listOf("-map", "1:a:0"))
            }
            args.addAll(videoEncodeArgs)
            if (audioFile != null) {
                args.addAll(audioEncodeArgs)
                val validAudioDuration = audioDurationSeconds?.takeIf { it > 0.5 }
                if (validAudioDuration != null) {
                    args.addAll(
                        listOf(
                            "-t",
                            formatFfmpegSeconds(
                                validAudioDuration + FFMPEG_SINGLE_SLIDE_CAP_BUFFER_SECONDS
                            ),
                        )
                    )
                }
                args.add("-shortest")
            } else {
                args.add("-an")
            }
            args.addAll(listOf("-movflags", "+faststart", outputFile.absolutePath))
        } else {
            val manifest =
                requireNotNull(concatFile) { "concatFile is required for multi-slide slideshow" }
            val totalDuration = perSlideSeconds * slideFiles.size
            val shouldLoopAudio =
                audioFile != null &&
                    audioDurationSeconds != null &&
                    audioDurationSeconds > 0.5 &&
                    audioDurationSeconds < totalDuration - 0.25

            args.addAll(listOf("-f", "concat", "-safe", "0", "-i", manifest.absolutePath))
            if (audioFile != null) {
                if (shouldLoopAudio) {
                    args.addAll(listOf("-stream_loop", "-1"))
                }
                args.addAll(listOf("-i", audioFile.absolutePath))
            }
            args.addAll(listOf("-map", "0:v:0"))
            if (audioFile != null) {
                args.addAll(listOf("-map", "1:a:0"))
            }
            args.addAll(videoEncodeArgs)
            if (audioFile != null) {
                args.addAll(audioEncodeArgs)
            } else {
                args.add("-an")
            }
            args.addAll(
                listOf(
                    "-t",
                    formatFfmpegSeconds(totalDuration),
                    "-movflags",
                    "+faststart",
                    outputFile.absolutePath,
                )
            )
        }
        return args
    }

    internal fun uniqueFile(dir: File, fileName: String): File {
        val direct = File(dir, fileName)
        if (!direct.exists()) return direct
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var counter = 1
        while (true) {
            val candidate = File(dir, "$stem ($counter)$ext")
            if (!candidate.exists()) return candidate
            counter++
        }
    }

    @CheckResult
    suspend fun fetchPhotoPost(canonicalUrl: String): Result<TikTokPhotoPost> =
        withContext(Dispatchers.IO) {
            val encoded = URLEncoder.encode(canonicalUrl, "UTF-8")
            val endpoint = "$TIKWM_BASE_URL/api/?url=$encoded&hd=1"

            fun executeOnce(): Pair<Int, Result<TikTokPhotoPost>> {
                val request =
                    Request.Builder()
                        .url(endpoint)
                        .header("User-Agent", BROWSER_USER_AGENT)
                        .build()
                return try {
                    httpClient.newCall(request).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            response.code to
                                Result.failure(
                                    IOException("TikTok photo API HTTP ${response.code}")
                                )
                        } else {
                            response.code to parseTikWmResponse(body, canonicalUrl)
                        }
                    }
                } catch (t: Throwable) {
                    0 to Result.failure(t)
                }
            }

            val (code, firstResult) = executeOnce()
            val errorMsg = firstResult.exceptionOrNull()?.message.orEmpty()
            val isRateLimited =
                code == 429 ||
                    errorMsg.contains("limit", ignoreCase = true) ||
                    errorMsg.contains("1 request", ignoreCase = true)
            if (firstResult.isFailure && isRateLimited) {
                delay(1_200L)
                return@withContext executeOnce().second
            }
            firstResult
        }

    private fun downloadBinary(url: String): Pair<String?, ByteArray> {
        val request =
            Request.Builder()
                .url(url)
                .header("User-Agent", BROWSER_USER_AGENT)
                .build()
        return httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Failed to download media (HTTP ${response.code})")
            }
            val contentType = response.header("Content-Type")
            val bytes =
                response.body?.bytes()?.takeIf { it.isNotEmpty() }
                    ?: throw IOException("Downloaded media was empty")
            contentType to bytes
        }
    }

    @CheckResult
    suspend fun downloadSelectedMedia(
        post: TikTokPhotoPost,
        selectedSlideIndices: List<Int>,
        includeAudio: Boolean,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<List<String>> =
        withContext(Dispatchers.IO) {
            val validIndices =
                selectedSlideIndices
                    .filter { it in post.images.indices }
                    .distinct()
                    .sorted()
            val shouldDownloadAudio = includeAudio && !post.musicUrl.isNullOrBlank()
            val total = validIndices.size + if (shouldDownloadAudio) 1 else 0
            if (total == 0) {
                return@withContext Result.failure(
                    IllegalArgumentException("No photos or audio selected")
                )
            }

            val baseVideoDir =
                App.videoDownloadDir.ifBlank {
                    FileUtil.getExternalDownloadDirectory().absolutePath
                }
            val photosDir = File(baseVideoDir, "Photos").apply { mkdirs() }
            val audioDir =
                File(
                        App.audioDownloadDir.ifBlank {
                            FileUtil.getExternalDownloadDirectory().absolutePath
                        }
                    )
                    .apply { mkdirs() }

            val savedPaths = mutableListOf<String>()
            var lastError: Throwable? = null
            var completed = 0
            val authorDisplay = post.author.ifBlank { "TikTok" }

            for (slideIdx in validIndices) {
                val imageUrl = post.images[slideIdx]
                runCatching {
                    val (contentType, bytes) = downloadBinary(imageUrl)
                    val ext = detectImageExtension(contentType, bytes)
                    val file =
                        uniqueFile(photosDir, buildSlideFileName(post, slideIdx, ext))
                    file.writeBytes(bytes)
                    runCatching {
                        MediaScannerConnection.scanFile(
                            App.context,
                            arrayOf(file.absolutePath),
                            null,
                            null,
                        )
                    }
                    val slideTitle =
                        if (post.images.size > 1) {
                            "${post.title.ifBlank { "TikTok Photo" }} (${slideIdx + 1}/${post.images.size})"
                        } else {
                            post.title.ifBlank { "TikTok Photo" }
                        }
                    DatabaseUtil.insertInfo(
                        DownloadedVideoInfo(
                            id = 0,
                            videoTitle = slideTitle,
                            videoAuthor = authorDisplay,
                            videoUrl = post.canonicalUrl,
                            thumbnailUrl = file.absolutePath,
                            videoPath = file.absolutePath,
                            videoId = post.id,
                            extractor = "TikTok Photo",
                        )
                    )
                    file.absolutePath
                }.onSuccess { path ->
                    savedPaths.add(path)
                }.onFailure { th ->
                    if (th is CancellationException) throw th
                    lastError = th
                    Log.w(TAG, "Failed to download slide ${slideIdx + 1}: ${th.message}")
                }
                completed++
                onProgress(completed, total)
            }

            if (shouldDownloadAudio) {
                val musicUrl = post.musicUrl
                runCatching {
                    val (contentType, bytes) = downloadBinary(musicUrl)
                    val ext = detectAudioExtension(contentType, musicUrl)
                    val file = uniqueFile(audioDir, buildAudioFileName(post, ext))
                    file.writeBytes(bytes)
                    runCatching {
                        MediaScannerConnection.scanFile(
                            App.context,
                            arrayOf(file.absolutePath),
                            null,
                            null,
                        )
                    }
                    val audioTitle =
                        post.title.ifBlank { post.musicTitle ?: "TikTok Audio" }
                    DatabaseUtil.insertInfo(
                        DownloadedVideoInfo(
                            id = 0,
                            videoTitle = audioTitle,
                            videoAuthor = authorDisplay,
                            videoUrl = post.canonicalUrl,
                            thumbnailUrl = post.images.firstOrNull().orEmpty(),
                            videoPath = file.absolutePath,
                            videoId = post.id,
                            extractor = "TikTok",
                        )
                    )
                    file.absolutePath
                }.onSuccess { path ->
                    savedPaths.add(path)
                }.onFailure { th ->
                    if (th is CancellationException) throw th
                    lastError = th
                    Log.w(TAG, "Failed to download TikTok audio: ${th.message}")
                }
                completed++
                onProgress(completed, total)
            }

            if (savedPaths.isEmpty()) {
                Result.failure(lastError ?: IOException("Failed to download TikTok media"))
            } else {
                Result.success(savedPaths)
            }
        }

    fun enqueuePhotoDownload(
        post: TikTokPhotoPost,
        selectedSlideIndices: List<Int>,
        includeAudio: Boolean,
    ) {
        val validCount =
            selectedSlideIndices.filter { it in post.images.indices }.distinct().size
        val total = validCount + if (includeAudio && !post.musicUrl.isNullOrBlank()) 1 else 0
        if (total == 0) return

        val postTitle =
            post.title.ifBlank {
                post.author.takeIf { it.isNotEmpty() }?.let { "@$it" } ?: "TikTok Photos"
            }
        val taskId = "tiktok_photo_${post.id}_${System.currentTimeMillis()}"
        val notificationId = taskId.hashCode()

        val job =
            App.applicationScope.launch(Dispatchers.IO) {
                try {
                    withContext(Dispatchers.Main) {
                        App.context.makeToast(
                            App.context.getString(R.string.tiktok_saving_photos, total)
                        )
                    }
                    NotificationUtil.notifyProgress(
                        notificationId = notificationId,
                        progress = 0,
                        text = App.context.getString(R.string.tiktok_photo_progress, 0, total),
                        title = postTitle,
                        taskId = taskId,
                    )

                    val result =
                        downloadSelectedMedia(
                            post = post,
                            selectedSlideIndices = selectedSlideIndices,
                            includeAudio = includeAudio,
                        ) { completed, totalItems ->
                            val pct =
                                if (totalItems > 0) ((completed * 100f) / totalItems).toInt() else 0
                            NotificationUtil.notifyProgress(
                                notificationId = notificationId,
                                progress = pct,
                                text =
                                    App.context.getString(
                                        R.string.tiktok_photo_progress,
                                        completed,
                                        totalItems,
                                    ),
                                title = postTitle,
                                taskId = taskId,
                            )
                        }

                    result
                        .onSuccess { paths ->
                            val openIntent =
                                FileUtil.createIntentForOpeningFile(paths.firstOrNull())?.let {
                                    PendingIntent.getActivity(
                                        App.context,
                                        notificationId,
                                        it,
                                        PendingIntent.FLAG_IMMUTABLE,
                                    )
                                }
                            val savedText =
                                App.context.getString(R.string.tiktok_photos_saved, paths.size)
                            NotificationUtil.finishNotification(
                                notificationId = notificationId,
                                title = postTitle,
                                text = savedText,
                                intent = openIntent,
                            )
                            withContext(Dispatchers.Main) { App.context.makeToast(savedText) }
                        }
                        .onFailure { th ->
                            if (th is CancellationException) throw th
                            NotificationUtil.cancelNotification(notificationId)
                            NotificationUtil.notifyError(
                                title = postTitle,
                                textId = R.string.tiktok_photos_failed,
                                notificationId = notificationId,
                                report = th.message ?: "Unknown error",
                            )
                            withContext(Dispatchers.Main) {
                                App.context.makeToast(R.string.tiktok_photos_failed)
                            }
                        }
                } catch (_: CancellationException) {
                    NotificationUtil.cancelNotification(notificationId)
                } finally {
                    activeTasks.remove(taskId)
                }
            }
        activeTasks[taskId] = job
        if (!job.isActive) activeTasks.remove(taskId)
    }

    private fun probeAudioDurationSeconds(audioFile: File, fallbackSeconds: Int?): Double? {
        val retriever = MediaMetadataRetriever()
        val probed =
            try {
                retriever.setDataSource(audioFile.absolutePath)
                retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?.div(1000.0)
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        return probed ?: fallbackSeconds?.takeIf { it > 0 }?.toDouble()
    }

    private fun normalizeSlideToCanvas(
        imageBytes: ByteArray,
        targetSize: Pair<Int, Int>?,
        outputFile: File,
    ): Pair<Int, Int> {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
            throw IOException("Failed to decode TikTok photo dimensions")
        }
        val target = targetSize ?: computeCanvasSize(boundsOpts.outWidth, boundsOpts.outHeight)
        val (targetW, targetH) = target

        var sampleSize = 1
        val halfW = boundsOpts.outWidth / 2
        val halfH = boundsOpts.outHeight / 2
        while ((halfW / sampleSize) >= targetW && (halfH / sampleSize) >= targetH) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val src =
            BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOpts)
                ?: throw IOException("Failed to decode TikTok photo")
        var out: Bitmap? = null
        try {
            out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawColor(Color.BLACK)
            val scale = minOf(targetW.toFloat() / src.width, targetH.toFloat() / src.height)
            val drawW = src.width * scale
            val drawH = src.height * scale
            val left = (targetW - drawW) / 2f
            val top = (targetH - drawH) / 2f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(src, null, RectF(left, top, left + drawW, top + drawH), paint)
            FileOutputStream(outputFile).use { fos ->
                if (!out.compress(Bitmap.CompressFormat.JPEG, 95, fos)) {
                    throw IOException("Failed to write normalized slide frame")
                }
            }
            return target
        } finally {
            src.recycle()
            out?.recycle()
        }
    }

    internal fun buildFfmpegEnvironment(
        packagesDir: File,
        binDir: File,
        cacheDir: File,
        existingPath: String? = System.getenv("PATH"),
    ): Map<String, String> {
        val pythonLibDir = File(packagesDir, "python/usr/lib")
        val ffmpegLibDir = File(packagesDir, "ffmpeg/usr/lib")
        val aria2cLibDir = File(packagesDir, "aria2c/usr/lib")
        val ldLibraryPath =
            listOf(
                    ffmpegLibDir.absolutePath,
                    pythonLibDir.absolutePath,
                    aria2cLibDir.absolutePath,
                )
                .joinToString(":")
        val path =
            listOfNotNull(
                    existingPath?.takeIf { it.isNotBlank() },
                    binDir.absolutePath,
                )
                .joinToString(":")
        return mapOf(
            "LD_LIBRARY_PATH" to ldLibraryPath,
            "PATH" to path,
            "TMPDIR" to cacheDir.absolutePath,
        )
    }

    private fun resolveFfmpegExecutable(context: Context): Pair<File, Map<String, String>> {
        val appContext = context.applicationContext
        val binDir = File(appContext.applicationInfo.nativeLibraryDir)
        val ffmpegBin = File(binDir, "libffmpeg.so")
        val packagesDir = File(File(appContext.noBackupFilesDir, "youtubedl-android"), "packages")
        if (!File(packagesDir, "ffmpeg/usr/lib").exists()) {
            FFmpeg.init(appContext)
        }
        if (!File(packagesDir, "aria2c/usr/lib").exists()) {
            Aria2c.init(appContext)
        }
        if (!ffmpegBin.exists()) {
            throw IOException("Bundled FFmpeg binary not found")
        }

        return ffmpegBin to buildFfmpegEnvironment(packagesDir, binDir, appContext.cacheDir)
    }

    private suspend fun runFfmpegProcess(
        command: List<String>,
        workDir: File,
        env: Map<String, String>,
        expectedDurationSeconds: Double,
        onProgressPercent: (Int) -> Unit = {},
    ) = coroutineScope {
        val processBuilder = ProcessBuilder(command).directory(workDir).redirectErrorStream(true)
        processBuilder.environment().putAll(env)
        val process = processBuilder.start()
        val startedAtNs = System.nanoTime()
        val lastProgressAtNs = AtomicLong(startedAtNs)
        val lastEncodedMicros = AtomicLong(-1L)
        val timeoutReason = AtomicReference<String?>(null)
        val maxWallTimeMs =
            maxOf(FFMPEG_MIN_WALL_TIMEOUT_MS, (expectedDurationSeconds * 6_000.0).toLong())
                .coerceAtMost(FFMPEG_MAX_WALL_TIMEOUT_MS)

        val watchdog =
            launch(Dispatchers.IO) {
                while (isActive) {
                    delay(2_000L)
                    val nowNs = System.nanoTime()
                    val idleMs = TimeUnit.NANOSECONDS.toMillis(nowNs - lastProgressAtNs.get())
                    val totalMs = TimeUnit.NANOSECONDS.toMillis(nowNs - startedAtNs)
                    when {
                        idleMs >= FFMPEG_STALL_TIMEOUT_MS -> {
                            val lastSec =
                                lastEncodedMicros.get().takeIf { it >= 0L }?.div(1_000_000.0)
                            timeoutReason.compareAndSet(
                                null,
                                "FFmpeg stalled for ${idleMs / 1000}s without progress" +
                                    (lastSec?.let {
                                        " (last encoded: ${formatFfmpegSeconds(it)}s)"
                                    } ?: ""),
                            )
                            process.destroyForcibly()
                            break
                        }
                        totalMs >= maxWallTimeMs -> {
                            timeoutReason.compareAndSet(
                                null,
                                "FFmpeg exceeded ${maxWallTimeMs / 1000}s render timeout",
                            )
                            process.destroyForcibly()
                            break
                        }
                    }
                }
            }

        val cancelHandle =
            coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    process.destroyForcibly()
                }
            }

        var completed = false
        val tailLines = ArrayDeque<String>(40)
        var lastNotifiedPct = -1
        var lastNotifyAtNs = 0L
        try {
            process.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (!isActive) throw CancellationException("FFmpeg render cancelled")
                    val micros = parseFfmpegProgressMicros(line)
                    if (micros != null) {
                        if (micros > lastEncodedMicros.get()) {
                            lastEncodedMicros.set(micros)
                            lastProgressAtNs.set(System.nanoTime())
                        }
                        val pct = computeMergeProgressPercent(micros, expectedDurationSeconds)
                        val nowNs = System.nanoTime()
                        val elapsedSinceNotifyMs =
                            TimeUnit.NANOSECONDS.toMillis(nowNs - lastNotifyAtNs)
                        if (
                            pct > lastNotifiedPct &&
                                elapsedSinceNotifyMs >= PROGRESS_NOTIFY_MIN_INTERVAL_MS
                        ) {
                            lastNotifiedPct = pct
                            lastNotifyAtNs = nowNs
                            onProgressPercent(pct)
                        }
                    } else if (line.trim() == "progress=end") {
                        lastProgressAtNs.set(System.nanoTime())
                    } else if (!isFfmpegProgressLine(line) && line.isNotBlank()) {
                        if (tailLines.size >= 40) tailLines.removeFirst()
                        tailLines.addLast(line)
                    }
                }
            }
            val exitCode = process.waitFor()
            completed = true
            timeoutReason.get()?.let { reason ->
                val tail = tailLines.joinToString("\n")
                throw IOException(if (tail.isNotBlank()) "$reason\n$tail" else reason)
            }
            if (exitCode != 0) {
                val tail = tailLines.joinToString("\n").ifBlank { "No FFmpeg error output" }
                throw IOException("FFmpeg failed (exit $exitCode): $tail")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            timeoutReason.get()?.let { reason ->
                val tail = tailLines.joinToString("\n")
                throw IOException(if (tail.isNotBlank()) "$reason\n$tail" else reason, ioe)
            }
            throw ioe
        } finally {
            watchdog.cancel()
            cancelHandle?.dispose()
            if (!completed) {
                process.destroyForcibly()
            }
        }
    }

    @CheckResult
    suspend fun downloadAsVideo(
        post: TikTokPhotoPost,
        selectedSlideIndices: List<Int>,
        onDownloadProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
        onRendering: () -> Unit = {},
        onRenderProgress: (percent: Int) -> Unit = {},
    ): Result<String> =
        withContext(Dispatchers.IO) {
            val validIndices =
                selectedSlideIndices
                    .filter { it in post.images.indices }
                    .distinct()
                    .sorted()
            if (validIndices.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("No photos selected"))
            }

            runCatching {
                App.awaitLibrariesInitialized()
                val wakeLock =
                    runCatching {
                        val pm =
                            App.context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SealPlus::TikTokVideoMerge")
                            ?.apply {
                                setReferenceCounted(false)
                                acquire(FFMPEG_MAX_WALL_TIMEOUT_MS + 30_000L)
                            }
                    }.getOrNull()
                val workDir =
                    File(
                            App.context.cacheDir,
                            "tiktok_slideshow_${post.id}_${System.currentTimeMillis()}",
                        )
                        .apply { mkdirs() }
                try {
                    val hasAudio = !post.musicUrl.isNullOrBlank()
                    val totalSteps = validIndices.size + if (hasAudio) 1 else 0
                    var completed = 0
                    var canvasSize: Pair<Int, Int>? = null
                    val slideFiles = mutableListOf<File>()

                    for ((slot, slideIdx) in validIndices.withIndex()) {
                        val (_, bytes) = downloadBinary(post.images[slideIdx])
                        val slideFile =
                            File(workDir, "slide_${slot.toString().padStart(3, '0')}.jpg")
                        canvasSize = normalizeSlideToCanvas(bytes, canvasSize, slideFile)
                        slideFiles.add(slideFile)
                        completed++
                        onDownloadProgress(completed, totalSteps)
                    }

                    val audioFile =
                        post.musicUrl?.takeIf { it.isNotBlank() }?.let { musicUrl ->
                            val (contentType, bytes) = downloadBinary(musicUrl)
                            val ext = detectAudioExtension(contentType, musicUrl)
                            val file = File(workDir, "audio.$ext")
                            file.writeBytes(bytes)
                            completed++
                            onDownloadProgress(completed, totalSteps)
                            file
                        }

                    val audioDuration =
                        audioFile?.let { probeAudioDurationSeconds(it, post.musicDurationSeconds) }
                    val perSlideSeconds =
                        computeSlideDurationSeconds(slideFiles.size, audioDuration)
                    val expectedDurationSeconds =
                        if (slideFiles.size == 1) {
                            audioDuration?.takeIf { it > 0.5 } ?: perSlideSeconds
                        } else {
                            perSlideSeconds * slideFiles.size
                        }
                    val concatFile =
                        if (slideFiles.size >= 2) {
                            File(workDir, "slides.txt").apply {
                                writeText(buildConcatManifest(slideFiles, perSlideSeconds))
                            }
                        } else {
                            null
                        }

                    val tempOut = File(workDir, "output.mp4")
                    onRendering()
                    val (ffmpegBin, env) = resolveFfmpegExecutable(App.context)
                    val command =
                        buildFfmpegSlideshowCommand(
                            ffmpegPath = ffmpegBin.absolutePath,
                            slideFiles = slideFiles,
                            concatFile = concatFile,
                            audioFile = audioFile,
                            audioDurationSeconds = audioDuration,
                            perSlideSeconds = perSlideSeconds,
                            outputFile = tempOut,
                        )
                    runFfmpegProcess(
                        command = command,
                        workDir = workDir,
                        env = env,
                        expectedDurationSeconds = expectedDurationSeconds,
                        onProgressPercent = onRenderProgress,
                    )
                    if (!tempOut.exists() || tempOut.length() <= 0L) {
                        throw IOException("Generated video file is empty")
                    }

                    val videoDir =
                        File(
                                App.videoDownloadDir.ifBlank {
                                    FileUtil.getExternalDownloadDirectory().absolutePath
                                }
                            )
                            .apply { mkdirs() }
                    val finalFile = uniqueFile(videoDir, buildVideoFileName(post))
                    try {
                        tempOut.inputStream().use { input ->
                            finalFile.outputStream().use { output -> input.copyTo(output) }
                        }
                    } catch (th: Throwable) {
                        finalFile.delete()
                        throw th
                    }

                    runCatching {
                        MediaScannerConnection.scanFile(
                            App.context,
                            arrayOf(finalFile.absolutePath),
                            arrayOf("video/mp4"),
                            null,
                        )
                    }

                    DatabaseUtil.insertInfo(
                        DownloadedVideoInfo(
                            id = 0,
                            videoTitle = post.title.ifBlank { "TikTok Video" },
                            videoAuthor = post.author.ifBlank { "TikTok" },
                            videoUrl = post.canonicalUrl,
                            thumbnailUrl = post.images.firstOrNull().orEmpty(),
                            videoPath = finalFile.absolutePath,
                            videoId = post.id,
                            extractor = "TikTok",
                        )
                    )
                    finalFile.absolutePath
                } finally {
                    runCatching {
                        if (wakeLock?.isHeld == true) wakeLock.release()
                    }
                    runCatching { workDir.deleteRecursively() }
                }
            }.onFailure { th ->
                if (th is CancellationException) throw th
            }
        }

    fun enqueueVideoDownload(post: TikTokPhotoPost, selectedSlideIndices: List<Int>) {
        val validCount =
            selectedSlideIndices.filter { it in post.images.indices }.distinct().size
        if (validCount == 0) return

        val postTitle =
            post.title.ifBlank {
                post.author.takeIf { it.isNotEmpty() }?.let { "@$it" } ?: "TikTok Video"
            }
        val taskId = "tiktok_video_${post.id}_${System.currentTimeMillis()}"
        val notificationId = taskId.hashCode()
        val hasAudio = !post.musicUrl.isNullOrBlank()
        val totalAssets = validCount + if (hasAudio) 1 else 0

        val job =
            App.applicationScope.launch(Dispatchers.IO) {
                try {
                    withContext(Dispatchers.Main) {
                        App.context.makeToast(R.string.tiktok_creating_video)
                    }
                    NotificationUtil.notifyProgress(
                        notificationId = notificationId,
                        progress = 0,
                        text = App.context.getString(R.string.tiktok_photo_progress, 0, totalAssets),
                        title = postTitle,
                        taskId = taskId,
                    )

                    val result =
                        downloadAsVideo(
                            post = post,
                            selectedSlideIndices = selectedSlideIndices,
                            onDownloadProgress = { completed, total ->
                                val pct =
                                    if (total > 0) ((completed * 65f) / total).toInt().coerceIn(0, 65)
                                    else 65
                                NotificationUtil.notifyProgress(
                                    notificationId = notificationId,
                                    progress = pct,
                                    text =
                                        App.context.getString(
                                            R.string.tiktok_photo_progress,
                                            completed,
                                            total,
                                        ),
                                    title = postTitle,
                                    taskId = taskId,
                                )
                            },
                            onRendering = {
                                NotificationUtil.notifyProgress(
                                    notificationId = notificationId,
                                    progress = 65,
                                    text = App.context.getString(R.string.tiktok_merging_video),
                                    title = postTitle,
                                    taskId = taskId,
                                )
                            },
                            onRenderProgress = { pct ->
                                NotificationUtil.notifyProgress(
                                    notificationId = notificationId,
                                    progress = pct,
                                    text =
                                        "${App.context.getString(R.string.tiktok_merging_video)} ($pct%)",
                                    title = postTitle,
                                    taskId = taskId,
                                )
                            },
                        )

                    result
                        .onSuccess { videoPath ->
                            val openIntent =
                                FileUtil.createIntentForOpeningFile(videoPath)?.let {
                                    PendingIntent.getActivity(
                                        App.context,
                                        notificationId,
                                        it,
                                        PendingIntent.FLAG_IMMUTABLE,
                                    )
                                }
                            val savedText = App.context.getString(R.string.tiktok_video_saved)
                            NotificationUtil.finishNotification(
                                notificationId = notificationId,
                                title = postTitle,
                                text = savedText,
                                intent = openIntent,
                            )
                            withContext(Dispatchers.Main) { App.context.makeToast(savedText) }
                        }
                        .onFailure { th ->
                            if (th is CancellationException) throw th
                            NotificationUtil.cancelNotification(notificationId)
                            NotificationUtil.notifyError(
                                title = postTitle,
                                textId = R.string.tiktok_video_failed,
                                notificationId = notificationId,
                                report = th.message ?: "Unknown error",
                            )
                            withContext(Dispatchers.Main) {
                                App.context.makeToast(R.string.tiktok_video_failed)
                            }
                        }
                } catch (_: CancellationException) {
                    NotificationUtil.cancelNotification(notificationId)
                } finally {
                    activeTasks.remove(taskId)
                }
            }
        activeTasks[taskId] = job
        if (!job.isActive) activeTasks.remove(taskId)
    }
}
