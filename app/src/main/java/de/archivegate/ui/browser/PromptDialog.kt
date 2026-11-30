package de.archivegate.ui.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.archivegate.R
import de.archivegate.browser.PagePrompt

/**
 * Dialoge, die eine Webseite anfordert. Titel werden bewusst als "Die Seite meldet" dargestellt,
 * damit Seiten keine App-Dialoge vortäuschen können.
 */
@Composable
fun PromptDialog(prompt: PagePrompt) {
    val pageSays = stringResource(R.string.prompt_page_says)
    when (prompt) {
        is PagePrompt.Alert -> AlertDialog(
            onDismissRequest = prompt.respond,
            title = { Text(pageSays) },
            text = { Text(prompt.message) },
            confirmButton = { TextButton(onClick = prompt.respond) { Text(stringResource(R.string.prompt_ok)) } },
        )

        is PagePrompt.Confirm -> AlertDialog(
            onDismissRequest = { prompt.respond(null) },
            title = { Text(prompt.title?.takeIf { it.isNotBlank() } ?: pageSays) },
            text = { Text(prompt.message) },
            confirmButton = { TextButton(onClick = { prompt.respond(true) }) { Text(stringResource(R.string.prompt_ok)) } },
            dismissButton = { TextButton(onClick = { prompt.respond(false) }) { Text(stringResource(R.string.cancel)) } },
        )

        is PagePrompt.Text -> {
            var text by remember(prompt) { mutableStateOf(prompt.default) }
            AlertDialog(
                onDismissRequest = { prompt.respond(null) },
                title = { Text(pageSays) },
                text = {
                    androidx.compose.foundation.layout.Column {
                        if (prompt.message.isNotBlank()) Text(prompt.message, Modifier.padding(bottom = 8.dp))
                        OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true)
                    }
                },
                confirmButton = { TextButton(onClick = { prompt.respond(text) }) { Text(stringResource(R.string.prompt_ok)) } },
                dismissButton = { TextButton(onClick = { prompt.respond(null) }) { Text(stringResource(R.string.cancel)) } },
            )
        }

        is PagePrompt.Choice -> ChoiceDialog(prompt)
    }
}

@Composable
private fun ChoiceDialog(prompt: PagePrompt.Choice) {
    val selected = remember(prompt) {
        prompt.options.filter { it.selected && !it.isGroupHeader }.map { it.id }.toMutableStateList()
    }
    AlertDialog(
        onDismissRequest = { prompt.respond(null) },
        title = prompt.title?.takeIf { it.isNotBlank() }?.let { { Text(it) } },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(prompt.options, key = { it.id + it.label }) { option ->
                    if (option.isGroupHeader) {
                        Text(
                            option.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        )
                        return@items
                    }
                    val checked = option.id in selected
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable(enabled = !option.disabled) {
                            if (prompt.multiple) {
                                if (checked) selected.remove(option.id) else selected.add(option.id)
                            } else {
                                // Einfachauswahl schließt sofort – wie ein natives <select>.
                                prompt.respond(listOf(option.id))
                            }
                        },
                    ) {
                        if (prompt.multiple) Checkbox(checked = checked, onCheckedChange = null, enabled = !option.disabled)
                        else RadioButton(selected = checked, onClick = null, enabled = !option.disabled)
                        Text(option.label, Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp))
                    }
                }
            }
        },
        confirmButton = {
            if (prompt.multiple) {
                TextButton(onClick = { prompt.respond(selected.toList()) }) { Text(stringResource(R.string.prompt_ok)) }
            }
        },
        dismissButton = { TextButton(onClick = { prompt.respond(null) }) { Text(stringResource(R.string.cancel)) } },
    )
}
