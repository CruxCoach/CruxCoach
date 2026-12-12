package com.cruxcoach.android.communityclient

import androidx.lifecycle.SavedStateHandle
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.OutgoingAttachment
import com.cruxcoach.communityclient.OutgoingMedia
import com.cruxcoach.communityclient.UploadedBlob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/** One line above the composer about a pick, with the button that helps next to it. */
enum class AttachNotice { TOO_BIG_IMAGE, TOO_BIG_FILE, AUDIO, PROGRAM, VIDEO, UNSUPPORTED, UNREADABLE, LIMIT, CAMERA_REFUSED }

/** What a document's provider tells about it before it is read. */
internal data class FileFacts(val name: String?, val type: String?, val size: Long?)

/** A picked picture or file above the composer: [attachment] is null while it is being prepared. */
data class PickedItem(val id: String, val attachment: OutgoingAttachment? = null, val image: Boolean = true)

/** The composer's picks and the line about the last one that did not work. */
data class AttachState(val items: List<PickedItem> = emptyList(), val notice: AttachNotice? = null) {
    val ready: List<OutgoingAttachment> get() = items.mapNotNull { it.attachment }
    val preparing: Boolean get() = items.any { it.attachment == null }
}

/**
 * The pictures and files picked for one composer (a room's, a thread's, the new-topic sheet's),
 * kept by its view model: prepared off the main thread into the community's outgoing folder,
 * mirrored into the saved state under [key] as local names and their facts (never a content
 * address), so they survive rotation and the app's end. Without [preparer] (no media store)
 * nothing can be picked.
 */
internal class AttachmentDraft(
    private val preparer: MediaPreparer?,
    private val files: OutgoingFiles?,
    private val savedState: SavedStateHandle,
    private val key: String,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val counter = AtomicInteger()
    private val _state = MutableStateFlow(AttachState(items = restored()))

    val state: StateFlow<AttachState> = _state.asStateFlow()

    /** Pictures and files can be picked here. */
    val available: Boolean get() = preparer != null

    /** Room for this many more. */
    val room: Int get() = OutgoingMedia.MAX_ATTACHMENTS - _state.value.items.size

    /** Pictures from the photo picker (each opened when its turn comes). */
    fun addImages(opens: List<() -> InputStream?>) {
        val p = preparer ?: return
        add(opens.map { open -> { p.prepareImage(open) } }, image = true)
    }

    /** A file from the document picker; [describe] (its name, type and size) is asked off the main thread. */
    fun addFile(open: () -> InputStream?, describe: () -> FileFacts) {
        val p = preparer ?: return
        add(
            listOf {
                val facts = describe()
                // Refused at once when the provider says it is too big; else the copy stops at the cap.
                if (facts.size != null && facts.size > OutgoingFiles.FILE_MAX_BYTES) Prepared.Refused(PickProblem.TOO_BIG)
                else p.prepareFile(open, facts.name, facts.type)
            },
            image = false,
        )
    }

    /** A photo the camera screen took into [capture] (a file of the outgoing folder), which goes once it is read. */
    fun addCaptured(capture: File) {
        val p = preparer ?: return
        add(listOf { try { p.prepareImage { capture.inputStream() } } finally { capture.delete() } }, image = true)
    }

    /** A new file for the camera screen to take a photo into, or null without media. */
    fun captureFile(): File? = files?.newFile("cap")

    /** The file of a pick's local name, for its thumbnail. */
    fun fileOf(localName: String): File? = files?.fileOf(localName)

    fun cameraRefused() = _state.update { it.copy(notice = AttachNotice.CAMERA_REFUSED) }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    /** × on a pick: it goes, and its file. */
    fun remove(id: String) {
        val gone = _state.value.items.firstOrNull { it.id == id } ?: return
        _state.update { s -> s.copy(items = s.items.filterNot { it.id == id }) }
        gone.attachment?.let { files?.delete(listOf(it.localName)) }
        save()
    }

    /**
     * The ready picks for a message being sent: they leave the composer, their files stay for the
     * upload. Null, with the line about the limit, when there are more than a message takes: then
     * nothing leaves and nothing is sent.
     */
    fun take(): List<OutgoingAttachment>? {
        val taken = _state.value.ready
        if (taken.size > OutgoingMedia.MAX_ATTACHMENTS) {
            _state.update { it.copy(notice = AttachNotice.LIMIT) }
            return null
        }
        _state.update { s -> s.copy(items = s.items.filter { it.attachment == null }, notice = null) }
        save()
        return taken
    }

    /** Whether a failed message's attachments fit next to what is picked; if not, the line about the limit shows. */
    fun fits(attachments: List<OutgoingAttachment>): Boolean {
        if (attachments.isEmpty() || _state.value.items.size + notPicked(attachments).size <= OutgoingMedia.MAX_ATTACHMENTS) return true
        _state.update { it.copy(notice = AttachNotice.LIMIT) }
        return false
    }

    /**
     * A failed message's attachments, back in the composer after its text. False, with the line
     * about the limit, when they do not [fit][fits] next to what is picked: then nothing changes.
     */
    fun putBack(attachments: List<OutgoingAttachment>): Boolean {
        if (attachments.isEmpty()) return true
        if (!fits(attachments)) return false
        val back = notPicked(attachments).map { PickedItem(it.localName, it, it.kind == MediaKind.IMAGE) }
        _state.update { s -> s.copy(items = s.items + back) }
        save()
        return true
    }

    private fun notPicked(attachments: List<OutgoingAttachment>): List<OutgoingAttachment> {
        val known = _state.value.ready.mapTo(HashSet()) { it.localName }
        return attachments.filter { it.localName !in known }
    }

    /** The screen is gone for good: what was picked and not sent goes, files and all. */
    fun discardAll() {
        files?.delete(_state.value.ready.map { it.localName })
        _state.value = AttachState()
        savedState[key] = ArrayList<String>()
    }

    private fun add(jobs: List<() -> Prepared>, image: Boolean) {
        val fits = jobs.take(maxOf(0, room))
        if (fits.size < jobs.size) _state.update { it.copy(notice = AttachNotice.LIMIT) }
        for (job in fits) {
            val id = "pick-" + counter.incrementAndGet()
            _state.update { s -> s.copy(items = s.items + PickedItem(id, image = image), notice = if (fits.size < jobs.size) s.notice else null) }
            scope.launch(io) {
                val result = runCatching(job).getOrElse { Prepared.Refused(PickProblem.UNREADABLE) }
                settle(id, result, image)
            }
        }
    }

    private fun settle(id: String, result: Prepared, image: Boolean) {
        val stillWanted = _state.value.items.any { it.id == id }
        when (result) {
            is Prepared.Ready -> {
                if (!stillWanted) {
                    files?.delete(listOf(result.attachment.localName))
                    return
                }
                val a = result.attachment
                _state.update { s -> s.copy(items = s.items.map { if (it.id == id) PickedItem(a.localName, a, a.kind == MediaKind.IMAGE) else it }) }
            }
            is Prepared.Refused -> _state.update { s ->
                s.copy(items = s.items.filterNot { it.id == id }, notice = if (stillWanted) noticeOf(result.problem, image) else s.notice)
            }
        }
        save()
    }

    private fun save() {
        savedState[key] = OutgoingAttachments.encode(_state.value.ready)
    }

    private fun restored(): List<PickedItem> =
        OutgoingAttachments.decode(savedState.get<ArrayList<String>>(key))
            .filter { files?.fileOf(it.localName)?.isFile == true }
            .map { PickedItem(it.localName, it, it.kind == MediaKind.IMAGE) }

    companion object {
        fun noticeOf(problem: PickProblem, image: Boolean): AttachNotice = when (problem) {
            PickProblem.TOO_BIG -> if (image) AttachNotice.TOO_BIG_IMAGE else AttachNotice.TOO_BIG_FILE
            PickProblem.AUDIO -> AttachNotice.AUDIO
            PickProblem.PROGRAM -> AttachNotice.PROGRAM
            PickProblem.VIDEO -> AttachNotice.VIDEO
            PickProblem.UNSUPPORTED -> AttachNotice.UNSUPPORTED
            PickProblem.UNREADABLE -> AttachNotice.UNREADABLE
        }
    }
}

/**
 * Attachments as saved state keeps them: one flat list of strings, [FIELDS] per attachment, the
 * local name and the facts (and the server's answer once uploaded), never a content address.
 */
internal object OutgoingAttachments {
    const val FIELDS = 15
    private val NAME = Regex("[0-9a-f]{20}\\.(jpg|png|gif|bin)")
    private val HASH = Regex("[0-9a-f]{64}")

    fun encode(attachments: List<OutgoingAttachment>): ArrayList<String> = ArrayList<String>().apply {
        for (a in attachments) {
            val up = a.uploaded
            add(a.localName); add(if (a.kind == MediaKind.IMAGE) "i" else "f"); add(a.mime); add(a.size.toString()); add(a.sha256)
            add(a.width?.toString().orEmpty()); add(a.height?.toString().orEmpty()); add(a.blurhash.orEmpty()); add(a.filename.orEmpty())
            add(up?.url.orEmpty()); add(up?.mime.orEmpty()); add(up?.size?.toString().orEmpty()); add(up?.dim.orEmpty())
            add(up?.blurhash.orEmpty()); add(up?.thumb.orEmpty())
        }
    }

    /** [count] attachments from [flat] at [from]; a damaged one ends the list (the ones before it stay). */
    fun decode(flat: List<String>?, from: Int = 0, count: Int = Int.MAX_VALUE): List<OutgoingAttachment> {
        if (flat == null) return emptyList()
        val out = ArrayList<OutgoingAttachment>()
        var i = from
        while (out.size < count && i + FIELDS <= flat.size) {
            val f = flat.subList(i, i + FIELDS)
            val kind = when (f[1]) { "i" -> MediaKind.IMAGE; "f" -> MediaKind.FILE; else -> null }
            val size = f[3].toLongOrNull()
            if (!NAME.matches(f[0]) || kind == null || size == null || size < 0 || !HASH.matches(f[4]) || f[2].isEmpty()) break
            val uploaded = if (f[9].isEmpty()) null else {
                UploadedBlob(f[9], f[10], f[11].toLongOrNull() ?: break, f[12].ifEmpty { null }, f[13].ifEmpty { null }, f[14].ifEmpty { null })
            }
            out += OutgoingAttachment(
                f[0], kind, f[2], size, f[4], f[5].toIntOrNull(), f[6].toIntOrNull(), f[7].ifEmpty { null }, f[8].ifEmpty { null }, uploaded,
            )
            i += FIELDS
        }
        return out
    }
}
