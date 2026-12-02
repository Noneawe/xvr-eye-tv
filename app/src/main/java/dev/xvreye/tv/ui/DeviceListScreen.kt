package dev.xvreye.tv.ui

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Language
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.xvreye.tv.Device
import dev.xvreye.tv.Lang
import dev.xvreye.tv.Langs
import dev.xvreye.tv.Prefs
import dev.xvreye.tv.R
import dev.xvreye.tv.t

/** Start screen: the saved recorders as large cards, "Add recorder" last. Back leaves the app. */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalTvMaterial3Api::class)
@Composable
fun DeviceListScreen(devices: List<Device>, onOpen: (Device) -> Unit, onAdd: () -> Unit) {
    val ctx = LocalContext.current
    var langDialog by remember { mutableStateOf(false) }
    val grid = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().padding(ScreenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("XVR eye", style = MaterialTheme.typography.displaySmall)
                Text(t(R.string.devices_title), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val cur = Langs.all.firstOrNull { it.tag == Prefs.lang(ctx) }
            Button({ langDialog = true }) {
                Icon(Icons.Default.Language, null); Spacer(Modifier.width(8.dp))
                Text(if (cur != null) cur.flag + "  " + cur.name else t(R.string.language))
            }
        }
        Spacer(Modifier.height(24.dp))
        if (devices.isEmpty()) Text(t(R.string.no_devices_hint), Modifier.widthIn(max = 700.dp).padding(bottom = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        LazyVerticalGrid(GridCells.Fixed(3), Modifier.focusRequester(grid).focusRestorer(), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp),
            contentPadding = PaddingValues(8.dp)) {
            items(devices, key = { it.id }) { d -> DeviceCard(d) { onOpen(d) } }
            item(key = "add") {
                Card(onClick = onAdd, Modifier.fillMaxWidth().height(140.dp), scale = CardDefaults.scale(focusedScale = 1.06f), border = CardDefaults.border(focusedBorder = FocusRing)) {
                    Row(Modifier.fillMaxSize().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Add, null, Modifier.size(40.dp)); Spacer(Modifier.width(16.dp))
                        Text(t(R.string.add_device), style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
    }
    // initial focus: the first card (or "Add recorder" when the list is empty)
    LaunchedEffect(Unit) { runCatching { grid.requestFocus() } }
    if (langDialog) LanguageDialog(onDismiss = { langDialog = false }) { l ->
        langDialog = false
        if (l.tag != Prefs.lang(ctx)) { Prefs.setLang(ctx, l.tag); (ctx as? Activity)?.recreate() }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun DeviceCard(d: Device, onClick: () -> Unit) {
    Card(onClick, Modifier.fillMaxWidth().height(140.dp), scale = CardDefaults.scale(focusedScale = 1.06f), border = CardDefaults.border(focusedBorder = FocusRing)) {
        Row(Modifier.fillMaxSize().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Dns, null, Modifier.size(40.dp)); Spacer(Modifier.width(16.dp))
            Column {
                Text(d.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(d.host + ":" + d.port, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                if (d.channels > 0) Text(t(R.string.ch_count, d.channels), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The 15 languages with flags, plus "follow the system". Opens with focus on the language in use. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun LanguageDialog(onDismiss: () -> Unit, onPick: (Lang) -> Unit) {
    val ctx = LocalContext.current
    val options = listOf(Lang("", "🌐", t(R.string.theme_system))) + Langs.all
    val current = options.indexOfFirst { it.tag == Prefs.lang(ctx) }.coerceAtLeast(0)
    val initial = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        Surface(Modifier.widthIn(max = 900.dp), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(32.dp)) {
                Text(t(R.string.language), style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(16.dp))
                LazyVerticalGrid(GridCells.Fixed(2), Modifier.heightIn(max = 520.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(options.size) { i ->
                        val l = options[i]
                        ListItem(selected = i == current, onClick = { onPick(l) }, headlineContent = { Text(l.name.replace(" (Latinoamérica)", " (LatAm)")) }, leadingContent = { Text(l.flag) },
                            modifier = if (i == current) Modifier.focusRequester(initial) else Modifier)
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { initial.requestFocus() } }
}
