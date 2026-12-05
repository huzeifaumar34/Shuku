package app.shuku

object NativeBridge {
    init {
        System.loadLibrary("shuku_native")
    }

    /** Version of the native engine. */
    external fun version(): String

    /**
     * Lists a ZIP's entries by reading only the central directory (no full read).
     * Each entry comes back as "name|uncompressedSize|compressedSize".
     * [path] can be "/proc/self/fd/N" for a file opened through SAF.
     * Returns null on failure.
     */
    external fun listZip(path: String): Array<String>?
}
