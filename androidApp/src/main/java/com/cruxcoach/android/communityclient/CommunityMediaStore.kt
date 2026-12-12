package com.cruxcoach.android.communityclient

import android.app.ActivityManager
import android.content.Context
import coil.ImageLoader
import coil.compose.AsyncImagePainter
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.disk.DiskCache
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.Options
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunitySigner
import com.cruxcoach.communityclient.MediaAttachment
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.MediaReadTokens
import com.cruxcoach.communityclient.MediaRef
import com.cruxcoach.communityclient.MessageMedia
import com.cruxcoach.communityclient.RoomListItem
import com.cruxcoach.communityclient.UnixClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okio.buffer
import okio.source
import java.io.File

/**
 * A room whose media stay in memory, never on disk: one not open to all members (private, hidden,
 * a direct message), and one not known yet.
 */
internal fun RoomListItem?.keepsMediaInMemory(): Boolean =
    this == null || channel.isPrivate || channel.isHidden || channel.type == ChannelType.DM

/** A video, voice note or file fetched for playing or saving: a download file, or bytes in memory for a private room. */
internal sealed interface MediaBody {
    class OnDisk(val file: File) : MediaBody
    class InMemory(val bytes: ByteArray) : MediaBody
}

/** A checked body waiting for the save dialog's answer. */
internal class PendingSave(val attachment: MediaAttachment, val body: MediaBody)

/** Why an attachment shows no content, as the screen tells it: one line, and the button that helps. */
enum class MediaProblem { NEEDS_APPROVAL, FAILED, CORRUPT, TOO_LARGE, UNPLAYABLE }

internal fun problemOf(error: Throwable?): MediaProblem = when (error) {
    is MediaLoadException.NeedsApproval -> MediaProblem.NEEDS_APPROVAL
    is MediaLoadException.Corrupt -> MediaProblem.CORRUPT
    is MediaLoadException.TooLarge, is OutOfMemoryError -> MediaProblem.TOO_LARGE
    is kotlinx.coroutines.CancellationException -> MediaProblem.FAILED
    // A checked body the decoder cannot read cannot be shown either.
    is IllegalStateException -> MediaProblem.CORRUPT
    else -> MediaProblem.FAILED
}

/** What [state] tells about [request]: the failure of an earlier request (before "Retry") counts as none. */
internal fun problemFor(state: AsyncImagePainter.State, request: ImageRequest): MediaProblem? =
    (state as? AsyncImagePainter.State.Error)?.takeIf { it.result.request.data == request.data }?.let { problemOf(it.result.throwable) }

/**
 * One community's media on this phone, made with its client in [CommunityClientHolder]: the
 * read token, the media client ([MediaNetwork]), a Coil image loader of its own (never the app's)
 * with a memory cache, and a disk cache under the app's cache directory in a folder for this
 * community. Media from private rooms stay in memory: they are never written to disk.
 */
class CommunityMediaStore internal constructor(
    private val context: Context,
    val endpoint: CommunityEndpoint,
    val tokens: MediaReadTokens,
    private val network: MediaNetwork,
    private val disk: MediaDiskCache,
    /** Lives as long as the community's client; saves finish there when the screen is gone. */
    val scope: CoroutineScope,
    private val callFactory: OkHttpClient? = null,
    private val allowInsecure: Boolean = false,
    private val allowHardware: Boolean = true,
    /** The most a private room's video, voice note or file may hold in memory ([memoryCapFor] on a phone). */
    private val memoryCap: Long = PRIVATE_MAX_BYTES,
    outgoingDir: File = File(dirFor(context, endpoint), "outgoing"),
) {
    /**
     * Pictures and files prepared for sending (S10), in a folder under this community's media
     * folder: [wipe] and [wipeDisk] take it along.
     */
    internal val outgoing = OutgoingFiles(outgoingDir)

    /** Prepares picked pictures and files into [outgoing]. */
    internal val preparer by lazy { MediaPreparer(outgoing) }

    private val loader = lazy {
        ImageLoader.Builder(context)
            .apply { callFactory?.let { okHttpClient(it) } }
            .memoryCache { MemoryCache.Builder(context).maxSizePercent(MEMORY_SHARE).build() }
            .diskCache(null as DiskCache?)
            .respectCacheHeaders(false)
            .allowHardware(allowHardware)
            .crossfade(false)
            .build()
    }

    /** Draws this community's images, and nothing else. */
    val imageLoader: ImageLoader by loader

    /** A private room's images as checked bytes, in memory only, so the viewer need not fetch them again. */
    private val privateImages = MemoryBytes(PRIVATE_IMAGE_BYTES)

    /** The checked body the system's save dialog is open for; here, so it outlives the screen behind the dialog. */
    @Volatile
    private var pendingSave: PendingSave? = null

    private val _saving = MutableStateFlow<String?>(null)

    /** The address of the attachment a save is being prepared for (downloaded and checked before the dialog opens). */
    internal val saving: StateFlow<String?> = _saving.asStateFlow()

    /** Holders of each download file beyond the first; [release] deletes the file when the last lets go. */
    private val holds = HashMap<File, Int>()

    init {
        // Downloads left behind by an ended process.
        disk.clearDownloads()
    }

    /** [content]'s attachments on this community's server (from [tags], the `imeta` of the newest edit) and the text without their links. */
    fun media(content: String, tags: List<List<String>>): MessageMedia = MessageMedia.of(content, tags, endpoint, allowInsecure)

    /**
     * An image's bytes: from the disk cache, else downloaded (token, size cap, type, SHA-256, image
     * signature) and kept on disk unless it is from a [privateRoom].
     */
    internal suspend fun imageBytes(ref: MediaRef, mime: String, privateRoom: Boolean): Pair<ByteArray, DataSource> = withContext(Dispatchers.IO) {
        cached(ref.sha256)?.takeIf { imageBytesMatch(it, mime) }?.let { return@withContext it to DataSource.DISK }
        val bytes = network.bytes(ref, mime, IMAGE_MAX_BYTES)
        if (!imageBytesMatch(bytes, mime)) throw MediaLoadException.Corrupt("not $mime")
        if (privateRoom) privateImages.put(ref.sha256, bytes) else disk.put(ref.sha256, bytes)
        bytes to DataSource.NETWORK
    }

    /** Checked bytes this phone already holds: a private room's image in memory, else the disk cache. */
    private fun cached(sha256: String): ByteArray? = privateImages.get(sha256) ?: disk.get(sha256)

    /**
     * Shows [ref] (an image of type [mime]) at [widthPx]×[heightPx] through [imageLoader]. [attempt]
     * makes a new request after "Retry" or a granted signature.
     */
    internal fun imageRequest(ref: MediaRef, mime: String, privateRoom: Boolean, widthPx: Int, heightPx: Int, attempt: String): ImageRequest {
        val key = "community-media:${ref.sha256}"
        return ImageRequest.Builder(context)
            .data(MediaImage(ref, mime, privateRoom, attempt))
            .size(widthPx.coerceIn(1, MAX_DECODE_PX), heightPx.coerceIn(1, MAX_DECODE_PX))
            .memoryCacheKey(key)
            .placeholderMemoryCacheKey(key)
            .diskCachePolicy(CachePolicy.DISABLED)
            .crossfade(false)
            .fetcherFactory(ImageFetcherFactory())
            .build()
    }

    /** The typed model keeps Coil's own URL fetcher away from these requests. */
    private data class MediaImage(val ref: MediaRef, val mime: String, val privateRoom: Boolean, val attempt: String)

    private inner class ImageFetcherFactory : Fetcher.Factory<MediaImage> {
        override fun create(data: MediaImage, options: Options, imageLoader: ImageLoader): Fetcher = object : Fetcher {
            override suspend fun fetch(): SourceResult {
                val (bytes, source) = imageBytes(data.ref, data.mime, data.privateRoom)
                // Read from the checked array as the decoder goes, not copied into a buffer first.
                return SourceResult(ImageSource(bytes.inputStream().source().buffer(), options.context), data.mime, source)
            }
        }
    }

    /** The most a download for playing or saving may have: less for a private room's, which stays in memory. */
    internal fun downloadCap(privateRoom: Boolean): Long = if (privateRoom) memoryCap else FILE_MAX_BYTES

    /** The `imeta` size already says the attachment is over [downloadCap]: nothing is requested. */
    internal fun tooLargeToDownload(attachment: MediaAttachment, privateRoom: Boolean): Boolean =
        (attachment.size ?: 0) > downloadCap(privateRoom)

    /**
     * A video, voice note or file for playing or saving, checked like an image. A private room's
     * stays in memory (at most [downloadCap]); others go to a download file, which [release]
     * deletes. Running out of memory counts as too large.
     */
    internal suspend fun download(attachment: MediaAttachment, privateRoom: Boolean): MediaBody = try {
        fetchBody(attachment, privateRoom)
    } catch (e: OutOfMemoryError) {
        throw MediaLoadException.TooLarge()
    }

    private suspend fun fetchBody(attachment: MediaAttachment, privateRoom: Boolean): MediaBody {
        if (tooLargeToDownload(attachment, privateRoom)) throw MediaLoadException.TooLarge()
        if (attachment.kind == MediaKind.IMAGE) withContext(Dispatchers.IO) { cached(attachment.ref.sha256) }?.let { return MediaBody.InMemory(it) }
        // A file is never decoded, so only its hash must match; what plays must also be of its announced type.
        val mime = attachment.mime.takeIf { attachment.kind != MediaKind.FILE }
        if (privateRoom) return MediaBody.InMemory(network.bytes(attachment.ref, mime, memoryCap))
        val target = withContext(Dispatchers.IO) { disk.newDownload(attachment.ref.ext) }
        network.toFile(attachment.ref, mime, FILE_MAX_BYTES, target)
        return MediaBody.OnDisk(target)
    }

    /** [download] after a tap: where only the user can sign (Amber), it asks for the hour's signature first. */
    internal suspend fun downloadApproving(attachment: MediaAttachment, privateRoom: Boolean): MediaBody = try {
        download(attachment, privateRoom)
    } catch (e: MediaLoadException.NeedsApproval) {
        if (!approve()) throw e
        download(attachment, privateRoom)
    }

    /** One more holder of [body] (the player's video, saved as well): its file goes after the last [release]. */
    internal fun retain(body: MediaBody) {
        if (body is MediaBody.OnDisk) synchronized(holds) { holds[body.file] = (holds[body.file] ?: 0) + 1 }
    }

    internal fun release(body: MediaBody?) {
        val file = (body as? MediaBody.OnDisk)?.file ?: return
        val last = synchronized(holds) {
            val others = holds[file] ?: 0
            if (others > 0) holds[file] = others - 1 else holds.remove(file)
            others == 0
        }
        if (last) file.delete()
    }

    /**
     * "Save": downloads and checks [attachment] (or takes the body [held] that is already here),
     * so the save dialog opens only for bytes that can be written. Over the `imeta` size cap,
     * nothing is requested. While it runs, [saving] names the attachment.
     */
    internal suspend fun prepareSave(attachment: MediaAttachment, privateRoom: Boolean, held: MediaBody? = null): MediaBody {
        if (held != null) {
            retain(held)
            return held
        }
        if (tooLargeToDownload(attachment, privateRoom)) throw MediaLoadException.TooLarge()
        if (!_saving.compareAndSet(null, attachment.url)) throw MediaLoadException.Refused(0)
        try {
            return downloadApproving(attachment, privateRoom)
        } finally {
            _saving.value = null
        }
    }

    /** The dialog opens for [attachment] with its checked [body]. */
    internal fun holdForSave(attachment: MediaAttachment, body: MediaBody) {
        pendingSave?.let { release(it.body) }
        pendingSave = PendingSave(attachment, body)
    }

    /** What the dialog was opened for, once; null when nothing waits (the process ended meanwhile). */
    internal fun takePendingSave(): PendingSave? = pendingSave.also { pendingSave = null }

    /** The user tapped "Load images" (Amber): one signature for the next hour. */
    suspend fun approve(): Boolean = tokens.approve()

    /** Wipes this community's media from the phone: images in memory, the disk cache, downloads, files waiting to be sent and the read token. */
    fun wipe() {
        if (loader.isInitialized()) imageLoader.memoryCache?.clear()
        privateImages.clear()
        dropDownloads()
        disk.wipe()
        outgoing.dir.deleteRecursively()
        tokens.clear()
    }

    /** The client ends: images in memory and downloads go; the disk cache stays. */
    internal fun close() {
        if (loader.isInitialized()) imageLoader.memoryCache?.clear()
        privateImages.clear()
        dropDownloads()
        disk.clearDownloads()
    }

    private fun dropDownloads() {
        takePendingSave()?.let { release(it.body) }
        synchronized(holds) { holds.clear() }
    }

    override fun toString(): String = "CommunityMediaStore(${endpoint.host})"

    companion object {
        /** Images above this are refused. */
        const val IMAGE_MAX_BYTES = 25L * 1024 * 1024

        /** A private room's videos, voice notes and files, which stay in memory: at most this, less on a phone with a small heap ([memoryCapFor]). */
        const val PRIVATE_MAX_BYTES = 64L * 1024 * 1024

        /** A quarter of the app's heap, at most [PRIVATE_MAX_BYTES]: 32 MB at a 128 MB heap, 48 MB at 192 MB. */
        internal fun memoryCapFor(context: Context): Long {
            val heapMb = context.getSystemService(ActivityManager::class.java)?.memoryClass ?: 128
            return minOf(PRIVATE_MAX_BYTES, heapMb * 1024L * 1024 / 4)
        }

        /** Other videos, voice notes and files (downloaded to a file). */
        const val FILE_MAX_BYTES = 256L * 1024 * 1024

        private const val PRIVATE_IMAGE_BYTES = 16L * 1024 * 1024
        private const val MEMORY_SHARE = 0.1
        private const val MAX_DECODE_PX = 4096

        /** The folder of [endpoint]'s media under the app's cache directory. */
        fun dirFor(context: Context, endpoint: CommunityEndpoint): File =
            File(root(context), endpoint.host.lowercase().map { if (it.isLetterOrDigit() || it == '.' || it == '-') it else '_' }.joinToString(""))

        /** The store for [endpoint], signing read tokens with [signer]; [needsUser]: each signature asks the user (Amber). */
        fun create(context: Context, endpoint: CommunityEndpoint, signer: CommunitySigner, clock: UnixClock, needsUser: () -> Boolean, scope: CoroutineScope): CommunityMediaStore {
            val tokens = MediaReadTokens(endpoint.host, signer, clock, needsUser)
            val http = CommunityMediaHttp(endpoint, tokens)
            return CommunityMediaStore(
                context.applicationContext, endpoint, tokens, http, MediaDiskCache(dirFor(context, endpoint)), scope,
                callFactory = http.client, memoryCap = memoryCapFor(context),
            ).also { store ->
                // What an ended app left in the outgoing folder goes after a few days.
                scope.launch(Dispatchers.IO) { store.outgoing.sweep() }
            }
        }

        /** Wipes [endpoint]'s disk cache while no store is open for it. */
        fun wipeDisk(context: Context, endpoint: CommunityEndpoint) {
            dirFor(context, endpoint).deleteRecursively()
        }

        /** Wipes the media folders of every community. */
        fun wipeAll(context: Context) {
            root(context).deleteRecursively()
        }

        private fun root(context: Context) = File(context.cacheDir, "community-media")
    }
}

/** Byte arrays by key in memory, the least recently used dropped above [maxBytes]. */
internal class MemoryBytes(private val maxBytes: Long) {
    private val entries = LinkedHashMap<String, ByteArray>(16, 0.75f, true)
    private var total = 0L

    @Synchronized
    fun get(key: String): ByteArray? = entries[key]

    @Synchronized
    fun put(key: String, bytes: ByteArray) {
        if (bytes.size > maxBytes) return
        entries.put(key, bytes)?.let { total -= it.size }
        total += bytes.size
        val oldest = entries.entries.iterator()
        while (total > maxBytes && oldest.hasNext()) {
            total -= oldest.next().value.size
            oldest.remove()
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        total = 0
    }

    @Synchronized
    fun size(): Int = entries.size
}
