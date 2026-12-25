package com.cruxcoach.communityclient

/**
 * A blob on the community's own media server, `https://<host>/media/<sha256>.<ext>`: the only
 * address the app loads media from. Every download is checked against [sha256] before it is
 * shown, played or saved.
 */
data class MediaRef(val url: String, val sha256: String, val ext: String)

object CommunityMediaUrls {
    private const val MAX_EXT = 8

    /**
     * [url] as a blob of [endpoint]'s media server, else null. Exactly `https://<host>/media/`
     * with the community's host as joined (default port, no user info), 64 lower-case hex, a dot
     * and an extension of 1–8 lower-case letters or digits (the relay's `is_safe_ext`), and
     * nothing after it: no query, no fragment. The relay's other forms do not count: a bare hash
     * has no type, and `<hash>.thumb.jpg` is served under its original's hash, so its bytes could
     * not be checked. Plain http only for a local test relay ([allowInsecure] and an http endpoint).
     */
    fun parse(url: String, endpoint: CommunityEndpoint, allowInsecure: Boolean = false): MediaRef? {
        if (!endpoint.secure && !allowInsecure) return null
        val prefix = endpoint.httpOrigin + "/media/"
        if (url.length > prefix.length + 65 + MAX_EXT || !url.startsWith(prefix)) return null
        val name = url.substring(prefix.length)
        if (name.length < 66 || name[64] != '.') return null
        val hash = name.substring(0, 64)
        val ext = name.substring(65)
        if (!hash.isHex(64) || ext.length > MAX_EXT || !ext.all { it in 'a'..'z' || it in '0'..'9' }) return null
        return MediaRef(url, hash, ext)
    }
}

/** How an attachment shows: images inline, videos as a card, voice notes as a player row, the rest as a file chip. */
enum class MediaKind { IMAGE, VIDEO, VOICE, FILE }

/**
 * One attachment of a message, from its NIP-92 `imeta` tag. Only attachments on the community's
 * own media server exist here; any other address stays a link in the text.
 */
data class MediaAttachment(
    val ref: MediaRef,
    val kind: MediaKind,
    /** The `m` type the author's app gave, lower case; the server's answer must say the same. */
    val mime: String?,
    val width: Int? = null,
    val height: Int? = null,
    val blurhash: String? = null,
    /** A video's poster (`image`, else `thumb`) when it is a checkable blob on the same server. */
    val poster: MediaRef? = null,
    val size: Long? = null,
    /** The file name the author gave, without path, control or direction characters. */
    val filename: String? = null,
    val alt: String? = null,
    val durationSeconds: Double? = null,
) {
    val url: String get() = ref.url

    /** The name to show and to offer when saving: the given file name, else a short one from the hash. */
    val name: String get() = filename ?: "${ref.sha256.take(8)}.${ref.ext}"

    /** Width over height from `dim`, if it gave both. */
    val aspect: Float? get() = if (width != null && height != null) width.toFloat() / height else null

    /**
     * An app or program (an APK above all): its chip carries a warning. The server stores whatever
     * it does not recognise as `.bin`, plain text too. That warns as well, unless the name, which
     * the file is saved under, says it is text or data.
     */
    val isExecutable: Boolean
        get() {
            val named = filename?.substringAfterLast('.', "")?.lowercase().orEmpty()
            return (mime != null && mime in EXECUTABLE_TYPES) || named in EXECUTABLE_EXTENSIONS ||
                (ref.ext in EXECUTABLE_EXTENSIONS && !(ref.ext == UNRECOGNISED && named in TEXT_EXTENSIONS))
        }

    companion object {
        /** Images shown inline. A GIF shows as a still: the app has no GIF decoder. */
        val IMAGE_TYPES = setOf("image/jpeg", "image/png", "image/webp", "image/gif")

        /** The image type a poster's extension stands for; its answer must agree. */
        fun posterType(ref: MediaRef): String? = when (ref.ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> null
        }

        private val EXECUTABLE_EXTENSIONS = setOf(
            "apk", "apks", "apkm", "xapk", "aab", "dex", "jar", "exe", "msi", "msix", "appx", "com", "scr", "bat",
            "cmd", "ps1", "vbs", "vbe", "js", "jse", "wsf", "hta", "lnk", "sh", "run", "bin", "elf", "so", "dll",
            "deb", "rpm", "dmg", "pkg", "app", "appimage",
        )
        /** The server's extension for bytes it does not recognise. */
        private const val UNRECOGNISED = "bin"

        /** Text and data that no system runs. Short on purpose: what is not listed keeps the warning. */
        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "log", "csv", "tsv", "json", "geojson", "xml", "yaml", "yml", "gpx", "tcx", "kml", "fit", "ics", "vcf", "srt",
        )
        private val EXECUTABLE_TYPES = setOf(
            "application/vnd.android.package-archive", "application/x-msdownload", "application/x-dosexec",
            "application/x-executable", "application/x-elf", "application/x-mach-binary", "application/java-archive",
            "application/x-sh", "application/x-msi", "application/javascript", "text/javascript",
        )
    }
}

/**
 * A message's attachments and the text to render with them: the Markdown links to the
 * attachments (the Buzz apps write `![image](url)` or `[voice-note-….mp4](url)` next to the
 * `imeta` tag) are taken out, so they do not show twice.
 */
data class MessageMedia(val attachments: List<MediaAttachment>, val text: String) {
    companion object {
        /** More than this many attachments in one message are left out; their links stay in the text. */
        const val MAX_ATTACHMENTS = 20

        /**
         * The attachments in [tags] (a message's `imeta` tags as its newest edit leaves them) on
         * [endpoint]'s media server, in tag order, one per address. An `imeta` whose `x` names
         * another hash, or whose address is elsewhere, is no attachment: its link stays in [content].
         */
        fun of(content: String, tags: List<List<String>>, endpoint: CommunityEndpoint, allowInsecure: Boolean = false): MessageMedia {
            if (tags.none { it.firstOrNull() == "imeta" }) return MessageMedia(emptyList(), content)
            val attachments = tags.asSequence()
                .filter { it.firstOrNull() == "imeta" }
                .mapNotNull { attachmentOf(imetaFields(it), endpoint, allowInsecure) }
                .distinctBy { it.url }
                .take(MAX_ATTACHMENTS)
                .toList()
            if (attachments.isEmpty()) return MessageMedia(emptyList(), content)
            return MessageMedia(attachments, withoutLinksTo(content, attachments.map { it.url }))
        }
    }
}

/** `key value` entries of one `imeta` tag; the first of a repeated key counts. */
internal fun imetaFields(tag: List<String>): Map<String, String> = buildMap {
    for (part in tag.drop(1)) {
        val space = part.indexOf(' ')
        if (space <= 0) continue
        val key = part.substring(0, space)
        if (key !in this) put(key, part.substring(space + 1).trim())
    }
}

private fun attachmentOf(fields: Map<String, String>, endpoint: CommunityEndpoint, allowInsecure: Boolean): MediaAttachment? {
    val ref = fields["url"]?.let { CommunityMediaUrls.parse(it, endpoint, allowInsecure) } ?: return null
    val announced = fields["x"]
    if (announced != null && announced != ref.sha256) return null
    val mime = fields["m"]?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it.length <= 100 && '/' in it }
    val filename = cleanFilename(fields["filename"])
    val dims = fields["dim"]?.split('x')?.mapNotNull { it.trim().toIntOrNull()?.takeIf { n -> n in 1..100_000 } }?.takeIf { it.size == 2 }
    val poster = listOfNotNull(fields["image"], fields["thumb"])
        .firstNotNullOfOrNull { url -> CommunityMediaUrls.parse(url, endpoint, allowInsecure)?.takeIf { MediaAttachment.posterType(it) != null } }
    return MediaAttachment(
        ref = ref,
        kind = kindOf(mime, filename),
        mime = mime,
        width = dims?.get(0),
        height = dims?.get(1),
        blurhash = fields["blurhash"]?.takeIf(Blurhash::isValid),
        poster = poster,
        size = fields["size"]?.toLongOrNull()?.takeIf { it >= 0 },
        filename = filename,
        alt = fields["alt"]?.trim()?.take(MAX_ALT)?.ifEmpty { null },
        durationSeconds = fields["duration"]?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 && it < 1e7 },
    )
}

/**
 * As the Buzz apps tell them apart (mobile `classifyMediaUrl`, desktop `isVoiceNoteAttachment`):
 * a voice note is an MP4 named `voice-note-….mp4`, or an older upload of an audio type. Without an `m`
 * type nothing is decoded: the attachment is a file to save.
 */
internal fun kindOf(mime: String?, filename: String?): MediaKind {
    val name = filename?.lowercase()
    return when {
        mime == null -> MediaKind.FILE
        mime == "video/mp4" && name != null && name.startsWith("voice-note-") && name.endsWith(".mp4") -> MediaKind.VOICE
        mime.startsWith("audio/") -> MediaKind.VOICE
        mime.startsWith("video/") -> MediaKind.VIDEO
        mime in MediaAttachment.IMAGE_TYPES -> MediaKind.IMAGE
        else -> MediaKind.FILE
    }
}

private const val MAX_ALT = 500
private const val MAX_FILENAME = 120

/** The last path segment, without control and direction characters (no "gpj.exe" tricks), at most 120 characters. */
internal fun cleanFilename(raw: String?): String? {
    val last = raw?.substringAfterLast('/')?.substringAfterLast('\\') ?: return null
    return last.filterNot { it.code < 32 || it.code == 127 || it in '‪'..'‮' || it in '⁦'..'⁩' || it == '‎' || it == '‏' }
        .trim().take(MAX_FILENAME).ifEmpty { null }
}

/**
 * A Markdown image or link to [address] (escaped for a pattern). Its words are bounded: Android's
 * pattern engine keeps a step per character on a stack of 8 MB and throws once that is full, which
 * one message of 256 KB reached. Names and alt texts are far shorter.
 */
internal fun linkPatternTo(address: String): String =
    """!?\[(?:[^\[\]\\\n]|\\.){0,1000}+]\(\s*<?$address>?(?:\s+(?:"[^"\n]*"|'[^'\n]*'))?\s*\)"""

/**
 * [content] without the Markdown images and links to [urls], and without lines that are only one
 * of the addresses; the blank lines that leaves are folded. Unchanged if none was there.
 */
internal fun withoutLinksTo(content: String, urls: List<String>): String {
    var text = content
    for (url in urls.distinct()) {
        if (!text.contains(url)) continue
        val address = Regex.escape(url)
        val linkPattern = linkPatternTo(address)
        // A spoiler wrapped around exactly the link (Buzz desktop's `||![image](url)||`) goes with it.
        val wrapped = Regex("""\|\|[ \t]*$linkPattern[ \t]*\|\|""")
        val bare = Regex("""(?m)^[ \t]*<?$address>?[ \t]*$""")
        text = bare.replace(Regex(linkPattern).replace(wrapped.replace(text, ""), ""), "")
    }
    if (text == content) return content
    // `||` delimiter lines with nothing left between them (a spoiler block around a removed link).
    text = text.replace(Regex("""(?m)^[ \t]*\|\|[ \t]*\n(?:[ \t]*\n)*[ \t]*\|\|[ \t]*$"""), "")
    return text.replace(Regex("""\n[ \t]*(?:\n[ \t]*)+\n"""), "\n\n").trim()
}
