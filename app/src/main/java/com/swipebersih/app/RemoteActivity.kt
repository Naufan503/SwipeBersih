package com.swipebersih.app

import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil.Coil
import coil.ImageLoader
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ikon launcher "Pilah Viewer": sambungkan ke laptop, lalu pakai tampilan Pilah untuk file di sana. */
class RemoteActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // jendela selalu penuh sampai belakang status bar: sembunyi / tampil bar tidak mengubah ukuran layar app
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        Coil.setImageLoader(
            ImageLoader.Builder(applicationContext).components { add(VideoFrameDecoder.Factory()) }.build()
        )
        val prefs = getSharedPreferences("remote", MODE_PRIVATE)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF80CBC4))) {
                Surface(Modifier.fillMaxSize()) {
                    var connected by remember { mutableStateOf(Remote.active) }
                    var address by remember { mutableStateOf(prefs.getString("address", "") ?: "") }
                    var pin by remember { mutableStateOf(prefs.getString("pin", "") ?: "") }
                    var busy by remember { mutableStateOf(false) }
                    var error by remember { mutableStateOf<String?>(null) }
                    val scope = rememberCoroutineScope()
                    fun connect() {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { Remote.connect(applicationContext, address, pin) }
                                prefs.edit().putString("address", address).putString("pin", pin).apply()
                                connected = true
                            } catch (e: Exception) {
                                error = Remote.explain(e)
                            }
                            busy = false
                        }
                    }
                    // sudah pernah terhubung: kalau server menyala, langsung tampil
                    LaunchedEffect(Unit) { if (!connected && address.isNotEmpty() && pin.isNotEmpty()) connect() }

                    if (connected) {
                        App(header = {
                            var info by remember { mutableStateOf<String?>(null) }
                            LaunchedEffect(Unit) {
                                while (true) {
                                    info = withContext(Dispatchers.IO) {
                                        try {
                                            val (done, total) = Remote.status()
                                            if (done < total) "Laptop menyiapkan thumbnail $done/$total" else Remote.problem
                                        } catch (e: Exception) {
                                            Remote.explain(e)
                                        }
                                    }
                                    delay(2000)
                                }
                            }
                            info?.let {
                                Text(it, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                            }
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Computer, null, tint = MaterialTheme.colorScheme.primary)
                                Text(
                                    "Laptop • ${Remote.serverName}", Modifier.weight(1f).padding(start = 8.dp),
                                    color = MaterialTheme.colorScheme.primary, maxLines = 1
                                )
                                TextButton(onClick = { Remote.disconnect(); connected = false }) { Text("Putuskan") }
                            }
                        })
                    } else {
                        Column(
                            Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(Icons.Default.Computer, null, Modifier.size(72.dp), MaterialTheme.colorScheme.primary)
                            Text("Pilah Viewer", style = MaterialTheme.typography.headlineMedium)
                            Text("Isi alamat dan PIN yang tampil di laptop", Modifier.padding(vertical = 8.dp))
                            OutlinedTextField(
                                address, { address = it }, label = { Text("Alamat, mis. 192.168.1.5") },
                                singleLine = true, enabled = !busy,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                            )
                            OutlinedTextField(
                                pin, { pin = it }, label = { Text("PIN") }, singleLine = true, enabled = !busy,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                            )
                            Spacer(Modifier.height(16.dp))
                            if (busy) CircularProgressIndicator()
                            else Button(onClick = { connect() }, enabled = address.isNotBlank() && pin.isNotBlank()) {
                                Text("Hubungkan")
                            }
                            error?.let { Text(it, Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
}
