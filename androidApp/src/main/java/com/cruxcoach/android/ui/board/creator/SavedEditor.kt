package com.cruxcoach.android.ui.board.creator

import android.os.Bundle
import com.cruxcoach.android.community.EditorAutosave
import com.cruxcoach.domain.community.ClimbEditorState

/**
 * The unsaved work of a climb editor, as Android keeps it for a screen it ends in the background. Only what cannot be
 * read again: holds and texts, what the climb was before, the draft it belongs to and the board it is set on.
 */
internal data class SavedEditor(
    val climb: ClimbEditorState,
    /** [ClimbEditorUiState.original], or while a save still ran, what was stored before it. */
    val original: ClimbEditorState?,
    /** What that save was about to store. */
    val writing: ClimbEditorState?,
    val uuid: String?,
    /** The uuid a new climb gets from that save. It is in the database only if the save got through. */
    val newUuid: String?,
    val published: Boolean,
    val brand: String,
    val layoutId: Int,
    val sizeId: Int,
) {
    fun toBundle() = Bundle().apply {
        putBundle(CLIMB, climb.toBundle())
        putBundle(ORIGINAL, original?.toBundle())
        putBundle(WRITING, writing?.toBundle())
        putString(UUID, uuid)
        putString(NEW_UUID, newUuid)
        putBoolean(PUBLISHED, published)
        putString(BRAND, brand)
        putInt(LAYOUT, layoutId)
        putInt(SIZE, sizeId)
    }

    companion object {
        /** Null when there was nothing to keep. */
        fun from(bundle: Bundle?): SavedEditor? {
            val climb = bundle?.getBundle(CLIMB) ?: return null
            return SavedEditor(
                climb = climb.toClimb(),
                original = bundle.getBundle(ORIGINAL)?.toClimb(),
                writing = bundle.getBundle(WRITING)?.toClimb(),
                uuid = bundle.getString(UUID),
                newUuid = bundle.getString(NEW_UUID),
                published = bundle.getBoolean(PUBLISHED),
                brand = bundle.getString(BRAND) ?: return null,
                layoutId = bundle.getInt(LAYOUT),
                sizeId = bundle.getInt(SIZE),
            )
        }

        private fun ClimbEditorState.toBundle() = Bundle().also {
            it.putString(HOLDS, EditorAutosave.encodeHolds(selectedHolds))
            it.putString(NAME, name.take(MAX_TEXT))
            it.putString(DESCRIPTION, description.take(MAX_TEXT))
            setterGradeId?.let { grade -> it.putInt(GRADE, grade) }
            angle?.let { angle -> it.putInt(ANGLE, angle) }
        }

        private fun Bundle.toClimb() = ClimbEditorState(
            selectedHolds = EditorAutosave.decodeHolds(getString(HOLDS).orEmpty()),
            name = getString(NAME).orEmpty(),
            description = getString(DESCRIPTION).orEmpty(),
            setterGradeId = if (containsKey(GRADE)) getInt(GRADE) else null,
            angle = if (containsKey(ANGLE)) getInt(ANGLE) else null,
        )

        /** Ten times what a climb may have. Android ends an app that asks it to keep too much. */
        private const val MAX_TEXT = 5_000

        private const val CLIMB = "climb"
        private const val ORIGINAL = "original"
        private const val WRITING = "writing"
        private const val UUID = "uuid"
        private const val NEW_UUID = "new_uuid"
        private const val PUBLISHED = "published"
        private const val BRAND = "brand"
        private const val LAYOUT = "layout"
        private const val SIZE = "size"
        private const val HOLDS = "holds"
        private const val NAME = "name"
        private const val DESCRIPTION = "description"
        private const val GRADE = "grade"
        private const val ANGLE = "angle"
    }
}
