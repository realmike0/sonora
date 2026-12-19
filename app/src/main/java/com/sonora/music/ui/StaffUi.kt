package com.sonora.music.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sonora.music.SonoraId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun hhmm(ms: Long) = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(ms))

/** Campo di scrittura in stile chat: pillola con il tasto invio, sale con la tastiera. */
@Composable
fun ChatInputBar(text: String, onChange: (String) -> Unit, hint: String, enabled: Boolean = true, onSend: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextField(
            value = text, onValueChange = onChange, placeholder = { Text(hint) }, maxLines = 5, shape = RoundedCornerShape(26.dp),
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            modifier = Modifier.weight(1f)
        )
        FilledIconButton(enabled = enabled && text.isNotBlank(), modifier = Modifier.size(52.dp), onClick = onSend) {
            Icon(Icons.AutoMirrored.Rounded.Send, tr("Invia"))
        }
    }
}

@Composable
private fun Bubble(mine: Boolean, who: String?, text: String, ts: Long, highlight: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Surface(
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = if (mine) 20.dp else 4.dp, bottomEnd = if (mine) 4.dp else 20.dp),
            color = when {
                highlight -> MaterialTheme.colorScheme.tertiaryContainer
                mine -> MaterialTheme.colorScheme.primaryContainer
                else -> MaterialTheme.colorScheme.surfaceContainerHigh
            },
            modifier = Modifier.fillMaxWidth(0.82f)
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                if (who != null) Text(who, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Text(text)
                if (ts > 0) Text(hhmm(ts), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Assistente AI dell'app: risponde alle domande comuni e, se serve, passa la richiesta a un moderatore. */
@Composable
fun BotChat(onHuman: (String) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hello = tr("Ciao! Sono l'assistente di Sonora. Come posso aiutarti?")
    var msgs by remember { mutableStateOf(listOf(false to hello)) }
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var human by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    LaunchedEffect(msgs.size, busy) { list.animateScrollToItem(msgs.size) }
    Column(modifier.imePadding().navigationBarsPadding().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text(tr("Indietro")) }
            Text(tr("Assistenza"), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(1f))
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(msgs.size) { i ->
                val (user, t) = msgs[i]
                Bubble(mine = user, who = if (user) null else "AI", text = t, ts = 0L)
            }
            if (busy) item { Text(tr("L'AI sta scrivendo…"), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Button(
            onClick = { onHuman(msgs.lastOrNull { it.first }?.second.orEmpty()) },
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            colors = if (human) androidx.compose.material3.ButtonDefaults.buttonColors()
            else androidx.compose.material3.ButtonDefaults.filledTonalButtonColors()
        ) { Text(tr("Parla con un moderatore")) }
        ChatInputBar(text, { text = it.take(500) }, tr("Scrivi un messaggio…"), enabled = !busy) {
            val q = text.trim(); text = ""
            val before = msgs
            msgs = before + (true to q)
            busy = true
            scope.launch {
                try {
                    val r = SonoraId.botAsk(context, q, before)
                    msgs = msgs + (false to r.reply)
                    if (r.human) human = true
                } catch (e: Exception) {
                    msgs = msgs + (false to (e.message ?: tr("Non riesco a rispondere ora.")))
                    human = true
                } finally { busy = false }
            }
        }
    }
}

/** Area dello staff: gruppo dei moderatori, chat con l'admin e ticket degli utenti. */
@Composable
fun StaffPage(userName: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var st by remember { mutableStateOf<SonoraId.StaffState?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableIntStateOf(0) }
    var dm by remember { mutableStateOf<String?>(null) }
    var ticket by remember { mutableStateOf<String?>(null) }
    var bump by remember { mutableIntStateOf(0) }
    LaunchedEffect(bump) { try { st = SonoraId.staffState(context) } catch (e: Exception) { err = e.message } }
    val s = st
    if (s == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (err != null) Text(err!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(20.dp)) else BouncyLoader(40.dp)
        }
        return
    }
    val admin = s.role == "admin"
    val name = userName.ifBlank { if (admin) "Admin" else "Moderatore" }
    Column(modifier.padding(horizontal = 12.dp)) {
        if (admin) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Chat dello staff attiva"), Modifier.weight(1f))
                Switch(checked = s.enabled, onCheckedChange = { on -> scope.launch { runCatching { SonoraId.staffToggle(context, on) }; bump++ } })
            }
        } else if (!s.enabled) {
            Text(tr("L'admin ha disattivato la chat dello staff: puoi solo leggere."), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            FilterChip(selected = tab == 0, onClick = { tab = 0; dm = null; ticket = null }, label = { Text(tr("Gruppo")) })
            FilterChip(selected = tab == 1, onClick = { tab = 1; dm = null; ticket = null }, label = { Text(if (admin) tr("Moderatori") else tr("Admin")) })
            FilterChip(selected = tab == 2, onClick = { tab = 2; dm = null; ticket = null }, label = { Text(tr("Ticket")) })
        }
        Box(Modifier.weight(1f).fillMaxWidth().imePadding().navigationBarsPadding()) {
            when (tab) {
                0 -> StaffChat("all", name, canSend = s.enabled || admin, notice = admin)
                1 -> if (admin) {
                    val d = dm
                    if (d == null) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (s.dms.isEmpty()) Text(tr("Nessun moderatore."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            s.dms.forEach { m ->
                                Surface(onClick = { dm = m.uid }, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(16.dp)) {
                                        Text(m.name, style = MaterialTheme.typography.titleSmall)
                                        if (m.last > 0) Text(hhmm(m.last), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    } else {
                        Column {
                            TextButton(onClick = { dm = null }) { Text(tr("Indietro")) }
                            Box(Modifier.weight(1f)) { StaffChat("dm:$d", name, canSend = true, notice = false) }
                        }
                    }
                } else StaffChat("dm:" + s.me, name, canSend = s.enabled, notice = false)
                else -> StaffTickets(ticket, { ticket = it })
            }
        }
    }
}

@Composable
private fun StaffChat(thread: String, name: String, canSend: Boolean, notice: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var msgs by remember(thread) { mutableStateOf<List<SonoraId.StaffMsg>>(emptyList()) }
    var text by remember(thread) { mutableStateOf("") }
    var asNotice by remember(thread) { mutableStateOf(false) }
    var err by remember(thread) { mutableStateOf<String?>(null) }
    var bump by remember(thread) { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    LaunchedEffect(thread, bump) {
        while (true) {
            runCatching { SonoraId.staffMsgs(context, thread) }.getOrNull()?.let { msgs = it.second }
            delay(4000)
        }
    }
    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) list.animateScrollToItem(msgs.size - 1) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(msgs.size) { i ->
                val m = msgs[i]
                val who = (if (m.kind == "notice") tr("Avviso") + " · " else "") + m.name.ifBlank { "?" } + if (m.role == "admin") " · Admin" else ""
                Bubble(mine = m.mine, who = who, text = m.text, ts = m.ts, highlight = m.kind == "notice")
            }
        }
        err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (canSend) {
            if (notice) Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = asNotice, onCheckedChange = { asNotice = it })
                Text(tr("Invia come avviso"), style = MaterialTheme.typography.bodySmall)
            }
            ChatInputBar(text, { text = it.take(800) }, tr("Scrivi un messaggio…")) {
                val t = text.trim(); text = ""; err = null
                scope.launch {
                    try { SonoraId.staffSend(context, thread, name, t, asNotice); asNotice = false; bump++ } catch (e: Exception) { err = e.message; text = t }
                }
            }
        } else Text(tr("Chat disattivata dall'admin."), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp))
    }
}

@Composable
private fun StaffTickets(open: String?, onOpen: (String?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<SonoraId.TicketRow>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload, open) { items = runCatching { SonoraId.staffTickets(context) }.getOrDefault(emptyList()) }
    if (open == null) {
        val l = items
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (l == null) BouncyLoader(40.dp)
            else if (l.isEmpty()) Text(tr("Nessun ticket aperto."), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else l.forEach { t ->
                Surface(onClick = { onOpen(t.id) }, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(t.subject, style = MaterialTheme.typography.titleSmall)
                        Text(hhmm(t.updated), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        return
    }
    var data by remember(open) { mutableStateOf<SonoraId.TicketFull?>(null) }
    var text by remember(open) { mutableStateOf("") }
    var err by remember(open) { mutableStateOf<String?>(null) }
    var bump by remember(open) { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    LaunchedEffect(open, bump) {
        while (true) {
            data = runCatching { SonoraId.staffTicket(context, open) }.getOrNull() ?: data
            delay(6000)
        }
    }
    val d = data
    LaunchedEffect(d?.messages?.size) { val n = d?.messages?.size ?: 0; if (n > 0) list.animateScrollToItem(n - 1) }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onOpen(null); reload++ }) { Text(tr("Indietro")) }
            Text(d?.subject ?: "", style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.weight(1f))
            if (d?.status == "open") TextButton(onClick = {
                scope.launch { runCatching { SonoraId.staffTicketClose(context, open) }; onOpen(null); reload++ }
            }) { Text(tr("Chiudi")) }
        }
        if (d == null) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { BouncyLoader(40.dp) }
        else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(d.messages.size) { i ->
                    val m = d.messages[i]
                    val staff = m.side != "user"
                    Bubble(mine = staff, who = if (staff) tr(if (m.side == "admin") "Admin" else "Moderatore") else tr("Utente"), text = m.text, ts = m.ts)
                }
            }
            err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (d.status == "open") ChatInputBar(text, { text = it.take(1000) }, tr("Rispondi all'utente…")) {
                val t = text.trim(); text = ""; err = null
                scope.launch { try { SonoraId.staffTicketMsg(context, open, t); bump++ } catch (e: Exception) { err = e.message; text = t } }
            }
        }
    }
}
