package app.shuku

import java.io.File

object FileOps {
    /** A name that does not exist yet in [dir]: "a.txt", "a (1).txt", "a (2).txt"... */
    fun uniqueTarget(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            f = File(dir, "$base ($i)$ext")
            if (!f.exists()) return f
            i++
        }
    }

    fun copy(src: File, dstDir: File): Boolean {
        if (src.isDirectory) {
            val s = src.canonicalPath
            val d = dstDir.canonicalPath
            if (d == s || d.startsWith(s + File.separator)) return false // cannot copy a folder into itself
            val target = uniqueTarget(dstDir, src.name)
            if (!target.mkdirs()) return false
            var ok = true
            src.listFiles()?.forEach { ok = copy(it, target) && ok }
            return ok
        }
        val target = uniqueTarget(dstDir, src.name)
        return try {
            src.inputStream().use { i ->
                target.outputStream().use { o ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                    }
                }
            }
            true
        } catch (e: Exception) {
            target.delete()
            false
        }
    }

    fun move(src: File, dstDir: File): Boolean {
        if (src.parentFile?.canonicalPath == dstDir.canonicalPath) return true // already there
        val target = uniqueTarget(dstDir, src.name)
        if (src.renameTo(target)) return true
        return copy(src, dstDir) && deleteRecursive(src)
    }

    fun deleteRecursive(f: File): Boolean {
        var ok = true
        if (f.isDirectory) f.listFiles()?.forEach { ok = deleteRecursive(it) && ok }
        return f.delete() && ok
    }
}
