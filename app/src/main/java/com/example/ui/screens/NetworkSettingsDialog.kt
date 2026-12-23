package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.webrtc.CustomTurnSettings

@Composable
fun NetworkSettingsDialog(
    initialSettings: CustomTurnSettings,
    onSave: (turnUrl: String, username: String, credential: String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    var turnUrl by remember(initialSettings) { mutableStateOf(initialSettings.turnUrl) }
    var username by remember(initialSettings) { mutableStateOf(initialSettings.username) }
    var credential by remember(initialSettings) { mutableStateOf(initialSettings.credential) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = {
            Text(
                text = stringResource(R.string.network_settings_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.network_settings_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = turnUrl,
                    onValueChange = { turnUrl = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.network_turn_url_label)) },
                    placeholder = { Text(stringResource(R.string.network_turn_url_placeholder)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("turn_url_input")
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.network_turn_username_label)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("turn_username_input")
                )
                OutlinedTextField(
                    value = credential,
                    onValueChange = { credential = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text(stringResource(R.string.network_turn_credential_label)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("turn_credential_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(turnUrl, username, credential) },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("save_turn_settings_button")
            ) {
                Text(text = stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (initialSettings.isConfigured || turnUrl.isNotBlank()) {
                    TextButton(
                        onClick = onClear,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("clear_turn_settings_button")
                    ) {
                        Text(
                            text = stringResource(R.string.action_clear),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("dismiss_turn_settings_button")
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        }
    )
}
