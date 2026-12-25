package com.cruxcoach.android.ui.spraywall

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import com.cruxcoach.domain.spraywall.EditableHold
import com.cruxcoach.domain.spraywall.HoldOutline
import com.cruxcoach.domain.spraywall.SprayHoldEditorState
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

private const val UNSAVED = "unsaved"

/** [work] is what this screen holds unsaved, null when nothing. Android keeps it when it ends the app in the background. */
internal fun SavedStateHandle.keepUnsaved(work: () -> Bundle?) = setSavedStateProvider(UNSAVED) { work() ?: Bundle() }

/** What the screen held when Android ended the app, null when nothing was unsaved. */
internal fun SavedStateHandle.unsaved(): Bundle? = get<Bundle>(UNSAVED)?.takeUnless { it.isEmpty }

/**
 * The hold editor's holds as bytes, about 100 per hold: Android ends an app that asks it to keep too much. Shapes come
 * back the way they are stored, so a hold nobody touched still equals the stored one.
 */
internal object EditedHolds {
    fun encode(holds: List<EditableHold>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(holds.size)
            for (hold in holds) {
                out.writeLong(hold.id)
                out.writeFloat(hold.x)
                out.writeFloat(hold.y)
                out.writeFloat(hold.radius)
                out.writeUTF(HoldOutline.fit(hold.outline)?.let(HoldOutline::encode).orEmpty())
            }
        }
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): List<EditableHold> = DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        List(input.readInt()) {
            EditableHold(
                id = input.readLong(), x = input.readFloat(), y = input.readFloat(), radius = input.readFloat(),
                outline = input.readUTF().takeIf { it.isNotEmpty() }?.let(HoldOutline::decode),
            )
        }
    }
}

/** This wall's holds with the edits of before; holds added from here on get ids of their own. */
internal fun SprayHoldEditorState.withEdits(holds: List<EditableHold>, lastRadius: Float) =
    copy(holds = holds, lastRadius = lastRadius, nextTempId = minOf(-1L, (holds.minOfOrNull { it.id } ?: 0L) - 1))
