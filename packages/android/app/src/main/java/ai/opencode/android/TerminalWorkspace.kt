package ai.opencode.android

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import org.json.JSONObject
import java.io.File

/**
 * The folder new terminals start in. The app keeps the chosen path both in
 * preferences (for this screen) and in a small file the engine reads when it
 * creates a PTY, so a change applies without restarting the engine.
 *
 * Android gives an app a Storage Access Framework grant, not a POSIX mount.
 * The shell runs as this app's UID, so a tree URI alone cannot back a working
 * directory. Shared storage therefore needs All files access (Android 11+) or
 * the legacy read/write grant (Android 10 and older); this object checks that
 * grant before persisting a path and reports the missing grant instead of
 * silently falling back to the app workspace.
 */
object TerminalWorkspace {
    private const val PREFS = "opencode-android"
    private const val KEY = "terminal.workspace"
    private const val FILE = "terminal-workspace"
    const val STORAGE_PERMISSION_CODE = 9005

    fun defaultDirectory(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "workspace").apply { mkdirs() }

    fun syncFile(context: Context, directory: String?) {
        val file = File(context.filesDir, FILE)
        if (directory == null) {
            file.delete()
            return
        }
        file.writeText(directory)
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun saved(context: Context): String? = prefs(context).getString(KEY, null)

    /** Whether Android lets this app read and write shared storage. */
    fun hasStorageAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Environment.isExternalStorageManager()
        return context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    /**
     * Probes the real folder instead of the inode: `canRead()` on a directory
     * can succeed while scoped storage still refuses to list or write it.
     */
    fun isAccessible(path: String): Boolean {
        if (!path.startsWith("/")) return false
        val directory = File(path)
        if (!directory.isDirectory) return false
        if (directory.list() == null) return false
        return directory.canWrite()
    }

    fun info(context: Context): JSONObject {
        val fallback = defaultDirectory(context).absolutePath
        val custom = saved(context)
        val directory = custom ?: fallback
        val accessible = isAccessible(directory)
        // A revoked or deleted folder must not keep feeding the engine a stale
        // cwd; clear the sync file so new terminals use the engine workspace.
        if (custom != null) syncFile(context, if (accessible) custom else null)
        return JSONObject().apply {
            put("directory", directory)
            put("defaultDirectory", fallback)
            put("custom", custom != null)
            put("accessible", accessible)
            put("storageAccess", hasStorageAccess(context))
        }
    }

    /** Persists a picked folder, or returns the current info plus an error code. */
    fun pick(context: Context, uri: Uri?): JSONObject {
        if (uri == null) return info(context).put("cancelled", true)
        val path = path(uri) ?: return info(context).put("error", "unsupported")
        if (needsSharedStorageAccess(context, path) && !hasStorageAccess(context)) {
            return info(context).put("error", "permission")
        }
        if (!isAccessible(path)) return info(context).put("error", "inaccessible")
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // A provider may not offer a persistable grant; the direct path is
            // still usable for this install while the folder stays reachable.
        }
        prefs(context).edit().putString(KEY, path).apply()
        syncFile(context, path)
        return info(context)
    }

    /**
     * Resolves an Open Project tree pick to a POSIX path without touching the
     * terminal workspace preference. The engine runs as this app's UID, so a
     * shared-storage folder still needs the All files grant; without it this
     * reports `permission` instead of returning a path the engine cannot open.
     */
    fun projectPick(context: Context, uri: Uri?): JSONObject {
        if (uri == null) return JSONObject().put("cancelled", true)
        val path = path(uri) ?: return JSONObject().put("error", "unsupported")
        if (needsSharedStorageAccess(context, path) && !hasStorageAccess(context)) {
            return JSONObject().put("error", "permission")
        }
        if (!isAccessible(path)) return JSONObject().put("error", "inaccessible")
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // Non-persistable providers still leave the direct path usable.
        }
        return JSONObject().put("directory", path)
    }

    fun reset(context: Context): JSONObject {
        prefs(context).edit().remove(KEY).apply()
        syncFile(context, null)
        defaultDirectory(context)
        return info(context)
    }

    /**
     * Sends the user to the system grant that matches this Android version.
     * Returns false when no settings activity could be opened.
     */
    fun requestAccess(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            activity.requestPermissions(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ),
                STORAGE_PERMISSION_CODE,
            )
            return true
        }
        val app = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${activity.packageName}"),
        )
        return try {
            activity.startActivity(app)
            true
        } catch (_: Exception) {
            try {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun needsSharedStorageAccess(context: Context, path: String): Boolean {
        val own = context.getExternalFilesDir(null)?.absolutePath
        if (own != null && (path == own || path.startsWith("$own/"))) return false
        return path.startsWith("/storage/")
    }

    /**
     * Maps a tree document id back to a filesystem path. Primary storage is
     * `primary:<relative>`; a removable volume is `<volume>:<relative>`.
     */
    private fun path(uri: Uri): String? {
        val id = try {
            DocumentsContract.getTreeDocumentId(uri)
        } catch (_: Exception) {
            return null
        }
        val split = id.split(":", limit = 2)
        val volume = split[0]
        val relative = split.getOrNull(1)?.trim('/') ?: return null
        val root = when (volume) {
            "primary" -> Environment.getExternalStorageDirectory().absolutePath
            "home" -> return null
            else -> "/storage/$volume"
        }
        return if (relative.isEmpty()) root else "$root/$relative"
    }
}
