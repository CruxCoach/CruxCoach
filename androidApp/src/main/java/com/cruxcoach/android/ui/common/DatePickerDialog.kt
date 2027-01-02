package com.cruxcoach.android.ui.common

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.material3.DatePickerDialog as MaterialDatePickerDialog

/** Material's date dialog, with its buttons above the keyboard when the date is typed: see [AlertDialog]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePickerDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    MaterialDatePickerDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            MakeRoomForKeyboard()
            confirmButton()
        },
        dismissButton = dismissButton,
        content = content,
    )
}
