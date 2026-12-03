package moe.rukamori.archivetune.playback.api

import java.security.MessageDigest

/** Auth is derived from the already-signed-in account, never from stream URLs. */
fun youtubeListenHeaders(
    cookie: String,
    sapisid: String,
    clientId: String,
    clientVersion: String,
    userAgent: String,
    visitorData: String?,
    pageId: String?,
): Map<String, String> {
    val origin = "https://music.youtube.com"
    val timestamp = System.currentTimeMillis() / 1000
    val digest = MessageDigest.getInstance("SHA-1")
        .digest("$timestamp $sapisid $origin".encodeToByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return buildMap {
        put("Cookie", cookie)
        put("Authorization", "SAPISIDHASH ${timestamp}_$digest")
        put("X-Goog-AuthUser", "0")
        put("X-Goog-Api-Format-Version", "1")
        put("X-Origin", origin)
        put("Referer", "$origin/")
        put("X-YouTube-Client-Name", clientId)
        put("X-YouTube-Client-Version", clientVersion)
        put("User-Agent", userAgent)
        put("Cache-Control", "no-cache")
        visitorData?.let { put("X-Goog-Visitor-Id", it) }
        pageId?.let { put("X-Goog-PageId", it) }
    }
}
