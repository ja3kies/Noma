package dev.juuri.noma.updates

internal const val PREVIEW_APK = "noma-preview.apk"
internal const val PREVIEW_FEED = "https://api.github.com/repos/ja3kies/Noma/releases?per_page=30"

internal data class PreviewReleaseEntry(
    val tag: String,
    val prerelease: Boolean,
    val draft: Boolean,
    val assets: Set<String>,
)

internal data class PreviewRelease(val code: Int) {
    val pageUrl: String get() = "https://github.com/ja3kies/Noma/releases/tag/noma-preview-$code"
}

internal fun newestPreview(entries: List<PreviewReleaseEntry>): PreviewRelease? {
    return entries.asSequence()
        .filter { it.prerelease && !it.draft && PREVIEW_APK in it.assets }
        .mapNotNull { Regex("noma-preview-([1-9][0-9]{0,9})").matchEntire(it.tag)?.groupValues?.get(1)?.toIntOrNull() }
        .filter { it in 3..2_100_000_000 }
        .maxOrNull()?.let(::PreviewRelease)
}
