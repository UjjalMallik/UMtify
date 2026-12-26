package com.music.bitchord.extensions

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Playback state as extensions see it, and the translation from a
 * stream of player snapshots to the Orpheon `track` / `playback` /
 * `queue` events.
 *
 * The player reports far more often than a script should be woken:
 * every buffering flip, metadata touch and timeline edit reaches
 * [ExtensionEventMapper.onSnapshot]. The mapper keeps the last
 * snapshot it acted on and emits only real transitions — a track
 * starting, pausing, resuming, seeking, ending, being skipped, the
 * queue changing shape — plus a throttled position tick while
 * playing, so a scrobbler can tell half-way from the start without
 * being flooded. Nothing is invented: every event is a difference
 * between two snapshots the real player produced.
 */
data class PlaybackSnapshot(
    val track: TrackInfo?,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    /** Media3 playback state name: idle, buffering, ready, ended. */
    val state: String,
    val queue: List<TrackInfo> = emptyList(),
    val queueIndex: Int = -1,
    val atMs: Long = System.currentTimeMillis(),
) {
    val trackKey: String? get() = track?.let { it.uri.ifBlank { it.id } }
}

/** One event to deliver: the listener name and its JSON payload. */
data class ExtensionEvent(val name: String, val json: String)

object ExtensionPlaybackJson {

    fun trackObject(track: TrackInfo): JsonObject {
        val base = ExtJson.encodeToJsonElement(TrackInfo.serializer(), track)
        return base as JsonObject
    }

    /**
     * `myspoti.player.current()`: the track's own fields at the top
     * level (what a script reading `current().title` expects), the
     * same track nested under `track`, and the live position/state
     * beside them.
     */
    fun nowPlaying(snapshot: PlaybackSnapshot): String? {
        val track = snapshot.track ?: return null
        val fields = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        fields.putAll(trackObject(track))
        fields["track"] = trackObject(track)
        fields["positionMs"] = JsonPrimitive(snapshot.positionMs.coerceAtLeast(0))
        fields["durationMs"] = JsonPrimitive(
            snapshot.durationMs.takeIf { it > 0 } ?: track.durationMs,
        )
        fields["isPlaying"] = JsonPrimitive(snapshot.isPlaying)
        fields["playing"] = JsonPrimitive(snapshot.isPlaying)
        fields["state"] = JsonPrimitive(stateName(snapshot))
        fields["queueIndex"] = JsonPrimitive(snapshot.queueIndex)
        return JsonObject(fields).toString()
    }

    fun stateName(snapshot: PlaybackSnapshot): String = when {
        snapshot.track == null -> "idle"
        snapshot.state == "ended" -> "ended"
        snapshot.isPlaying -> "playing"
        snapshot.state == "buffering" -> "buffering"
        else -> "paused"
    }
}

class ExtensionEventMapper(
    private val positionTickMs: Long = POSITION_TICK_MS,
) {
    private var last: PlaybackSnapshot? = null
    private var lastPositionTickAtMs: Long = 0L
    private var trackStartedAtMs: Long = 0L

    @Synchronized
    fun reset() {
        last = null
        lastPositionTickAtMs = 0L
        trackStartedAtMs = 0L
    }

    /** Events for the move from the previous snapshot to [snapshot]. */
    @Synchronized
    fun onSnapshot(snapshot: PlaybackSnapshot): List<ExtensionEvent> {
        val previous = last
        val events = mutableListOf<ExtensionEvent>()
        val trackChanged = previous?.trackKey != snapshot.trackKey
        if (trackChanged) {
            val prevTrack = previous?.track
            if (prevTrack != null && previous != null) {
                val skipped = previous.state != "ended" &&
                    (previous.durationMs <= 0 ||
                        previous.positionMs < previous.durationMs - END_TOLERANCE_MS)
                events += playbackEvent(
                    if (skipped) "skipped" else "ended",
                    previous,
                    extra = mapOf("skipped" to JsonPrimitive(skipped)),
                )
            }
            if (snapshot.track != null) {
                trackStartedAtMs = snapshot.atMs
                lastPositionTickAtMs = snapshot.atMs
                events += trackEvent("started", snapshot, previous)
                events += playbackEvent(
                    if (snapshot.isPlaying) "playing" else "paused",
                    snapshot,
                )
            }
            if (snapshot.queue.isNotEmpty() || previous?.queue?.isNotEmpty() == true) {
                events += queueEvent(snapshot)
            }
        } else if (snapshot.track != null && previous != null) {
            when {
                snapshot.state == "ended" && previous.state != "ended" ->
                    events += playbackEvent("ended", snapshot)
                snapshot.isPlaying && !previous.isPlaying ->
                    events += playbackEvent("playing", snapshot)
                !snapshot.isPlaying && previous.isPlaying &&
                    snapshot.state != "buffering" ->
                    events += playbackEvent("paused", snapshot)
                isSeek(previous, snapshot) ->
                    events += playbackEvent("seeked", snapshot)
            }
            if (queueShapeChanged(previous, snapshot)) {
                events += queueEvent(snapshot)
            }
        }
        last = snapshot
        return events
    }

    /**
     * The throttled position tick, or null when it is not due: not
     * playing, no track, or the last tick (or track start) is still
     * inside [positionTickMs].
     */
    @Synchronized
    fun positionTick(nowMs: Long): ExtensionEvent? {
        val snapshot = last ?: return null
        if (snapshot.track == null || !snapshot.isPlaying) return null
        if (snapshot.state == "ended") return null
        if (nowMs - lastPositionTickAtMs < positionTickMs) return null
        lastPositionTickAtMs = nowMs
        // The stored snapshot's position is as old as its timestamp;
        // while playing the playhead has moved with the clock.
        val advanced = snapshot.copy(
            positionMs = snapshot.positionMs + (nowMs - snapshot.atMs).coerceAtLeast(0),
            atMs = nowMs,
        )
        last = advanced
        return playbackEvent("position", advanced)
    }

    private fun isSeek(previous: PlaybackSnapshot, snapshot: PlaybackSnapshot): Boolean {
        val expected = previous.positionMs +
            if (previous.isPlaying) (snapshot.atMs - previous.atMs).coerceAtLeast(0) else 0L
        return kotlin.math.abs(snapshot.positionMs - expected) > SEEK_TOLERANCE_MS
    }

    private fun queueShapeChanged(
        previous: PlaybackSnapshot,
        snapshot: PlaybackSnapshot,
    ): Boolean {
        if (previous.queueIndex != snapshot.queueIndex) return true
        if (previous.queue.size != snapshot.queue.size) return true
        return previous.queue.zip(snapshot.queue).any { (a, b) ->
            a.uri.ifBlank { a.id } != b.uri.ifBlank { b.id }
        }
    }

    private fun baseFields(
        type: String,
        state: String,
        snapshot: PlaybackSnapshot,
    ): LinkedHashMap<String, kotlinx.serialization.json.JsonElement> {
        val fields = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        fields["type"] = JsonPrimitive(type)
        fields["state"] = JsonPrimitive(state)
        fields["isPlaying"] = JsonPrimitive(snapshot.isPlaying)
        fields["playing"] = JsonPrimitive(snapshot.isPlaying)
        fields["positionMs"] = JsonPrimitive(snapshot.positionMs.coerceAtLeast(0))
        fields["durationMs"] = JsonPrimitive(
            snapshot.durationMs.takeIf { it > 0 }
                ?: snapshot.track?.durationMs ?: 0L,
        )
        fields["queueIndex"] = JsonPrimitive(snapshot.queueIndex)
        fields["atMs"] = JsonPrimitive(snapshot.atMs)
        if (trackStartedAtMs > 0L) {
            fields["startedAtMs"] = JsonPrimitive(trackStartedAtMs)
        }
        snapshot.track?.let { fields["track"] = ExtensionPlaybackJson.trackObject(it) }
        return fields
    }

    private fun trackEvent(
        state: String,
        snapshot: PlaybackSnapshot,
        previous: PlaybackSnapshot?,
    ): ExtensionEvent {
        val fields = baseFields(ExtensionRuntime.EVENT_TRACK, state, snapshot)
        // The track's own fields flattened beside the nested copy:
        // listeners in the wild read both shapes.
        snapshot.track?.let { fields.putAll(ExtensionPlaybackJson.trackObject(it)) }
        previous?.track?.let {
            fields["previousTrack"] = ExtensionPlaybackJson.trackObject(it)
            fields["previousPositionMs"] =
                JsonPrimitive(previous.positionMs.coerceAtLeast(0))
        }
        return ExtensionEvent(ExtensionRuntime.EVENT_TRACK, JsonObject(fields).toString())
    }

    private fun playbackEvent(
        state: String,
        snapshot: PlaybackSnapshot,
        extra: Map<String, JsonPrimitive> = emptyMap(),
    ): ExtensionEvent {
        val fields = baseFields(ExtensionRuntime.EVENT_PLAYBACK, state, snapshot)
        fields.putAll(extra)
        return ExtensionEvent(
            ExtensionRuntime.EVENT_PLAYBACK,
            JsonObject(fields).toString(),
        )
    }

    private fun queueEvent(snapshot: PlaybackSnapshot): ExtensionEvent {
        val fields = baseFields(ExtensionRuntime.EVENT_QUEUE, "changed", snapshot)
        fields["queue"] = JsonArray(
            snapshot.queue.take(MAX_QUEUE_TRACKS)
                .map { ExtensionPlaybackJson.trackObject(it) },
        )
        fields["index"] = JsonPrimitive(snapshot.queueIndex)
        fields["currentIndex"] = JsonPrimitive(snapshot.queueIndex)
        return ExtensionEvent(ExtensionRuntime.EVENT_QUEUE, JsonObject(fields).toString())
    }

    companion object {
        /** Position ticks while playing; a scrobbler needs progress, not a flood. */
        const val POSITION_TICK_MS = 15_000L
        const val SEEK_TOLERANCE_MS = 4_000L
        const val END_TOLERANCE_MS = 3_000L
        const val MAX_QUEUE_TRACKS = 100
    }
}
