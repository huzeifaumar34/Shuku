package app.shuku

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

sealed interface Dlg {
    object None : Dlg
    object NewFolder : Dlg
    object NewFile : Dlg
    object ThemeDlg : Dlg
    object About : Dlg
    data class Rename(val file: File) : Dlg
    data class Delete(val files: List<File>) : Dlg
    data class Compress(val files: List<File>) : Dlg
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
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
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            toast("Nenhuma app para abrir este ficheiro")
        }
    }

    private fun extractTo(arc: File, dest: File, only: Set<String>? = null, onProgress: (Int, Int) -> Unit): String {
        val all = ArchiveOps.list(arc) ?: return "${arc.name}: arquivo inválido ou não suportado"
        // A selected folder ("name/") brings all of its contents.
        val entries = if (only == null) all
        else all.filter { e -> only.any { s -> e.name == s || (s.endsWith("/") && e.name.startsWith(s)) } }
        val r = ArchiveOps.extract(arc, dest, entries, onProgress)
        return if (r.failed.isEmpty()) "${arc.name}: extraído (${r.extracted} itens)"
        else "${arc.name}: ${r.extracted} extraídos, ${r.failed.size} falhas\n" + r.failed.take(5).joinToString("\n")
    }

    private fun testArchive(arc: File, onProgress: (Int, Int) -> Unit): String {
        val entries = ArchiveOps.list(arc) ?: return "${arc.name}: arquivo inválido ou não suportado"
        val r = ArchiveOps.test(arc, entries, onProgress)
        return if (r.failed.isEmpty()) "${arc.name}: sem erros (${r.extracted} itens)"
        else "${arc.name}: ${r.failed.size} erro(s)\n" + r.failed.take(5).joinToString("\n")
    }

    private fun iconFor(item: FItem): String {
        if (item.isDir) return "📁"
        return when (item.file.extension.lowercase()) {
            "zip", "7z", "rar", "tar", "gz", "xz", "bz2", "zst", "jar", "cbz" -> "🗜️"
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic" -> "🖼️"
            "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav" -> "🎵"
            "mp4", "mkv", "avi", "mov", "webm", "3gp" -> "🎬"
            "apk", "xapk" -> "📦"
            "pdf" -> "📕"
            "txt", "md", "log", "json", "xml", "csv", "html", "js", "kt", "java", "c", "cpp", "py", "sh" -> "📝"
            else -> "📄"
        }
    }

    private fun count(n: Int) = "$n ${if (n == 1) "item" else "itens"}"

    /** Folders always first; then by [sort] (0 name, 1 size, 2 date, 3 type). */
    private fun sortItems(list: List<FItem>, sort: Int, desc: Boolean): List<FItem> {
        val by: Comparator<FItem> = when (sort) {
            1 -> compareBy<FItem> { it.size }
            2 -> compareBy<FItem> { it.mtime }
            3 -> compareBy<FItem, String>(String.CASE_INSENSITIVE_ORDER) { it.file.extension }
            else -> compareBy<FItem, String>(String.CASE_INSENSITIVE_ORDER) { it.file.name }
        }
        val dirFirst: Comparator<FItem> = compareByDescending<FItem> { it.isDir }
        return list.sortedWith(dirFirst.then(if (desc) by.reversed() else by))
    }

    // ---------- small UI helpers ----------

    @Composable
    private fun Bar(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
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

    @Composable
    private fun SheetOption(icon: String, label: String, onClick: () -> Unit) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(icon, fontSize = 22.sp, modifier = Modifier.padding(end = 16.dp))
            Text(label, style = MaterialTheme.typography.bodyLarge)
        }
    }

    @Composable
    private fun MenuItem(text: String, enabled: Boolean = true, onClick: () -> Unit) {
        DropdownMenuItem(text = { Text(text) }, enabled = enabled, onClick = onClick)
    }

    @Composable
    private fun FileRow(item: FItem, selected: Boolean, compact: Boolean, fmt: SimpleDateFormat, onClick: () -> Unit, onLong: () -> Unit) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .combinedClickable(onClick = onClick, onLongClick = onLong)
                .padding(horizontal = 12.dp, vertical = if (compact) 6.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(iconFor(item), fontSize = if (compact) 22.sp else 32.sp, modifier = Modifier.padding(end = 12.dp))
            Column(Modifier.weight(1f)) {
                Text(item.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!compact) {
                    Text(if (item.isDir) count(item.count) else humanSize(item.size), style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(
                if (compact && !item.isDir) humanSize(item.size) else fmt.format(Date(item.mtime)),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }

    @Composable
    private fun FileCell(item: FItem, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .combinedClickable(onClick = onClick, onLongClick = onLong)
                .padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(iconFor(item), fontSize = 40.sp)
            Text(item.file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, textAlign = TextAlign.Center)
        }
    }

    // ---------- main screen ----------

    @Composable
    private fun Manager() {
        val prefs = remember { getSharedPreferences("shuku_ui", Context.MODE_PRIVATE) }
        var refresh by remember { mutableIntStateOf(0) }
        val roots = remember(refresh) { Storage.roots(this) }
        var dir by remember { mutableStateOf(roots[0].second) }
        var viewMode by remember { mutableIntStateOf(prefs.getInt("view", 0)) }   // 0 detalhado, 1 compacto, 2 grade
        var sortBy by remember { mutableIntStateOf(prefs.getInt("sort", 0)) }
        var desc by remember { mutableStateOf(prefs.getBoolean("desc", false)) }
        var showHidden by remember { mutableStateOf(prefs.getBoolean("hidden", false)) }
        var query by remember { mutableStateOf<String?>(null) }
        var selected by remember { mutableStateOf(setOf<File>()) }
        var clip by remember { mutableStateOf<Pair<List<File>, Boolean>?>(null) }
        var dlg by remember { mutableStateOf<Dlg>(Dlg.None) }
        var sheetFile by remember { mutableStateOf<File?>(null) }
        var archive by remember { mutableStateOf<Pair<File, List<ZEntry>>?>(null) }
        var archiveSel by remember(archive) { mutableStateOf(setOf<String>()) }
        var busy by remember { mutableStateOf<String?>(null) }
        var prog by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        var job by remember { mutableStateOf<Job?>(null) }
        var status by remember { mutableStateOf("") }
        var menuMain by remember { mutableStateOf(false) }
        var menuView by remember { mutableStateOf(false) }
        var menuSel by remember { mutableStateOf(false) }
        var menuArc by remember { mutableStateOf(false) }
        var menuPlus by remember { mutableStateOf(false) }
        val fmt = remember { SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()) }

        fun savePrefs() {
            prefs.edit().putInt("view", viewMode).putInt("sort", sortBy).putBoolean("desc", desc)
                .putBoolean("hidden", showHidden).apply()
        }

        val listing by produceState(emptyList<FItem>(), dir, showHidden, refresh) {
            value = withContext(Dispatchers.IO) { Storage.listDir(dir, showHidden) }
        }
        val shown = remember(listing, query, sortBy, desc) {
            val q = query?.trim().orEmpty()
            sortItems(listing.filter { q.isEmpty() || it.file.name.contains(q, ignoreCase = true) }, sortBy, desc)
        }
        val root = roots.map { it.second }.firstOrNull { dir.path.startsWith(it.path) } ?: roots[0].second
        val rootLabel = roots.firstOrNull { it.second == root }?.first ?: ""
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

        fun extractArchives(files: List<File>, inPlace: Boolean) {
            runBg("A extrair…") {
                files.joinToString("\n") { f ->
                    val parent = f.parentFile ?: dir
                    val dest = if (inPlace) parent else FileOps.uniqueTarget(parent, f.nameWithoutExtension)
                    extractTo(f, dest) { d, t -> prog = d to t }
                }
            }
        }

        fun testArchives(files: List<File>) {
            runBg("A testar…") { files.joinToString("\n") { f -> testArchive(f) { d, t -> prog = d to t } } }
        }

        fun paste() {
            val c = clip ?: return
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
        }

        fun openArchiveView(f: File) {
            runBg("A ler…") {
                val e = ArchiveOps.list(f)
                if (e == null) "${f.name}: arquivo inválido ou não suportado" else { archive = f to e; "" }
            }
        }

        fun goUp() { dir.parentFile?.let { dir = it } }

        BackHandler(enabled = archive != null || selected.isNotEmpty() || query != null || dir != root) {
            when {
                archive != null -> archive = null
                selected.isNotEmpty() -> selected = emptySet()
                query != null -> query = null
                else -> goUp()
            }
        }

        val bar = MaterialTheme.colorScheme.primaryContainer
        val onBar = MaterialTheme.colorScheme.onPrimaryContainer

        @Composable
        fun BarBtn(label: String, onClick: () -> Unit) {
            TextButton(
                onClick = onClick,
                contentPadding = PaddingValues(horizontal = 6.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = onBar),
            ) { Text(label, fontSize = 20.sp) }
        }

        val onItemClick: (FItem) -> Unit = { it ->
            when {
                selected.isNotEmpty() -> selected = if (it.file in selected) selected - it.file else selected + it.file
                it.isDir -> { dir = it.file; query = null }
                ArchiveOps.isArchive(it.file) -> sheetFile = it.file
                else -> openFile(it.file)
            }
        }
        val onItemLong: (FItem) -> Unit = { it -> selected = if (it.file in selected) selected - it.file else selected + it.file }

        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                val arc = archive

                // ---------- top bar ----------
                Surface(color = bar, contentColor = onBar) {
                    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        when {
                            arc != null -> {
                                BarBtn("←") { archive = null }
                                Column(Modifier.weight(1f)) {
                                    Text(arc.first.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                                    Text(count(arc.second.size), style = MaterialTheme.typography.bodySmall)
                                }
                                Box {
                                    BarBtn("⋮") { menuArc = true }
                                    DropdownMenu(expanded = menuArc, onDismissRequest = { menuArc = false }) {
                                        if (archiveSel.isNotEmpty()) MenuItem("Extrair ${archiveSel.size} selecionados") {
                                            menuArc = false
                                            val f = arc.first
                                            val sel = archiveSel
                                            runBg("A extrair…") { extractTo(f, f.parentFile ?: dir, sel) { d, t -> prog = d to t } }
                                        }
                                        MenuItem("Extrair aqui") { menuArc = false; extractArchives(listOf(arc.first), true) }
                                        MenuItem("Extrair para pasta") { menuArc = false; extractArchives(listOf(arc.first), false) }
                                        MenuItem("Testar") { menuArc = false; testArchives(listOf(arc.first)) }
                                        MenuItem("Fechar") { menuArc = false; archive = null }
                                    }
                                }
                            }
                            selected.isNotEmpty() -> {
                                BarBtn("✕") { selected = emptySet() }
                                Text("${selected.size}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                                BarBtn("☑") { selected = shown.map { it.file }.toSet() }
                                Box {
                                    BarBtn("⋮") { menuSel = true }
                                    val allArchives = selected.all { ArchiveOps.isArchive(it) }
                                    DropdownMenu(expanded = menuSel, onDismissRequest = { menuSel = false }) {
                                        MenuItem("Compactar…") { menuSel = false; dlg = Dlg.Compress(selected.toList()) }
                                        MenuItem("Extrair…", enabled = allArchives) {
                                            menuSel = false
                                            val files = selected.toList()
                                            selected = emptySet()
                                            extractArchives(files, false)
                                        }
                                        MenuItem("Testar", enabled = allArchives) {
                                            menuSel = false
                                            val files = selected.toList()
                                            selected = emptySet()
                                            testArchives(files)
                                        }
                                        MenuItem("Copiar") { menuSel = false; clip = selected.toList() to false; selected = emptySet() }
                                        MenuItem("Recortar") { menuSel = false; clip = selected.toList() to true; selected = emptySet() }
                                        if (selected.size == 1) MenuItem("Renomear") { menuSel = false; dlg = Dlg.Rename(selected.first()) }
                                        MenuItem("Excluir") { menuSel = false; dlg = Dlg.Delete(selected.toList()) }
                                    }
                                }
                            }
                            query != null -> {
                                val focus = remember { FocusRequester() }
                                LaunchedEffect(Unit) { focus.requestFocus() }
                                BarBtn("←") { query = null }
                                OutlinedTextField(
                                    value = query.orEmpty(),
                                    onValueChange = { query = it },
                                    singleLine = true,
                                    placeholder = { Text("Pesquisar nesta pasta") },
                                    modifier = Modifier.weight(1f).focusRequester(focus),
                                )
                                BarBtn("✕") { query = "" }
                            }
                            else -> {
                                BarBtn("←") { if (dir != root) goUp() else finish() }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (dir == root) rootLabel else dir.name,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(dir.path, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                }
                                BarBtn("🔍") { query = "" }
                                Box {
                                    BarBtn("☰") { menuView = true }
                                    DropdownMenu(expanded = menuView, onDismissRequest = { menuView = false }) {
                                        MenuItem("Visualizar", enabled = false) {}
                                        listOf("Detalhado", "Compacto", "Grade").forEachIndexed { i, label ->
                                            MenuItem((if (viewMode == i) "✓ " else "    ") + label) { viewMode = i; savePrefs(); menuView = false }
                                        }
                                        MenuItem((if (showHidden) "✓ " else "    ") + "Mostrar ocultos") { showHidden = !showHidden; savePrefs(); menuView = false }
                                        HorizontalDivider()
                                        MenuItem("Ordenar", enabled = false) {}
                                        listOf("Nome", "Tamanho", "Data", "Tipo").forEachIndexed { i, label ->
                                            MenuItem((if (sortBy == i) "✓ " else "    ") + label) { sortBy = i; savePrefs(); menuView = false }
                                        }
                                        MenuItem((if (desc) "✓ " else "    ") + "Decrescente") { desc = !desc; savePrefs(); menuView = false }
                                    }
                                }
                                Box {
                                    BarBtn("⋮") { menuMain = true }
                                    DropdownMenu(expanded = menuMain, onDismissRequest = { menuMain = false }) {
                                        MenuItem("Multiseleção") { menuMain = false; shown.firstOrNull()?.let { selected = setOf(it.file) } }
                                        MenuItem("Nova pasta") { menuMain = false; dlg = Dlg.NewFolder }
                                        MenuItem("Atualizar") { menuMain = false; refresh++ }
                                        HorizontalDivider()
                                        roots.forEach { r -> MenuItem(r.first) { menuMain = false; dir = r.second; selected = emptySet(); query = null } }
                                        MenuItem("Livre ${humanSize(space.first)} de ${humanSize(space.second)}", enabled = false) {}
                                        HorizontalDivider()
                                        MenuItem("Tema") { menuMain = false; dlg = Dlg.ThemeDlg }
                                        MenuItem("Sobre") { menuMain = false; dlg = Dlg.About }
                                        MenuItem("Sair") { menuMain = false; finish() }
                                    }
                                }
                            }
                        }
                    }
                }

                // ---------- clipboard / progress / status ----------
                val c = clip
                if (c != null) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${count(c.first.size)} para ${if (c.second) "mover" else "copiar"} · toca em ⬇ para colar",
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { clip = null }) { Text("Cancelar") }
                    }
                }
                busy?.let { label ->
                    val j = job
                    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        if (j != null) TextButton(onClick = { j.cancelled = true }) { Text("Cancelar") }
                    }
                    val p = prog
                    if (p != null && p.second > 0) {
                        LinearProgressIndicator(progress = { (p.first / p.second.toFloat()).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                if (status.isNotEmpty()) {
                    Text(
                        status + "  ✕", style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth().clickable { status = "" }.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }

                // ---------- content ----------
                Box(Modifier.weight(1f)) {
                    if (arc != null) {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(arc.second) { e ->
                                val on = e.name in archiveSel
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                        .clickable { archiveSel = if (on) archiveSel - e.name else archiveSel + e.name }
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Text((if (e.isDir) "📁 " else "📄 ") + e.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (e.isDir) "pasta" else (if (e.method == 100) humanSize(e.usize)
                                        else "${humanSize(e.usize)} (comprimido: ${humanSize(e.csize)})") + (if (e.encrypted) " · protegido" else ""),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    } else if (viewMode == 2) {
                        LazyVerticalGrid(columns = GridCells.Adaptive(96.dp), modifier = Modifier.fillMaxSize()) {
                            gridItems(shown, key = { it.file.path }) { item ->
                                FileCell(item, item.file in selected, { onItemClick(item) }, { onItemLong(item) })
                            }
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(shown, key = { it.file.path }) { item ->
                                FileRow(item, item.file in selected, viewMode == 1, fmt, { onItemClick(item) }, { onItemLong(item) })
                            }
                        }
                    }
                }
            }

            // ---------- floating button: + (new) or ⬇ (paste) ----------
            if (archive == null) {
                Box(Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                    FloatingActionButton(onClick = { if (clip != null) paste() else menuPlus = true }) {
                        Text(if (clip != null) "⬇" else "+", fontSize = 24.sp)
                    }
                    DropdownMenu(expanded = menuPlus, onDismissRequest = { menuPlus = false }) {
                        MenuItem("Nova pasta") { menuPlus = false; dlg = Dlg.NewFolder }
                        MenuItem("Novo ficheiro") { menuPlus = false; dlg = Dlg.NewFile }
                    }
                }
            }
        }

        // ---------- bottom sheet for archives ----------
        sheetFile?.let { f ->
            ModalBottomSheet(onDismissRequest = { sheetFile = null }) {
                Text(f.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                HorizontalDivider()
                SheetOption("👁", "Exibir") { sheetFile = null; openArchiveView(f) }
                SheetOption("📤", "Extrair aqui") { sheetFile = null; extractArchives(listOf(f), true) }
                SheetOption("📂", "Extrair para ./${f.nameWithoutExtension}/") { sheetFile = null; extractArchives(listOf(f), false) }
                SheetOption("✅", "Testar") { sheetFile = null; testArchives(listOf(f)) }
                SheetOption("↗", "Abrir com…") { sheetFile = null; openFile(f) }
                Spacer(Modifier.height(24.dp))
            }
        }

        // ---------- dialogs ----------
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
                            ThemeStore.accents.forEach { (_, col) ->
                                Box(
                                    Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(Color(col))
                                        .then(if (themeCfg.accent == col) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                                        .clickable { setTheme(themeCfg.copy(accent = col)) }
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
            Dlg.About -> AlertDialog(
                onDismissRequest = { dlg = Dlg.None },
                title = { Text("Shuku") },
                text = { Text("Gestor de ficheiros e arquivos.\nMotor nativo ${NativeBridge.version()}\nFormatos: ZIP, ZIP64 e 7z (leitura).") },
                confirmButton = { TextButton(onClick = { dlg = Dlg.None }) { Text("OK") } },
            )
            Dlg.NewFolder -> TextDialog("Nova pasta", "", onOk = { name ->
                dlg = Dlg.None
                if (name.isEmpty() || name.contains('/')) toast("Nome inválido")
                else if (!File(dir, name).mkdir()) toast("Não foi possível criar a pasta")
                refresh++
            }, onCancel = { dlg = Dlg.None })
            Dlg.NewFile -> TextDialog("Novo ficheiro", "", onOk = { name ->
                dlg = Dlg.None
                val f = File(dir, name)
                if (name.isEmpty() || name.contains('/') || f.exists()) toast("Nome inválido ou já existe")
                else if (!try { f.createNewFile() } catch (e: Exception) { false }) toast("Não foi possível criar o ficheiro")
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
                "Compactar em ZIP",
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
                        runBg("A compactar…", j) {
                            j.total = files.sumOf { FileOps.sizeOf(it) }
                            val dest = FileOps.uniqueTarget(target, clean)
                            val ok = ArchiveOps.createZip(files, dest, j)
                            if (j.cancelled) "Cancelado"
                            else if (ok) "Criado: ${dest.name} (${humanSize(dest.length())})"
                            else "Falha ao compactar"
                        }
                    }
                },
                onCancel = { dlg = Dlg.None },
            )
            is Dlg.Delete -> AlertDialog(
                onDismissRequest = { dlg = Dlg.None },
                title = { Text("Excluir ${d.files.size} item(ns)?") },
                text = { Text("Esta ação não pode ser desfeita.") },
                confirmButton = {
                    TextButton(onClick = {
                        dlg = Dlg.None
                        selected = emptySet()
                        runBg("A excluir…") {
                            val fail = d.files.count { !FileOps.deleteRecursive(it) }
                            if (fail == 0) "Excluído" else "$fail falhas"
                        }
                    }) { Text("Excluir") }
                },
                dismissButton = { TextButton(onClick = { dlg = Dlg.None }) { Text("Cancelar") } },
            )
        }
    }

}
