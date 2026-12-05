package app.shuku

object NativeBridge {
    init {
        System.loadLibrary("shuku_native")
    }

    const val OK = 0
    const val ERR_UNSUPPORTED = -3
    const val ERR_CRC = -7

    /** Version of the native engine. */
    external fun version(): String

    /**
     * Lists a ZIP's entries by reading only the central directory (no full read).
     * Each record is UTF-8 bytes: "usize|csize|localOffset|method|crc|flags|name".
     * [path] can be "/proc/self/fd/N" for a file opened through SAF.
     * Returns null on failure.
     */
    external fun listZip(path: String): Array<ByteArray>?

    /**
     * Extracts one entry (stored/deflate) to [outFd] with streaming and CRC check.
     * Thread-safe. Returns 0 on success, negative on error (see ERR_* in the native code).
     */
    external fun extractEntry(
        path: String, offset: Long, method: Int, csize: Long, usize: Long, crc: Long, flags: Int, outFd: Int
    ): Int
}
