package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityMediaUrls
import com.cruxcoach.communityclient.MediaReadTokens
import com.cruxcoach.communityclient.MediaRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Why media did not load. The messages name no address and never a token. */
sealed class MediaLoadException(message: String) : IOException(message) {
    /** Amber: there is no read token yet; a tap on "Load images" asks for one. */
    class NeedsApproval : MediaLoadException("the read token needs a signature")

    /** The body does not hash to its name, or is not of the type announced: it is never shown. */
    class Corrupt(reason: String) : MediaLoadException("damaged: $reason")

    class TooLarge : MediaLoadException("over the size limit")

    /** The relay answered [code]: refused, gone, or a redirect, which is never followed. */
    class Refused(val code: Int) : MediaLoadException("HTTP $code")

    /** Not a media address of this community: never requested. */
    class NotAllowed : MediaLoadException("not a media address of this community")
}

/** Downloads of checked media; the store's seam for tests. */
internal interface MediaNetwork {
    /** The body of [ref] in memory, at most [maxBytes], checked against its type [mime] (if given) and hash. */
    suspend fun bytes(ref: MediaRef, mime: String?, maxBytes: Long): ByteArray

    /** The same into [target]; on any failure [target] is deleted. */
    suspend fun toFile(ref: MediaRef, mime: String?, maxBytes: Long, target: File)
}

/** Marks a request the media client sends after its own checks; nothing else gets through. */
internal object MediaFetchTag

/** Lets through only the media client's own GETs of this community's media addresses. */
internal class MediaGuardInterceptor(private val isMediaUrl: (String) -> Boolean) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.tag(MediaFetchTag::class.java) == null || request.method != "GET" || !isMediaUrl(request.url.toString())) {
            throw MediaLoadException.NotAllowed()
        }
        return chain.proceed(request)
    }
}

/**
 * Adds `Authorization: Nostr <read token>` to a request whose address passes [isMediaUrl], and to
 * no other; any Authorization a request brought is dropped first.
 */
internal class MediaAuthInterceptor(
    private val isMediaUrl: (String) -> Boolean,
    private val header: () -> String?,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val clean = request.newBuilder().removeHeader("Authorization")
        if (isMediaUrl(request.url.toString())) header()?.let { clean.header("Authorization", it) }
        return chain.proceed(clean.build())
    }
}

/**
 * OkHttp repeats a request by itself after a 503 with `Retry-After: 0`, whatever the client's
 * retry setting; without the header it hands the answer over instead.
 */
internal object NoRepeatInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        return if (response.header("Retry-After") == null) response else response.newBuilder().removeHeader("Retry-After").build()
    }
}

/**
 * The community's own media client: a fresh OkHttp client (not the app's), without redirects,
 * cookies, cache or repeats, that reaches only `https://<host>/media/<sha256>.<ext>` of
 * [endpoint] (plain http only for a local test relay, [allowInsecure]) and adds the read token
 * there. Every body is capped, its type compared with the `imeta` type and its SHA-256 with the
 * address before anyone sees it.
 */
internal class CommunityMediaHttp(
    private val endpoint: CommunityEndpoint,
    private val tokens: MediaReadTokens,
    private val allowInsecure: Boolean = false,
) : MediaNetwork {
    fun isMediaUrl(url: String): Boolean = CommunityMediaUrls.parse(url, endpoint, allowInsecure) != null

    val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .addInterceptor(MediaGuardInterceptor(::isMediaUrl))
        .addInterceptor(MediaAuthInterceptor(::isMediaUrl, tokens::currentHeader))
        .addNetworkInterceptor(NoRepeatInterceptor)
        .build()

    /**
     * In memory, held once: with a Content-Length (the relay sends one) the body is read straight
     * into an array of that size; only without one does it grow in pieces, joined once at the end.
     */
    override suspend fun bytes(ref: MediaRef, mime: String?, maxBytes: Long): ByteArray =
        fetch(ref, mime, maxBytes) { input, length -> readHashed(input, length, maxBytes) }

    override suspend fun toFile(ref: MediaRef, mime: String?, maxBytes: Long, target: File) {
        try {
            withContext(Dispatchers.IO) { target.outputStream() }.use { sink ->
                fetch(ref, mime, maxBytes) { input, _ -> Unit to copyHashed(input, maxBytes, sink) }
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    /** Requests [ref] and lets [read] take the body (with its announced length, -1 if none) and hash it; the hash must match. */
    private suspend fun <T> fetch(ref: MediaRef, mime: String?, maxBytes: Long, read: (InputStream, Long) -> Pair<T, String>): T {
        if (!isMediaUrl(ref.url)) throw MediaLoadException.NotAllowed()
        val header = tokens.header() ?: throw MediaLoadException.NeedsApproval()
        val request = Request.Builder().url(ref.url).get().tag(MediaFetchTag::class.java, MediaFetchTag).build()
        val (result, hash) = execute(request) { response ->
            if (response.code == 401) tokens.invalidate(header)
            if (response.code != 200) throw MediaLoadException.Refused(response.code)
            val type = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
            if (mime != null && type != mime) throw MediaLoadException.Corrupt("type")
            val body = response.body ?: throw MediaLoadException.Refused(response.code)
            val length = body.contentLength()
            if (length > maxBytes) throw MediaLoadException.TooLarge()
            body.byteStream().use { read(it, length) }
        }
        if (hash != ref.sha256) throw MediaLoadException.Corrupt("hash")
        return result
    }

    private suspend fun <T> execute(request: Request, read: (Response) -> T): T = withContext(Dispatchers.IO) {
        val call = client.newCall(request)
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    runCatching { response.use(read) }.fold(cont::resume, cont::resumeWithException)
                }
            })
        }
    }

    override fun toString(): String = "CommunityMediaHttp(${endpoint.host})"
}

/** Copies [input] to [sink], at most [maxBytes], and returns the SHA-256 of what it copied (hex). */
internal fun copyHashed(input: InputStream, maxBytes: Long, sink: OutputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        total += n
        if (total > maxBytes) throw MediaLoadException.TooLarge()
        digest.update(buffer, 0, n)
        sink.write(buffer, 0, n)
    }
    return digest.hex()
}

/**
 * Reads [input] into memory, at most [maxBytes], with its SHA-256 (hex). With a known [length]
 * the bytes go straight into one array of that size, and a body that runs shorter or longer is
 * refused; without one they are read in pieces and joined once, so no buffer grows by copying.
 */
internal fun readHashed(input: InputStream, length: Long, maxBytes: Long): Pair<ByteArray, String> {
    val digest = MessageDigest.getInstance("SHA-256")
    if (length in 0..maxBytes) {
        val bytes = ByteArray(length.toInt())
        var filled = 0
        while (filled < bytes.size) {
            val n = input.read(bytes, filled, minOf(READ_CHUNK, bytes.size - filled))
            if (n < 0) throw MediaLoadException.Corrupt("length")
            digest.update(bytes, filled, n)
            filled += n
        }
        if (input.read() >= 0) throw MediaLoadException.Corrupt("length")
        return bytes to digest.hex()
    }
    val pieces = ArrayList<ByteArray>()
    var total = 0L
    while (true) {
        val piece = ByteArray(READ_CHUNK)
        var filled = 0
        while (filled < piece.size) {
            val n = input.read(piece, filled, piece.size - filled)
            if (n < 0) break
            filled += n
        }
        total += filled
        if (total > maxBytes) throw MediaLoadException.TooLarge()
        digest.update(piece, 0, filled)
        if (filled == piece.size) pieces += piece else pieces += piece.copyOf(filled)
        if (filled < READ_CHUNK) break
    }
    val bytes = ByteArray(total.toInt())
    var at = 0
    for (piece in pieces) {
        System.arraycopy(piece, 0, bytes, at, piece.size)
        at += piece.size
    }
    return bytes to digest.hex()
}

private const val READ_CHUNK = 256 * 1024

private fun MessageDigest.hex(): String = digest().joinToString("") { "%02x".format(it) }

/** The bytes start like an image of [mime]: what the decoder sees is what the `imeta` and the server announced. */
internal fun imageBytesMatch(bytes: ByteArray, mime: String): Boolean {
    fun at(offset: Int, vararg expected: Int) = bytes.size >= offset + expected.size &&
        expected.indices.all { (bytes[offset + it].toInt() and 0xFF) == expected[it] }
    return when (mime) {
        "image/jpeg" -> at(0, 0xFF, 0xD8, 0xFF)
        "image/png" -> at(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        "image/gif" -> at(0, 0x47, 0x49, 0x46, 0x38)
        "image/webp" -> at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50)
        else -> false
    }
}

/**
 * The community's media on disk: blobs named by their hash under [dir], the oldest dropped above
 * [maxBytes]; downloads for playing or saving in [downloads], deleted after use. Only media from
 * rooms open to all members come here.
 */
internal class MediaDiskCache(val dir: File, private val maxBytes: Long = DISK_CACHE_BYTES) {
    private val blobs = File(dir, "blobs")
    val downloads = File(dir, "downloads")

    /** The blob [sha256] if it is here and still hashes to its name; the read counts as a use. */
    @Synchronized
    fun get(sha256: String): ByteArray? {
        if (!isHash(sha256)) return null
        val file = File(blobs, sha256)
        if (!file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (digest != sha256) {
            file.delete()
            return null
        }
        file.setLastModified(System.currentTimeMillis())
        return bytes
    }

    @Synchronized
    fun put(sha256: String, bytes: ByteArray) {
        if (!isHash(sha256) || bytes.size > maxBytes) return
        blobs.mkdirs()
        val part = File(blobs, "$sha256.part")
        runCatching {
            part.writeBytes(bytes)
            if (!part.renameTo(File(blobs, sha256))) part.delete()
        }.onFailure { part.delete() }
        trim()
    }

    /** Drops the least recently used blobs until the rest fit in [maxBytes]. */
    @Synchronized
    fun trim() {
        val files = blobs.listFiles()?.filter { it.isFile && isHash(it.name) }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= maxBytes) break
            total -= file.length()
            file.delete()
        }
    }

    /** A new file for a download of type [ext]. */
    fun newDownload(ext: String): File {
        downloads.mkdirs()
        return File.createTempFile("media-", ".$ext", downloads)
    }

    fun clearDownloads() {
        downloads.deleteRecursively()
    }

    /** Everything of this community on disk goes. */
    @Synchronized
    fun wipe() {
        dir.deleteRecursively()
    }

    private fun isHash(name: String) = name.length == 64 && name.all { it in '0'..'9' || it in 'a'..'f' }

    companion object {
        const val DISK_CACHE_BYTES = 150L * 1024 * 1024
    }
}
