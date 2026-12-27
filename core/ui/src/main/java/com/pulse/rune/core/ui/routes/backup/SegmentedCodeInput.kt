package com.pulse.rune.core.ui.routes.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private const val SEGMENT_COUNT = 4
private const val SEGMENT_LENGTH = 4

// Four 4-character boxes instead of one "XXXX-XXXX-XXXX-XXXX" field, so the
// user is never left wondering whether to type the hyphens themselves -
// BackupManagerImpl.normalizedCode() tolerates either way already, but this
// removes the question instead of just tolerating the answer. [value]/
// [onValueChange] carry the combined code with no hyphens (up to 16 chars);
// the caller is free to display or submit it as-is.
@Composable
fun SegmentedCodeInput(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val focusRequesters = remember { List(SEGMENT_COUNT) { FocusRequester() } }
    val raw = value.filter { it != '-' }.uppercase().take(SEGMENT_COUNT * SEGMENT_LENGTH)

    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(SEGMENT_COUNT) { index ->
            val start = index * SEGMENT_LENGTH
            val segment = raw.drop(start).take(SEGMENT_LENGTH)
            OutlinedTextField(
                value = segment,
                onValueChange = { input ->
                    val cleaned = input.filter { it.isLetterOrDigit() }.uppercase().take(SEGMENT_LENGTH)
                    val newRaw = raw.take(start) + cleaned + raw.drop(start + segment.length)
                    onValueChange(newRaw.take(SEGMENT_COUNT * SEGMENT_LENGTH))
                    if (cleaned.length == SEGMENT_LENGTH && index < SEGMENT_COUNT - 1) {
                        focusRequesters[index + 1].requestFocus()
                    }
                },
                modifier = Modifier
                    .width(72.dp)
                    .focusRequester(focusRequesters[index])
                    .onPreviewKeyEvent { event ->
                        // Backspace on an already-empty box moves back to the
                        // previous one instead of doing nothing - otherwise
                        // deleting across a box boundary needs an extra tap.
                        if (event.type == KeyEventType.KeyDown &&
                            event.key == Key.Backspace && segment.isEmpty() && index > 0
                        ) {
                            focusRequesters[index - 1].requestFocus()
                            true
                        } else {
                            false
                        }
                    },
                singleLine = true,
                textStyle = TextStyle(textAlign = TextAlign.Center),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii, capitalization = KeyboardCapitalization.Characters
                )
            )
        }
    }
}
