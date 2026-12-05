package app.shuku

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initial = intent?.data
        setContent {
            MaterialTheme { ShukuScreen(initial) }
        }
    }

    private fun list(uri: Uri): List<ZEntry> {
        val pfd = contentResolver.openFileDescriptor(uri, "r") ?: return emptyList()
        return pfd.use {
            NativeBridge.listZip("/proc/self/fd/${it.fd}")?.mapNotNull { b -> ZEntry.parse(b) } ?: emptyList()
        }
    }

    @Composable
    private fun ShukuScreen(initial: Uri?) {
        var zipUri by remember { mutableStateOf(initial) }
        var entries by remember { mutableStateOf(initial?.let { list(it) } ?: emptyList()) }
        var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        var status by remember { mutableStateOf("") }

        val openZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                zipUri = uri
                entries = list(uri)
                status = if (entries.isEmpty()) "ZIP inválido ou não suportado (ZIP64 em breve)" else ""
            }
        }
        val pickDest = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { dest ->
            val src = zipUri
            if (dest != null && src != null) {
                val snapshot = entries
                progress = 0 to snapshot.size
                status = ""
                thread(name = "shuku-extract") {
                    val r = Extractor(this@MainActivity).extract(src, snapshot, dest) { d, t -> progress = d to t }
                    progress = null
                    status = if (r.failed.isEmpty()) "Extraído: ${r.extracted} itens"
                    else "Extraído: ${r.extracted}, falhas: ${r.failed.size}\n" + r.failed.take(5).joinToString("\n")
                }
            }
        }

        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("Shuku ${NativeBridge.version()}", style = MaterialTheme.typography.titleLarge)
            Row(Modifier.padding(vertical = 12.dp)) {
                Button(onClick = { openZip.launch(arrayOf("application/zip")) }) { Text("Abrir ZIP") }
                Button(
                    onClick = { pickDest.launch(null) },
                    enabled = entries.isNotEmpty() && progress == null,
                    modifier = Modifier.padding(start = 8.dp),
                ) { Text("Extrair tudo") }
            }
            progress?.let { (d, t) ->
                LinearProgressIndicator(progress = { if (t == 0) 0f else d / t.toFloat() }, modifier = Modifier.fillMaxWidth())
                Text("$d / $t", style = MaterialTheme.typography.bodySmall)
            }
            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
            LazyColumn {
                items(entries) { e ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(e.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${humanSize(e.usize)} (comprimido: ${humanSize(e.csize)})" + if (e.encrypted) " · protegido" else "",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
