package expo.modules.standaloneruntime

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import org.json.JSONObject

/**
 * OpenAI's Codex, a static program that libstaticld.so starts. That finds its
 * way by the layout here: the real files in real/, and links to itself where
 * the package had them.
 */
object Codex : HostedProgram("codex", "Codex") {
  private const val REGISTRY = "https://registry.npmjs.org/@openai/codex"
  private val PROGRAMS = listOf("bin/codex", "bin/codex-code-mode-host", "codex-path/rg")

  override val helpers = listOf("libstaticld.so")
  override val spaceNeededMb = 650
  override fun newest() = NpmPackage.parse(read("$REGISTRY/${NpmPackage.variant(read("$REGISTRY/latest"), "@openai/codex-linux-arm64")}"))
  override fun program(app: Context) = File(installed(app), "real/codex")
  override fun ownFiles(home: File) = listOf(File(home, ".codex"))

  /** Voice chat and the desktop sandbox don't work on Android, and are 60 MB. */
  override fun place(path: String): String? {
    val inside = path.split('/').drop(2).joinToString("/")
    return when {
      !path.startsWith("vendor/") -> path
      inside in PROGRAMS -> "real/${inside.substringAfterLast('/')}"
      inside == "codex-package.json" -> inside
      else -> null
    }
  }

  override fun unpacked(app: Context, folder: File) {
    for (p in PROGRAMS) if (!File(folder, "real/${p.substringAfterLast('/')}").isFile) throw IOException("the package looks different than expected")
  }

  override fun command(app: Context, dir: File, resume: Boolean): List<String> {
    for (p in PROGRAMS) link(File(installed(app), p), lib(app, "libstaticld.so"))
    File(OpenCodeServerService.homeDir(app), ".codex").mkdirs()
    val settings = AgentEnvironment.codexSettings(opencodeConfig(app), AgentEnvironment.hostedInstructions(title, paths(app, dir)) + "\n\n" + AgentEnvironment.CODEX_PICTURES)
    notices = TerminalNotices()
    return listOf(File(installed(app), "bin/codex").path) + settings.flatMap { listOf("-c", it) } +
      // Else it leaves a second copy of itself, and a server that goes on after it is closed.
      (if (resume) listOf("resume", "--last") else emptyList()) + "--no-daemon"
  }

  override fun environment(app: Context) = AgentEnvironment.codexKeys(opencodeConfig(app)) + mapOf(
    "CODEX_HOME" to File(OpenCodeServerService.homeDir(app), ".codex").path,
    "SSL_CERT_DIR" to CERTIFICATES.firstOrNull { File(it).isDirectory }.orEmpty(),
  )

  /** Since Android 14 they come with an update of their own. */
  private val CERTIFICATES = listOf("/apex/com.android.conscrypt/cacerts", "/system/etc/security/cacerts")

  @Volatile private var notices = TerminalNotices()

  /** It tells its terminal when it is done or needs the user, as other terminals show in a desktop notification. */
  override fun printed(app: Context, bytes: ByteArray) {
    for (text in notices.read(bytes)) {
      val alert = AgentEnvironment.codexAlert(text)
      if (alert.kind == "completed") runCatching { Assistant.control(app, JSONObject().put("do", "finished").put("program", id)) }
      AgentAlerts.post(app, alert)
    }
  }

  /** The pictures it made, newest first. It keeps them by chat. */
  fun pictures(app: Context): List<Map<String, Any>> = album(app)
    .walkTopDown().maxDepth(3).filter { it.isFile && it.extension.lowercase() in listOf("png", "gif", "jpg", "jpeg", "webp") }
    .sortedByDescending { it.lastModified() }.take(200)
    .map { mapOf("path" to it.path, "time" to it.lastModified().toDouble(), "size" to it.length().toDouble()) }.toList()

  private fun album(app: Context) = File(OpenCodeServerService.homeDir(app), ".codex/generated_images")

  /** Puts a copy where the phone's gallery finds it. */
  fun savePicture(app: Context, path: String) {
    val picture = File(path).canonicalFile
    if (!picture.path.startsWith(album(app).canonicalPath + File.separator)) throw IllegalArgumentException("That isn't one of its pictures")
    if (Build.VERSION.SDK_INT < 29) throw IllegalStateException("This needs Android 10 or newer. Ask Codex to copy the picture to your folder instead.")
    val type = when (picture.extension.lowercase()) { "gif" -> "image/gif"; "webp" -> "image/webp"; "jpg", "jpeg" -> "image/jpeg"; else -> "image/png" }
    val about = ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, picture.name)
      put(MediaStore.MediaColumns.MIME_TYPE, type)
      put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Codex")
      put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val to = app.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, about) ?: throw IOException("The gallery didn't take it")
    try {
      (app.contentResolver.openOutputStream(to) ?: throw IOException("The gallery didn't take it")).use { out -> picture.inputStream().use { it.copyTo(out) } }
      app.contentResolver.update(to, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    } catch (t: Throwable) {
      runCatching { app.contentResolver.delete(to, null, null) }
      throw t
    }
  }
}
