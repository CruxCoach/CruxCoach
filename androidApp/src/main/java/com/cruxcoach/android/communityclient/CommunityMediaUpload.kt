package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.CommunityEvent
import com.cruxcoach.communityclient.CommunityEventTemplates
import com.cruxcoach.communityclient.CommunitySigner
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.MediaUploadException
import com.cruxcoach.communityclient.MediaUploader
import com.cruxcoach.communityclient.OutgoingAttachment
import com.cruxcoach.communityclient.OutgoingMedia
import com.cruxcoach.communityclient.PUBLISH_NOT_SENT
import com.cruxcoach.communityclient.UnixClock
import com.cruxcoach.communityclient.SignerNoAnswerException
import com.cruxcoach.communityclient.UploadSignException
import com.cruxcoach.communityclient.UploadedBlob
import com.cruxcoach.communityclient.uploadToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import okio.source
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Marks the upload client's own request after its checks; nothing else gets through. */
internal object UploadTag

/** A request the upload client would not send: not a `PUT` to the media server's `/upload`. */
internal class UploadBlockedException : IOException("not the media server's upload address")

/** Lets through only the upload client's own `PUT` to exactly [uploadUrl]. */
internal class UploadGuardInterceptor(private val uploadUrl: HttpUrl) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.tag(UploadTag::class.java) == null || request.method != "PUT" || request.url != uploadUrl) throw UploadBlockedException()
        return chain.proceed(request)
    }
}

/**
 * Puts prepared pictures and files on the community's media server: `PUT /upload` (Blossom
 * BUD-02) on [endpoint]'s own host and nowhere else, with one `t=upload` token per file bound to
 * its hash and the `X-SHA-256` header. A fresh OkHttp client of its own (not the app's, not the
 * media reader's): no redirects, cookies, cache or repeats. The answer counts only when its address
 * is a blob of the same server under the file's own hash ([OutgoingMedia.checkedBlob]).
 *
 * A token is signed through the signer port when its upload starts, which is after the user's
 * send tap; with Amber each one asks. It lives only in its request (and its file's retries):
 * never logged, kept or shown. "Slow down" (429) is tried again after a short pause, twice,
 * with the same token while it has time left, so Amber does not ask again for it.
 */
internal class CommunityMediaUpload(
    private val endpoint: CommunityEndpoint,
    private val signer: CommunitySigner,
    private val clock: UnixClock,
    private val files: OutgoingFiles,
    private val allowInsecure: Boolean = false,
    /** Waits before a try after "slow down"; tests pass their own. */
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : MediaUploader {
    private val uploadUrl: HttpUrl = endpoint.httpUrl("/upload").toHttpUrl()

    val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        // The server checks a picture before it answers.
        .readTimeout(60, TimeUnit.SECONDS)
        .addInterceptor(UploadGuardInterceptor(uploadUrl))
        .addNetworkInterceptor(NoRepeatInterceptor)
        .build()

    override suspend fun upload(attachment: OutgoingAttachment, progress: (Float) -> Unit): UploadedBlob {
        if (!endpoint.secure && !allowInsecure) throw MediaUploadException("restricted: no secure media server")
        val file = files.fileOf(attachment.localName)?.takeIf { it.isFile && it.length() == attachment.size }
            ?: throw MediaUploadException("invalid: the prepared file is gone")
        var token: CommunityEvent? = null
        var tries = 0
        while (true) {
            val current = token?.takeIf { clock.nowSeconds() - it.createdAt <= TOKEN_REUSE_SECONDS } ?: signToken(attachment).also { token = it }
            try {
                return put(file, attachment, current, progress)
            } catch (e: MediaUploadException) {
                if (e.reason != RATE_LIMITED || tries >= RATE_LIMIT_PAUSES_MS.size) throw e
                pause(RATE_LIMIT_PAUSES_MS[tries++])
            }
        }
    }

    private suspend fun signToken(attachment: OutgoingAttachment): CommunityEvent = try {
        signer.sign(CommunityEventTemplates.uploadToken(endpoint.host, attachment.sha256, clock.nowSeconds() - OutgoingMedia.UPLOAD_BACKDATE_SECONDS))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw UploadSignException(noAnswer = e is SignerNoAnswerException)
    }

    private suspend fun put(file: File, attachment: OutgoingAttachment, token: CommunityEvent, progress: (Float) -> Unit): UploadedBlob {
        // The phone app's content types: an image's own, any other file as plain bytes (the server sniffs).
        val type = if (attachment.kind == MediaKind.IMAGE) attachment.mime else "application/octet-stream"
        val request = Request.Builder()
            .url(uploadUrl)
            .header("Authorization", OutgoingMedia.authorization(token))
            .header("X-SHA-256", attachment.sha256)
            .put(FileBody(file, type.toMediaType(), progress))
            .tag(UploadTag::class.java, UploadTag)
            .build()
        return try {
            execute(request) { answer(it, attachment) }
        } catch (e: IOException) {
            throw MediaUploadException("$PUBLISH_NOT_SENT: upload")
        }
    }

    /** The message went out: its prepared files go. */
    override fun sent(attachments: List<OutgoingAttachment>) {
        files.delete(attachments.map { it.localName })
    }

    private fun answer(response: Response, attachment: OutgoingAttachment): UploadedBlob {
        if (response.code !in 200..299) throw MediaUploadException(reasonFor(response.code))
        val source = response.body.source()
        if (source.request(MAX_ANSWER_BYTES + 1)) throw MediaUploadException(ANSWER_INVALID)
        val json = runCatching { Json.parseToJsonElement(source.buffer.readUtf8()) as? JsonObject }.getOrNull()
            ?: throw MediaUploadException(ANSWER_INVALID)
        fun text(key: String) = (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return OutgoingMedia.checkedBlob(
            attachment, text("url"), text("sha256"), (json["size"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull,
            text("type"), text("dim"), text("blurhash"), text("thumb"), endpoint, allowInsecure,
        ) ?: throw MediaUploadException(ANSWER_INVALID)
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

    override fun toString(): String = "CommunityMediaUpload(${endpoint.host})"

    companion object {
        private const val MAX_ANSWER_BYTES = 64L * 1024
        private const val ANSWER_INVALID = "invalid: upload answer"
        private const val RATE_LIMITED = "rate-limited: upload (429)"

        /** The pauses before the second and third try after "slow down". */
        val RATE_LIMIT_PAUSES_MS = listOf(2_000L, 5_000L)

        /** A token goes again only this long after its time, well inside the server's 60 s. */
        private const val TOKEN_REUSE_SECONDS = OutgoingMedia.UPLOAD_TOKEN_SECONDS - 20

        /**
         * The server's status as a relay-style reason (buzz-media `error.rs`): the screens show
         * 403 as "not allowed", 429 as "slow down", an unreachable server as the network, the rest as refused.
         */
        fun reasonFor(code: Int): String = when (code) {
            401 -> "invalid: upload not authorized (401)"
            403 -> "restricted: upload not allowed (403)"
            413 -> "invalid: upload too large (413)"
            415 -> "invalid: upload type refused (415)"
            422 -> "invalid: upload refused (422)"
            429 -> RATE_LIMITED
            502, 503, 504 -> "$PUBLISH_NOT_SENT: upload ($code)"
            in 300..399 -> "invalid: upload redirected ($code)"
            else -> "error: upload ($code)"
        }
    }
}

/** A prepared file as the request body, in 64 KB steps with the share sent so far; sent once, never repeated. */
private class FileBody(private val file: File, private val type: MediaType, private val progress: (Float) -> Unit) : RequestBody() {
    override fun contentType(): MediaType = type
    override fun contentLength(): Long = file.length()
    override fun isOneShot(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        val total = contentLength().coerceAtLeast(1)
        var sent = 0L
        file.source().use { source ->
            val buffer = Buffer()
            while (true) {
                val n = source.read(buffer, CHUNK)
                if (n < 0) break
                sink.write(buffer, n)
                sent += n
                progress((sent.toFloat() / total).coerceAtMost(1f))
            }
        }
    }

    private companion object {
        const val CHUNK = 64L * 1024
    }
}
