package com.cruxcoach.communityclient

import kotlin.io.encoding.Base64

/**
 * A picture or file the user attached to a message, prepared on the phone (an image decoded and
 * written anew without any metadata, a file as picked) and waiting in the community's outgoing
 * folder under [localName]. [uploaded] is the media server's checked answer once its upload went
 * through: sending again does not upload it a second time.
 */
data class OutgoingAttachment(
    /** The file's name in the community's outgoing folder (never a path, never a content URI). */
    val localName: String,
    /** [MediaKind.IMAGE] or [MediaKind.FILE]. */
    val kind: MediaKind,
    /** The type as prepared (an image: `image/jpeg`, `image/png` or `image/gif`), lower case. */
    val mime: String,
    val size: Long,
    val sha256: String,
    val width: Int? = null,
    val height: Int? = null,
    val blurhash: String? = null,
    /** A file's name as picked, without path, control or direction characters; images carry none. */
    val filename: String? = null,
    val uploaded: UploadedBlob? = null,
) {
    /** An app or program (an APK above all): its chip carries slice 9's warning. */
    val isExecutable: Boolean
        get() = kind == MediaKind.FILE && MediaAttachment(
            MediaRef("", sha256, filename?.substringAfterLast('.', "")?.lowercase().orEmpty()), MediaKind.FILE, mime, filename = filename,
        ).isExecutable
}

/**
 * The media server's answer to an upload (a BUD-02 blob descriptor), as far as it was checked: the
 * address is a blob of the community's own server under the file's own hash ([OutgoingMedia.checkedBlob]).
 */
data class UploadedBlob(
    val url: String,
    /** The type the server found in the bytes; it goes into `imeta` as `m`. */
    val mime: String,
    val size: Long,
    val dim: String? = null,
    val blurhash: String? = null,
    val thumb: String? = null,
)

/** Puts prepared files on the community's media server (Blossom `PUT /upload`), one at a time. */
interface MediaUploader {
    /**
     * Uploads [attachment]'s file, reporting 0..1 to [progress], and returns the server's checked
     * answer. Throws [MediaUploadException] with a relay-style reason, or [UploadSignException]
     * when the upload token was not signed (refused in Amber).
     */
    suspend fun upload(attachment: OutgoingAttachment, progress: (Float) -> Unit): UploadedBlob

    /** A message with these attachments went out: their prepared files may go. */
    fun sent(attachments: List<OutgoingAttachment>) {}
}

/**
 * An upload that did not go through. [reason] starts with a NIP-01 prefix as the relay's answers
 * do (`offline: not sent`, `rate-limited:`, `restricted:`, `invalid:`, `error:`), so the screens
 * show it like a refused message; it never holds a token or a header.
 */
class MediaUploadException(val reason: String) : Exception(reason)

/**
 * The upload token was not signed (refused in Amber, or the key is gone): shown like a refused
 * signature, or with [noAnswer] like one Amber never answered.
 */
class UploadSignException(val noAnswer: Boolean = false) : Exception("upload token not signed")

/**
 * A Blossom upload token for one file (kind:24242, `t=upload`): `x` binds it to the file's hash,
 * `expiration` lies [OutgoingMedia.UPLOAD_TOKEN_SECONDS] after `created_at` (what NIP-FI's strict
 * mode allows at most), and the `server` tag names the community's host. The content must not be
 * empty (buzz-media `auth.rs`).
 */
fun CommunityEventTemplates.uploadToken(serverHost: String, sha256: String, createdAt: Long): UnsignedEvent {
    require(sha256.isHex(64)) { "not a sha256: $sha256" }
    return UnsignedEvent(
        createdAt = createdAt,
        kind = BLOSSOM_AUTH_KIND,
        tags = listOf(
            listOf("t", "upload"),
            listOf("x", sha256),
            listOf("expiration", (createdAt + OutgoingMedia.UPLOAD_TOKEN_SECONDS).toString()),
            listOf("server", serverHost),
        ),
        content = "Upload community media",
    )
}

/** How attachments go into a message, as the Buzz phone app writes them (`media_upload.dart`, `attachments.dart`). */
object OutgoingMedia {
    /** An upload token's lifetime from its `created_at`. */
    const val UPLOAD_TOKEN_SECONDS = 60L

    /** How far an upload token's `created_at` lies back: a phone clock a little ahead stays inside the relay's 5 s future limit. */
    const val UPLOAD_BACKDATE_SECONDS = 5L

    /** At most this many attachments go with one message. */
    const val MAX_ATTACHMENTS = 10

    /** The `Authorization` value for a signed Blossom token. */
    fun authorization(token: CommunityEvent): String = "Nostr " + Base64.encode(token.toJson().encodeToByteArray())

    /**
     * One `imeta` tag in the phone app's order (`BlobDescriptor.toImetaTag`): `url`, `m` (the
     * server's type), `x`, `size`, then `dim`, `blurhash` and `thumb` as the server gave them
     * (an image's own size and blurhash where it gave none), and a file's `filename`.
     */
    fun imetaTag(attachment: OutgoingAttachment): List<String> {
        val blob = requireNotNull(attachment.uploaded) { "not uploaded" }
        val ownDim = if (attachment.width != null && attachment.height != null) "${attachment.width}x${attachment.height}" else null
        return buildList {
            add("imeta")
            add("url ${blob.url}")
            add("m ${blob.mime}")
            add("x ${attachment.sha256}")
            add("size ${blob.size}")
            (blob.dim ?: ownDim)?.let { add("dim $it") }
            (blob.blurhash ?: attachment.blurhash)?.let { add("blurhash $it") }
            blob.thumb?.let { add("thumb $it") }
            if (attachment.kind == MediaKind.FILE) attachment.filename?.let { add("filename $it") }
        }
    }

    /** The Markdown link next to the tag (`BlobDescriptor.toMarkdownImage`): `![image](url)`, a file as `[name](url)`. */
    fun markdownLink(attachment: OutgoingAttachment): String {
        val blob = requireNotNull(attachment.uploaded) { "not uploaded" }
        val label = (attachment.filename ?: "file").replace(Regex("""[\\\[\]]""")) { "\\" + it.value }
        return when {
            blob.mime.startsWith("audio/") -> "![audio](${blob.url})"
            blob.mime.startsWith("video/") -> "![video](${blob.url})"
            blob.mime.startsWith("image/") -> "![image](${blob.url})"
            else -> "[$label](${blob.url})"
        }
    }

    /** The message's content: the text, then one link per attachment on its own line (no empty first line without text). */
    fun content(text: String, attachments: List<OutgoingAttachment>): String {
        if (attachments.isEmpty()) return text
        val links = attachments.joinToString("\n", transform = ::markdownLink)
        return if (text.isEmpty()) links else text + "\n" + links
    }

    /**
     * A file name for `imeta`: the last path segment, without control and direction characters,
     * at most 120 characters (what slice 9 shows) and 255 UTF-8 bytes (the phone app's cap); "file" if nothing is left.
     */
    fun safeFilename(raw: String?): String {
        val clean = cleanFilename(raw) ?: return "file"
        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < clean.length) {
            val end = if (clean[i].isHighSurrogate() && i + 1 < clean.length) i + 2 else i + 1
            val piece = clean.substring(i, end)
            val size = piece.encodeToByteArray().size
            if (bytes + size > 255) break
            out.append(piece)
            bytes += size
            i = end
        }
        return out.toString().trim().ifEmpty { "file" }
    }

    /**
     * The server's answer to [attachment]'s upload, if it holds: `url` is a blob of [endpoint]'s
     * media server under the file's own hash (slice 9's rule, [CommunityMediaUrls.parse]), `sha256`
     * and `size` are the file's, the type is a plain type (an image: the type it was prepared as,
     * under its extension). `dim`, `blurhash` and `thumb` are kept only when well-formed; `thumb`
     * only as the server's own `<hash>.thumb.jpg` beside it. Null when the answer does not hold.
     */
    fun checkedBlob(
        attachment: OutgoingAttachment,
        url: String?,
        sha256: String?,
        size: Long?,
        type: String?,
        dim: String?,
        blurhash: String?,
        thumb: String?,
        endpoint: CommunityEndpoint,
        allowInsecure: Boolean = false,
    ): UploadedBlob? {
        val ref = url?.let { CommunityMediaUrls.parse(it, endpoint, allowInsecure) } ?: return null
        if (ref.sha256 != attachment.sha256 || sha256?.lowercase() != attachment.sha256 || size != attachment.size) return null
        val mime = type?.substringBefore(';')?.trim()?.lowercase()?.takeIf(::plainType) ?: return null
        if (attachment.kind == MediaKind.IMAGE && (mime != attachment.mime || MediaAttachment.posterType(ref) != mime)) return null
        return UploadedBlob(
            url = ref.url,
            mime = mime,
            size = size,
            dim = dim?.takeIf { Regex("""[1-9][0-9]{0,4}x[1-9][0-9]{0,4}""").matches(it) },
            blurhash = blurhash?.takeIf(Blurhash::isValid),
            thumb = thumb?.takeIf { it == endpoint.httpOrigin + "/media/" + attachment.sha256 + ".thumb.jpg" },
        )
    }

    /** For an edit: the message's text without the links to its attachments, which the user cannot change here. */
    fun editableText(content: String, tags: List<List<String>>, endpoint: CommunityEndpoint, allowInsecure: Boolean = false): String =
        MessageMedia.of(content, tags, endpoint, allowInsecure).text

    /**
     * The content an edit saves: the new [text], then each attachment's link as the message had it
     * (one per line, as the phone app writes them). With the `imeta` tags the edit carries
     * (`EDIT_CARRIED_TAGS`), the edited message keeps every attachment: none is added or lost.
     */
    fun editedContent(text: String, content: String, tags: List<List<String>>, endpoint: CommunityEndpoint, allowInsecure: Boolean = false): String {
        val links = MessageMedia.of(content, tags, endpoint, allowInsecure).attachments.mapNotNull { linkIn(content, it.url) }
        if (links.isEmpty()) return text
        return if (text.isEmpty()) links.joinToString("\n") else text + "\n" + links.joinToString("\n")
    }

    /** The Markdown image or link to [url] in [content] (as slice 9 takes it out), or a line that is only the address. */
    private fun linkIn(content: String, url: String): String? {
        if (!content.contains(url)) return null
        val address = Regex.escape(url)
        Regex(linkPatternTo(address)).find(content)?.let { return it.value }
        return Regex("""(?m)^[ \t]*<?$address>?[ \t]*$""").find(content)?.value?.trim()
    }

    private fun plainType(type: String): Boolean =
        type.length in 3..100 && type.count { it == '/' } == 1 && !type.startsWith('/') && !type.endsWith('/') &&
            type.all { it in 'a'..'z' || it in '0'..'9' || it in "/.+-_" }
}
