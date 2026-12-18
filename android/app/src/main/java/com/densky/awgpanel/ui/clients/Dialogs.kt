package com.densky.awgpanel.ui.clients

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.densky.awgpanel.R
import com.densky.awgpanel.util.isValidClientName

/** What is wrong with the name as a string resource; null when it will do. [current] is the client's own name while renaming. */
internal fun nameProblem(name: String, taken: Collection<String>, current: String): Int? {
    val value = name.trim()
    return when {
        value.isEmpty() -> R.string.name_empty
        !isValidClientName(value) -> R.string.name_invalid
        value != current && value in taken -> R.string.name_taken
        else -> null
    }
}

/**
 * Asks for a client name: a new client or a new name for an existing one. The name is checked
 * against the panel's own rule before anything is sent.
 */
@Composable
internal fun NameDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    taken: Collection<String>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    val problem = nameProblem(text, taken, current = initial)
    // Renaming to the very same name is nothing to ask the panel about.
    val nothingToDo = text.trim() == initial
    val ready = problem == null && !nothingToDo && !busy
    val confirm = { onConfirm(text.trim()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(R.string.name_label)) },
                placeholder = { Text(stringResource(R.string.name_hint)) },
                supportingText = if (problem != null) ({ Text(stringResource(problem)) }) else null,
                isError = problem != null,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (ready) confirm() }),
            )
        },
        confirmButton = { TextButton(onClick = confirm, enabled = ready) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Deleting cannot be undone and kills the client's config: it is never done on a single tap. */
@Composable
internal fun ConfirmDeleteDialog(name: String, busy: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_title_fmt, name)) },
        text = { Text(stringResource(R.string.delete_warning)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.delete_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
