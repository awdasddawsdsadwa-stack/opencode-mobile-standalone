package expo.modules.standaloneruntime

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.Uri
import android.os.PowerManager
import android.system.Os
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.URL
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * Another maker's coding assistant, run in a terminal next to the opencode
 * engine. The user downloads it from its maker's own npm package and signs in
 * inside it. The files are never changed, and this app never sees or uses that
 * sign-in. [id] is its folder, its page, and its name in notifications.
 */
abstract class HostedProgram(val id: String, val title: String) {
  /** The programs in this app it can't run without. */
  protected abstract val helpers: List<String>
  /** Room for the archive and the unpacked files, which are both there for a moment. */
  protected abstract val spaceNeededMb: Int
  /** What the registry says about the newest one for this phone. */
  protected abstract fun newest(): NpmPackage.Release
  /** Where a file of the package goes, or null to leave it out. */
  open fun place(path: String): String? = path
  /** The unpacked program, inside [installed]. */
  protected abstract fun program(app: Context): File
  /** Anything still to do after unpacking into [folder]. */
  protected open fun unpacked(app: Context, folder: File) {}
  /** What it keeps in the home folder: sign-in, chats and settings. */
  protected abstract fun ownFiles(home: File): List<File>
  /** Set up its surroundings, and say what to run in the terminal. */
  protected abstract fun command(app: Context, dir: File, resume: Boolean): List<String>
  protected abstract fun environment(app: Context): Map<String, String>
  /** Everything it prints. */
  protected open fun printed(app: Context, bytes: ByteArray) {}

  data class State(
    val phase: String,
    val done: Long = 0,
    val total: Long = 0,
    val error: String? = null,
    val version: String? = null,
    val running: Boolean = false,
    val exitCode: Int? = null,
  ) {
    fun toMap() = mapOf(
      "phase" to phase, "done" to done.toDouble(), "total" to total.toDouble(), "error" to error,
      "version" to version, "running" to running, "exitCode" to exitCode,
    )
  }

  @Volatile private var job = State("none")
  @Volatile private var run = 0
  private val worker = Executors.newSingleThreadExecutor()
  private val writer = Executors.newSingleThreadExecutor()

  protected fun root(app: Context) = File(app.filesDir, id).apply { mkdirs() }
  protected fun installed(app: Context) = File(root(app), "package")
  private fun versionFile(app: Context) = File(root(app), "version")
  protected fun lib(app: Context, name: String) = File(app.applicationInfo.nativeLibraryDir, name)

  fun supported(app: Context) = (helpers + listOf("libbash.so", "libptyrun.so", "libbrowser.so")).all { lib(app, it).canExecute() }

  fun state(context: Context): State {
    val app = context.applicationContext
    val version = if (program(app).isFile) runCatching { versionFile(app).readText().trim() }.getOrNull() else null
    val now = when {
      !supported(app) -> State("unsupported")
      job.phase == "none" && version != null -> State("ready")
      else -> job
    }
    return now.copy(version = version, running = process?.isAlive == true, exitCode = exitCode)
  }

  private fun set(app: Context, next: State) {
    job = next
    changed(app)
  }

  private fun changed(app: Context) {
    runCatching { onChange?.invoke(id, state(app)) }
  }

  // --- Getting it ---

  fun install(context: Context) {
    val app = context.applicationContext
    if (!supported(app) || job.phase == "downloading" || job.phase == "unpacking") return
    val mine = ++run
    set(app, State("downloading"))
    worker.execute {
      val awake = wakeLock(app, "opencode:$id-download")
      awake.acquire(60 * 60_000L)
      val fresh = File(root(app), "package.new")
      try {
        val release = newest()
        if (run != mine) return@execute
        if (program(app).isFile && versionFile(app).let { it.isFile && it.readText().trim() == release.version }) {
          set(app, State("none"))
          return@execute
        }
        val archive = File(root(app), "${release.version.filter { it.isLetterOrDigit() || it == '.' || it == '-' }}.tgz")
        root(app).listFiles()?.filter { it.name.endsWith(".tgz") && it != archive }?.forEach { it.delete() }
        fresh.deleteRecursively()
        if (root(app).usableSpace + archive.length() < spaceNeededMb * 1024L * 1024) throw IOException("the phone needs about $spaceNeededMb MB of free space")
        val whole = AppUpdate.fetch(release.url, archive) { done, total ->
          if (run == mine) set(app, State("downloading", done, total))
          run == mine
        }
        if (!whole) return@execute
        set(app, State("unpacking"))
        if (NpmPackage.sha512(archive) != release.sha512) {
          archive.delete()
          throw IOException("the download is damaged")
        }
        var shown = 0L
        val done = archive.inputStream().use { input ->
          NpmPackage.unpack(input, fresh, ::place) { bytes ->
            if (run == mine && bytes - shown > 8_000_000L) { shown = bytes; set(app, State("unpacking", bytes)) }
            run == mine
          }
        }
        if (!done) return@execute
        unpacked(app, fresh)
        if (!File(fresh, program(app).relativeTo(installed(app)).path).isFile) throw IOException("the package looks different than expected")
        stop()
        installed(app).deleteRecursively()
        if (!fresh.renameTo(installed(app))) throw IOException("the files could not be saved")
        versionFile(app).writeText(release.version)
        archive.delete()
        if (run == mine) set(app, State("none"))
      } catch (t: Throwable) {
        if (run == mine) set(app, State("failed", error = t.message ?: t.javaClass.simpleName))
      } finally {
        fresh.deleteRecursively()
        if (awake.isHeld) awake.release()
      }
    }
  }

  fun cancel(context: Context) {
    run++
    set(context.applicationContext, State("none"))
  }

  /** Frees the space. Its own settings, chats and sign-in in the home folder stay, unless [everything]. */
  fun remove(context: Context, everything: Boolean) {
    val app = context.applicationContext
    run++
    stop()
    root(app).deleteRecursively()
    if (everything) ownFiles(OpenCodeServerService.homeDir(app)).forEach { it.deleteRecursively() }
    set(app, State("none"))
  }

  protected fun read(url: String): String {
    val c = URL(url).openConnection() as HttpURLConnection
    try {
      c.connectTimeout = 15_000
      c.readTimeout = 20_000
      if (c.responseCode != 200) throw IOException("the server answered ${c.responseCode}")
      return c.inputStream.bufferedReader().use { it.readText() }
    } finally {
      c.disconnect()
    }
  }

  // --- Running it ---

  private val lock = Any()
  @Volatile private var process: Process? = null
  @Volatile private var exitCode: Int? = null
  private var input: OutputStream? = null
  private val backlog = TerminalBacklog()
  private var rows = 40
  private var cols = 48
  private var screenUp = false
  @Volatile private var printed = 0L
  @Volatile private var printedAt = 0L
  private var network: ConnectivityManager.NetworkCallback? = null

  /** The terminal is there and empty. It gets what was printed before it, then everything new. */
  fun screenReady() {
    synchronized(lock) {
      // Another program may have been on it.
      Terminal.print("\u001bc".toByteArray() + backlog.replay())
      screenUp = true
    }
    redraw()
  }

  fun screenGone() = synchronized(lock) { screenUp = false }

  /** Programs draw themselves again when their window changes size. */
  private fun redraw() {
    val (r, c) = synchronized(lock) { rows to cols }
    frame('s', "${r - 1} $c".toByteArray())
    writer.execute { Thread.sleep(150) }
    frame('s', "$r $c".toByteArray())
  }

  fun start(context: Context, workDir: String, resume: Boolean) {
    val app = context.applicationContext
    if (!program(app).isFile) throw IllegalStateException("$title isn't downloaded yet")
    stop()
    val dir = File(workDir.ifBlank { OpenCodeServerService.defaultWorkDir(app) }).apply { mkdirs() }
      .takeIf { it.isDirectory && it.canRead() } ?: throw IllegalStateException("Can't open the folder $workDir. Allow file access, or choose another one.")
    link(File(root(app), "bin/bash"), lib(app, "libbash.so"))
    writeDns(app, null)
    val command = listOf(lib(app, "libptyrun.so").path, "$rows", "$cols") + command(app, dir, resume)
    val pb = ProcessBuilder(command).directory(dir).redirectErrorStream(true)
    pb.environment().putAll(surroundings(app) + environment(app))
    val proc = synchronized(lock) {
      backlog.clear()
      // Clears what the last run left on the screen.
      show("\u001bc".toByteArray())
      printed = 0
      exitCode = null
      pb.start().also { process = it; input = it.outputStream }
    }
    followNetwork(app)
    followLinks(app)
    changed(app)
    thread(isDaemon = true, name = id) { pump(app, proc) }
  }

  private fun pump(app: Context, proc: Process) {
    val awake = wakeLock(app, "opencode:$id")
    var renewed = 0L
    val buffer = ByteArray(32 * 1024)
    try {
      while (true) {
        val n = proc.inputStream.read(buffer)
        if (n < 0) break
        // It keeps drawing for as long as it works, and is quiet while it waits for the user.
        val now = System.currentTimeMillis()
        if (now - renewed > 20_000) { awake.acquire(90_000L); renewed = now }
        val bytes = buffer.copyOf(n)
        val current = synchronized(lock) { (process === proc).also { if (it) show(bytes) } }
        if (current) runCatching { printed(app, bytes) }
      }
    } catch (_: IOException) {
    }
    val code = runCatching { proc.waitFor() }.getOrDefault(-1)
    if (awake.isHeld) awake.release()
    val last = synchronized(lock) {
      if (process !== proc) return@synchronized false
      process = null
      input = null
      exitCode = code
      true
    }
    if (last) {
      stopFollowing(app)
      changed(app)
    }
  }

  private fun show(bytes: ByteArray) {
    printed += bytes.size
    printedAt = System.currentTimeMillis()
    backlog.add(bytes)
    if (screenUp) Terminal.print(bytes)
  }

  /** The user closed it. */
  fun close(context: Context) {
    val app = context.applicationContext
    stop()
    stopFollowing(app)
    changed(app)
  }

  private fun stop() {
    val old = synchronized(lock) {
      val p = process ?: return
      process = null
      // The helper hangs up on the program when this closes, as closing a terminal window does.
      runCatching { input?.close() }
      input = null
      p
    }
    if (!runCatching { old.waitFor(3, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false)) old.destroyForcibly()
  }

  private fun frame(type: Char, body: ByteArray) {
    writer.execute {
      runCatching {
        val to = synchronized(lock) { input } ?: return@execute
        for (part in body.asList().chunked(32 * 1024)) {
          to.write(byteArrayOf(type.code.toByte(), (part.size shr 8).toByte(), part.size.toByte()))
          to.write(part.toByteArray())
        }
        to.flush()
      }
    }
  }

  /** Keys, exactly as a terminal sends them. */
  fun keys(data: String) = frame('d', data.toByteArray())

  /** While it starts it keeps early text but drops Enter. It is ready once its first screen is drawn. */
  private fun awaitStart() {
    if (printed > FIRST_SCREEN && System.currentTimeMillis() - printedAt > 400) return
    val from = System.currentTimeMillis()
    while (printed < FIRST_SCREEN && System.currentTimeMillis() - from < 30_000 && synchronized(lock) { process } != null) Thread.sleep(50)
    if (System.currentTimeMillis() - from > 50) Thread.sleep(800)
  }

  /** A message, then Enter. */
  fun send(context: Context, text: String) {
    val app = context.applicationContext
    val clean = text.replace("\r\n", "\n").filter { it == '\n' || it == '\t' || it >= ' ' }
    writer.execute { awaitStart() }
    if (clean.isNotEmpty()) keys(if ('\n' in clean) "\u001b[200~$clean\u001b[201~" else clean)
    // Together with the text, Enter would count as part of a paste. A slow phone needs a while to take the text in.
    writer.execute {
      val sent = System.currentTimeMillis()
      while (clean.isNotEmpty() && printedAt < sent && System.currentTimeMillis() - sent < 3_000) Thread.sleep(30)
      Thread.sleep(250)
    }
    keys("\r")
    // As with the other chats: a new message lifts an earlier Stop.
    thread(isDaemon = true) { runCatching { Assistant.control(app, JSONObject().put("do", "resume")) } }
  }

  fun resize(newRows: Int, newCols: Int) {
    if (newRows < 5 || newCols < 10) return
    synchronized(lock) {
      if (rows == newRows && cols == newCols) return
      rows = newRows
      cols = newCols
    }
    frame('s', "$newRows $newCols".toByteArray())
  }

  // --- Its surroundings ---

  private fun openFile(app: Context) = File(app.cacheDir, "tmp/open-url-$id")
  protected fun dnsFile(app: Context) = File(root(app), "resolv.conf")

  private fun surroundings(app: Context): Map<String, String> {
    val env = OpenCodeServerService.sandboxEnv(app)
    return env + mapOf(
      "PATH" to "${File(root(app), "bin").path}:${env["PATH"]}",
      "TERM" to "xterm-256color",
      "COLORTERM" to "truecolor",
      "LANG" to "C.UTF-8",
      "SHELL" to lib(app, "libbash.so").path,
      "BROWSER" to lib(app, "libbrowser.so").path,
      "OPEN_URL_FILE" to openFile(app).path,
    )
  }

  /** The library folder moves with every update of this app. */
  protected fun link(at: File, to: File) {
    if (runCatching { Os.readlink(at.path) }.getOrNull() == to.path) return
    at.parentFile?.mkdirs()
    at.delete()
    Os.symlink(to.path, at.path)
  }

  /** A file with the key to the phone's tools in it. */
  protected fun secret(app: Context, name: String, text: String) = File(root(app), name).apply {
    if (!exists()) createNewFile()
    setReadable(false, false); setReadable(true, true); setWritable(false, false); setWritable(true, true)
    writeText(text)
  }

  protected fun opencodeConfig(app: Context) = File(OpenCodeServerService.configDir(app), "opencode.json").takeIf { it.isFile }?.readText()

  protected fun paths(app: Context, dir: File) =
    AgentEnvironment.Paths(OpenCodeServerService.homeDir(app).path, dir.path, Workspaces.isShared(dir), AssistantConfig.phoneControl(app))

  private fun connectivity(app: Context) = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

  /** Where to look up addresses: whatever the phone uses right now, also with a VPN. */
  private fun writeDns(app: Context, link: LinkProperties?) {
    val now = link ?: runCatching { connectivity(app).let { it.getLinkProperties(it.activeNetwork) } }.getOrNull()
    // Addresses that only work on one network card come last.
    val servers = now?.dnsServers.orEmpty().sortedBy { it is Inet6Address && it.isLinkLocalAddress }.mapNotNull { it.hostAddress }.take(3)
    AgentEnvironment.writeAtomic(dnsFile(app), AgentEnvironment.resolvConf(servers))
  }

  private fun followNetwork(app: Context) = synchronized(lock) {
    if (network != null) return@synchronized
    val callback = object : ConnectivityManager.NetworkCallback() {
      override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
        runCatching { writeDns(app, link) }
      }
    }
    if (runCatching { connectivity(app).registerDefaultNetworkCallback(callback) }.isSuccess) network = callback
  }

  @Volatile private var links: Thread? = null

  /** Opens the pages it asks for, which is how its sign-in works. */
  private fun followLinks(app: Context) {
    val file = openFile(app)
    file.delete()
    if (links?.isAlive == true) return
    links = thread(isDaemon = true, name = "$id-links") {
      while (process?.isAlive == true) {
        Thread.sleep(400)
        val url = runCatching { file.takeIf { it.isFile }?.readText()?.trim() }.getOrNull() ?: continue
        file.delete()
        open(app, url)
      }
    }
  }

  private fun stopFollowing(app: Context) = synchronized(lock) {
    network?.let { runCatching { connectivity(app).unregisterNetworkCallback(it) } }
    network = null
  }

  /** Only web pages: what it prints can come from anywhere. */
  fun open(app: Context, url: String) {
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
    if (uri.scheme != "https" && uri.scheme != "http") return
    runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
  }

  private fun wakeLock(app: Context, name: String) =
    (app.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, name).apply { setReferenceCounted(false) }

  companion object {
    /** More than the few codes they send before they draw anything. */
    private const val FIRST_SCREEN = 600L
    @Volatile var onChange: ((String, State) -> Unit)? = null
    val all by lazy { listOf(ClaudeCode, Codex) }
    fun of(id: String) = all.first { it.id == id }
  }
}
