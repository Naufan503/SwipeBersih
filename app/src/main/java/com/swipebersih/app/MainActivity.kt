package com.swipebersih.app

import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.Coil
import coil.ImageLoader
import coil.decode.VideoFrameDecoder

class MainActivity : ComponentActivity() {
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
        startLog("onCreate")
        // Mulai membaca file pengaturan (daftar keep/erase/favorit bisa besar) di thread lain selagi UI disiapkan
        getSharedPreferences("marks", MODE_PRIVATE)
        getSharedPreferences("preview_rot", MODE_PRIVATE)
        Coil.setImageLoader(
            ImageLoader.Builder(applicationContext)
                .components { add(VideoFrameDecoder.Factory()) }
                .build()
        )
        // Dibuka app lain untuk memilih foto / video (GET_CONTENT, OPEN_DOCUMENT, PICK)?
        val spec = parsePick(intent)
        val pick = spec?.let {
            PickMode(
                limit = it.limit, patterns = it.patterns,
                onCancel = { setResult(RESULT_CANCELED); finish() },
                onDone = { list ->
                    if (list.isEmpty()) setResult(RESULT_CANCELED) else setResult(RESULT_OK, buildPickResult(list))
                    finish()
                }
            )
        }
        // Dibuka app lain lewat "Buka dengan" (ACTION_VIEW): tampilkan media itu saja, dengan tombol Download
        val external = if (spec == null) parseExternalView(this, intent) else null
        if (external != null) {
            setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Surface(Modifier.fillMaxSize()) { ExternalViewer(external) { finish() } }
                }
            }
            return
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CompositionLocalProvider(LocalPick provides pick) {
                    Surface(Modifier.fillMaxSize()) { Root() }
                }
            }
        }
    }
}

@Composable
private fun Root() {
    val context = LocalContext.current
    val permissions = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    fun allowed() = permissions.any {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }
    var granted by remember { mutableStateOf(allowed()) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted = allowed() }

    LaunchedEffect(Unit) { if (!granted) launcher.launch(permissions) }

    if (granted) {
        App()
    } else {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Izinkan akses foto dan video. Jika dialog tidak muncul, aktifkan lewat Pengaturan > Aplikasi.")
            Button(onClick = { launcher.launch(permissions) }) { Text("Beri izin") }
        }
    }
}
