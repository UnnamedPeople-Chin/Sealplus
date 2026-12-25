package com.junkfood.seal.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.junkfood.seal.App
import com.junkfood.seal.App.Companion.context
import com.junkfood.seal.R
import com.junkfood.seal.util.FileUtil.getFileProvider
import com.junkfood.seal.util.PreferenceUtil.getInt
import com.junkfood.seal.util.PreferenceUtil.getString
import com.junkfood.seal.util.PreferenceUtil.updateLong
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.util.Locale
import java.util.regex.Pattern
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.util.concurrent.TimeUnit

object UpdateUtil {

    private const val OWNER = "UnnamedPeople-Chin"
    private const val REPO = "Sealplus"
    private const val ARM64 = "arm64-v8a"
    private const val ARM32 = "armeabi-v7a"
    private const val X86 = "x86"
    private const val X64 = "x86_64"
    private const val TAG = "UpdateUtil"
    private const val USER_AGENT = "SealPlus"
    private const val RELEASES_API_URL =
        "https://api.github.com/repos/${OWNER}/${REPO}/releases?per_page=15"
    private const val RELEASES_ATOM_URL = "https://github.com/${OWNER}/${REPO}/releases.atom"
    private const val EXPANDED_ASSETS_BASE_URL =
        "https://github.com/${OWNER}/${REPO}/releases/expanded_assets/"
    private const val RELEASES_ETAG_KEY = "github_releases_etag"
    private const val RELEASES_CACHE_KEY = "github_releases_cache_json"

    private fun getClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private const val ytdlpNightlyBuildRelease =
        "https://api.github.com/repos/yt-dlp/yt-dlp-nightly-builds/releases/latest"

    private val jsonFormat = Json { ignoreUnknownKeys = true }

    suspend fun updateYtDlp(): YoutubeDL.UpdateStatus? =
        withContext(Dispatchers.IO) {
            val channel =
                when (YT_DLP_UPDATE_CHANNEL.getInt()) {
                    YT_DLP_NIGHTLY -> YoutubeDL.UpdateChannel.NIGHTLY
                    else -> YoutubeDL.UpdateChannel.STABLE
                }

            YoutubeDL.getInstance()
                .updateYoutubeDL(appContext = context, updateChannel = channel)
                .also {
                    if (it == YoutubeDL.UpdateStatus.DONE) {
                        YoutubeDL.getInstance().version(context)?.let {
                            PreferenceUtil.encodeString(YT_DLP_VERSION, it)
                        }
                    }
                    val now = System.currentTimeMillis()
                    YT_DLP_UPDATE_TIME.updateLong(now)
                }
        }

    fun Release.resolveVersion(): Version =
        (tagName?.takeIf { it.isNotBlank() } ?: name).toVersion()

    fun findMatchingAsset(
        release: Release,
        supportedAbis: Array<String> = Build.SUPPORTED_ABIS,
    ): AssetsItem? {
        val apkAssets =
            release.assets?.filter { it.name?.endsWith(".apk", ignoreCase = true) == true }
                ?: return null
        for (abi in supportedAbis) {
            apkAssets.firstOrNull { it.name?.contains(abi, ignoreCase = true) == true }?.let {
                return it
            }
        }
        return apkAssets.firstOrNull {
            it.name?.contains("universal", ignoreCase = true) == true
        } ?: apkAssets.firstOrNull()
    }

    internal fun selectLatestRelease(releaseList: List<Release>, stable: Boolean): Release? =
        releaseList
            .asSequence()
            .filter { it.draft != true }
            .filter { if (stable) it.resolveVersion() is Version.Stable else true }
            .maxByOrNull { it.resolveVersion() }

    fun getLatestRelease(): Release {
        val stable = UPDATE_CHANNEL.getInt() == STABLE
        val cachedEtag = RELEASES_ETAG_KEY.getString()
        val cachedJson = RELEASES_CACHE_KEY.getString()

        val requestBuilder =
            Request.Builder()
                .url(RELEASES_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", USER_AGENT)
        if (cachedEtag.isNotBlank() && cachedJson.isNotBlank()) {
            requestBuilder.header("If-None-Match", cachedEtag)
        }

        val client = getClient()
        return client.newCall(requestBuilder.build()).execute().use { response ->
            when {
                response.code == 304 && cachedJson.isNotBlank() -> {
                    val releaseList = jsonFormat.decodeFromString<List<Release>>(cachedJson)
                    selectLatestRelease(releaseList, stable)
                        ?: throw IOException("No valid release found")
                }

                response.isSuccessful -> {
                    val bodyText =
                        response.body?.string()
                            ?: throw IOException("Empty response body from releases API")
                    val releaseList = jsonFormat.decodeFromString<List<Release>>(bodyText)
                    response.header("ETag")?.takeIf { it.isNotBlank() }?.let { etag ->
                        PreferenceUtil.encodeString(RELEASES_ETAG_KEY, etag)
                        PreferenceUtil.encodeString(RELEASES_CACHE_KEY, bodyText)
                    }
                    selectLatestRelease(releaseList, stable)
                        ?: throw IOException("No valid release found")
                }

                response.code == 403 || response.code == 429 || response.code >= 500 -> {
                    Log.w(TAG, "GitHub API unavailable (HTTP ${response.code}); falling back to Atom feed")
                    getLatestReleaseFromAtomFeed(client = client, stable = stable)
                }

                else -> throw IOException("GitHub releases API HTTP ${response.code}")
            }
        }
    }

    private fun getLatestReleaseFromAtomFeed(client: OkHttpClient, stable: Boolean): Release {
        val atomRequest =
            Request.Builder().url(RELEASES_ATOM_URL).header("User-Agent", USER_AGENT).build()
        val atomXml =
            client.newCall(atomRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("GitHub releases Atom feed HTTP ${response.code}")
                }
                response.body?.string()
                    ?: throw IOException("Empty response body from releases Atom feed")
            }

        val selected =
            selectLatestRelease(parseReleasesAtom(atomXml), stable)
                ?: throw IOException("No valid release found in Atom feed")
        val tag =
            selected.tagName?.takeIf { it.isNotBlank() }
                ?: throw IOException("Missing tag in Atom release entry")

        val assetsRequest =
            Request.Builder()
                .url("${EXPANDED_ASSETS_BASE_URL}${tag}")
                .header("User-Agent", USER_AGENT)
                .build()
        val assetsHtml =
            client.newCall(assetsRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("GitHub expanded assets HTTP ${response.code}")
                }
                response.body?.string().orEmpty()
            }
        val assets = parseExpandedAssetsHtml(assetsHtml)
        return selected.copy(assets = assets)
    }

    private val ATOM_ENTRY_REGEX = Regex("""<entry\b[^>]*>(.*?)</entry>""", RegexOption.DOT_MATCHES_ALL)
    private val ATOM_TAG_HREF_REGEX =
        Regex("""<link\b[^>]*href="([^"]*/releases/tag/([^"/?#]+))"[^>]*/?>""")
    private val ATOM_TITLE_REGEX = Regex("""<title\b[^>]*>(.*?)</title>""", RegexOption.DOT_MATCHES_ALL)
    private val ATOM_UPDATED_REGEX = Regex("""<updated\b[^>]*>(.*?)</updated>""", RegexOption.DOT_MATCHES_ALL)
    private val ATOM_CONTENT_REGEX = Regex("""<content\b[^>]*>(.*?)</content>""", RegexOption.DOT_MATCHES_ALL)
    private val HTML_LI_REGEX = Regex("""<li\b[^>]*>(.*?)</li>""", RegexOption.DOT_MATCHES_ALL)
    private val APK_HREF_REGEX =
        Regex("""href="(/${OWNER}/${REPO}/releases/download/[^"]+\.apk)"""", RegexOption.IGNORE_CASE)
    private val HUMAN_SIZE_REGEX = Regex(""">(\d+(?:\.\d+)?)\s*(Bytes|KB|MB|GB)<""", RegexOption.IGNORE_CASE)

    internal fun parseReleasesAtom(atomXml: String): List<Release> {
        return ATOM_ENTRY_REGEX.findAll(atomXml)
            .mapNotNull { match ->
                val entry = match.groupValues[1]
                val linkMatch = ATOM_TAG_HREF_REGEX.find(entry) ?: return@mapNotNull null
                val htmlUrl = unescapeHtmlEntities(linkMatch.groupValues[1])
                val rawTag =
                    runCatching { URLDecoder.decode(linkMatch.groupValues[2], "UTF-8") }
                        .getOrDefault(linkMatch.groupValues[2])
                val title =
                    ATOM_TITLE_REGEX.find(entry)?.groupValues?.get(1)?.let(::unescapeHtmlEntities)?.trim()
                val updated = ATOM_UPDATED_REGEX.find(entry)?.groupValues?.get(1)?.trim()
                val body =
                    ATOM_CONTENT_REGEX.find(entry)?.groupValues?.get(1)?.let { content ->
                        atomHtmlToMarkdown(unescapeHtmlEntities(content))
                    }
                Release(
                    htmlUrl = htmlUrl,
                    tagName = rawTag,
                    name = title?.takeIf { it.isNotBlank() } ?: rawTag,
                    draft = false,
                    publishedAt = updated,
                    body = body,
                )
            }
            .toList()
    }

    internal fun atomHtmlToMarkdown(rawHtml: String): String {
        if (rawHtml.isBlank()) return ""
        var text = rawHtml.replace("\r\n", "\n")
        text =
            text.replace(Regex("""<a\b[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)) {
                val url = it.groupValues[1].trim()
                val label = it.groupValues[2].replace(Regex("""<[^>]+>"""), "").trim()
                if (label.isNotEmpty()) "[$label]($url)" else url
            }
        text =
            text.replace(Regex("""<(?:strong|b)\b[^>]*>(.*?)</(?:strong|b)>""", RegexOption.DOT_MATCHES_ALL)) {
                "**${it.groupValues[1]}**"
            }
        text =
            text.replace(Regex("""<(?:em|i)\b[^>]*>(.*?)</(?:em|i)>""", RegexOption.DOT_MATCHES_ALL)) {
                "*${it.groupValues[1]}*"
            }
        text =
            text.replace(Regex("""<code\b[^>]*>(.*?)</code>""", RegexOption.DOT_MATCHES_ALL)) {
                "`${it.groupValues[1]}`"
            }
        text =
            text.replace(Regex("""<h([1-6])\b[^>]*>(.*?)</h\1>""", RegexOption.DOT_MATCHES_ALL)) {
                val level = it.groupValues[1].toIntOrNull()?.coerceIn(1, 6) ?: 3
                "\n${"#".repeat(level)} ${it.groupValues[2].trim()}\n"
            }
        text =
            text.replace(Regex("""<li\b[^>]*>(.*?)</li>""", RegexOption.DOT_MATCHES_ALL)) {
                "\n- ${it.groupValues[1].trim()}"
            }
        text = text.replace(Regex("""<hr\b[^>]*/?>"""), "\n---\n")
        text = text.replace(Regex("""<br\b[^>]*/?>"""), "\n")
        text = text.replace(Regex("""</(?:p|ul|ol|div)>"""), "\n")
        text = text.replace(Regex("""<[^>]+>"""), "")
        text = unescapeHtmlEntities(text)
        return text
            .lines()
            .map { it.trimEnd() }
            .joinToString("\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    internal fun parseExpandedAssetsHtml(html: String): List<AssetsItem> {
        val items = mutableListOf<AssetsItem>()
        for (liMatch in HTML_LI_REGEX.findAll(html)) {
            val block = liMatch.groupValues[1]
            val hrefMatch = APK_HREF_REGEX.find(block) ?: continue
            val path = hrefMatch.groupValues[1]
            val fileName = path.substringAfterLast('/')
            val sizeBytes =
                HUMAN_SIZE_REGEX.find(block)?.let { m ->
                    parseHumanSizeBytes("${m.groupValues[1]} ${m.groupValues[2]}")
                }
            items.add(
                AssetsItem(
                    name = fileName,
                    size = sizeBytes,
                    browserDownloadUrl = "https://github.com$path",
                )
            )
        }
        return items
    }

    internal fun parseHumanSizeBytes(sizeText: String): Long? {
        val parts = sizeText.trim().split(Regex("""\s+"""))
        if (parts.size != 2) return null
        val value = parts[0].toDoubleOrNull() ?: return null
        val multiplier =
            when (parts[1].uppercase(Locale.US)) {
                "BYTES" -> 1.0
                "KB" -> 1024.0
                "MB" -> 1024.0 * 1024.0
                "GB" -> 1024.0 * 1024.0 * 1024.0
                else -> return null
            }
        return (value * multiplier).toLong().takeIf { it > 0L }
    }

    private fun unescapeHtmlEntities(input: String): String =
        input
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")

    fun isUpdateAvailable(release: Release, context: Context = App.context): Boolean =
        context.getCurrentVersion() < release.resolveVersion()

    internal fun resolveUpdateCandidate(currentVersion: Version, latestRelease: Release): Release? =
        if (currentVersion < latestRelease.resolveVersion()) latestRelease else null

    internal fun resolveApkDirectory(externalFilesDir: File?, cacheDir: File): File {
        val apkDir = externalFilesDir ?: File(cacheDir, "apk")
        if (!apkDir.exists()) apkDir.mkdirs()
        return apkDir
    }

    suspend fun checkForUpdate(context: Context = App.context): Release? =
        withContext(Dispatchers.IO) {
            resolveUpdateCandidate(
                currentVersion = context.getCurrentVersion(),
                latestRelease = getLatestRelease(),
            )
        }

    private fun Context.getCurrentVersion(): Version =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager
                .getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
                .versionName
                .toVersion()
        } else {
            packageManager.getPackageInfo(packageName, 0).versionName.toVersion()
        }

    private fun Context.getLatestApk(): File =
        File(resolveApkDirectory(getExternalFilesDir("apk"), cacheDir), "latest.apk")

    fun installLatestApk(context: Context = App.context) =
        context.run {
            kotlin
                .runCatching {
                    val apkFile = getLatestApk()
                    require(apkFile.exists()) { "Downloaded APK not found" }
                    val contentUri =
                        FileProvider.getUriForFile(this, getFileProvider(), apkFile)
                    val intent =
                        Intent(Intent.ACTION_VIEW).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            setDataAndType(contentUri, "application/vnd.android.package-archive")
                        }
                    startActivity(intent)
                }
                .onFailure { throwable: Throwable ->
                    throwable.printStackTrace()
                    context.makeToast(R.string.app_update_failed)
                }
        }

    suspend fun deleteOutdatedApk(context: Context = App.context) =
        context.runCatching {
            val apkFile = getLatestApk()
            if (apkFile.exists()) {
                val apkVersion =
                    context.packageManager
                        .getPackageArchiveInfo(apkFile.absolutePath, 0)
                        ?.versionName
                        .toVersion()
                if (apkVersion == EMPTY_VERSION || apkVersion <= context.getCurrentVersion()) {
                    apkFile.delete()
                }
            }
        }

    suspend fun downloadApk(
        context: Context = App.context,
        release: Release,
    ): Flow<DownloadStatus> =
        withContext(Dispatchers.IO) {
            val apkFile = context.getLatestApk()
            if (apkFile.exists()) {
                val apkVersion =
                    context.packageManager
                        .getPackageArchiveInfo(apkFile.absolutePath, 0)
                        ?.versionName
                        .toVersion()
                val targetVersion = release.resolveVersion()
                Log.d(TAG, apkVersion.toString())
                if (
                    apkVersion != EMPTY_VERSION &&
                        targetVersion != EMPTY_VERSION &&
                        apkVersion >= targetVersion
                ) {
                    return@withContext flow<DownloadStatus> {
                        emit(DownloadStatus.Finished(apkFile))
                    }
                }
            }

            val targetUrl =
                findMatchingAsset(release)?.browserDownloadUrl
                    ?: throw IOException("No compatible APK asset found for this device")
            val request = Request.Builder().url(targetUrl).build()
            val response = getClient().newCall(request).execute()
            if (!response.isSuccessful) {
                val code = response.code
                response.close()
                throw IOException("Failed to download APK (HTTP $code)")
            }
            val responseBody =
                response.body
                    ?: run {
                        response.close()
                        throw IOException("APK download response was empty")
                    }
            return@withContext responseBody.downloadFileWithProgress(apkFile)
        }

    private fun ResponseBody.downloadFileWithProgress(saveFile: File): Flow<DownloadStatus> =
        flow {
                emit(DownloadStatus.Progress(0))

                var deleteFile = true

                try {
                    byteStream().use { inputStream ->
                        saveFile.outputStream().use { outputStream ->
                            val totalBytes = contentLength()
                            val data = ByteArray(8_192)
                            var progressBytes = 0L

                            while (true) {
                                val bytes = inputStream.read(data)

                                if (bytes == -1) {
                                    break
                                }

                                outputStream.write(data, 0, bytes)
                                progressBytes += bytes
                                if (totalBytes > 0L) {
                                    emit(
                                        DownloadStatus.Progress(
                                            percent = ((progressBytes * 100) / totalBytes).toInt()
                                        )
                                    )
                                } else {
                                    emit(DownloadStatus.Progress(percent = -1))
                                }
                            }

                            when {
                                totalBytes > 0L && progressBytes < totalBytes ->
                                    throw Exception("missing bytes")
                                totalBytes > 0L && progressBytes > totalBytes ->
                                    throw Exception("too many bytes")
                                else -> deleteFile = false
                            }
                        }
                    }

                    emit(DownloadStatus.Finished(saveFile))
                } finally {
                    if (deleteFile) {
                        saveFile.delete()
                    }
                }
            }
            .flowOn(Dispatchers.IO)
            .distinctUntilChanged()

    @Serializable
    data class Release(
        @SerialName("html_url") val htmlUrl: String? = null,
        @SerialName("tag_name") val tagName: String? = null,
        val name: String? = null,
        val draft: Boolean? = null,
        @SerialName("prerelease") val preRelease: Boolean? = null,
        @SerialName("created_at") val createdAt: String? = null,
        @SerialName("published_at") val publishedAt: String? = null,
        val assets: List<AssetsItem>? = null,
        val body: String? = null,
    )

    @Serializable
    data class AssetsItem(
        val name: String? = null,
        @SerialName("content_type") val contentType: String? = null,
        val size: Long? = null,
        @SerialName("download_count") val downloadCount: Int? = null,
        @SerialName("created_at") val createdAt: String? = null,
        @SerialName("updated_at") val updatedAt: String? = null,
        @SerialName("browser_download_url") val browserDownloadUrl: String? = null,
    )

    sealed class DownloadStatus {
        object NotYet : DownloadStatus()

        data class Progress(val percent: Int) : DownloadStatus()

        data class Finished(val file: File) : DownloadStatus()
    }

    private val pattern = Pattern.compile("""v?(\d+)\.(\d+)\.(\d+)(-(\w+)\.(\d+))?""")
    private val EMPTY_VERSION = Version.Stable()

    fun String?.toVersion(): Version =
        this?.run {
            val matcher = pattern.matcher(this)
            if (matcher.find()) {
                val major = matcher.group(1)?.toInt() ?: 0
                val minor = matcher.group(2)?.toInt() ?: 0
                val patch = matcher.group(3)?.toInt() ?: 0
                val buildNumber = matcher.group(6)?.toInt() ?: 0
                when (matcher.group(5)) {
                    "alpha" -> Version.Alpha(major, minor, patch, buildNumber)
                    "beta" -> Version.Beta(major, minor, patch, buildNumber)
                    "rc" -> Version.ReleaseCandidate(major, minor, patch, buildNumber)
                    else -> Version.Stable(major, minor, patch)
                }
            } else EMPTY_VERSION
        } ?: EMPTY_VERSION

    sealed class Version(val major: Int, val minor: Int, val patch: Int, val build: Int = 0) :
        Comparable<Version> {
        companion object {
            // private const val ABI = 1L
            private const val BUILD = 10L
            private const val VARIANT = 100L
            private const val PATCH = 10_000L
            private const val MINOR = 1_000_000L
            private const val MAJOR = 100_000_000L

            private const val STABLE = VARIANT * 4
            private const val ALPHA = VARIANT * 1
            private const val BETA = VARIANT * 2
            private const val RELEASE_CANDIDATE = VARIANT * 3
        }

        abstract fun toVersionName(): String

        abstract fun toNumber(): Long

        class Alpha(
            versionMajor: Int = 0,
            versionMinor: Int = 0,
            versionPatch: Int = 0,
            versionBuild: Int = 0,
        ) : Version(versionMajor, versionMinor, versionPatch, versionBuild) {
            override fun toVersionName(): String = "${major}.${minor}.${patch}-alpha.$build"

            override fun toNumber(): Long =
                major * MAJOR + minor * MINOR + patch * PATCH + build * BUILD + ALPHA
        }

        class Beta(versionMajor: Int, versionMinor: Int, versionPatch: Int, versionBuild: Int) :
            Version(versionMajor, versionMinor, versionPatch, versionBuild) {
            override fun toVersionName(): String = "${major}.${minor}.${patch}-beta.$build"

            override fun toNumber(): Long =
                major * MAJOR + minor * MINOR + patch * PATCH + build * BUILD + BETA
        }

        class ReleaseCandidate(
            versionMajor: Int,
            versionMinor: Int,
            versionPatch: Int,
            versionBuild: Int,
        ) : Version(versionMajor, versionMinor, versionPatch, versionBuild) {
            override fun toVersionName(): String = "${major}.${minor}.${patch}-rc.$build"

            override fun toNumber(): Long =
                major * MAJOR + minor * MINOR + patch * PATCH + build * BUILD + RELEASE_CANDIDATE
        }

        class Stable(versionMajor: Int = 0, versionMinor: Int = 0, versionPatch: Int = 0) :
            Version(versionMajor, versionMinor, versionPatch) {
            override fun toVersionName(): String = "${major}.${minor}.${patch}"

            override fun toNumber(): Long =
                major * MAJOR + minor * MINOR + patch * PATCH + build * BUILD + STABLE
            // Prioritize stable versions

        }

        override operator fun compareTo(other: Version): Int =
            this.toNumber().compareTo(other.toNumber())
    }
}
