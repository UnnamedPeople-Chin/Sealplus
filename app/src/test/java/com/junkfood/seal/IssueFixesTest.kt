package com.junkfood.seal

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import com.junkfood.seal.download.Task
import com.junkfood.seal.download.TaskFactory
import com.junkfood.seal.download.decodeTaskList
import com.junkfood.seal.download.encodeTaskList
import com.junkfood.seal.ui.page.shouldAllowUpdateSheetTransition
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.FileUtil
import com.junkfood.seal.util.Format
import com.junkfood.seal.util.ReleaseNoteBlock
import com.junkfood.seal.util.ReleaseNoteSpan
import com.junkfood.seal.util.ReleaseNotesParser
import com.junkfood.seal.util.ThumbnailUtil
import com.junkfood.seal.util.TikTokPhotoPost
import com.junkfood.seal.util.TikTokPhotoUtil
import com.junkfood.seal.util.UpdateUtil
import com.junkfood.seal.util.UpdateUtil.resolveVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale

class IssueFixesTest {
    @Test
    fun sanitizeCustomCommandUrls_stripsInjectedOptionFlagsAndKeepsUrls() {
        val mixed = "https://example.com/x --exec touch --config-locations /tmp/x https://youtu.be/abc -o bad ytsearch:test"
        assertEquals(
            listOf("https://example.com/x", "touch", "/tmp/x", "https://youtu.be/abc", "bad", "ytsearch:test"),
            DownloadUtil.sanitizeCustomCommandUrls(mixed),
        )
        assertEquals(emptyList<String>(), DownloadUtil.sanitizeCustomCommandUrls("--exec -f --cookies -o"))
        assertEquals(emptyList<String>(), DownloadUtil.sanitizeCustomCommandUrls("   \n\t  "))
    }

    @Test
    fun normalizeUrls_canonicalizePinterestAndStripYouTubeAutoMix() {
        assertEquals(
            "https://www.pinterest.com/pin/1121748219720052669/",
            DownloadUtil.canonicalizePinterestUrl(
                "https://id.pinterest.com/pin/1121748219720052669/sent/?invite_code=abc&sfo=1"
            ),
        )
        assertEquals(
            "https://www.pinterest.com/pin/1121748219720052669/",
            DownloadUtil.normalizeInputUrl(
                "https://www.pinterest.com/login/?next=%2Fpin%2F1121748219720052669%2Fsent%2F%3Finvite_code%3Dabc"
            ),
        )
        assertEquals(
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            DownloadUtil.normalizeYouTubeMixUrl(
                "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVMdQw4w9WgXcQ&index=2"
            ),
        )
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            DownloadUtil.normalizeInputUrl(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RDdQw4w9WgXcQ"
            ),
        )
        val regularPlaylist =
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=OLAK5uy_example123&index=1"
        assertEquals(regularPlaylist, DownloadUtil.normalizeYouTubeMixUrl(regularPlaylist))
    }

    @Test
    fun archiveHelpers_matchCaseInsensitivelyAndRemoveOnlyTargetEntry() {
        val archiveFile = File.createTempFile("seal_archive_test", ".txt")
        try {
            archiveFile.writeText(
                "youtube abc123\n" +
                    "instagram xyz789\n" +
                    "tiktok abc123\n"
            )

            assertTrue(
                FileUtil.containsArchiveEntry(
                    archiveFile = archiveFile,
                    extractorKey = "Youtube",
                    extractor = "youtube",
                    videoId = "abc123",
                )
            )
            assertFalse(
                FileUtil.containsArchiveEntry(
                    archiveFile = archiveFile,
                    extractorKey = "Youtube",
                    extractor = "youtube",
                    videoId = "missing",
                )
            )

            assertTrue(
                FileUtil.removeEntryFromArchiveFile(
                    archiveFile = archiveFile,
                    extractor = "Youtube",
                    videoId = "abc123",
                )
            )
            assertFalse(
                FileUtil.containsArchiveEntry(
                    archiveFile = archiveFile,
                    extractorKey = "Youtube",
                    extractor = "youtube",
                    videoId = "abc123",
                )
            )
            assertTrue(
                FileUtil.containsArchiveEntry(
                    archiveFile = archiveFile,
                    extractorKey = "TikTok",
                    extractor = "tiktok",
                    videoId = "abc123",
                )
            )
            assertTrue(
                FileUtil.containsArchiveEntry(
                    archiveFile = archiveFile,
                    extractorKey = "Instagram",
                    extractor = "instagram",
                    videoId = "xyz789",
                )
            )
        } finally {
            archiveFile.delete()
        }
    }

    @Test
    fun filenameAndTemplateHelpers_boundIdAndSanitizeFat32Chars() {
        assertEquals(
            DownloadUtil.OUTPUT_TEMPLATE_ID,
            DownloadUtil.migrateOutputTemplate("%(title).200B [%(id)s].%(ext)s"),
        )
        assertEquals(
            "%(title).200B.%(ext)s",
            DownloadUtil.migrateOutputTemplate("%(title).200B.%(ext)s"),
        )
        assertEquals(
            "Title _ With _ Illegal _ Chars _ End",
            FileUtil.sanitizeFileName("Title : With / Illegal * Chars | End... "),
        )
        assertEquals("download", FileUtil.sanitizeFileName("   ...  "))
    }

    @Test
    fun formatHelpers_preferOriginalAudioAndDisambiguateDuplicateHlsIds() {
        assertEquals(
            "lang,res:1080",
            DownloadUtil.resolveFormatSorter(
                formatSorting = false,
                sortingFields = "",
                preferOriginalAudio = true,
                presetSorter = "res:1080",
            ),
        )
        assertEquals(
            "lang,vcodec:av01",
            DownloadUtil.resolveFormatSorter(
                formatSorting = true,
                sortingFields = "vcodec:av01",
                preferOriginalAudio = true,
                presetSorter = "res:1080",
            ),
        )
        assertEquals(
            "res:1080,lang",
            DownloadUtil.resolveFormatSorter(
                formatSorting = true,
                sortingFields = "res:1080,lang",
                preferOriginalAudio = true,
                presetSorter = "",
            ),
        )

        val video = Format(formatId = "137", vcodec = "avc1", acodec = "none")
        val audioEn = Format(formatId = "251", vcodec = "none", acodec = "opus", language = "en", languagePreference = 10)
        val audioEs = Format(formatId = "251", vcodec = "none", acodec = "opus", language = "es", languagePreference = -1)
        val uniqueAudio = Format(formatId = "140", vcodec = "none", acodec = "mp4a", language = "en")

        assertEquals(
            "137+251[language=en]",
            TaskFactory.buildFormatSelector(listOf(video, audioEn), listOf(video, audioEn, audioEs)),
        )
        assertEquals(
            "137+140",
            TaskFactory.buildFormatSelector(listOf(video, uniqueAudio), listOf(video, uniqueAudio)),
        )
    }

    @Test
    fun tikTokPhotoUrlHelpers_detectAndCanonicalizePhotoUrls() {
        val fullPhotoUrl =
            "https://www.tiktok.com/@_.ismail10/photo/7715173486842400018?_r=1&_t=ZS-9Bx3FFoeio8"
        assertTrue(TikTokPhotoUtil.isTikTokPhotoUrl(fullPhotoUrl))
        assertEquals(
            "https://www.tiktok.com/@_.ismail10/photo/7715173486842400018",
            TikTokPhotoUtil.canonicalizeTikTokPhotoUrl(fullPhotoUrl),
        )

        val mobileNoHandleUrl = "https://m.tiktok.com/photo/7715173486842400018?foo=bar"
        assertTrue(TikTokPhotoUtil.isTikTokPhotoUrl(mobileNoHandleUrl))
        assertEquals(
            "https://www.tiktok.com/photo/7715173486842400018",
            TikTokPhotoUtil.canonicalizeTikTokPhotoUrl(mobileNoHandleUrl),
        )

        assertTrue(TikTokPhotoUtil.isPotentialTikTokShortlink("https://vt.tiktok.com/ZSsGFYjM8/"))
        assertTrue(TikTokPhotoUtil.isPotentialTikTokShortlink("https://vm.tiktok.com/ZM123/"))
        assertTrue(TikTokPhotoUtil.isPotentialTikTokShortlink("https://www.tiktok.com/t/ZP8abc/"))

        val videoUrl = "https://www.tiktok.com/@_.ismail10/video/7715173486842400018"
        assertFalse(TikTokPhotoUtil.isTikTokPhotoUrl(videoUrl))
        assertFalse(TikTokPhotoUtil.isPotentialTikTokShortlink(videoUrl))
        assertNull(TikTokPhotoUtil.canonicalizeTikTokPhotoUrl(videoUrl))

        val youtubeUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        assertFalse(TikTokPhotoUtil.isTikTokPhotoUrl(youtubeUrl))
        assertFalse(TikTokPhotoUtil.isPotentialTikTokShortlink(youtubeUrl))
    }

    @Test
    fun tikWmParser_extractsSlidesMusicAndRejectsUnsafeUrls() {
        val validJson =
            """
            {
              "code": 0,
              "msg": "success",
              "data": {
                "id": "7715173486842400018",
                "title": "Barca Vibes #fyp",
                "music": "/music/7715173486842400018.mp3",
                "music_info": {
                  "title": "original sound - dennnyn",
                  "play": ""
                },
                "images": [
                  "https://p16-common-sign.tiktokcdn-us.com/slide1.jpeg",
                  "file:///etc/passwd",
                  "javascript:alert(1)",
                  "https://p16-common-sign.tiktokcdn-us.com/slide2.webp"
                ],
                "author": {
                  "unique_id": "_.ismail10",
                  "nickname": "Ismail"
                }
              }
            }
            """.trimIndent()

        val parsed =
            TikTokPhotoUtil.parseTikWmResponse(
                jsonText = validJson,
                fallbackUrl = "https://www.tiktok.com/@_.ismail10/photo/7715173486842400018",
            )
        assertTrue(parsed.isSuccess)
        val post = parsed.getOrThrow()
        assertEquals("7715173486842400018", post.id)
        assertEquals("Barca Vibes #fyp", post.title)
        assertEquals("_.ismail10", post.author)
        assertEquals(
            listOf(
                "https://p16-common-sign.tiktokcdn-us.com/slide1.jpeg",
                "https://p16-common-sign.tiktokcdn-us.com/slide2.webp",
            ),
            post.images,
        )
        assertEquals("https://www.tikwm.com/music/7715173486842400018.mp3", post.musicUrl)
        assertEquals("original sound - dennnyn", post.musicTitle)

        val unsafeMusicJson =
            """
            {
              "code": 0,
              "msg": "success",
              "data": {
                "id": "123",
                "music": "javascript:alert(1)",
                "images": ["https://cdn.example.com/1.jpg"]
              }
            }
            """.trimIndent()
        val unsafeMusicPost =
            TikTokPhotoUtil.parseTikWmResponse(unsafeMusicJson, "https://www.tiktok.com/photo/123")
                .getOrThrow()
        assertNull(unsafeMusicPost.musicUrl)

        val emptyImagesJson = """{"code":0,"msg":"success","data":{"id":"123","images":[]}}"""
        assertTrue(TikTokPhotoUtil.parseTikWmResponse(emptyImagesJson, "https://www.tiktok.com/photo/123").isFailure)

        val errorJson = """{"code":-1,"msg":"Free Api Limit: 1 request/second"}"""
        assertTrue(TikTokPhotoUtil.parseTikWmResponse(errorJson, "https://www.tiktok.com/photo/123").isFailure)
    }

    @Test
    fun tikTokPhotoFileHelpers_detectExtensionsAndBuildSafeSlideNames() {
        val jpegMagic = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val webpMagic = "RIFF1234WEBP".toByteArray(Charsets.US_ASCII)

        assertEquals("jpg", TikTokPhotoUtil.detectImageExtension(null, jpegMagic))
        assertEquals("png", TikTokPhotoUtil.detectImageExtension("application/octet-stream", pngMagic))
        assertEquals("webp", TikTokPhotoUtil.detectImageExtension(null, webpMagic))
        assertEquals("webp", TikTokPhotoUtil.detectImageExtension("image/webp", jpegMagic))
        assertEquals("png", TikTokPhotoUtil.detectImageExtension("image/png", jpegMagic))

        val singlePost =
            TikTokPhotoPost(
                id = "7715",
                canonicalUrl = "https://www.tiktok.com/@u/photo/7715",
                title = "Hello: World / Test?*",
                author = "u",
                images = listOf("https://cdn.example.com/1.jpg"),
            )
        assertEquals(
            "Hello_ World _ Test__ [7715].jpg",
            TikTokPhotoUtil.buildSlideFileName(singlePost, 0, "jpg"),
        )

        val multiPost =
            singlePost.copy(
                images = listOf("https://cdn.example.com/1.jpg", "https://cdn.example.com/2.png")
            )
        assertEquals(
            "Hello_ World _ Test__ [7715] (01).jpg",
            TikTokPhotoUtil.buildSlideFileName(multiPost, 0, "jpg"),
        )
        assertEquals(
            "Hello_ World _ Test__ [7715] (02).png",
            TikTokPhotoUtil.buildSlideFileName(multiPost, 1, "png"),
        )

        val tempDir = Files.createTempDirectory("seal_tiktok_photo_test").toFile()
        try {
            val first = TikTokPhotoUtil.uniqueFile(tempDir, "slide.jpg")
            assertEquals("slide.jpg", first.name)
            first.writeText("one")
            val second = TikTokPhotoUtil.uniqueFile(tempDir, "slide.jpg")
            assertEquals("slide (1).jpg", second.name)
            second.writeText("two")
            val third = TikTokPhotoUtil.uniqueFile(tempDir, "slide.jpg")
            assertEquals("slide (2).jpg", third.name)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun releaseNotesParser_parsesStructureInlineSpansAndRejectsUnsafeLinks() {
        val markdown =
            """
            <!-- internal comment -->
            ## What's New in v3.4.0

            ### TikTok Support
            - **Full `/photo/` support**: saves slides to `Downloads/SealPlus/Photos`
              with *optional* MP3 audio ([Seal #2331](https://github.com/JunkFood02/Seal/issues/2331)).
              - Nested point with unsafe [click](javascript:alert(1)) and [file](file:///etc/passwd).

            ---
            Visit https only or read summary.
            """.trimIndent()

        val blocks = ReleaseNotesParser.parse(markdown, dialogTitle = "Seal Plus v3.4.0")
        assertTrue(blocks[0] is ReleaseNoteBlock.Heading)
        val heading = blocks[0] as ReleaseNoteBlock.Heading
        assertEquals(3, heading.level)
        assertEquals(listOf(ReleaseNoteSpan.Text("TikTok Support")), heading.spans)

        val bullet1 = blocks[1] as ReleaseNoteBlock.BulletItem
        assertEquals(0, bullet1.indentLevel)
        assertTrue(bullet1.spans.contains(ReleaseNoteSpan.Bold("Full ")))
        assertTrue(bullet1.spans.contains(ReleaseNoteSpan.Code("/photo/")))
        assertTrue(bullet1.spans.contains(ReleaseNoteSpan.Code("Downloads/SealPlus/Photos")))
        assertTrue(bullet1.spans.contains(ReleaseNoteSpan.Italic("optional")))
        assertTrue(
            bullet1.spans.contains(
                ReleaseNoteSpan.Link(
                    label = "Seal #2331",
                    url = "https://github.com/JunkFood02/Seal/issues/2331",
                )
            )
        )

        val bullet2 = blocks[2] as ReleaseNoteBlock.BulletItem
        assertEquals(1, bullet2.indentLevel)
        assertFalse(bullet2.spans.any { it is ReleaseNoteSpan.Link })
        assertTrue(bullet2.spans.contains(ReleaseNoteSpan.Text("click")))
        assertTrue(bullet2.spans.contains(ReleaseNoteSpan.Text("file")))

        assertEquals(ReleaseNoteBlock.Divider, blocks[3])
        assertEquals(
            ReleaseNoteBlock.Paragraph(
                listOf(ReleaseNoteSpan.Text("Visit https only or read summary."))
            ),
            blocks[4],
        )
    }

    @Test
    fun updateUtilHelpers_resolveVersionSelectAssetAndFormatMetadata() {
        val release =
            UpdateUtil.Release(
                tagName = "v3.4.1",
                name = "Release Notes Polish",
                publishedAt = "2026-12-08T04:27:10Z",
                assets =
                    listOf(
                        UpdateUtil.AssetsItem(
                            name = "SealPlus-3.4.1-arm64-v8a.apk.sha256",
                            size = 128L,
                            browserDownloadUrl = "https://example.com/sha256",
                        ),
                        UpdateUtil.AssetsItem(
                            name = "SealPlus-3.4.1-universal.apk",
                            size = 95_000_000L,
                            browserDownloadUrl = "https://example.com/universal.apk",
                        ),
                        UpdateUtil.AssetsItem(
                            name = "SealPlus-3.4.1-arm64-v8a.apk",
                            size = 70_480_779L,
                            browserDownloadUrl = "https://example.com/arm64.apk",
                        ),
                    ),
            )

        val resolved = release.resolveVersion()
        assertEquals("3.4.1", resolved.toVersionName())

        val matchedArm64 =
            UpdateUtil.findMatchingAsset(release, supportedAbis = arrayOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("SealPlus-3.4.1-arm64-v8a.apk", matchedArm64?.name)

        val fallbackUniversal =
            UpdateUtil.findMatchingAsset(release, supportedAbis = arrayOf("x86_64"))
        assertEquals("SealPlus-3.4.1-universal.apk", fallbackUniversal?.name)

        val formattedDate = ReleaseNotesParser.formatReleaseDate("2026-12-08T04:27:10Z")
        assertTrue(!formattedDate.isNullOrBlank() && formattedDate.contains("2026"))
        assertNull(ReleaseNotesParser.formatReleaseDate("invalid-date"))

        assertEquals("67.2 MB", ReleaseNotesParser.formatApkSize(70_480_779L))
        assertEquals("512 KB", ReleaseNotesParser.formatApkSize(524_288L))
        assertNull(ReleaseNotesParser.formatApkSize(0L))
        assertNull(ReleaseNotesParser.formatApkSize(null))

        assertEquals("v3.6.1 \u2192 v3.6.2", ReleaseNotesParser.formatVersionTransition("3.6.1", "v3.6.2"))
        assertNull(ReleaseNotesParser.formatVersionTransition("3.6.2", "v3.6.2"))
        assertNull(ReleaseNotesParser.formatVersionTransition(null, "v3.6.2"))

        assertEquals("Seal Plus" to "v3.6.2", ReleaseNotesParser.splitHeaderTitleAndBadge("Seal Plus v3.6.2", "v3.6.2"))
        assertEquals("Release Notes Polish" to "v3.4.1", ReleaseNotesParser.splitHeaderTitleAndBadge("Release Notes Polish", "v3.4.1"))
        assertEquals("v3.6.2" to null, ReleaseNotesParser.splitHeaderTitleAndBadge("v3.6.2", "v3.6.2"))
    }

    @Test
    fun tikTokPhotoVideoHelpers_computeCanvasTimingManifestAndFfmpegArgs() {
        val jsonWithDuration =
            """
            {
              "code": 0,
              "msg": "success",
              "data": {
                "id": "7716035264551865622",
                "title": "Kindness: Strength / Boundaries?",
                "music_info": {
                  "title": "original sound - ralphxaudio",
                  "play": "https://cdn.example.com/sound.mp3",
                  "duration": 20
                },
                "images": ["https://cdn.example.com/cover.jpg"],
                "author": {"unique_id": "deepbysaqlain"}
              }
            }
            """.trimIndent()
        val parsed =
            TikTokPhotoUtil.parseTikWmResponse(
                jsonText = jsonWithDuration,
                fallbackUrl = "https://www.tiktok.com/@deepbysaqlain/photo/7716035264551865622",
            ).getOrThrow()
        assertEquals(20, parsed.musicDurationSeconds)
        assertEquals(
            "Kindness_ Strength _ Boundaries_ [7716035264551865622].mp4",
            TikTokPhotoUtil.buildVideoFileName(parsed),
        )

        // Canvas dimensions: even, no upscaling, orientation-aware
        assertEquals(1080 to 1920, TikTokPhotoUtil.computeCanvasSize(2160, 3840))
        assertEquals(720 to 1280, TikTokPhotoUtil.computeCanvasSize(721, 1281))
        assertEquals(1920 to 1080, TikTokPhotoUtil.computeCanvasSize(3840, 2160))
        assertEquals(1080 to 1080, TikTokPhotoUtil.computeCanvasSize(1440, 1440))
        assertEquals(1080 to 1920, TikTokPhotoUtil.computeCanvasSize(0, 0))

        // Slide timing rules
        assertEquals(20.0, TikTokPhotoUtil.computeSlideDurationSeconds(1, 20.0), 0.001)
        assertEquals(5.0, TikTokPhotoUtil.computeSlideDurationSeconds(1, null), 0.001)
        assertEquals(5.0, TikTokPhotoUtil.computeSlideDurationSeconds(4, 20.0), 0.001)
        assertEquals(1.5, TikTokPhotoUtil.computeSlideDurationSeconds(10, 8.0), 0.001)
        assertEquals(3.0, TikTokPhotoUtil.computeSlideDurationSeconds(3, null), 0.001)

        // Locale safety (Indonesian locale uses ',' for decimals unless Locale.US is enforced)
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("id-ID"))

            val slide1 = File("/tmp/slide_000.jpg")
            val slide2 = File("/tmp/slide_001.jpg")
            val audio = File("/tmp/audio.mp3")
            val concatFile = File("/tmp/slides.txt")
            val outFile = File("/tmp/output.mp4")

            val manifest = TikTokPhotoUtil.buildConcatManifest(listOf(slide1, slide2), 4.5)
            assertEquals(
                "file 'slide_000.jpg'\nduration 4.500\nfile 'slide_001.jpg'\nduration 4.500\nfile 'slide_001.jpg'\n",
                manifest,
            )

            // Single slide with audio: explicit stream mapping, fast still-image encode, progress pipe, and hard -t cap alongside -shortest
            val singleAudioCmd =
                TikTokPhotoUtil.buildFfmpegSlideshowCommand(
                    ffmpegPath = "/lib/libffmpeg.so",
                    slideFiles = listOf(slide1),
                    concatFile = null,
                    audioFile = audio,
                    audioDurationSeconds = 20.0,
                    perSlideSeconds = 20.0,
                    outputFile = outFile,
                )
            assertTrue("-loop" in singleAudioCmd)
            assertTrue("-shortest" in singleAudioCmd)
            assertTrue("-progress" in singleAudioCmd)
            assertTrue("pipe:1" in singleAudioCmd)
            assertTrue("-nostats" in singleAudioCmd)
            assertTrue("0:v:0" in singleAudioCmd)
            assertTrue("1:a:0" in singleAudioCmd)
            assertTrue("21.000" in singleAudioCmd)
            assertTrue("fps=5,format=yuv420p" in singleAudioCmd)
            assertTrue("ultrafast" in singleAudioCmd)
            assertFalse("fps=30,format=yuv420p" in singleAudioCmd)
            assertTrue("libx264" in singleAudioCmd)
            assertTrue("aac" in singleAudioCmd)
            assertTrue("+faststart" in singleAudioCmd)
            assertFalse("-an" in singleAudioCmd)

            // Single slide with audio of unknown duration: still maps streams & relies on -shortest without crashing
            val singleUnknownDurCmd =
                TikTokPhotoUtil.buildFfmpegSlideshowCommand(
                    ffmpegPath = "/lib/libffmpeg.so",
                    slideFiles = listOf(slide1),
                    concatFile = null,
                    audioFile = audio,
                    audioDurationSeconds = null,
                    perSlideSeconds = 5.0,
                    outputFile = outFile,
                )
            assertTrue("0:v:0" in singleUnknownDurCmd)
            assertTrue("1:a:0" in singleUnknownDurCmd)
            assertTrue("-shortest" in singleUnknownDurCmd)
            assertFalse("-t" in singleUnknownDurCmd)

            // Single slide without audio
            val singleSilentCmd =
                TikTokPhotoUtil.buildFfmpegSlideshowCommand(
                    ffmpegPath = "/lib/libffmpeg.so",
                    slideFiles = listOf(slide1),
                    concatFile = null,
                    audioFile = null,
                    audioDurationSeconds = null,
                    perSlideSeconds = 5.0,
                    outputFile = outFile,
                )
            assertTrue("0:v:0" in singleSilentCmd)
            assertFalse("1:a:0" in singleSilentCmd)
            assertTrue("-an" in singleSilentCmd)
            assertTrue("5.000" in singleSilentCmd)
            assertFalse("-shortest" in singleSilentCmd)

            // Multi-slide where audio is shorter than total duration -> loop audio + explicit map
            val multiLoopCmd =
                TikTokPhotoUtil.buildFfmpegSlideshowCommand(
                    ffmpegPath = "/lib/libffmpeg.so",
                    slideFiles = listOf(slide1, slide2, slide1, slide2, slide1),
                    concatFile = concatFile,
                    audioFile = audio,
                    audioDurationSeconds = 4.0,
                    perSlideSeconds = 1.5,
                    outputFile = outFile,
                )
            assertTrue("-stream_loop" in multiLoopCmd)
            assertTrue("0:v:0" in multiLoopCmd)
            assertTrue("1:a:0" in multiLoopCmd)
            assertTrue("7.500" in multiLoopCmd)
            assertTrue("fps=5,format=yuv420p" in multiLoopCmd)
            assertTrue("aac" in multiLoopCmd)

            // Multi-slide matching audio duration -> no loop needed
            val multiFitCmd =
                TikTokPhotoUtil.buildFfmpegSlideshowCommand(
                    ffmpegPath = "/lib/libffmpeg.so",
                    slideFiles = listOf(slide1, slide2),
                    concatFile = concatFile,
                    audioFile = audio,
                    audioDurationSeconds = 10.0,
                    perSlideSeconds = 5.0,
                    outputFile = outFile,
                )
            assertFalse("-stream_loop" in multiFitCmd)
            assertTrue("10.000" in multiFitCmd)

            // Multi-slide silent
            val multiSilentCmd =
                TikTokPhotoUtil.buildFfmpegSlideshowCommand(
                    ffmpegPath = "/lib/libffmpeg.so",
                    slideFiles = listOf(slide1, slide2, slide1),
                    concatFile = concatFile,
                    audioFile = null,
                    audioDurationSeconds = null,
                    perSlideSeconds = 3.0,
                    outputFile = outFile,
                )
            assertTrue("0:v:0" in multiSilentCmd)
            assertFalse("1:a:0" in multiSilentCmd)
            assertTrue("-an" in multiSilentCmd)
            assertTrue("9.000" in multiSilentCmd)

            // FFmpeg progress parsing & merge percentage mapping
            assertEquals(12_500_000L, TikTokPhotoUtil.parseFfmpegProgressMicros("out_time_us=12500000"))
            assertEquals(8_000_000L, TikTokPhotoUtil.parseFfmpegProgressMicros("out_time_ms=8000000"))
            assertNull(TikTokPhotoUtil.parseFfmpegProgressMicros("out_time_us=N/A"))
            assertNull(TikTokPhotoUtil.parseFfmpegProgressMicros("out_time_us=-500"))
            assertNull(TikTokPhotoUtil.parseFfmpegProgressMicros("frame=120"))
            assertEquals(65, TikTokPhotoUtil.computeMergeProgressPercent(0L, 60.0))
            assertEquals(82, TikTokPhotoUtil.computeMergeProgressPercent(30_000_000L, 60.0))
            assertEquals(99, TikTokPhotoUtil.computeMergeProgressPercent(60_000_000L, 60.0))
            assertEquals(99, TikTokPhotoUtil.computeMergeProgressPercent(90_000_000L, 60.0))
            assertEquals(65, TikTokPhotoUtil.computeMergeProgressPercent(10_000_000L, 0.0))
            assertFalse(TikTokPhotoUtil.cancelTask("non-existent-tiktok-task"))

            // FFmpeg runtime environment prioritizes ffmpeg libs first, with python and aria2c fallbacks
            val env =
                TikTokPhotoUtil.buildFfmpegEnvironment(
                    packagesDir = File("/data/packages"),
                    binDir = File("/app/lib/arm64"),
                    cacheDir = File("/data/cache"),
                    existingPath = "/system/bin",
                )
            val ld = env["LD_LIBRARY_PATH"]!!.replace('\\', '/')
            val idxFfmpeg = ld.indexOf("/data/packages/ffmpeg/usr/lib")
            val idxPython = ld.indexOf("/data/packages/python/usr/lib")
            val idxAria2c = ld.indexOf("/data/packages/aria2c/usr/lib")
            assertTrue(idxFfmpeg >= 0 && idxPython > idxFfmpeg && idxAria2c > idxPython)
            val pathEnv = env["PATH"]!!.replace('\\', '/')
            assertTrue("/system/bin:" in pathEnv && pathEnv.endsWith("/app/lib/arm64"))
            assertTrue(env["TMPDIR"]!!.replace('\\', '/').endsWith("/data/cache"))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun upstreamSyncHelpers_taskBackupResilienceAndThumbnailJpegDetection() {
        val task1 =
            Task(
                url = "https://example.com/v1",
                preferences = DownloadUtil.DownloadPreferences.EMPTY,
                id = "task-1",
            )
        val state1 =
            Task.State(
                downloadState = Task.DownloadState.Idle,
                videoInfo = null,
                viewState = Task.ViewState(url = "https://example.com/v1", title = "First"),
            )
        val task2 =
            Task(
                url = "https://example.com/v2",
                preferences = DownloadUtil.DownloadPreferences.EMPTY,
                id = "task-2",
            )
        val state2 =
            Task.State(
                downloadState = Task.DownloadState.ReadyWithInfo,
                videoInfo = null,
                viewState = Task.ViewState(url = "https://example.com/v2", title = "Second"),
            )

        val encoded = encodeTaskList(linkedMapOf(task1 to state1, task2 to state2))
        val decoded = decodeTaskList(encoded)
        assertEquals(2, decoded.size)
        assertEquals("First", decoded[task1]?.viewState?.title)
        assertEquals("Second", decoded[task2]?.viewState?.title)

        // Inject a malformed pair into the serialized array and confirm valid entries survive
        val withCorruptEntry =
            encoded.removeSuffix("]") + """,{"bad":true},{"bad":true}]"""
        val recovered = decodeTaskList(withCorruptEntry)
        assertEquals(2, recovered.size)
        assertEquals("First", recovered[task1]?.viewState?.title)
        assertEquals("Second", recovered[task2]?.viewState?.title)

        // JPEG magic byte detection for Original-quality JPG passthrough
        assertTrue(ThumbnailUtil.isJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())))
        assertFalse(ThumbnailUtil.isJpeg("RIFF1234WEBP".toByteArray(Charsets.US_ASCII)))
        assertFalse(ThumbnailUtil.isJpeg(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)))
        assertFalse(ThumbnailUtil.isJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
        assertFalse(ThumbnailUtil.isJpeg(ByteArray(0)))
    }

    @Test
    fun updaterFixes_candidateResolutionAndApkDirectoryFallback() {
        val current = UpdateUtil.Version.Stable(3, 6, 0)
        val newerRelease = UpdateUtil.Release(tagName = "v3.6.1", name = "Seal Plus v3.6.1")
        val sameRelease = UpdateUtil.Release(tagName = "v3.6.0", name = "Seal Plus v3.6.0")
        val olderRelease = UpdateUtil.Release(tagName = "v3.5.1", name = "Seal Plus v3.5.1")

        assertEquals(newerRelease, UpdateUtil.resolveUpdateCandidate(current, newerRelease))
        assertNull(UpdateUtil.resolveUpdateCandidate(current, sameRelease))
        assertNull(UpdateUtil.resolveUpdateCandidate(current, olderRelease))

        val tempRoot =
            File(System.getProperty("java.io.tmpdir"), "sealplus-updater-test-${System.nanoTime()}")
        try {
            val externalDir = File(tempRoot, "ext/apk")
            val cacheDir = File(tempRoot, "cache")

            val resolvedExternal = UpdateUtil.resolveApkDirectory(externalDir, cacheDir)
            assertEquals(externalDir, resolvedExternal)
            assertTrue(resolvedExternal.exists() && resolvedExternal.isDirectory)

            val resolvedFallback = UpdateUtil.resolveApkDirectory(null, cacheDir)
            assertEquals(File(cacheDir, "apk"), resolvedFallback)
            assertTrue(resolvedFallback.exists() && resolvedFallback.isDirectory)
        } finally {
            tempRoot.deleteRecursively()
        }

        // Atom feed + expanded assets fallback parsing (used when api.github.com returns HTTP 403/429)
        val sampleAtom =
            """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <updated>2026-12-25T07:02:04Z</updated>
                <link rel="alternate" type="text/html" href="https://github.com/UnnamedPeople-Chin/Sealplus/releases/tag/v3.6.3-beta.1"/>
                <title>Seal Plus v3.6.3 Beta</title>
                <content type="html">&lt;p&gt;Beta build&lt;/p&gt;</content>
              </entry>
              <entry>
                <updated>2026-12-25T07:02:04Z</updated>
                <link rel="alternate" type="text/html" href="https://github.com/UnnamedPeople-Chin/Sealplus/releases/tag/v3.6.2"/>
                <title>Seal Plus v3.6.2</title>
                <content type="html">&lt;h3&gt;UI Polish&lt;/h3&gt;&lt;ul&gt;&lt;li&gt;&lt;strong&gt;Bottom Sheet&lt;/strong&gt;: Cleaner &lt;code&gt;UpdateDialog&lt;/code&gt;.&lt;/li&gt;&lt;/ul&gt;&lt;p&gt;See &lt;a href=&quot;https://github.com/UnnamedPeople-Chin/Sealplus&quot;&gt;repo&lt;/a&gt;&lt;/p&gt;</content>
              </entry>
            </feed>
            """.trimIndent()
        val parsedReleases = UpdateUtil.parseReleasesAtom(sampleAtom)
        assertEquals(2, parsedReleases.size)
        val latestStable = UpdateUtil.selectLatestRelease(parsedReleases, stable = true)
        assertEquals("v3.6.2", latestStable?.tagName)
        assertEquals("Seal Plus v3.6.2", latestStable?.name)
        assertEquals("2026-12-25T07:02:04Z", latestStable?.publishedAt)
        assertTrue(latestStable?.body?.contains("### UI Polish") == true)
        assertTrue(latestStable?.body?.contains("- **Bottom Sheet**: Cleaner `UpdateDialog`.") == true)
        assertTrue(latestStable?.body?.contains("[repo](https://github.com/UnnamedPeople-Chin/Sealplus)") == true)
        val latestPre = UpdateUtil.selectLatestRelease(parsedReleases, stable = false)
        assertEquals("v3.6.3-beta.1", latestPre?.tagName)

        val sampleExpandedAssets =
            """
            <ul>
              <li class="Box-row">
                <a href="/UnnamedPeople-Chin/Sealplus/releases/download/v3.6.2/SealPlus-3.6.2-arm64-v8a.apk">SealPlus-3.6.2-arm64-v8a.apk</a>
                <span>59.7 MB</span>
              </li>
              <li class="Box-row">
                <a href="/UnnamedPeople-Chin/Sealplus/releases/download/v3.6.2/SealPlus-3.6.2-universal.apk">SealPlus-3.6.2-universal.apk</a>
                <span>190 MB</span>
              </li>
            </ul>
            """.trimIndent()
        val parsedAssets = UpdateUtil.parseExpandedAssetsHtml(sampleExpandedAssets)
        assertEquals(2, parsedAssets.size)
        assertEquals("SealPlus-3.6.2-arm64-v8a.apk", parsedAssets[0].name)
        assertEquals(
            "https://github.com/UnnamedPeople-Chin/Sealplus/releases/download/v3.6.2/SealPlus-3.6.2-arm64-v8a.apk",
            parsedAssets[0].browserDownloadUrl,
        )
        assertEquals("59.7 MB", ReleaseNotesParser.formatApkSize(parsedAssets[0].size))
        assertEquals(524_288L, UpdateUtil.parseHumanSizeBytes("512 KB"))
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun updateSheetTransition_allowsExpandingWhileDownloadingAndBlocksHidingOnly() {
        assertTrue(shouldAllowUpdateSheetTransition(isDownloading = true, targetValue = SheetValue.Expanded))
        assertTrue(shouldAllowUpdateSheetTransition(isDownloading = true, targetValue = SheetValue.PartiallyExpanded))
        assertFalse(shouldAllowUpdateSheetTransition(isDownloading = true, targetValue = SheetValue.Hidden))
        assertTrue(shouldAllowUpdateSheetTransition(isDownloading = false, targetValue = SheetValue.Hidden))
        assertTrue(shouldAllowUpdateSheetTransition(isDownloading = false, targetValue = SheetValue.Expanded))
    }
}
