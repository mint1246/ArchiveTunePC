package moe.rukamori.archivetune.playback.api

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.encodedPath
import io.ktor.http.takeFrom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.random.Random

/** One fresh pair of server-issued URLs per real playback session. Never persist or log them. */
class YouTubeListenEndpoints(val playback: String?, val watchtime: String?)

interface YouTubeListenTransport {
    suspend fun endpoints(videoId: String): YouTubeListenEndpoints?
    suspend fun ping(url: String, parameters: Map<String, String>): Boolean
}

private val TRACKING_HOSTS = setOf("www.youtube.com", "music.youtube.com", "s.youtube.com")
private val TRACKING_PATHS = setOf("/api/stats/playback", "/api/stats/watchtime")

/** Use a dedicated client with followRedirects=false; attach sign-in headers only to tracking endpoints. */
suspend fun sendYouTubeListenPing(
    client: HttpClient,
    baseUrl: String,
    parameters: Map<String, String>,
    authHeaders: Map<String, String>,
): Boolean {
    val target = URLBuilder().takeFrom(baseUrl)
    if (target.protocol != URLProtocol.HTTPS || target.host !in TRACKING_HOSTS ||
        target.build().port != 443 || target.user != null || target.password != null ||
        target.encodedPath !in TRACKING_PATHS
    ) return false
    parameters.forEach { (key, value) -> target.parameters[key] = value }
    return client.get(target.build()) {
        headers { authHeaders.forEach { (key, value) -> append(key, value) } }
    }.status.value in 200..299
}

/**
 * Feed from a single playback dispatcher. Only reports observed forward progress while audible.
 * Missing samples, seeks, stalls, and skipped sections must not become listen time.
 */
class YouTubeListenReporter(
    scope: CoroutineScope,
    private val minimumListenMs: () -> Long = { 10_000L },
    private val transport: () -> YouTubeListenTransport?,
) {
    private data class Segment(val start: Long, val end: Long)
    private class Session(
        val videoId: String,
        val nonce: String,
        val transport: YouTubeListenTransport,
    ) {
        val valid = kotlinx.coroutines.flow.MutableStateFlow(true)
        var endpoints: YouTubeListenEndpoints? = null
        var historySent = false
        var listenedMs = 0L
        var pendingMs = 0L
        var hasEnqueued = false
        val pending = mutableListOf<Segment>()
    }
    private data class Update(val session: Session, val segments: List<Segment>)
    private val updates = Channel<Update>(32)
    private var current: Session? = null
    private var key: Any? = null
    private var previousPosition = 0L
    private var previousTime = 0L
    private var previousPlaying = false

    init {
        scope.launch {
            for ((session, segments) in updates) {
                try {
                    if (!session.valid.value) continue
                    val endpoints = session.endpoints ?: session.transport.endpoints(session.videoId)?.also {
                        session.endpoints = it
                    } ?: continue
                    if (!session.valid.value) continue
                    val parameters = mapOf(
                        "cpn" to session.nonce,
                        "ver" to "2",
                        "c" to "WEB_REMIX",
                        "prettyPrint" to "false",
                        "ct" to seconds(segments.last().end),
                    )
                    if (!session.historySent) {
                        session.historySent = endpoints.playback?.let { session.transport.ping(it, parameters) } == true
                    }
                    if (!session.valid.value) continue
                    endpoints.watchtime?.let {
                        session.transport.ping(it, parameters + mapOf(
                            "st" to segments.joinToString(",") { segment -> seconds(segment.start) },
                            "et" to segments.joinToString(",") { segment -> seconds(segment.end) },
                        ))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Best effort: never block playback or log signed URLs or headers.
                }
            }
        }
    }

    fun sample(
        sessionKey: Any?,
        videoId: String?,
        positionMs: Long,
        nowMs: Long,
        playing: Boolean,
        eligible: Boolean,
        speed: Float = 1f,
    ) {
        if (!eligible) {
            current?.valid?.value = false
            current = null
            key = null
            previousPlaying = false
            return
        }
        if (key != sessionKey || current?.videoId != videoId) {
            current?.let(::flush)
            key = sessionKey
            previousPlaying = false
            current = null
        }
        if (current == null && playing && videoId != null && VIDEO_ID.matches(videoId)) {
            current = transport()?.let { Session(videoId, nonce(), it) }
        }
        val position = positionMs.coerceAtLeast(0)
        val elapsed = nowMs - previousTime
        val advanced = position - previousPosition
        val allowedAdvance = elapsed * speed.coerceIn(0.25f, 4f) + 250
        current?.let { session ->
            if (previousPlaying && elapsed in 1..3_000 && advanced > 0 && advanced <= allowedAdvance) {
                val last = session.pending.lastOrNull()
                if (last?.end == previousPosition) {
                    session.pending[session.pending.lastIndex] = Segment(last.start, position)
                } else {
                    session.pending += Segment(previousPosition, position)
                }
                val credited = minOf(elapsed, advanced)
                session.listenedMs += credited
                session.pendingMs += credited
            }
            val threshold = if (!session.hasEnqueued) minimumListenMs().coerceAtLeast(1_000L) else STEADY_FLUSH_INTERVAL_MS
            if (session.pendingMs >= threshold || (previousPlaying && !playing)) flush(session)
        }
        previousTime = nowMs
        previousPosition = position
        previousPlaying = playing && current != null
    }

    /** Discard the current position baseline on an explicit seek. */
    fun discontinuity() {
        previousPlaying = false
    }

    private fun flush(session: Session) {
        if (session.listenedMs < minimumListenMs().coerceAtLeast(1_000L) || session.pending.isEmpty()) return
        if (updates.trySend(Update(session, session.pending.toList())).isSuccess) session.hasEnqueued = true
        session.pending.clear()
        session.pendingMs = 0
    }

    private companion object {
        const val STEADY_FLUSH_INTERVAL_MS = 45_000L
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        const val NONCE_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        fun nonce() = buildString { repeat(16) { append(NONCE_ALPHABET[Random.nextInt(64)]) } }
        fun seconds(ms: Long) = "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}"
    }
}
