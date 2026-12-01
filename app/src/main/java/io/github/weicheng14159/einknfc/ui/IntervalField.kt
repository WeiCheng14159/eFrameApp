package io.github.weicheng14159.einknfc.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.weicheng14159.einknfc.RotationInterval

/**
 * A number plus a sec / min / hour unit. Only valid intervals (3 s to 24 h) reach [onChange];
 * the text keeps what the user typed, so e.g. "120 sec" doesn't jump to "2 min" mid-entry.
 */
@Composable
internal fun IntervalField(seconds: Int, onChange: (Int) -> Unit) {
    val (initialValue, initialUnit) = RotationInterval.split(seconds)
    var text by rememberSaveable { mutableStateOf(initialValue.toString()) }
    var unit by rememberSaveable { mutableStateOf(initialUnit) }
    val parsed = RotationInterval.parse(text, unit)

    fun commit(newText: String, newUnit: RotationInterval.Unit) {
        text = newText
        unit = newUnit
        RotationInterval.parse(newText, newUnit).seconds?.let(onChange)
    }

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { value -> commit(value.filter(Char::isDigit).take(5), unit) },
            modifier = Modifier.width(112.dp),
            singleLine = true,
            isError = parsed.error != null,
            supportingText = { Text(parsed.error ?: "Min 3 sec") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        )
        // Top padding lines the buttons up with the text box rather than its supporting text.
        SingleChoiceSegmentedButtonRow(Modifier.weight(1f).padding(top = 8.dp)) {
            RotationInterval.Unit.entries.forEachIndexed { i, u ->
                SegmentedButton(
                    selected = unit == u,
                    onClick = { commit(text, u) },
                    shape = SegmentedButtonDefaults.itemShape(i, RotationInterval.Unit.entries.size),
                    icon = {},
                ) { Text(u.label, maxLines = 1) }
            }
        }
    }
}
