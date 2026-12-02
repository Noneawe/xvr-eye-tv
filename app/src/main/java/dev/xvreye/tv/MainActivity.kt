package dev.xvreye.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.xvreye.tv.ui.DeviceEditScreen
import dev.xvreye.tv.ui.DeviceListScreen
import dev.xvreye.tv.ui.DeviceScreen
import dev.xvreye.tv.ui.LiveScreen
import dev.xvreye.tv.ui.PlaybackScreen
import dev.xvreye.tv.ui.TvTheme

class MainActivity : ComponentActivity() {
    override fun onStart() { super.onStart(); Net.start() }
    override fun onStop() { super.onStop(); Net.stop() }
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(Langs.wrap(newBase)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Tr.app = Langs.wrap(applicationContext)
        val store = DeviceStore(this)
        Net.init(this)
        dev.xvreye.tv.net.Aspects.init(this)
        setContent {
            TvTheme {
                var devices by remember { mutableStateOf(store.all()) }
                fun update(l: List<Device>) { devices = l; store.save(l) }
                fun find(id: String?) = devices.first { it.id == id }
                val nav = rememberNavController()
                // Back from the recorder list leaves the app at once (no exit dialog); every other screen goes one step back.
                NavHost(nav, startDestination = "devices") {
                    composable("devices") {
                        DeviceListScreen(devices, onOpen = { nav.navigate("device/${it.id}") }, onAdd = { nav.navigate("edit/new") })
                    }
                    composable("edit/{id}") { e ->
                        val id = e.arguments?.getString("id")
                        DeviceEditScreen(devices.firstOrNull { it.id == id }, onBack = { nav.popBackStack() },
                            onSave = { d -> update(if (devices.any { it.id == d.id }) devices.map { if (it.id == d.id) d else it } else devices + d); nav.popBackStack() },
                            onDelete = { d -> update(devices - d); nav.popBackStack("devices", false) })
                    }
                    composable("device/{id}") { e ->
                        val d = find(e.arguments?.getString("id"))
                        DeviceScreen(d, onBack = { nav.popBackStack() },
                            onLive = { ch -> nav.navigate("live/${d.id}/$ch") },
                            onPlayback = { ch -> nav.navigate("play/${d.id}/$ch") },
                            onEdit = { nav.navigate("edit/${d.id}") },
                            onCount = { n -> if (d.channels != n) update(devices.map { if (it.id == d.id) it.copy(channels = n) else it }) })
                    }
                    composable("live/{id}/{ch}") { e ->
                        val d = find(e.arguments?.getString("id")); val ch = e.arguments?.getString("ch")!!.toInt()
                        LiveScreen(d, ch, onBack = { nav.popBackStack() }, onRecordings = { c -> nav.navigate("play/${d.id}/$c") { popUpTo("device/${d.id}") } })
                    }
                    composable("play/{id}/{ch}") { e ->
                        PlaybackScreen(find(e.arguments?.getString("id")), e.arguments?.getString("ch")!!.toInt(), onBack = { nav.popBackStack() })
                    }
                }
            }
        }
    }
}
