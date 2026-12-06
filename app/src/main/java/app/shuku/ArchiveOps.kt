package app.shuku

import android.os.ParcelFileDescriptor
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class ExtractResult(val extracted: Int, val failed: List<String>)

object ArchiveOps {
    val archiveExts = setOf("zip", "jar", "cbz", "7z", "apk")

    fun isArchive(f: File) = f.extension.lowercase() in archiveExts

    private fun is7z(f: File) = f.extension.equals("7z", ignoreCase = true)

    fun list(f: File): List<ZEntry>? {
        if (is7z(f)) {
            val h = NativeBridge.open7z(f.absolutePath)
            if (h == 0L) return null
            return try { NativeBridge.list7z(h)?.mapNotNull { ZEntry.parse(it) } } finally { NativeBridge.close7z(h) }
        }
        return NativeBridge.listZip(f.absolutePath)?.mapNotNull { ZEntry.parse(it) }
    }

    private fun errText(r: Int) = when (r) {
        NativeBridge.ERR_CRC -> "dados corrompidos (CRC)"
        NativeBridge.ERR_MEM -> "bloco sólido demasiado grande para a memória"
        NativeBridge.ERR_UNSUPPORTED -> "método ou palavra-passe não suportados"
        else -> "erro $r"
    }

    /** 7z is extracted sequentially (a solid block is decoded once and reused for the files inside it). */
    private fun extract7z(arc: File, destDir: File, entries: List<ZEntry>, onProgress: (Int, Int) -> Unit): ExtractResult {
        destDir.mkdirs()
        val destCanon = destDir.canonicalPath
        val h = NativeBridge.open7z(arc.absolutePath)
        if (h == 0L) return ExtractResult(0, listOf("não foi possível abrir o 7z"))
        val failed = mutableListOf<String>()
        var ok = 0
        val ordered = entries.sortedBy { it.offset }
        try {
            ordered.forEachIndexed { i, e ->
                try {
                    val target = File(destDir, e.name.replace('\\', '/'))
                    if (!target.canonicalPath.startsWith(destCanon + File.separator)) {
                        failed += "${e.name}: caminho inseguro"
                    } else if (e.isDir) {
                        target.mkdirs()
                        ok++
                    } else {
                        target.parentFile?.mkdirs()
                        val mode = ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or
                            ParcelFileDescriptor.MODE_TRUNCATE
                        val r = ParcelFileDescriptor.open(target, mode).use { NativeBridge.extract7zEntry(h, e.offset, it.fd) }
                        if (r == NativeBridge.OK) ok++
                        else {
                            target.delete()
                            failed += "${e.name}: ${errText(r)}"
                        }
                    }
                } catch (t: Throwable) {
                    failed += "${e.name}: ${t.javaClass.simpleName}"
                }
                onProgress(i + 1, ordered.size)
            }
        } finally {
            NativeBridge.close7z(h)
        }
        return ExtractResult(ok, failed)
    }

    // Already-compressed formats are stored (level 0) instead of wasting CPU on deflate.
    private val storedExts = setOf(
        "zip", "jar", "apk", "jpg", "jpeg", "png", "gif", "webp", "heic", "mp3", "mp4", "m4a", "mkv", "avi", "mov",
        "aac", "ogg", "opus", "flac", "7z", "rar", "gz", "xz", "bz2", "zst", "docx", "xlsx", "pptx", "pdf",
    )

    /** Creates a ZIP of [items] at [dest]. Honors [job] cancellation; deletes [dest] on failure or cancel. */
    fun createZip(items: List<File>, dest: File, job: Job, level: Int = 6): Boolean {
        val destCanon = dest.canonicalPath
        val buf = ByteArray(256 * 1024)
        return try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(dest), 256 * 1024)).use { zos ->
                zos.setLevel(level)
                fun add(f: File, path: String) {
                    if (job.cancelled) throw InterruptedException()
                    if (f.canonicalPath == destCanon) return // never include the archive being written
                    if (f.isDirectory) {
                        val e = ZipEntry("$path/")
                        e.time = f.lastModified()
                        zos.putNextEntry(e)
                        zos.closeEntry()
                        f.listFiles()?.forEach { add(it, "$path/${it.name}") }
                    } else {
                        val e = ZipEntry(path)
                        e.time = f.lastModified()
                        zos.setLevel(if (f.extension.lowercase() in storedExts) 0 else level)
                        zos.putNextEntry(e)
                        f.inputStream().use { i ->
                            while (true) {
                                if (job.cancelled) throw InterruptedException()
                                val n = i.read(buf)
                                if (n < 0) break
                                zos.write(buf, 0, n)
                                job.done.addAndGet(n.toLong())
                            }
                        }
                        zos.closeEntry()
                    }
                }
                items.forEach { add(it, it.name) }
            }
            true
        } catch (e: Exception) {
            dest.delete()
            false
        }
    }

    /** Tests integrity: decodes every entry into /dev/null (CRC is checked natively). Single thread. */
    fun test(arc: File, entries: List<ZEntry>, onProgress: (Int, Int) -> Unit): ExtractResult {
        val failed = mutableListOf<String>()
        var ok = 0
        val sevenZ = is7z(arc)
        val h = if (sevenZ) NativeBridge.open7z(arc.absolutePath) else -1L
        if (sevenZ && h == 0L) return ExtractResult(0, listOf("não foi possível abrir o 7z"))
        try {
            val ordered = if (sevenZ) entries.sortedBy { it.offset } else entries
            ordered.forEachIndexed { i, e ->
                if (e.isDir) {
                    ok++
                } else if (e.encrypted) {
                    failed += "${e.name}: protegido por palavra-passe"
                } else {
                    val r = ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_WRITE_ONLY).use {
                        if (sevenZ) NativeBridge.extract7zEntry(h, e.offset, it.fd)
                        else NativeBridge.extractEntry(arc.absolutePath, e.offset, e.method, e.csize, e.usize, e.crc, e.flags, it.fd)
                    }
                    if (r == NativeBridge.OK) ok++ else failed += "${e.name}: ${errText(r)}"
                }
                onProgress(i + 1, ordered.size)
            }
        } finally {
            if (sevenZ) NativeBridge.close7z(h)
        }
        return ExtractResult(ok, failed)
    }

    /** Extracts into [destDir] with a small thread pool; inflate, CRC and I/O happen in C++. */
    fun extract(zip: File, destDir: File, entries: List<ZEntry>, onProgress: (Int, Int) -> Unit): ExtractResult {
        if (is7z(zip)) return extract7z(zip, destDir, entries, onProgress)
        destDir.mkdirs()
        val destCanon = destDir.canonicalPath
        val failed = java.util.Collections.synchronizedList(mutableListOf<String>())
        val done = AtomicInteger(0)
        val ok = AtomicInteger(0)
        val total = entries.size
        val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))

        for (e in entries) {
            pool.execute {
                try {
                    val target = File(destDir, e.name.replace('\\', '/'))
                    // Zip-slip protection: the final path must stay inside destDir.
                    if (!target.canonicalPath.startsWith(destCanon + File.separator)) {
                        failed += "${e.name}: caminho inseguro"
                    } else if (e.isDir) {
                        target.mkdirs()
                        ok.incrementAndGet()
                    } else if (e.encrypted) {
                        failed += "${e.name}: protegido por palavra-passe (em breve)"
                    } else {
                        target.parentFile?.mkdirs()
                        val mode = ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or
                            ParcelFileDescriptor.MODE_TRUNCATE
                        val r = ParcelFileDescriptor.open(target, mode).use {
                            NativeBridge.extractEntry(
                                zip.absolutePath, e.offset, e.method, e.csize, e.usize, e.crc, e.flags, it.fd
                            )
                        }
                        if (r == NativeBridge.OK) ok.incrementAndGet()
                        else {
                            target.delete()
                            failed += "${e.name}: erro $r"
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
        return ExtractResult(ok.get(), failed.toList())
    }
}
