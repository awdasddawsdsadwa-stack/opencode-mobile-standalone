package expo.modules.standaloneruntime

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Downloads a new version of this app and hands it to Android, which asks the
 * user and refuses anything that isn't signed with the same key.
 */
object AppUpdate {
  data class State(val phase: String, val done: Long = 0, val total: Long = 0, val error: String? = null) {
    fun toMap() = mapOf("phase" to phase, "done" to done.toDouble(), "total" to total.toDouble(), "error" to error)
  }

  @Volatile var onChange: ((State) -> Unit)? = null
  @Volatile var state = State("idle")
    private set
  @Volatile private var run = 0
  private val worker = Executors.newSingleThreadExecutor()

  private fun set(next: State) {
    state = next
    runCatching { onChange?.invoke(next) }
  }

  private fun folder(app: Context) = File(app.cacheDir, "update")

  fun versionName(app: Context): String? = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()

  /** Get [version] from [url]. Carries on where an earlier try stopped. */
  fun download(context: Context, url: String, version: String) {
    val app = context.applicationContext
    if (state.phase == "downloading") return
    val mine = ++run
    set(State("downloading"))
    worker.execute {
      val awake = (app.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "opencode:update")
      awake.acquire(30 * 60_000L)
      try {
        val name = version.filter { it.isLetterOrDigit() || it == '.' } + ".apk"
        val dir = folder(app).apply { mkdirs() }
        dir.listFiles()?.filter { !it.name.startsWith(name) }?.forEach { it.delete() }
        val apk = File(dir, name)
        if (!apk.isFile) {
          val part = File(dir, "$name.part")
          if (!fetch(url, part) { done, total -> if (run == mine) set(State("downloading", done, total)); run == mine }) return@execute
          if (!part.renameTo(apk)) throw IOException("the file could not be saved")
        }
        problemWith(app, apk)?.let {
          apk.delete()
          throw IOException(it)
        }
        if (run == mine) set(State("ready", apk.length(), apk.length()))
      } catch (t: Throwable) {
        if (run == mine) set(State("failed", error = t.message ?: t.javaClass.simpleName))
      } finally {
        if (awake.isHeld) awake.release()
      }
    }
  }

  fun cancel() {
    run++
    set(State("idle"))
  }

  /** False when it was cancelled. A dropped connection continues from the same place. */
  fun fetch(url: String, part: File, pauseMs: Long = 2_000, progress: (Long, Long) -> Boolean): Boolean {
    var tries = 0
    while (true) {
      val before = part.length()
      try {
        return attempt(url, part, progress)
      } catch (e: IOException) {
        // Only tries that brought nothing count.
        tries = if (part.length() > before) 1 else tries + 1
        if (tries >= 5) throw e
        Thread.sleep(pauseMs * tries)
      }
    }
  }

  private fun attempt(url: String, part: File, progress: (Long, Long) -> Boolean): Boolean {
    val from = part.length()
    val c = URL(url).openConnection() as HttpURLConnection
    try {
      c.connectTimeout = 15_000
      c.readTimeout = 30_000
      if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
      val code = c.responseCode
      if (code == 416) {
        // What is there is not a beginning of this file.
        part.delete()
        throw IOException("the download has to start again")
      }
      if (code != 200 && code != 206) throw IOException("the server answered $code")
      var done = if (code == 206) from else 0L
      val length = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
      val total = if (length >= 0) done + length else 0L
      if (!progress(done, total)) return false
      var shown = System.nanoTime()
      java.io.FileOutputStream(part, code == 206).use { out ->
        c.inputStream.use { input ->
          val buffer = ByteArray(64 * 1024)
          while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            done += n
            if (System.nanoTime() - shown > 400_000_000L) {
              shown = System.nanoTime()
              if (!progress(done, total)) return false
            }
          }
        }
      }
      if (total > 0 && done < total) throw IOException("the connection was cut off")
      progress(done, total)
      return true
    } finally {
      c.disconnect()
    }
  }

  @Suppress("DEPRECATION")
  private fun problemWith(app: Context, apk: File): String? {
    val it = app.packageManager.getPackageArchiveInfo(apk.path, 0) ?: return "the downloaded file is damaged"
    if (it.packageName != app.packageName) return "the downloaded file is another app"
    val now = app.packageManager.getPackageInfo(app.packageName, 0)
    return if (it.versionCode <= now.versionCode) "the downloaded file isn't newer than this app" else null
  }

  /** Android shows its own question; until it is answered nothing changes. */
  fun install(context: Context) {
    val app = context.applicationContext
    if (state.phase != "ready" && state.phase != "installing") return
    set(state.copy(phase = "installing"))
    worker.execute {
      val installer = app.packageManager.packageInstaller
      try {
        val apk = folder(app).listFiles()?.firstOrNull { it.name.endsWith(".apk") } ?: throw IOException("the downloaded file is gone")
        // Left behind when a question was dismissed without an answer.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
          setAppPackageName(app.packageName)
          setSize(apk.length())
          if (Build.VERSION.SDK_INT >= 26) setInstallReason(PackageManager.INSTALL_REASON_USER)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
          session.openWrite("app", 0, apk.length()).use { out ->
            apk.inputStream().use { it.copyTo(out, 256 * 1024) }
            session.fsync(out)
          }
          // Android adds its answer to this intent, so it can't be immutable.
          val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
          val reply = PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java), flags)
          session.commit(reply.intentSender)
        }
      } catch (t: Throwable) {
        set(State("failed", error = t.message ?: t.javaClass.simpleName))
      }
    }
  }

  internal fun answered(app: Context, status: Int, message: String?) {
    when (status) {
      PackageInstaller.STATUS_SUCCESS -> set(State("idle"))
      // The user said no, or dismissed the question. The file is still good. Abandoning
      // an old session also reports this, while the new one is under way.
      PackageInstaller.STATUS_FAILURE_ABORTED -> if (state.phase == "installing") set(state.copy(phase = "ready"))
      else -> {
        folder(app).deleteRecursively()
        set(State("failed", error = message ?: "Android refused it ($status)"))
      }
    }
  }

  /** A finished update leaves its file behind. */
  fun cleanUp(context: Context) {
    val app = context.applicationContext
    worker.execute {
      if (state.phase != "idle") return@execute
      folder(app).listFiles()?.filter { it.name.endsWith(".apk") && problemWith(app, it) != null }?.forEach { it.delete() }
    }
  }
}

class UpdateReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
    if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
      @Suppress("DEPRECATION")
      val question = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
      runCatching { context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
      return
    }
    AppUpdate.answered(context.applicationContext, status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
  }
}
