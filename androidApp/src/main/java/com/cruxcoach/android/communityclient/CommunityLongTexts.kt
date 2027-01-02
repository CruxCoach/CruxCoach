package com.cruxcoach.android.communityclient

import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.util.UUID

/**
 * What a text field puts into the saved state of its screen. Android takes about 1 MB there for the
 * whole app and ends it above that when the user leaves the app, so a longer text stays in memory
 * here and the saved state holds its number only. It comes back while the app's process lives.
 */
internal object LongTexts {
    /** The longest text saved with the screen; the relay takes a little over ten times as much. */
    const val MAX_SAVED_CHARS = 20_000

    /** Texts kept in memory, the last ones; more fields than that never hold one at a time. */
    private const val MAX_HELD = 4
    private const val TEXT = "t"
    private const val HELD = "h"
    private val held = LinkedHashMap<String, String>()

    fun fits(text: String): Boolean = text.length <= MAX_SAVED_CHARS

    @Synchronized
    fun save(text: String): String {
        if (fits(text)) return TEXT + text
        val id = held.entries.firstOrNull { it.value == text }?.key ?: UUID.randomUUID().toString()
        held.remove(id)
        held[id] = text
        while (held.size > MAX_HELD) held.remove(held.keys.first())
        return HELD + id
    }

    /** The text [save] was given; empty if it was a long one of a process that ended. */
    @Synchronized
    fun restore(saved: String): String = if (saved.startsWith(TEXT)) saved.drop(TEXT.length) else held[saved.drop(HELD.length)].orEmpty()

    /** For a field of a plain String. */
    val StringSaver: Saver<String, String> = Saver(save = { save(it) }, restore = { restore(it) })

    /** [TextFieldValue.Saver] for a field that takes a text of any length. */
    val FieldSaver: Saver<TextFieldValue, Any> = Saver(
        save = { arrayListOf(save(it.text), it.selection.start, it.selection.end) },
        restore = { saved ->
            val parts = saved as List<*>
            val text = restore(parts[0] as String)
            TextFieldValue(text, TextRange((parts[1] as Int).coerceAtMost(text.length), (parts[2] as Int).coerceAtMost(text.length)))
        },
    )
}
