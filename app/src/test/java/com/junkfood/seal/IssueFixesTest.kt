package com.junkfood.seal

import com.junkfood.seal.download.TaskFactory
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.FileUtil
import com.junkfood.seal.util.Format
import com.junkfood.seal.util.TikTokPhotoPost
import com.junkfood.seal.util.TikTokPhotoUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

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
}
