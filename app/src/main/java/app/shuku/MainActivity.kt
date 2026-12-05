package app.shuku

import android.content.Intent
import android.os.Bundle
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

sealed interface Dlg {
    object None : Dlg
    object NewFolder : Dlg
    object ThemeDlg : Dlg
    data class Rename(val file: File) : Dlg
    data class Delete(val files: List<File>) : Dlg
    data class Compress(val files: List<File>) : Dlg
    data class ZipMenu(val file: File) : Dlg
}

class MainActivity : ComponentActivity() {
    private var granted by mutableStateOf(false)
    private var themeCfg by mutableStateOf(ThemeConfig())

    private fun setTheme(c: ThemeConfig) {
        themeCfg = c
        ThemeStore.save(this, c)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        granted = Storage.hasAccess(this)
        themeCfg = ThemeStore.load(this)
        setContent {
            MaterialTheme(colorScheme = ThemeStore.scheme(themeCfg, isSystemInDarkTheme())) {
                Surface(Modifier.fillMaxSize()) {
                    if (granted) Manager() else PermissionScreen()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        granted = Storage.hasAccess(this)
    }

    @Composable
    private fun PermissionScreen() {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Shuku", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Para gerir os teus ficheiros e arquivos, o Shuku precisa de acesso ao armazenamento.",
                modifier = Modifier.padding(vertical = 16.dp),
            )
            Button(onClick = { Storage.request(this@MainActivity) }) { Text("Conceder acesso") }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun openFile(f: File) {
        val ext = f.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            toast("Nenhuma app para abrir este ficheiro")
        }
    }

    private fun extractTo(zip: File, dest: File, only: Set<String>? = null, onProgress: (Int, Int) -> Unit): String {
        val all = ArchiveOps.list(zip) ?: return "Arquivo inválido ou não suportado"
        // A selected folder ("name/") brings all of its contents.
        val entries = if (only == null) all
        else all.filter { e -> only.any { s -> e.name == s || (s.endsWith("/") && e.name.startsWith(s)) } }
        val r = ArchiveOps.extract(zip, dest, entries, onProgress)
        return if (r.failed.isEmpty()) "Extraído: ${r.extracted} itens"
        else "Extraído: ${r.extracted}, falhas: ${r.failed.size}\n" + r.failed.take(5).joinToString("\n")
    }

    @Composable
    private fun Bar(content: @Composable RowScope.() -> Unit) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, content = content)
    }

    @Composable
    private fun TextDialog(title: String, initial: String, onOk: (String) -> Unit, onCancel: () -> Unit) {
        var text by remember { mutableStateOf(initial) }
        AlertDialog(
            onDismissRequest = onCancel,
            title = { Text(title) },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { onOk(text.trim()) }) { Text("OK") } },
            dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
        )
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun Manager() {
        var refresh by remember { mutableIntStateOf(0) }
        val roots = remember(refresh) { Storage.roots(this) }
        var dir by remember { mutableStateOf(roots[0].second) }
        var showHidden by remember { mutableStateOf(false) }
        var selected by remember { mutableStateOf(setOf<File>()) }
        var clip by remember { mutableStateOf<Pair<List<File>, Boolean>?>(null) }
        var dlg by remember { mutableStateOf<Dlg>(Dlg.None) }
        var archive by remember { mutableStateOf<Pair<File, List<ZEntry>>?>(null) }
        var busy by remember { mutableStateOf<String?>(null) }
        var prog by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        var job by remember { mutableStateOf<Job?>(null) }
        var archiveSel by remember(archive) { mutableStateOf(setOf<String>()) }
        var status by remember { mutableStateOf("") }
        val fmt = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }

        val listing by produceState(emptyList<FItem>(), dir, showHidden, refresh) {
            value = withContext(Dispatchers.IO) { Storage.listDir(dir, showHidden) }
        }
        val root = roots.map { it.second }.firstOrNull { dir.path.startsWith(it.path) } ?: roots[0].second
        val space = remember(dir, refresh) { Storage.space(dir) }

        fun runBg(label: String, j: Job? = null, work: () -> String) {
            busy = label
            status = ""
            job = j
            thread {
                val msg = try { work() } catch (t: Throwable) { "Erro: ${t.javaClass.simpleName}" }
                busy = null
                prog = null
                job = null
                status = msg
                refresh++
            }
        }

        // Polls the running job's byte progress for the progress bar.
        LaunchedEffect(job) {
            val j = job
            while (j != null) {
                prog = j.progressKb()
                delay(200)
            }
        }

        BackHandler(enabled = archive != null || selected.isNotEmpty() || dir != root) {
            when {
                archive != null -> archive = null
                selected.isNotEmpty() -> selected = emptySet()
                else -> dir.parentFile?.let { dir = it }
            }
        }

        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            val arc = archive
            if (arc != null) {
                // ---- Archive contents ----
                Text(arc.first.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
                Text("${arc.second.size} itens", style = MaterialTheme.typography.bodySmall)
                Bar {
                    Button(onClick = {
                        val zip = arc.first
                        runBg("A extrair…") { extractTo(zip, zip.parentFile ?: dir) { d, t -> prog = d to t } }
                    }, enabled = busy == null) { Text("Extrair aqui") }
                    TextButton(onClick = {
                        val zip = arc.first
                        val parent = zip.parentFile ?: dir
                        runBg("A extrair…") {
                            extractTo(zip, FileOps.uniqueTarget(parent, zip.nameWithoutExtension)) { d, t -> prog = d to t }
                        }
                    }, enabled = busy == null) { Text("Extrair para pasta") }
                    if (archiveSel.isNotEmpty()) Button(onClick = {
                        val zip = arc.first
                        val sel = archiveSel
                        runBg("A extrair…") { extractTo(zip, zip.parentFile ?: dir, sel) { d, t -> prog = d to t } }
                    }, enabled = busy == null) { Text("Extrair ${archiveSel.size} sel.") }
                    TextButton(onClick = { archive = null }) { Text("Fechar") }
                }
            } else {
                // ---- File browser ----
                Text(dir.path, fontSize = 13.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
                Text("Livre ${humanSize(space.first)} de ${humanSize(space.second)}", style = MaterialTheme.typography.bodySmall)
                Bar {
                    roots.forEach { r -> TextButton(onClick = { dir = r.second; selected = emptySet() }) { Text(r.first) } }
                    TextButton(onClick = { refresh++ }) { Text("Atualizar") }
                    TextButton(onClick = { dlg = Dlg.ThemeDlg }) { Text("Tema") }
                    TextButton(onClick = { dir.parentFile?.let { dir = it } }, enabled = dir != root) { Text("Subir") }
                    TextButton(onClick = { dlg = Dlg.NewFolder }) { Text("Nova pasta") }
                    TextButton(onClick = { showHidden = !showHidden }) { Text(if (showHidden) "Ocultar ocultos" else "Mostrar ocultos") }
                    TextButton(onClick = { selected = listing.map { it.file }.toSet() }) { Text("Selecionar tudo") }
                }
                if (selected.isNotEmpty()) {
                    Bar {
                        Text("${selected.size} sel.", modifier = Modifier.padding(end = 8.dp))
                        TextButton(onClick = { clip = selected.toList() to false; selected = emptySet() }) { Text("Copiar") }
                        TextButton(onClick = { clip = selected.toList() to true; selected = emptySet() }) { Text("Mover") }
                        if (selected.size == 1) TextButton(onClick = { dlg = Dlg.Rename(selected.first()) }) { Text("Renomear") }
                        TextButton(onClick = { dlg = Dlg.Compress(selected.toList()) }) { Text("Comprimir") }
                        TextButton(onClick = { dlg = Dlg.Delete(selected.toList()) }) { Text("Apagar") }
                        TextButton(onClick = { selected = emptySet() }) { Text("Cancelar") }
                    }
                }
                val c = clip
                if (c != null) {
                    Bar {
                        Text("${c.first.size} itens (${if (c.second) "mover" else "copiar"})", modifier = Modifier.padding(end = 8.dp))
                        Button(onClick = {
                            val target = dir
                            val j = Job()
                            runBg(if (c.second) "A mover…" else "A copiar…", j) {
                                j.total = c.first.sumOf { FileOps.sizeOf(it) }
                                var fail = 0
                                c.first.forEach { f ->
                                    val ok = if (c.second) FileOps.move(f, target, j) else FileOps.copy(f, target, j)
                                    if (!ok) fail++
                                }
                                clip = null
                                if (j.cancelled) "Cancelado" else if (fail == 0) "Concluído" else "$fail falhas"
                            }
                        }, enabled = busy == null) { Text("Colar aqui") }
                        TextButton(onClick = { clip = null }) { Text("Cancelar") }
                    }
                }
            }

            busy?.let { label ->
                val j = job
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    if (j != null) TextButton(onClick = { j.cancelled = true }) { Text("Cancelar") }
                }
                val p = prog
                if (p != null && p.second > 0) LinearProgressIndicator(progress = { (p.first / p.second.toFloat()).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 6.dp))

            if (arc != null) {
                LazyColumn(Modifier.weight(1f)) {
                    items(arc.second) { e ->
                        val on = e.name in archiveSel
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                                .clickable { archiveSel = if (on) archiveSel - e.name else archiveSel + e.name }
                                .padding(vertical = 6.dp, horizontal = 4.dp)
                        ) {
                            Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (e.isDir) "pasta" else (if (e.method == 100) humanSize(e.usize) else "${humanSize(e.usize)} (comprimido: ${humanSize(e.csize)})") + (if (e.encrypted) " · protegido" else ""),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.weight(1f)) {
                    items(listing, key = { it.file.path }) { it ->
                        val isSel = it.file in selected
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(if (isSel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                                .combinedClickable(
                                    onClick = {
                                        when {
                                            selected.isNotEmpty() -> selected = if (isSel) selected - it.file else selected + it.file
                                            it.isDir -> dir = it.file
                                            ArchiveOps.isArchive(it.file) -> dlg = Dlg.ZipMenu(it.file)
                                            else -> openFile(it.file)
                                        }
                                    },
                                    onLongClick = { selected = if (isSel) selected - it.file else selected + it.file },
                                )
                                .padding(horizontal = 4.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (it.isDir) "📁" else if (ArchiveOps.isArchive(it.file)) "🗜️" else "📄", fontSize = 24.sp, modifier = Modifier.padding(end = 12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(it.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    (if (it.isDir) "" else humanSize(it.size) + " · ") + fmt.format(Date(it.mtime)),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }

        // ---- Dialogs ----
        when (val d = dlg) {
            Dlg.None -> {}
            Dlg.ThemeDlg -> AlertDialog(
                onDismissRequest = { dlg = Dlg.None },
                title = { Text("Tema") },
                text = {
                    Column {
                        Text("Modo", style = MaterialTheme.typography.labelLarge)
                        Bar {
                            listOf("Sistema", "Claro", "Escuro", "Preto").forEachIndexed { i, label ->
                                if (themeCfg.mode == i) Button(onClick = {}) { Text(label) }
                                else TextButton(onClick = { setTheme(themeCfg.copy(mode = i)) }) { Text(label) }
                            }
                        }
                        Text("Cor de destaque", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemeStore.accents.forEach { (_, c) ->
                                Box(
                                    Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(Color(c))
                                        .then(if (themeCfg.accent == c) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                                        .clickable { setTheme(themeCfg.copy(accent = c)) }
                                )
                            }
                        }
                        var hex by remember { mutableStateOf("") }
                        OutlinedTextField(
                            value = hex,
                            onValueChange = { v ->
                                hex = v
                                val h = v.removePrefix("#")
                                if (h.length == 6) h.toLongOrNull(16)?.let { setTheme(themeCfg.copy(accent = 0xFF000000L or it)) }
                            },
                            label = { Text("Cor própria (#RRGGBB)") },
                            singleLine = true,
                        )
                    }
                },
                confirmButton = { TextButton(onClick = { dlg = Dlg.None }) { Text("Fechar") } },
            )
            Dlg.NewFolder -> TextDialog("Nova pasta", "", onOk = { name ->
                dlg = Dlg.None
                if (name.isEmpty() || name.contains('/')) toast("Nome inválido")
                else if (!File(dir, name).mkdir()) toast("Não foi possível criar a pasta")
                refresh++
            }, onCancel = { dlg = Dlg.None })
            is Dlg.Rename -> TextDialog("Renomear", d.file.name, onOk = { name ->
                dlg = Dlg.None
                val target = File(d.file.parentFile, name)
                if (name.isEmpty() || name.contains('/') || target.exists()) toast("Nome inválido ou já existe")
                else if (!d.file.renameTo(target)) toast("Não foi possível renomear")
                selected = emptySet()
                refresh++
            }, onCancel = { dlg = Dlg.None })
            is Dlg.Compress -> TextDialog(
                "Comprimir em ZIP",
                if (d.files.size == 1) d.files[0].nameWithoutExtension + ".zip" else "Arquivo.zip",
                onOk = { name ->
                    dlg = Dlg.None
                    val clean = if (name.endsWith(".zip", ignoreCase = true)) name else "$name.zip"
                    if (name.isEmpty() || name.contains('/')) {
                        toast("Nome inválido")
                    } else {
                        val target = dir
                        val files = d.files
                        selected = emptySet()
                        val j = Job()
                        runBg("A comprimir…", j) {
                            j.total = files.sumOf { FileOps.sizeOf(it) }
                            val dest = FileOps.uniqueTarget(target, clean)
                            val ok = ArchiveOps.createZip(files, dest, j)
                            if (j.cancelled) "Cancelado"
                            else if (ok) "Criado: ${dest.name} (${humanSize(dest.length())})"
                            else "Falha ao comprimir"
                        }
                    }
                },
                onCancel = { dlg = Dlg.None },
            )
            is Dlg.Delete -> AlertDialog(
                onDismissRequest = { dlg = Dlg.None },
                title = { Text("Apagar ${d.files.size} item(ns)?") },
                text = { Text("Esta ação não pode ser desfeita.") },
                confirmButton = {
                    TextButton(onClick = {
                        dlg = Dlg.None
                        selected = emptySet()
                        runBg("A apagar…") {
                            val fail = d.files.count { !FileOps.deleteRecursive(it) }
                            if (fail == 0) "Apagado" else "$fail falhas"
                        }
                    }) { Text("Apagar") }
                },
                dismissButton = { TextButton(onClick = { dlg = Dlg.None }) { Text("Cancelar") } },
            )
            is Dlg.ZipMenu -> AlertDialog(
                onDismissRequest = { dlg = Dlg.None },
                title = { Text(d.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                text = {
                    Column {
                        TextButton(onClick = {
                            dlg = Dlg.None
                            runBg("A ler…") {
                                val e = ArchiveOps.list(d.file)
                                if (e == null) "Arquivo inválido ou não suportado" else { archive = d.file to e; "" }
                            }
                        }) { Text("Ver conteúdo") }
                        TextButton(onClick = {
                            dlg = Dlg.None
                            runBg("A extrair…") { extractTo(d.file, d.file.parentFile ?: dir) { a, b -> prog = a to b } }
                        }) { Text("Extrair aqui") }
                        TextButton(onClick = {
                            dlg = Dlg.None
                            val parent = d.file.parentFile ?: dir
                            runBg("A extrair…") {
                                extractTo(d.file, FileOps.uniqueTarget(parent, d.file.nameWithoutExtension)) { a, b -> prog = a to b }
                            }
                        }) { Text("Extrair para pasta") }
                        TextButton(onClick = { dlg = Dlg.None; openFile(d.file) }) { Text("Abrir com…") }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { dlg = Dlg.None }) { Text("Cancelar") } },
            )
        }
    }
}
