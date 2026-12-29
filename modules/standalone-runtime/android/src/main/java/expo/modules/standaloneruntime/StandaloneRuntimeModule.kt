package expo.modules.standaloneruntime

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import org.json.JSONObject

class StandaloneRuntimeModule : Module() {
  private fun ctx(): Context =
    appContext.reactContext ?: throw IllegalStateException("React context unavailable")

  override fun definition() = ModuleDefinition {
    Name("StandaloneRuntime")

    Events("onTerminalOutput", "onTerminalExit")

    AsyncFunction("getRuntimeInfo") {
      val context = ctx()
      val binary = OpenCodeServerService.findBinary(context)
      mapOf(
        "binaryFound" to (binary != null),
        "binaryPath" to binary?.absolutePath,
        "nativeLibDir" to context.applicationInfo.nativeLibraryDir,
        "workspaceDir" to OpenCodeServerService.defaultWorkDir(context),
        "arch" to (Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"),
        "sdkInt" to Build.VERSION.SDK_INT
      )
    }

    AsyncFunction("startLocalServer") { port: Int, workDir: String, proxyUrl: String?, useAdbShell: Boolean, serverPassword: String? ->
      val context = ctx()
      val intent = Intent(context, OpenCodeServerService::class.java).apply {
        action = OpenCodeServerService.ACTION_START
        putExtra(OpenCodeServerService.EXTRA_PORT, port)
        putExtra(OpenCodeServerService.EXTRA_WORKDIR, workDir)
        putExtra(OpenCodeServerService.EXTRA_PROXY, proxyUrl)
        putExtra(OpenCodeServerService.EXTRA_USE_ADB, useAdbShell)
        putExtra(OpenCodeServerService.EXTRA_SERVER_PASSWORD, serverPassword)
      }
      OpenCodeServerService.clearError()
      try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          context.startForegroundService(intent)
        } else {
          context.startService(intent)
        }
      } catch (t: Throwable) {
        OpenCodeServerService.appendLog("[error] startForegroundService failed: ${t.message}")
      }
      OpenCodeServerService.getStatus()
    }

    AsyncFunction("stopLocalServer") Coroutine { ->
      withContext(Dispatchers.IO) {
        OpenCodeServerService.stopServer(ctx())
        OpenCodeServerService.getStatus()
      }
    }

    AsyncFunction("getServerStatus") Coroutine { ->
      withContext(Dispatchers.IO) { OpenCodeServerService.getStatus() }
    }

    AsyncFunction("getServerLogs") { limit: Int ->
      OpenCodeServerService.getLogs(limit)
    }

    // Everything that can block uses Coroutine + Dispatchers.IO. A plain
    // AsyncFunction runs on the one thread all Expo modules share, so a slow
    // command there would freeze storage, clipboard and every other native call.
    AsyncFunction("execCommand") Coroutine { command: String, workDir: String, useAdb: Boolean ->
      withContext(Dispatchers.IO) {
        val res = if (useAdb) {
          check(AdbShellManager.ensureConnected()) { "Phone access is not connected" }
          val cd = if (workDir.isNotBlank()) "cd ${DeviceTools.quote(workDir)} 2>/dev/null; " else ""
          AdbShellManager.exec(cd + command, 120)
        } else {
          val dir = File(workDir.ifBlank { OpenCodeServerService.defaultWorkDir(ctx()) }).apply { mkdirs() }
          LocalShell.run("/system/bin/sh", command, dir, OpenCodeServerService.sandboxEnv(ctx()), 120)
        }
        mapOf("exitCode" to res.exitCode, "stdout" to res.stdout, "stderr" to res.stderr)
      }
    }

    AsyncFunction("setAgentBusy") { busy: Boolean ->
      OpenCodeServerService.setAgentBusy(ctx(), busy)
    }

    // --- Workspaces ---

    AsyncFunction("listWorkspaces") Coroutine { ->
      withContext(Dispatchers.IO) { Workspaces.list(ctx()) }
    }

    AsyncFunction("createWorkspace") Coroutine { name: String, shared: Boolean ->
      withContext(Dispatchers.IO) { Workspaces.create(ctx(), name, shared) }
    }

    AsyncFunction("hasFileAccess") {
      Workspaces.hasFileAccess(ctx())
    }

    AsyncFunction("requestFileAccess") {
      Workspaces.openFileAccessSettings(ctx())
    }

    // --- Developer tools bundle (git, python3, gh, jq, rg, jadx, apktool) ---

    AsyncFunction("getDevToolsStatus") Coroutine { ->
      withContext(Dispatchers.IO) { DevTools.status(ctx()) }
    }

    AsyncFunction("installDevTools") Coroutine { ->
      withContext(Dispatchers.IO) { DevTools.install(ctx()) }
    }

    AsyncFunction("startAdbDiscovery") {
      val context = ctx()
      AdbShellManager.startDiscovery(context, withNotification = false)
    }

    AsyncFunction("startAdbPairingNotification") {
      val context = ctx()
      AdbShellManager.startDiscovery(context, withNotification = true)
    }

    AsyncFunction("stopAdbPairingNotification") {
      val context = ctx()
      AdbPairingNotification.cancel(context)
      AdbShellManager.stopDiscovery()
    }

    AsyncFunction("openDeveloperSettings") {
      val context = ctx()
      val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      try {
        context.startActivity(devIntent)
        true
      } catch (_: Throwable) {
        val fallback = Intent(Settings.ACTION_SETTINGS).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallback)
        false
      }
    }

    AsyncFunction("stopAdbDiscovery") {
      AdbShellManager.stopDiscovery()
    }

    AsyncFunction("getAdbDiscoveryState") {
      AdbShellManager.getDiscoveryState()
    }

    AsyncFunction("pairAdb") Coroutine { host: String, port: Int, pairingCode: String ->
      withContext(Dispatchers.IO) {
        AdbShellManager.ensureCertLoaded(ctx())
        AdbShellManager.pair(host, port, pairingCode)
      }
    }

    AsyncFunction("connectAdb") Coroutine { host: String, port: Int ->
      withContext(Dispatchers.IO) {
        AdbShellManager.init(ctx())
        AdbShellManager.ensureCertLoaded(ctx())
        AdbShellManager.connect(host, port)
      }
    }

    AsyncFunction("disconnectAdb") Coroutine { ->
      withContext(Dispatchers.IO) { AdbShellManager.disconnect() }
    }

    AsyncFunction("turnOnPhoneAccess") Coroutine { ->
      withContext(Dispatchers.IO) {
        AdbShellManager.init(ctx())
        AdbShellManager.turnOn()
      }
    }

    AsyncFunction("enableUsbDebugging") Coroutine { ->
      withContext(Dispatchers.IO) { AdbShellManager.enableUsbDebugging() }
    }

    // --- Running in the background ---

    AsyncFunction("isBackgroundAllowed") {
      (ctx().getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx().packageName)
    }

    AsyncFunction("requestBackground") {
      val app = Uri.parse("package:${ctx().packageName}")
      listOf(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
      ).any { page -> runCatching { ctx().startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }

    /** The app's own system page, where phone makers put their auto-start and battery switches. */
    AsyncFunction("openAppSettings") {
      val page = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx().packageName}"))
      ctx().startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      true
    }

    AsyncFunction("getAdbStatus") Coroutine { ->
      withContext(Dispatchers.IO) { AdbShellManager.getStatus() }
    }

    AsyncFunction("pushFileAdb") Coroutine { localPath: String, remotePath: String ->
      withContext(Dispatchers.IO) {
        AdbShellManager.pushFile(localPath, remotePath)
      }
    }


    AsyncFunction("getMcpsAndSkills") Coroutine { ->
      withContext(Dispatchers.IO) {
        val config = OpenCodeServerService.configDir(ctx())
        val file = File(config, "opencode.json")
        val skills = File(config, "skills").listFiles().orEmpty()
          .filter { File(it, "SKILL.md").isFile }
          .sortedBy { it.name }
          .map { mapOf("name" to it.name, "content" to File(it, "SKILL.md").readText()) }
        mapOf(
          "mcps" to AgentEnvironment.parseMcps(if (file.isFile) file.readText() else null),
          "skills" to skills,
        )
      }
    }

    AsyncFunction("saveMcpConfig") { name: String, type: String, target: String, enabled: Boolean ->
      val cleanName = name.trim()
      require(cleanName.isNotEmpty()) { "MCP name cannot be empty" }
      val file = File(OpenCodeServerService.configDir(ctx()), "opencode.json")
      val existing = if (file.isFile) file.readText() else null
      AgentEnvironment.writeAtomic(file, AgentEnvironment.upsertMcp(existing, cleanName, type, target, enabled))
      true
    }

    AsyncFunction("deleteMcpConfig") { name: String ->
      val file = File(OpenCodeServerService.configDir(ctx()), "opencode.json")
      if (file.isFile) {
        val root = JSONObject(file.readText())
        root.optJSONObject("mcp")?.remove(name.trim())
        AgentEnvironment.writeAtomic(file, root.toString(2))
      }
      true
    }

    AsyncFunction("saveSkill") { name: String, content: String ->
      val context = ctx()
      val safeName = name.trim().replace(Regex("[^a-zA-Z0-9._-]"), "-")
      require(safeName.isNotEmpty()) { "Skill name cannot be empty" }
      val skillDir = File(context.filesDir, "home/.config/opencode/skills/$safeName").apply { mkdirs() }
      File(skillDir, "SKILL.md").writeText(content)
      true
    }

    AsyncFunction("deleteSkill") { name: String ->
      val context = ctx()
      val safeName = name.trim().replace(Regex("[^a-zA-Z0-9._-]"), "-")
      val skillDir = File(context.filesDir, "home/.config/opencode/skills/$safeName")
      skillDir.deleteRecursively()
      true
    }


    AsyncFunction("startTerminalSession") Coroutine { useAdb: Boolean, workDir: String ->
      val context = ctx()
      withContext(Dispatchers.IO) {
        TerminalSessionManager.startSession(
          context = context,
          useAdb = useAdb,
          workDir = workDir,
          onOutput = { sessionId, stream, data ->
            sendEvent("onTerminalOutput", mapOf("sessionId" to sessionId, "stream" to stream, "data" to data))
          },
          onExit = { sessionId, exitCode ->
            sendEvent("onTerminalExit", mapOf("sessionId" to sessionId, "exitCode" to exitCode))
          }
        )
      }
    }

    AsyncFunction("sendTerminalInput") { sessionId: String, data: String ->
      TerminalSessionManager.sendInput(sessionId, data)
    }

    AsyncFunction("stopTerminalSession") { sessionId: String ->
      TerminalSessionManager.stopSession(sessionId)
    }

    AsyncFunction("pullFileAdb") Coroutine { remotePath: String, localPath: String ->
      withContext(Dispatchers.IO) {
        AdbShellManager.pullFile(remotePath, localPath)
      }
    }
  }
}
