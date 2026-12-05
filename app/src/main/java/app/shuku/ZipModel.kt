package app.shuku

import java.util.Locale

data class ZEntry(
    val name: String,
    val usize: Long,
    val csize: Long,
    val offset: Long,
    val method: Int,
    val crc: Long,
    val flags: Int,
) {
    val isDir get() = name.endsWith("/")
    val encrypted get() = flags and 1 != 0

    companion object {
        /** Parses a native record: "usize|csize|offset|method|crc|flags|name". */
        fun parse(bytes: ByteArray): ZEntry? {
            val p = String(bytes, Charsets.UTF_8).split("|", limit = 7)
            if (p.size < 7) return null
            return ZEntry(
                name = p[6],
                usize = p[0].toLongOrNull() ?: return null,
                csize = p[1].toLongOrNull() ?: return null,
                offset = p[2].toLongOrNull() ?: return null,
                method = p[3].toIntOrNull() ?: return null,
                crc = p[4].toLongOrNull() ?: return null,
                flags = p[5].toIntOrNull() ?: return null,
            )
        }
    }
}

fun humanSize(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", b / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
}
