package com.jarvis.assistant.ui

import android.os.Bundle
import android.telecom.Call
import android.telecom.VideoProfile
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CallEnd
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.telecom.JarvisInCallService
import com.jarvis.assistant.telecom.stateCompat
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow

/** Minimal in-call UI shown only when JARVIS is the default phone app. */
class InCallActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true); setTurnScreenOn(true)
        val container = (application as JarvisApp).container
        setContent {
            JarvisTheme {
                val svc = JarvisInCallService.instance
                val state by (svc?.callsFlow ?: remember { MutableStateFlow(JarvisInCallService.CallsState()) }).collectAsState()
                val call = state.calls.firstOrNull()
                LaunchedEffect(call) { if (call == null) finish() }
                if (call != null) {
                    val number = call.details.handle?.schemeSpecificPart.orEmpty()
                    val name = remember(number) { runCatching { container.contacts.findByNumber(number)?.name }.getOrNull() } ?: number.ifBlank { "Unknown" }
                    var muted by remember { mutableStateOf(false) }
                    var speaker by remember { mutableStateOf(false) }
                    val ringing = call.stateCompat == Call.STATE_RINGING
                    Column(Modifier.fillMaxSize().background(Palette.Background).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(96.dp))
                        Text(if (ringing) "INCOMING CALL" else "ON CALL", style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
                        Spacer(Modifier.height(16.dp))
                        Text(name, style = MaterialTheme.typography.displaySmall, color = Palette.Text)
                        if (name != number) Text(number, color = Palette.Muted)
                        Spacer(Modifier.weight(1f))
                        Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                            if (ringing) {
                                RoundAction(Icons.Outlined.CallEnd, "Decline", Palette.Clay) { call.reject(false, null) }
                                RoundAction(Icons.Outlined.Call, "Answer", Palette.Sage) { call.answer(VideoProfile.STATE_AUDIO_ONLY) }
                            } else {
                                RoundAction(Icons.Outlined.MicOff, "Mute", if (muted) Palette.Brass else Palette.SurfaceHigh) { muted = !muted; svc?.setMuted(muted) }
                                RoundAction(Icons.Outlined.CallEnd, "End", Palette.Clay) { call.disconnect() }
                                RoundAction(Icons.Outlined.VolumeUp, "Speaker", if (speaker) Palette.Brass else Palette.SurfaceHigh) { speaker = !speaker; svc?.setSpeaker(speaker) }
                            }
                        }
                        Spacer(Modifier.height(64.dp))
                    }
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun RoundAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, color: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(onClick, Modifier.size(68.dp), shape = CircleShape, colors = IconButtonDefaults.filledIconButtonColors(containerColor = color)) {
            Icon(icon, label, tint = Palette.Text)
        }
        Spacer(Modifier.height(8.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
    }
}
