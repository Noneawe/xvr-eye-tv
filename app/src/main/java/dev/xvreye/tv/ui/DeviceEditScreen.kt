package dev.xvreye.tv.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.xvreye.tv.Address
import dev.xvreye.tv.Device
import dev.xvreye.tv.R
import dev.xvreye.tv.t
import androidx.compose.material3.OutlinedTextField

/**
 * Add or edit a recorder. A TV has no touch typing: every field is a focusable surface; OK opens the on-screen keyboard, Next moves down,
 * Back closes the keyboard without leaving the screen (the key is consumed only while a field is being edited).
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun DeviceEditScreen(existing: Device?, onBack: () -> Unit, onSave: (Device) -> Unit, onDelete: (Device) -> Unit) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var host by remember { mutableStateOf(existing?.host ?: "") }
    var port by remember { mutableStateOf((existing?.port ?: 34567).toString()) }
    var user by remember { mutableStateOf(existing?.user ?: "admin") }
    var pass by remember { mutableStateOf(existing?.password ?: "") }
    val focus = LocalFocusManager.current
    val first = remember { FocusRequester() }
    val valid = name.isNotBlank() && host.isNotBlank() && port.toIntOrNull() in 1..65535 && user.isNotBlank()
    Column(Modifier.fillMaxSize().padding(ScreenPadding).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(t(if (existing == null) R.string.new_device else R.string.edit_device), style = MaterialTheme.typography.headlineMedium)
        Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Field(t(R.string.name), name, { name = it }, outer = first, imeAction = ImeAction.Next)
            Field(t(R.string.host_label), host, { host = it.trim() }, imeAction = ImeAction.Next, keyboardType = KeyboardType.Uri)
            Field(t(R.string.port), port, { port = it.filter(Char::isDigit).take(5) }, imeAction = ImeAction.Next, keyboardType = KeyboardType.Number)
            Field(t(R.string.user), user, { user = it.trim() }, imeAction = ImeAction.Next)
            Field(t(R.string.password), pass, { pass = it }, imeAction = ImeAction.Done, password = true, onDone = { focus.moveFocus(FocusDirection.Down) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(onClick = {
                val first0 = existing?.addresses?.firstOrNull()
                val addr = (first0 ?: Address("Address", host)).copy(host = host, port = port.toInt())
                onSave((existing ?: Device(name = name, addresses = listOf(addr))).copy(name = name, addresses = listOf(addr) + (existing?.addresses?.drop(1) ?: emptyList()), user = user, password = pass))
            }, enabled = valid) { Text(t(R.string.save)) }
            OutlinedButton(onBack) { Text(t(R.string.cancel)) }
            if (existing != null) OutlinedButton({ onDelete(existing) }) { Text(t(R.string.delete)) }
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, outer: FocusRequester = remember { FocusRequester() }, imeAction: ImeAction, keyboardType: KeyboardType = KeyboardType.Text,
                  password: Boolean = false, onDone: () -> Unit = {}) {
    val inner = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    // The surface is what the D-pad focuses (white ring); OK hands focus to the text field, which opens the keyboard.
    Surface(onClick = { inner.requestFocus() }, Modifier.focusRequester(outer),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFF1B2028), focusedContainerColor = Color(0xFF1B2028), contentColor = Color.White, focusedContentColor = Color.White),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(3.dp, Color.White))),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f)) {
        // tv-material has no text field: the Material 3 one needs its own dark scheme, or the typed text is dark on dark
        androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(primary = Accent, surface = Color(0xFF1B2028), onSurface = Color.White)) {
        OutlinedTextField(value, onChange, Modifier.fillMaxWidth().focusRequester(inner)
            .onPreviewKeyEvent { e ->
                // Back or Escape ends editing and returns to the form (focus the surface again) instead of leaving the screen
                if ((e.key == Key.Back || e.key == Key.Escape) && e.type == KeyEventType.KeyUp) { outer.requestFocus(); true } else false
            }, label = { Text(label) }, singleLine = true,
            visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = KeyboardOptions(imeAction = imeAction, keyboardType = keyboardType),
            keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }, onDone = { onDone() }))
        }
    }
}
