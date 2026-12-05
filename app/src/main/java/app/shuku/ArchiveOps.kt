package app.shuku

import android.os.ParcelFileDescriptor
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class ExtractResult(val extracted: Int, val failed: List<String>)

object ArchiveOps {
    val archiveExts = setOf("zip", "jar", "cbz")

    fun isArchive(f: File) = f.extension.lowercase() in archiveExts

    fun list(zip: File): List<ZEntry>? =
        NativeBridge.listZip(zip.absolutePath)?.mapNotNull { ZEntry.parse(it) }

    /** Extracts into [destDir] with a small thread pool; inflate, CRC and I/O happen in C++. */
    fun extract(zip: File, destDir: File, entries: List<ZEntry>, onProgress: (Int, Int) -> Unit): ExtractResult {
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
