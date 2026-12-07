package dev.juuri.noma.updates

import org.json.JSONArray
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal object GithubPreviewFeed {
    private const val MAX_BYTES = 512 * 1024

    // Synchronous and bounded: callers must use an IO dispatcher.
    fun get(): PreviewRelease? {
        val connection = URL(PREVIEW_FEED).openConnection() as HttpsURLConnection
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Noma-Preview")
            check(connection.responseCode == 200) { "Preview feed unavailable" }
            val json = connection.inputStream.buffered().use { input ->
                val data = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                val until = System.nanoTime() + 8_000_000_000L
                while (true) {
                    check(System.nanoTime() < until) { "Preview feed timed out" }
                    val read = input.read(buffer)
                    if (read == -1) break
                    check(data.size() + read <= MAX_BYTES) { "Preview feed too large" }
                    data.write(buffer, 0, read)
                }
                JSONArray(data.toString(Charsets.UTF_8.name()))
            }
            newestPreview(List(json.length()) { index ->
                val entry = json.getJSONObject(index)
                val assets = entry.getJSONArray("assets")
                PreviewReleaseEntry(
                    entry.getString("tag_name"), entry.getBoolean("prerelease"), entry.getBoolean("draft"),
                    buildSet {
                        for (i in 0 until assets.length()) {
                            val asset = assets.getJSONObject(i)
                            if (asset.optString("state") == "uploaded") add(asset.optString("name"))
                        }
                    }
                )
            })
        } finally {
            connection.disconnect()
        }
    }
}
