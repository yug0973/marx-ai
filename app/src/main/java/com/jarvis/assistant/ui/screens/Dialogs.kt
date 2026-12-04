package com.jarvis.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.ui.theme.Palette

@Composable
fun FormDialog(title: String, confirmLabel: String, canConfirm: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Surface,
        title = { Text(title, color = Palette.Text) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { content() } },
        confirmButton = { TextButton(onClick = onConfirm, enabled = canConfirm) { Text(confirmLabel, color = if (canConfirm) Palette.Brass else Palette.Faint) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Palette.Muted) } },
    )
}

@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, singleLine: Boolean = true) =
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = singleLine, modifier = Modifier.fillMaxWidth())

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChipChoice(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(label(o)) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.BrassDim, selectedLabelColor = Palette.Text))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DayPicker(mask: Int, onChange: (Int) -> Unit) {
    val names = listOf("M", "T", "W", "T", "F", "S", "S")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        names.forEachIndexed { i, n ->
            val on = mask and (1 shl i) != 0
            FilterChip(selected = on, onClick = { onChange(mask xor (1 shl i)) }, label = { Text(n) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.BrassDim, selectedLabelColor = Palette.Text))
        }
    }
}

fun parseHm(s: String): Pair<Int, Int>? = Regex("^(\\d{1,2}):(\\d{2})$").find(s.trim())?.let {
    val h = it.groupValues[1].toInt(); val m = it.groupValues[2].toInt()
    if (h in 0..23 && m in 0..59) h to m else null
}
