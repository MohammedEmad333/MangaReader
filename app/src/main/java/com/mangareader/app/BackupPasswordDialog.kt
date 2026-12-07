package com.mangareader.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/** Why a password entered for creating a backup is not acceptable, or null if it is. */
internal fun backupPasswordProblem(password: String, confirmation: String): String? = when {
    password.length < BackupEnvelope.MIN_PASSWORD_LENGTH ->
        "Use at least ${BackupEnvelope.MIN_PASSWORD_LENGTH} characters."
    password != confirmation -> "The passwords don't match."
    else -> null
}

/**
 * Asks for a backup password. Masked fields, no autofill of a stored value,
 * and the text is handed over as a CharArray the caller wipes after use. The
 * password is never persisted or logged.
 *
 * [confirm] true: creating a backup (password typed twice).
 * [confirm] false: opening one ([error] shows a failed attempt).
 */
@Composable
internal fun BackupPasswordDialog(
    title: String,
    explanation: String,
    confirm: Boolean,
    error: String? = null,
    onDismiss: () -> Unit,
    onPassword: (CharArray) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val problem = if (confirm) backupPasswordProblem(password, confirmation) else null
    val canSubmit = if (confirm) problem == null else password.isNotEmpty()
    val keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(explanation, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Backup password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = keyboard,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (confirm) {
                    OutlinedTextField(
                        value = confirmation,
                        onValueChange = { confirmation = it },
                        label = { Text("Repeat password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = keyboard,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (password.isNotEmpty() && problem != null) {
                        Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSubmit,
                onClick = {
                    val chars = password.toCharArray()
                    password = ""
                    confirmation = ""
                    onPassword(chars)
                },
            ) { Text("Continue") }
        },
        dismissButton = {
            TextButton(onClick = {
                password = ""
                confirmation = ""
                onDismiss()
            }) { Text("Cancel") }
        },
    )
}
