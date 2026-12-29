package com.sonora.music.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sonora.music.PlayerViewModel
import com.sonora.music.SonoraId
import com.sonora.music.Track
import kotlinx.coroutines.launch

/** Sonora Connect (telecomando tra i tuoi dispositivi) e ascolto insieme (stanza con codice). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveSheet(vm: PlayerViewModel, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!SonoraId.signedIn) {
                Text(tr("Sonora Connect e Ascolta insieme"), style = MaterialTheme.typography.titleLarge)
                Text(tr("Per usarli accedi con il tuo Sonora ID."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { onDismiss(); vm.settingsOpen = true }) { Text(tr("Apri impostazioni")) }
                return@Column
            }

            // ── Sonora Connect
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Sonora Connect", style = MaterialTheme.typography.titleLarge)
                    Text(
                        tr("Comanda gli altri tuoi telefoni con lo stesso Sonora ID. Va acceso su tutti i dispositivi."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = vm.connectOn, onCheckedChange = { vm.setConnect(it) })
            }
            if (vm.connectOn) {
                // Stile Spotify Connect: prima si collega al dispositivo, POI compaiono i comandi.
                val target = vm.connectTarget
                val targetDev = vm.liveDevices.firstOrNull { it.did == target }
                if (target != null) {
                    val connected = vm.connectLink == com.sonora.music.PlayerViewModel.ConnectLink.Connected
                    val name = targetDev?.name ?: tr("Dispositivo")
                    val st = targetDev?.state
                    androidx.compose.material3.Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (!connected) {
                                androidx.compose.material3.CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp), strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(12.dp))
                            } else {
                                Artwork(st?.thumb, Modifier.size(46.dp), RoundedCornerShape(12.dp), px = 128)
                                Spacer(Modifier.width(10.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (connected) tr("Connesso") + (st?.let { " · " + it.title } ?: "")
                                    else tr("Connessione al dispositivo…"),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            // I comandi si mostrano SOLO quando il dispositivo è connesso.
                            if (connected) {
                                IconButton(onClick = { vm.sendRemote(target, "prev") }) { Icon(Icons.Rounded.SkipPrevious, null) }
                                IconButton(onClick = { vm.sendRemote(target, "toggle") }) {
                                    Icon(if (st?.playing == true) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null)
                                }
                                IconButton(onClick = { vm.sendRemote(target, "next") }) { Icon(Icons.Rounded.SkipNext, null) }
                            }
                        }
                    }
                    if (!connected) {
                        Text(
                            tr("Si collega automaticamente quando il dispositivo torna attivo; i comandi appariranno dopo la connessione."),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (vm.liveDevices.isEmpty()) {
                    Text(
                        tr("Nessun altro dispositivo rilevato. Su entrambi i telefoni: accedi con lo stesso Sonora ID, apri Sonora e accendi Connect. (Serve anche il server aggiornato.)"),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                vm.liveDevices.forEach { d ->
                    val st = d.state
                    val selected = vm.connectTarget == d.did
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Artwork(st?.thumb, Modifier.size(52.dp), RoundedCornerShape(14.dp), px = 128)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                st?.let { it.title + " · " + it.artist } ?: tr("Niente in riproduzione"),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(onClick = { vm.selectConnectDevice(d.did) }) {
                            Text(if (selected) tr("Connesso") else tr("Connetti"))
                        }
                    }
                }
                vm.liveError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Text(
                    tr("I comandi arrivano in pochi secondi. L'altro telefono deve avere Sonora aperto o in riproduzione."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            // ── Ascolta insieme
            Text(tr("Ascolta insieme"), style = MaterialTheme.typography.titleLarge)
            val code = vm.roomCode
            if (code == null) {
                Text(
                    tr("Crea una stanza e dai il codice agli amici: ascoltate lo stesso brano nello stesso momento. Chi crea la stanza comanda."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FilledTonalButton(onClick = { vm.createRoom() }, modifier = Modifier.fillMaxWidth()) { Text(tr("Crea stanza con il brano attuale")) }
                var typed by remember { mutableStateOf("") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = typed, onValueChange = { typed = it.uppercase().take(8) }, singleLine = true,
                        label = { Text(tr("Codice stanza")) }, modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { vm.joinRoom(typed) }, enabled = typed.length >= 4) { Text(tr("Entra")) }
                }
            } else {
                Text(
                    code, fontSize = 40.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 6.sp,
                    modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary
                )
                Text(
                    (if (vm.roomHost) tr("Sei tu a comandare: gli altri seguono quello che ascolti.") else tr("Stai seguendo l'host: i comandi li ha lui.")) +
                        if (vm.roomCount > 0) "  •  " + vm.roomCount else "",
                    style = MaterialTheme.typography.bodyMedium
                )
                vm.roomSync?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                OutlinedTextButtonLike(if (vm.roomHost) tr("Chiudi la stanza") else tr("Esci dalla stanza")) { vm.leaveRoom() }
            }
            vm.roomMsg?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun OutlinedTextButtonLike(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(label) }
}

/** Playlist pubblicate dalla community di Sonora: si cercano, si ascoltano e si salvano nella propria raccolta. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunitySheet(vm: PlayerViewModel, onDismiss: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<List<SonoraId.SharedPl>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var msg by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<SonoraId.SharedPl?>(null) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var publishing by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(q, reload) {
        loading = true
        try {
            list = SonoraId.sharedPlaylists(c, q)
            msg = null
        } catch (e: Exception) {
            msg = e.message
        }
        loading = false
    }
    LaunchedEffect(open?.id) {
        tracks = emptyList()
        val o = open ?: return@LaunchedEffect
        try { tracks = SonoraId.sharedTracks(c, o.id) } catch (e: Exception) { msg = e.message }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 12.dp)) {
            val o = open
            if (o != null) {
                TextButton(onClick = { open = null }) { Text("← " + tr("Indietro")) }
                Text(o.name, style = MaterialTheme.typography.titleLarge)
                Text(
                    o.author + " · " + o.count + " " + tr("brani") + if (o.descr.isNotBlank()) "\n" + o.descr else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { if (tracks.isNotEmpty()) { vm.play(tracks, 0); onDismiss() } }, enabled = tracks.isNotEmpty()) { Text(tr("Ascolta")) }
                    FilledTonalButton(
                        enabled = tracks.isNotEmpty(),
                        onClick = {
                            val p = vm.store.createPlaylist(o.name)
                            tracks.forEach { vm.store.addToPlaylist(p.id, it) }
                            scope.launch { SonoraId.savedShared(c, o.id) }
                            msg = tr("Salvata nella tua raccolta")
                        }
                    ) { Text(tr("Salva")) }
                }
                Row {
                    if (SonoraId.signedIn && !o.mine) TextButton(onClick = {
                        scope.launch { msg = try { SonoraId.reportShared(c, o.id); tr("Segnalata, grazie") } catch (e: Exception) { e.message } }
                    }) { Text(tr("Segnala")) }
                    if (o.mine || SonoraId.role == "mod" || SonoraId.role == "admin") TextButton(onClick = {
                        scope.launch {
                            try { SonoraId.deleteShared(c, o.id); open = null; reload++ } catch (e: Exception) { msg = e.message }
                        }
                    }) { Text(tr("Elimina")) }
                }
                LazyColumn(Modifier.height(320.dp)) {
                    items(tracks) { t ->
                        Row(
                            Modifier.fillMaxWidth().clickable { vm.play(tracks, tracks.indexOf(t)); onDismiss() }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Artwork(t.thumb, Modifier.size(44.dp), RoundedCornerShape(10.dp), px = 128)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                Text(t.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            } else if (publishing) {
                TextButton(onClick = { publishing = false }) { Text("← " + tr("Indietro")) }
                Text(tr("Quale playlist vuoi pubblicare?"), style = MaterialTheme.typography.titleMedium)
                Text(
                    tr("La vedranno tutti. Servono almeno 2 brani e l'email verificata. Viene controllata dall'AI e dai moderatori."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyColumn(Modifier.height(320.dp)) {
                    items(vm.store.playlists.toList()) { p ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                scope.launch {
                                    msg = try {
                                        SonoraId.publishPlaylist(c, p.name, "", vm.store.userName.ifBlank { "Anonimo" }, p.tracks)
                                        publishing = false; reload++
                                        tr("Pubblicata!")
                                    } catch (e: Exception) { e.message }
                                }
                            }.padding(vertical = 12.dp)
                        ) {
                            Text(p.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${p.tracks.size}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                Text(tr("Playlist della community"), style = MaterialTheme.typography.titleLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = q, onValueChange = { q = it }, singleLine = true, label = { Text(tr("Cerca")) },
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(onClick = {
                        if (!SonoraId.signedIn) msg = tr("Accedi con Sonora ID per pubblicare") else publishing = true
                    }) { Text(tr("Pubblica")) }
                }
                if (loading) Text(tr("Caricamento…"), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                else if (list.isEmpty()) Text(tr("Ancora nessuna playlist. Pubblica la prima!"), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(Modifier.height(360.dp)) {
                    items(list) { pl ->
                        Column(Modifier.fillMaxWidth().clickable { open = pl }.padding(vertical = 10.dp)) {
                            Text(pl.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                pl.author + " · " + pl.count + " " + tr("brani") + " · " + pl.saves + " " + tr("salvataggi"),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            msg?.let { Text(it, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
    }
}
