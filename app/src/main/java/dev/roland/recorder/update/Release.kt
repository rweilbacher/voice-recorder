package dev.roland.recorder.update

import org.json.JSONObject

/** A version number such as 0.5.1. */
data class Version(private val parts: List<Int>) : Comparable<Version> {
    override fun compareTo(other: Version): Int {
        for (i in 0 until maxOf(parts.size, other.parts.size)) {
            val difference = parts.getOrElse(i) { 0 }.compareTo(other.parts.getOrElse(i) { 0 })
            if (difference != 0) return difference
        }
        return 0
    }

    override fun toString() = parts.joinToString(".")

    companion object {
        /** Reads "0.8" or a tag such as "v0.8". Returns null for anything else. */
        fun parse(text: String): Version? {
            val parts = text.removePrefix("v").split('.').map { part -> part.takeIf { it.all(Char::isDigit) }?.toIntOrNull() ?: return null }
            return Version(parts)
        }
    }
}

/** A release on GitHub. [apk] is null until the build has attached it, a few minutes after publishing. */
data class Release(val version: Version, val apk: Apk?) {
    /** [sha256] is null if GitHub gives no checksum. */
    data class Apk(val address: String, val size: Long, val sha256: String?)

    companion object {
        /** Reads GitHub's description of a release. Returns null if its tag isn't a version. */
        fun parse(json: String): Release? {
            val release = JSONObject(json)
            val version = Version.parse(release.getString("tag_name")) ?: return null
            val assets = release.getJSONArray("assets")
            val apk = (0 until assets.length()).map(assets::getJSONObject)
                .firstOrNull { it.getString("name").endsWith(".apk") && it.optString("state", "uploaded") == "uploaded" }
            return Release(
                version,
                apk?.let {
                    val digest = it.optString("digest").takeIf { d -> d.startsWith("sha256:") }?.removePrefix("sha256:")
                    Apk(it.getString("browser_download_url"), it.getLong("size"), digest)
                },
            )
        }
    }
}
