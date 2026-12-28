package expo.modules.standaloneruntime

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import java.io.File

/** Project folders on the phone: private to the app, or in shared storage under `OpenCode/`. */
object Workspaces {
  private val INVALID = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

  fun privateRoot(context: Context) = File(OpenCodeServerService.defaultWorkDir(context))

  @Suppress("DEPRECATION")
  fun sharedRoot() = File(Environment.getExternalStorageDirectory(), "OpenCode")

  fun isShared(dir: File): Boolean =
    listOf("/sdcard", "/storage/", "/mnt/sdcard").any { dir.path.startsWith(it) }

  fun cleanName(name: String): String =
    name.trim().replace(INVALID, "-").replace(Regex("\\s+"), "-").trim('.', '-').take(64)

  fun list(context: Context): Map<String, Any?> {
    val roots = mutableListOf(privateRoot(context) to false)
    if (hasFileAccess(context)) roots.add(sharedRoot() to true)
    val projects = roots.flatMap { (root, shared) ->
      root.listFiles().orEmpty()
        .filter { it.isDirectory && !it.name.startsWith(".") }
        .map { mapOf("name" to it.name, "path" to it.absolutePath, "shared" to shared, "modifiedAt" to it.lastModified().toDouble()) }
    }.sortedByDescending { it["modifiedAt"] as Double }
    return mapOf(
      "root" to privateRoot(context).absolutePath,
      "sharedRoot" to sharedRoot().absolutePath,
      "fileAccess" to hasFileAccess(context),
      "projects" to projects,
    )
  }

  fun create(context: Context, name: String, shared: Boolean): String {
    val clean = cleanName(name)
    require(clean.isNotEmpty()) { "Enter a project name" }
    if (shared) check(hasFileAccess(context)) { "Allow file access first" }
    val dir = File(if (shared) sharedRoot() else privateRoot(context), clean)
    check(!dir.exists()) { "A project called $clean already exists" }
    check(dir.mkdirs()) { "Could not create ${dir.path}" }
    return dir.absolutePath
  }

  fun hasFileAccess(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      Environment.isExternalStorageManager()
    } else {
      context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

  /** Opens the system page where the user can allow access. Returns false when there is none to open. */
  fun openFileAccessSettings(context: Context): Boolean {
    val app = Uri.parse("package:${context.packageName}")
    val pages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      listOf(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, app),
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
      )
    } else {
      listOf(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
    }
    return pages.any { page ->
      runCatching { context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }
  }
}
