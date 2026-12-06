package app.shuku

import android.content.Context
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import java.io.File

/** Real icon and version of an .apk file, read through the PackageManager (cached). */
data class ApkInfo(val icon: ImageBitmap?, val version: String?)

object ApkInfoCache {
    private val cache = object : LruCache<String, ApkInfo>(300) {}

    fun get(ctx: Context, f: File): ApkInfo {
        val key = f.path + "|" + f.lastModified()
        cache.get(key)?.let { return it }
        val info = load(ctx, f)
        cache.put(key, info)
        return info
    }

    private fun load(ctx: Context, f: File): ApkInfo = try {
        val pm = ctx.packageManager
        val pi = pm.getPackageArchiveInfo(f.path, 0)
        val ai = pi?.applicationInfo
        if (pi == null || ai == null) {
            ApkInfo(null, null)
        } else {
            ai.sourceDir = f.path
            ai.publicSourceDir = f.path
            ApkInfo(ai.loadIcon(pm).toBitmap(96, 96).asImageBitmap(), pi.versionName)
        }
    } catch (t: Throwable) {
        ApkInfo(null, null)
    }
}
