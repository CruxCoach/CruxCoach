package com.cruxcoach.android.communityclient

import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.OutgoingAttachment
import com.cruxcoach.communityclient.OutgoingMedia
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom

/** Why a picked picture or file does not go: one line above the composer says it. */
internal enum class PickProblem {
    /** Over the cap: 40 MB for a picture, 100 MB for a file. */
    TOO_BIG,

    /** The media server takes no audio. */
    AUDIO,

    /** A program for a computer (the server refuses them); an APK goes, with a warning. */
    PROGRAM,

    /** Videos come with a later version. */
    VIDEO,

    /** A picture this phone cannot read, or a type the server refuses. */
    UNSUPPORTED,

    /** Nothing could be read (gone, empty, no access). */
    UNREADABLE,
}

/** A picked picture or file after preparation. */
internal sealed interface Prepared {
    data class Ready(val attachment: OutgoingAttachment) : Prepared
    data class Refused(val problem: PickProblem) : Prepared
}

/**
 * The community's outgoing folder: pictures and files prepared for sending, each under a random
 * name (`<hex>.jpg`, `.png`, `.gif` or `.bin`) that the saved state keeps instead of the content
 * address it came from. It lies under the community's media folder, so slice 9's media wipe takes
 * it along; a file goes when its message went out or the user removed it, and [sweep] clears what
 * an ended app left behind. No Android graphics here (see [MediaPreparer]); everything runs off
 * the main thread.
 */
internal class OutgoingFiles(
    val dir: File,
    private val fileMax: Long = FILE_MAX_BYTES,
) {
    private val random = SecureRandom()

    /** The file of [localName], or null if the name is not one of this folder's. */
    fun fileOf(localName: String): File? = localName.takeIf { NAME.matches(it) }?.let { File(dir, it) }

    fun delete(localNames: Collection<String>) {
        localNames.forEach { name -> fileOf(name)?.delete() }
    }

    /** A new file name in the folder with [ext]; the folder is made if needed. */
    fun newFile(ext: String): File {
        dir.mkdirs()
        val bytes = ByteArray(10).also(random::nextBytes)
        return File(dir, bytes.joinToString("") { "%02x".format(it) } + "." + ext)
    }

    /** Deletes files older than [maxAgeMillis]: left by an app that ended before they were sent or removed. */
    fun sweep(maxAgeMillis: Long = SWEEP_AFTER_MS, now: Long = System.currentTimeMillis()) {
        dir.listFiles()?.filter { it.isFile && now - it.lastModified() > maxAgeMillis }?.forEach { it.delete() }
    }

    /**
     * Copies [input] into a new file of the folder, at most [max] bytes; returns it with its SHA-256,
     * or null when it was more (nothing stays behind then).
     */
    fun copyIn(input: InputStream, max: Long, ext: String): Pair<File, String>? {
        val target = newFile(ext)
        return try {
            val hash = target.outputStream().use { out -> input.use { copyHashed(it, max, out) } }
            target to hash
        } catch (e: MediaLoadException.TooLarge) {
            target.delete()
            null
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    /**
     * A file from the document picker, sent as picked (bytes unchanged) up to 100 MB. Audio and
     * computer programs (by their magic bytes) are refused as the server refuses them, videos wait
     * for a later version, and a picture among them goes the picture way ([toImage]) so it is
     * sent without its metadata.
     */
    fun prepareFile(open: () -> InputStream?, displayName: String?, declaredType: String?, toImage: (File, Sniffed) -> Prepared): Prepared {
        val (file, hash) = try {
            copyIn(open() ?: return Prepared.Refused(PickProblem.UNREADABLE), fileMax, "tmp") ?: return Prepared.Refused(PickProblem.TOO_BIG)
        } catch (e: IOException) {
            return Prepared.Refused(PickProblem.UNREADABLE)
        } catch (e: SecurityException) {
            return Prepared.Refused(PickProblem.UNREADABLE)
        }
        var keep = false
        try {
            if (file.length() == 0L) return Prepared.Refused(PickProblem.UNREADABLE)
            val head = file.inputStream().use { it.readNBytesCompat(MediaBytes.SNIFF_BYTES) }
            return when (val type = MediaBytes.sniff(head)) {
                Sniffed.JPEG, Sniffed.PNG, Sniffed.GIF, Sniffed.WEBP, Sniffed.HEIF, Sniffed.BMP, Sniffed.OTHER_IMAGE -> toImage(file, type)
                Sniffed.AUDIO -> Prepared.Refused(PickProblem.AUDIO)
                Sniffed.VIDEO -> Prepared.Refused(PickProblem.VIDEO)
                Sniffed.PROGRAM -> Prepared.Refused(PickProblem.PROGRAM)
                Sniffed.ZIP, Sniffed.UNKNOWN -> {
                    val target = newFile("bin")
                    if (!file.renameTo(target)) return Prepared.Refused(PickProblem.UNREADABLE)
                    keep = true
                    val filename = OutgoingMedia.safeFilename(displayName)
                    Prepared.Ready(OutgoingAttachment(target.name, MediaKind.FILE, fileType(declaredType, filename, type), target.length(), hash, filename = filename))
                }
            }
        } finally {
            if (!keep) file.delete()
        }
    }

    /** The type a file is announced as: the picker's, if plain; an APK as one; else `application/octet-stream`. */
    private fun fileType(declared: String?, filename: String, type: Sniffed): String {
        if (type == Sniffed.ZIP && filename.lowercase().endsWith(".apk")) return APK_TYPE
        val plain = declared?.substringBefore(';')?.trim()?.lowercase()
            ?.takeIf { it.length in 3..100 && it.count { c -> c == '/' } == 1 && it.all { c -> c in 'a'..'z' || c in '0'..'9' || c in "/.+-_" } }
        return plain ?: "application/octet-stream"
    }

    companion object {
        /** Pictures above this are not read at all. */
        const val IMAGE_INPUT_MAX_BYTES = 40L * 1024 * 1024

        /** Files above this are refused, as by the phone app and the server. */
        const val FILE_MAX_BYTES = 100L * 1024 * 1024

        /** What an ended app left behind goes after three days. */
        const val SWEEP_AFTER_MS = 3L * 24 * 60 * 60 * 1000

        const val APK_TYPE = "application/vnd.android.package-archive"

        private val NAME = Regex("[0-9a-f]{20}\\.(jpg|png|gif|bin|tmp|cap)")

        /** The folder for a community's media folder [mediaDir]. */
        fun under(mediaDir: File) = OutgoingFiles(File(mediaDir, "outgoing"))
    }
}

/** Up to [n] bytes from the start (InputStream.readNBytes is API 33). */
internal fun InputStream.readNBytesCompat(n: Int): ByteArray {
    val out = ByteArray(n)
    var got = 0
    while (got < n) {
        val r = read(out, got, n - got)
        if (r < 0) break
        got += r
    }
    return if (got == n) out else out.copyOf(got)
}
