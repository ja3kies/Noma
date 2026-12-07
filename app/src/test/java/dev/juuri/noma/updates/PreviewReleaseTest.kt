package dev.juuri.noma.updates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewReleaseTest {
    private fun release(tag: String, preview: Boolean = true, draft: Boolean = false, asset: String = PREVIEW_APK) =
        PreviewReleaseEntry(tag, preview, draft, setOf(asset))

    @Test fun picksHighestNumericBuildWithTheExactPublicPreviewAsset() {
        val latest = newestPreview(listOf(
            release("noma-preview-90"),
            release("noma-preview-100"),
            release("noma-preview-200", preview = false),
            release("noma-preview-201", draft = true),
            release("noma-preview-202", asset = "noma-debug.apk"),
        ))
        assertEquals(100, latest?.code)
        assertEquals("https://github.com/ja3kies/Noma/releases/tag/noma-preview-100", latest?.pageUrl)
    }

    @Test fun malformedOrOutOfRangeTagsCannotConstructReleaseLinks() {
        assertNull(newestPreview(listOf(
            release("noma-preview-001"),
            release("noma-preview-100/path"),
            release("noma-preview-2147483648"),
            release("noma-preview-2100000001"),
            release("noma-preview-2"),
        )))
    }
}
