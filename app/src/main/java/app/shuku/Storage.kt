package app.shuku

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import java.io.File

data class FItem(val file: File, val isDir: Boolean, val size: Long, val mtime: Long, val count: Int = 0)

object Storage {
    fun hasAccess(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun request(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${activity.packageName}"))
                )
            } catch (e: Exception) {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            activity.requestPermissions(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 1
            )
        }
    }

    /** Internal storage plus any removable volume (SD card / USB OTG). */
    @Suppress("DEPRECATION")
    fun roots(ctx: Context): List<Pair<String, File>> {
        val primary = Environment.getExternalStorageDirectory()
        val list = mutableListOf("Interno" to primary)
        ctx.getExternalFilesDirs(null).filterNotNull().forEach {
            val f = File(it.absolutePath.substringBefore("/Android/data"))
            if (f.absolutePath != primary.absolutePath && f.exists() && list.none { r -> r.second.absolutePath == f.absolutePath }) {
                list += "Cartão SD" to f
            }
        }
        // USB OTG drives often don't show up above: scan /storage for any other readable volume.
        File("/storage").listFiles()?.forEach { v ->
            if (v.isDirectory && v.name != "emulated" && v.name != "self" && v.canRead() &&
                list.none { r -> r.second.absolutePath == v.absolutePath }
            ) {
                list += "USB/SD (${v.name})" to v
            }
        }
        return list
    }

    /** Returns (free, total) bytes. */
    fun space(f: File): Pair<Long, Long> = try {
        val s = StatFs(f.path)
        s.availableBytes to s.totalBytes
    } catch (e: Exception) {
        0L to 0L
    }

    fun listDir(dir: File, showHidden: Boolean): List<FItem> =
        (dir.listFiles() ?: emptyArray()).asSequence()
            .filter { showHidden || !it.name.startsWith(".") }
            .map {
                val dirItem = it.isDirectory
                FItem(it, dirItem, if (it.isFile) it.length() else 0L, it.lastModified(), if (dirItem) (it.list()?.size ?: 0) else 0)
            }
            .sortedWith(compareByDescending<FItem> { it.isDir }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.file.name })
            .toList()
}
