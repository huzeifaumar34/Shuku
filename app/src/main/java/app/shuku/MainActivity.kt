package app.shuku

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initial = intent?.data
        setContent {
            MaterialTheme { ShukuScreen(initial) }
        }
    }

    private fun list(uri: Uri): List<String> {
        val pfd = contentResolver.openFileDescriptor(uri, "r") ?: return emptyList()
        return pfd.use {
            NativeBridge.listZip("/proc/self/fd/${it.fd}")?.toList() ?: emptyList()
        }
    }

    @Composable
    private fun ShukuScreen(initial: Uri?) {
        var entries by remember { mutableStateOf(initial?.let { list(it) } ?: emptyList()) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) entries = list(uri)
        }
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("Shuku ${NativeBridge.version()}", style = MaterialTheme.typography.titleLarge)
            Button(onClick = { picker.launch(arrayOf("application/zip")) }, modifier = Modifier.padding(vertical = 12.dp)) {
                Text("Abrir ZIP")
            }
            LazyColumn {
                items(entries) { e ->
                    val p = e.split("|")
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(p[0], style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${human(p.getOrNull(1)?.toLongOrNull() ?: 0)} (comprimido: ${human(p.getOrNull(2)?.toLongOrNull() ?: 0)})",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }

    private fun human(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", b / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
    }
}
