package app.openlisten.core

import java.io.Closeable
import java.io.IOException

/**
 * Everything specific to one streaming site lives behind this interface.
 *
 * [search], [lookup] and [status] block on the network and never throw.
 * [openAudio] blocks too, and throws [ConnectionLost] if there is no audio to be had.
 */
interface StreamSource {
    /** Finds streams by name. Only covers streams that chose to be listed. */
    fun search(query: String): SearchResult

    /** Opens one stream by exact alias, numeric ID or full link. */
    fun lookup(input: String): Lookup

    fun status(alias: String): StreamStatus

    /** Whether [url] is an audio address on this site. */
    fun isAudioUrl(url: String): Boolean

    /** Connects to an address from [lookup]. */
    @Throws(ConnectionLost::class)
    fun openAudio(url: String): AudioConnection
}

/** Closing this from another thread ends a blocked [read]. */
interface AudioConnection : Closeable {
    /** Returns the number of bytes read, or -1 at the end. */
    @Throws(ConnectionLost::class)
    fun read(buffer: ByteArray): Int
}

/** The network or server let us down, as opposed to the phone's own storage. */
class ConnectionLost(cause: IOException) : IOException(cause.message, cause)

data class SearchHit(val alias: String, val name: String, val location: String?)

sealed interface SearchResult {
    data class Hits(val hits: List<SearchHit>) : SearchResult
    data class Failed(val reason: String) : SearchResult
}

data class Stream(
    val alias: String,
    val name: String,
    val isLive: Boolean,
    /** The stream's own message, often its service times. */
    val note: String?,
    /** Null if the site doesn't offer this stream without signing in. */
    val audioUrl: String?,
)

sealed interface Lookup {
    data class Found(val stream: Stream) : Lookup
    data object NotFound : Lookup
    data class Failed(val reason: String) : Lookup
}

sealed interface StreamStatus {
    data object Online : StreamStatus
    data class Offline(val message: String) : StreamStatus

    /** The check itself failed, so this says nothing about whether the stream is live. */
    data class Unknown(val reason: String) : StreamStatus
}
