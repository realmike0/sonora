package com.sonora.music.ui

import android.content.Intent
import android.media.audiofx.AudioEffect
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.sonora.music.Eq
import com.sonora.music.PlayerViewModel
import com.sonora.music.SleepTimer
import kotlinx.coroutines.delay

/** Timer di sospensione, velocità, tono ed equalizzatore esterno (ViPER FX e simili), dal player. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerToolsSheet(vm: PlayerViewModel, onDismiss: () -> Unit) {
    val c = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp).navigationBarsPadding()) {
            Text(tr("Timer di sospensione"), style = MaterialTheme.typography.titleMedium)
            val left = SleepTimer.endAt - now
            Text(
                when {
                    SleepTimer.endOfTrack -> tr("Si ferma alla fine del brano")
                    SleepTimer.endAt > 0 && left > 0 -> tr("Si ferma tra") + " " + (left / 60_000 + 1) + " min"
                    else -> tr("Spento")
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !SleepTimer.active, onClick = { vm.setSleep(0) }, label = { Text(tr("Spento")) })
                listOf(15, 30, 45, 60, 90).forEach { m ->
                    FilterChip(selected = false, onClick = { vm.setSleep(m) }, label = { Text("$m min") })
                }
                FilterChip(selected = SleepTimer.endOfTrack, onClick = { vm.setSleep(-1) }, label = { Text(tr("Fine brano")) })
            }

            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(tr("Velocità"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text("%.2fx".format(vm.speed), style = MaterialTheme.typography.bodyMedium)
            }
            Slider(
                value = vm.speed, valueRange = 0.5f..2f, steps = 29,
                onValueChange = { vm.setSpeedPitch(it, vm.pitch) }
            )
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(tr("Tono"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text("%.2fx".format(vm.pitch), style = MaterialTheme.typography.bodyMedium)
            }
            Slider(
                value = vm.pitch, valueRange = 0.5f..2f, steps = 29,
                onValueChange = { vm.setSpeedPitch(vm.speed, it) }
            )
            TextButton(onClick = { vm.setSpeedPitch(1f, 1f) }) { Text(tr("Ripristina")) }

            Spacer(Modifier.height(8.dp))
            FilledTonalButton(onClick = { vm.toolsOpen = false; vm.liveOpen = true }, modifier = Modifier.fillMaxWidth()) {
                Text(tr("Sonora Connect e Ascolta insieme"))
            }
            FilledTonalButton(onClick = { openExternalEq(c) }, modifier = Modifier.fillMaxWidth()) {
                Text(tr("Equalizzatore esterno (ViPER FX…)"))
            }
        }
    }
}

/** Apre l'equalizzatore di un'altra app (ViPER FX, Wavelet, equalizzatore di sistema) sulla sessione audio di Sonora. */
fun openExternalEq(c: android.content.Context) {
    val i = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
        .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, Eq.currentSession)
        .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, c.packageName)
        .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        c.startActivity(i)
    } catch (e: Exception) {
        Toast.makeText(c, tr("Nessun equalizzatore esterno trovato. Installa ViPER FX o simili."), Toast.LENGTH_LONG).show()
    }
}
