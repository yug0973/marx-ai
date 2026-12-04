package com.jarvis.assistant.ui.screens

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType

/** Minimal dial screen; required once Marx is the default phone app. */
@Composable
fun DialerSheet(initial: String, onCall: (String) -> Unit, onDismiss: () -> Unit) {
    var number by remember { mutableStateOf(initial) }
    FormDialog("Call", "Call", number.count { it.isDigit() } >= 3, onDismiss, { onCall(number.trim()) }) {
        OutlinedTextField(number, { number = it.filter { c -> c.isDigit() || c in "+*#" } }, label = { Text("Number") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
    }
}
