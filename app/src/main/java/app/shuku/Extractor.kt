package app.shuku

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class ExtractResult(val extracted: Int, val failed: List<String>)

/** Extracts ZIP entries into a SAF folder with a small thread pool; the heavy work happens in C++. */
class Extractor(private val ctx: Context) {

    fun extract(
        zipUri: Uri,
        entries: List<ZEntry>,
        destTree: Uri,
        onProgress: (done: Int, total: Int) -> Unit,
    ): ExtractResult {
        val root = DocumentFile.fromTreeUri(ctx, destTree) ?: return ExtractResult(0, listOf("destino inválido"))
        val zipPfd = ctx.contentResolver.openFileDescriptor(zipUri, "r")
            ?: return ExtractResult(0, listOf("não foi possível abrir o ZIP"))

        val zipPath = "/proc/self/fd/${zipPfd.fd}"
        val dirs = ConcurrentHashMap<String, DocumentFile>().apply { put("", root) }
        val dirLock = Any()
        val failed = java.util.Collections.synchronizedList(mutableListOf<String>())
        val done = AtomicInteger(0)
        val ok = AtomicInteger(0)
        val total = entries.size
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val pool = Executors.newFixedThreadPool(threads)

        fun getDir(parts: List<String>): DocumentFile? {
            var cur = root
            var key = ""
            for (part in parts) {
                key = if (key.isEmpty()) part else "$key/$part"
                val cached = dirs[key]
                cur = cached ?: synchronized(dirLock) {
                    dirs[key] ?: (cur.findFile(part)?.takeIf { it.isDirectory } ?: cur.createDirectory(part))
                        ?.also { dirs[key] = it }
                } ?: return null
            }
            return cur
        }

        for (e in entries) {
            pool.execute {
                try {
                    // Zip-slip protection: refuse absolute paths and "." / ".." segments.
                    val parts = e.name.replace('\\', '/').split("/").filter { it.isNotEmpty() }
                    if (parts.isEmpty() || parts.any { it == ".." || it == "." }) {
                        failed += "${e.name}: caminho inseguro"
                    } else if (e.isDir) {
                        if (getDir(parts) == null) failed += "${e.name}: pasta"
                        else ok.incrementAndGet()
                    } else if (e.encrypted) {
                        failed += "${e.name}: protegido por palavra-passe (em breve)"
                    } else {
                        val parent = getDir(parts.dropLast(1))
                        val leaf = parts.last()
                        val mime = MimeTypeMap.getSingleton()
                            .getMimeTypeFromExtension(leaf.substringAfterLast('.', "").lowercase())
                            ?: "application/octet-stream"
                        val file = parent?.createFile(mime, leaf)
                        if (file == null) {
                            failed += "${e.name}: não foi possível criar"
                        } else {
                            if (file.name != leaf) file.renameTo(leaf)
                            val out = ctx.contentResolver.openFileDescriptor(file.uri, "wt")
                            val r = if (out == null) -1 else out.use {
                                NativeBridge.extractEntry(
                                    zipPath, e.offset, e.method, e.csize, e.usize, e.crc, e.flags, it.fd
                                )
                            }
                            if (r == NativeBridge.OK) ok.incrementAndGet()
                            else {
                                file.delete()
                                failed += "${e.name}: erro $r"
                            }
                        }
                    }
                } catch (t: Throwable) {
                    failed += "${e.name}: ${t.javaClass.simpleName}"
                } finally {
                    onProgress(done.incrementAndGet(), total)
                }
            }
        }
        pool.shutdown()
        pool.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)
        zipPfd.close()
        return ExtractResult(ok.get(), failed.toList())
    }
}
