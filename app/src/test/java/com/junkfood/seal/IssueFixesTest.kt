package com.junkfood.seal

import com.junkfood.seal.download.TaskFactory
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.FileUtil
import com.junkfood.seal.util.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
}
