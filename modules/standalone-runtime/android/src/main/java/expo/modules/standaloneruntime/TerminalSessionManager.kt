package expo.modules.standaloneruntime

import android.content.Context
import com.flyfishxu.kadb.shell.AdbShellPacket
import com.flyfishxu.kadb.shell.AdbShellStream
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object TerminalSessionManager {
  private interface SessionHandle {
    fun writeInput(data: String)
    fun interrupt()
    fun close()
  }

  private val sessions = ConcurrentHashMap<String, SessionHandle>()
  private val pool = Executors.newCachedThreadPool()

  fun startSession(
    context: Context,
    useAdb: Boolean,
    workDir: String,
    onOutput: (sessionId: String, stream: String, data: String) -> Unit,
    onExit: (sessionId: String, exitCode: Int) -> Unit,
  ): String {
    val sessionId = UUID.randomUUID().toString().take(12)

    // One writer thread per session: a shared pool could deliver lines out of order.
    val writer = Executors.newSingleThreadExecutor()

    if (useAdb) {
      val stream: AdbShellStream = AdbShellManager.openShellStream()
      val pidFile = "/data/local/tmp/.opencode-term-$sessionId"
      sessions[sessionId] = object : SessionHandle {
        override fun writeInput(data: String) {
          writer.execute { runCatching { stream.write(data) } }
        }
        override fun interrupt() {
          pool.execute { runCatching { AdbShellManager.exec("pkill -INT -P \$(cat $pidFile)", 5) } }
        }
        override fun close() {
          runCatching { stream.close() }
          writer.shutdown()
          pool.execute { runCatching { AdbShellManager.exec("rm -f $pidFile", 5) } }
        }
      }

      pool.execute {
        var exitCode = 0
        val out = Utf8Stream()
        val err = Utf8Stream()
        try {
          val cd = if (workDir.isBlank()) "" else "cd ${DeviceTools.quote(workDir)} 2>/dev/null || cd /sdcard; "
          stream.write("echo \$\$ > $pidFile; ${cd}id; pwd\n")
          while (true) {
            when (val pkt = stream.read()) {
              is AdbShellPacket.StdOut -> out.decode(pkt.payload).let { if (it.isNotEmpty()) onOutput(sessionId, "stdout", it) }
              is AdbShellPacket.StdError -> err.decode(pkt.payload).let { if (it.isNotEmpty()) onOutput(sessionId, "stderr", it) }
              is AdbShellPacket.Exit -> {
                exitCode = pkt.payload.firstOrNull()?.toInt() ?: 0
                break
              }
              else -> break
            }
          }
        } catch (t: Throwable) {
          if (sessions.containsKey(sessionId)) {
            onOutput(sessionId, "stderr", "\n[Device shell closed: ${t.message ?: "disconnected"}]\n")
          }
          exitCode = -1
        } finally {
          sessions.remove(sessionId)?.close()
          onExit(sessionId, exitCode)
        }
      }
      return sessionId
    }

    val dir = File(workDir.ifBlank { OpenCodeServerService.defaultWorkDir(context) }).apply { mkdirs() }
    val env = OpenCodeServerService.sandboxEnv(context)
    val pidFile = File(env.getValue("TMPDIR"), "term-$sessionId.pid")
    // exec keeps the pid, which is how Ctrl+C finds what the shell is running:
    // there is no tty here, so writing 0x03 to its stdin would do nothing.
    val pb = ProcessBuilder("/system/bin/sh", "-c", "echo \$\$ > ${DeviceTools.quote(pidFile.path)}; exec /system/bin/sh -i")
      .directory(if (dir.isDirectory) dir else File(OpenCodeServerService.defaultWorkDir(context)))
      .redirectErrorStream(true)
    pb.environment().putAll(env)
    pb.environment()["TERM"] = "dumb"
    val proc = pb.start()
    val stdin: OutputStream = proc.outputStream

    sessions[sessionId] = object : SessionHandle {
      override fun writeInput(data: String) {
        writer.execute {
          runCatching {
            stdin.write(data.toByteArray(Charsets.UTF_8))
            stdin.flush()
          }
        }
      }
      override fun interrupt() {
        pool.execute {
          runCatching {
            val pid = pidFile.readText().trim().toInt()
            ProcessBuilder("/system/bin/pkill", "-INT", "-P", pid.toString()).start().waitFor()
          }
        }
      }
      override fun close() {
        runCatching { stdin.close() }
        runCatching { proc.destroyForcibly() }
        writer.shutdown()
        pidFile.delete()
      }
    }

    pool.execute {
      val buf = ByteArray(4096)
      val decoder = Utf8Stream()
      try {
        while (true) {
          val n = proc.inputStream.read(buf)
          if (n < 0) break
          val text = decoder.decode(buf, n)
          if (text.isNotEmpty()) onOutput(sessionId, "stdout", text)
        }
      } catch (_: Throwable) {
      }
      val code = runCatching { proc.waitFor() }.getOrDefault(-1)
      sessions.remove(sessionId)?.close()
      onExit(sessionId, code)
    }

    return sessionId
  }

  fun sendInput(sessionId: String, data: String): Boolean {
    val h = sessions[sessionId] ?: return false
    if (data == "\u0003") h.interrupt() else h.writeInput(data)
    return true
  }

  fun stopSession(sessionId: String): Boolean {
    val h = sessions.remove(sessionId) ?: return false
    h.close()
    return true
  }
}
