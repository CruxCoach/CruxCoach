package com.cruxcoach.android.communityclient

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContract
import com.cruxcoach.android.R
import com.cruxcoach.communityclient.MediaAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the one voice note that plays stands; [url] is null when none does. */
data class AudioState(
    val url: String? = null,
    val loading: Boolean = false,
    val playing: Boolean = false,
    /** The note is ready to play (a tap plays it on). */
    val prepared: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val problem: MediaProblem? = null,
)

/** Plays one voice note at a time, in the app. */
interface AudioControl {
    val state: StateFlow<AudioState>

    /** Plays [attachment], pauses it, or plays it on; another voice note stops. */
    fun toggle(attachment: MediaAttachment, privateRoom: Boolean)

    /** Pauses the note that plays and keeps its place (the app went to the background, another app took the sound). */
    fun pause()

    fun stop()
}

/**
 * Audio focus while something plays: asked for before each start (for a while only,
 * [AudioManager.AUDIOFOCUS_GAIN_TRANSIENT]), given back on pause and stop. When another app or a
 * call takes it, [onLoss] pauses playback; [speech] pauses rather than plays on quieter.
 */
internal class MediaFocus(context: Context, attributes: AudioAttributes, speech: Boolean, private val onLoss: () -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setWillPauseWhenDucked(speech)
        .setOnAudioFocusChangeListener({ change ->
            val lost = change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                (speech && change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            if (lost) onLoss()
        }, Handler(Looper.getMainLooper()))
        .build()

    /** False when the phone does not give the sound now (a call): then nothing starts. */
    fun request(): Boolean = audio == null || audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    fun abandon() {
        audio?.abandonAudioFocusRequest(request)
    }
}

/**
 * Voice notes through [MediaPlayer], from the checked download (a private room's from memory).
 * The file is never handed to another app; it is deleted when the next note starts or the screen
 * goes. It plays only with audio focus and pauses when the focus or the screen goes.
 */
internal class CommunityAudio(private val store: CommunityMediaStore, context: Context) : AudioControl {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(AudioState())
    override val state: StateFlow<AudioState> = _state.asStateFlow()
    private var player: MediaPlayer? = null
    private var body: MediaBody? = null
    private var job: Job? = null
    /** Whether the note should play: a pause or stop while it still loads keeps it from starting, in the background, once ready. */
    private var wanted = false
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = MediaFocus(context, attributes, speech = true, onLoss = ::pause)

    override fun toggle(attachment: MediaAttachment, privateRoom: Boolean) {
        val now = _state.value
        val current = player
        if (now.url == attachment.url && now.loading) {
            wanted = true
            return
        }
        if (now.url == attachment.url && current != null && now.problem == null) {
            if (now.playing) {
                pause()
            } else if (now.prepared && focus.request()) {
                wanted = true
                current.start()
                _state.update { it.copy(playing = true) }
                tick()
            }
            return
        }
        stop()
        _state.value = AudioState(url = attachment.url, loading = true, durationMs = ((attachment.durationSeconds ?: 0.0) * 1000).toInt())
        wanted = true
        job = main.launch {
            val downloaded = try {
                store.downloadApproving(attachment, privateRoom)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, problem = problemOf(e)) }
                return@launch
            } catch (e: OutOfMemoryError) {
                _state.update { it.copy(loading = false, problem = MediaProblem.TOO_LARGE) }
                return@launch
            }
            body = downloaded
            start(downloaded)
        }
    }

    private fun start(downloaded: MediaBody) {
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(attributes)
            when (downloaded) {
                is MediaBody.OnDisk -> mp.setDataSource(downloaded.file.path)
                is MediaBody.InMemory -> mp.setDataSource(BytesDataSource(downloaded.bytes))
            }
            mp.setOnPreparedListener {
                val duration = it.duration.takeIf { d -> d > 0 }
                // Paused while it loaded (the app went to the background) or without the sound (a call):
                // the note waits, ready, for the next tap.
                val go = wanted && focus.request()
                if (go) it.start()
                _state.update { s -> s.copy(loading = false, prepared = true, playing = go, durationMs = duration ?: s.durationMs) }
                if (go) tick()
            }
            mp.setOnCompletionListener {
                focus.abandon()
                _state.update { s -> s.copy(playing = false, positionMs = 0) }
            }
            mp.setOnErrorListener { _, _, _ ->
                focus.abandon()
                _state.update { s -> s.copy(loading = false, playing = false, problem = MediaProblem.UNPLAYABLE) }
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, playing = false, problem = MediaProblem.UNPLAYABLE) }
        }
    }

    override fun pause() {
        wanted = false
        val current = player ?: return
        if (!_state.value.playing) return
        runCatching { current.pause() }
        val position = runCatching { current.currentPosition }.getOrNull()
        focus.abandon()
        _state.update { it.copy(playing = false, positionMs = position ?: it.positionMs) }
    }

    private fun tick() {
        main.launch {
            while (isActive && _state.value.playing) {
                val position = runCatching { player?.currentPosition }.getOrNull() ?: break
                _state.update { it.copy(positionMs = position) }
                delay(TICK_MS)
            }
        }
    }

    override fun stop() {
        wanted = false
        job?.cancel()
        job = null
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        focus.abandon()
        store.release(body)
        body = null
        _state.value = AudioState()
    }

    private companion object {
        const val TICK_MS = 250L
    }
}

/** A body in memory as a [MediaPlayer] source: a private room's media never touch the disk. */
internal class BytesDataSource(private val bytes: ByteArray) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= bytes.size) return -1
        val count = minOf(size.toLong(), bytes.size - position).toInt()
        System.arraycopy(bytes, position.toInt(), buffer, offset, count)
        return count
    }

    override fun getSize(): Long = bytes.size.toLong()

    override fun close() = Unit
}

/** What the system's save dialog suggests: a file name and its type. */
data class SaveTarget(val name: String, val mime: String)

/** The system's save dialog (Storage Access Framework): the user picks the place, the app writes there. No permission. */
internal class SaveDocument : ActivityResultContract<SaveTarget, Uri?>() {
    override fun createIntent(context: Context, input: SaveTarget): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.mime)
            .putExtra(Intent.EXTRA_TITLE, input.name)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data
}

/** The type the save dialog gets: the one the file name stands for, else the `imeta` type. */
internal fun saveTargetOf(attachment: MediaAttachment): SaveTarget {
    val ext = attachment.name.substringAfterLast('.', "").lowercase()
    val byName = ext.takeIf { it.isNotEmpty() }?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
    return SaveTarget(attachment.name, byName ?: attachment.mime ?: "application/octet-stream")
}

/**
 * Writes the checked body of [pending] to [uri], which the save dialog created, and lets the body
 * go. A document that could not be written completely is deleted again, so no empty file stays
 * where the user chose. Tells how it went in a short toast and returns the problem, if any.
 */
internal suspend fun writeSaved(context: Context, store: CommunityMediaStore, pending: PendingSave, uri: Uri): MediaProblem? {
    var written = false
    val problem = try {
        withContext(Dispatchers.IO) {
            val out = context.contentResolver.openOutputStream(uri, "w") ?: throw java.io.IOException("no output")
            out.use { stream ->
                when (val b = pending.body) {
                    is MediaBody.OnDisk -> b.file.inputStream().use { it.copyTo(stream) }
                    is MediaBody.InMemory -> stream.write(b.bytes)
                }
            }
        }
        written = true
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        problemOf(e)
    } finally {
        store.release(pending.body)
        if (!written) discardDocument(context, uri)
    }
    toastSave(context, problem)
    return problem
}

/** The document the save dialog created, when nothing (or not all) could be written into it. */
internal fun discardDocument(context: Context, uri: Uri) {
    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
}

/** "Saved", or why not, in a short toast. */
internal suspend fun toastSave(context: Context, problem: MediaProblem?) = withContext(Dispatchers.Main) {
    val text = when (problem) {
        null -> R.string.community_media_saved
        MediaProblem.CORRUPT -> R.string.community_media_corrupt
        MediaProblem.TOO_LARGE -> R.string.community_media_too_large
        else -> R.string.community_media_save_failed
    }
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}
