package expo.modules.standaloneruntime

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import expo.modules.kotlin.Promise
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

  private var dictation: Promise? = null

  private fun isDefaultAssistant(app: Context) =
    Build.VERSION.SDK_INT >= 29 && (app.getSystemService(Context.ROLE_SERVICE) as android.app.role.RoleManager).isRoleHeld(ASSISTANT_ROLE)

  private fun phoneControl(): Map<String, Any?> {
    val app = ctx()
    val saved = AssistantConfig.read(app)
    val mode = AssistantConfig.phoneMode(saved)
    val live = Assistant.control(app, JSONObject().put("set", AssistantConfig.controlSettings(saved).put("model", AssistantConfig.modelKey(saved))))
    val helper = live?.optBoolean("helper") == true
    return mapOf(
      "mode" to mode,
      "unattended" to saved.optBoolean("unattended"),
      "skipApprovals" to saved.optBoolean("skipApprovals"),
      // The helper keeps its own copy, which it loses if the phone's temporary folder is cleared.
      // While it still has to ask, being allowed to draw the bar is part of the question.
      "ready" to (helper && mode != ControlState.OFF && (mode == ControlState.ASK || Settings.canDrawOverlays(app))),
      "helper" to helper,
      "vision" to live?.opt("vision")?.takeIf { it is Boolean },
      "speak" to saved.optBoolean("speak", true),
      "quickThinking" to saved.optBoolean("quickThinking", true),
      "skipAnimations" to saved.optBoolean("skipAnimations"),
      "calibration" to saved.optJSONObject("tuning")?.let { t ->
        mapOf(
          "at" to t.optLong("at").toDouble(), "readMs" to t.optInt("readMs"), "reactionMs" to t.optInt("reactionMs"), "animationMs" to t.optInt("animationMs"),
          "corrected" to !Tuning.from(t).straight,
        )
      },
      "speed" to live?.optJSONObject("speed")?.let { mapOf("turns" to it.optInt("turns"), "aiMs" to it.optInt("aiMs"), "phoneMs" to it.optInt("phoneMs")) },
      "isDefaultAssistant" to isDefaultAssistant(app),
    )
  }

  override fun definition() = ModuleDefinition {
    Name("StandaloneRuntime")

    // From Android, not from the bundled script: the two can disagree.
    Constant("appVersion") { AppUpdate.versionName(ctx()) }

    Events("onTerminalOutput", "onTerminalExit", "onUpdate", "onProgram")

    OnCreate {
      AppUpdate.onChange = { sendEvent("onUpdate", it.toMap()) }
      runCatching { AppUpdate.cleanUp(ctx()) }
      HostedProgram.onChange = { id, state -> sendEvent("onProgram", state.toMap() + ("id" to id)) }
    }

    View(TerminalView::class) {
      Prop("program") { view: TerminalView, id: String -> view.program = id }
      Prop("colors") { _: TerminalView, json: String -> Terminal.setColors(json) }
    }

    AsyncFunction("getProgram") Coroutine { id: String -> withContext(Dispatchers.IO) { HostedProgram.of(id).state(ctx()).toMap() } }

    AsyncFunction("installProgram") { id: String -> HostedProgram.of(id).install(ctx()) }

    AsyncFunction("cancelProgram") { id: String -> HostedProgram.of(id).cancel(ctx()) }

    AsyncFunction("removeProgram") Coroutine { id: String, everything: Boolean -> withContext(Dispatchers.IO) { HostedProgram.of(id).remove(ctx(), everything) } }

    AsyncFunction("startProgram") Coroutine { id: String, workDir: String, resume: Boolean -> withContext(Dispatchers.IO) { HostedProgram.of(id).start(ctx(), workDir, resume) } }

    AsyncFunction("closeProgram") Coroutine { id: String -> withContext(Dispatchers.IO) { HostedProgram.of(id).close(ctx()) } }

    AsyncFunction("sendProgram") { id: String, text: String -> HostedProgram.of(id).send(ctx(), text) }

    AsyncFunction("keyProgram") { id: String, keys: String -> HostedProgram.of(id).keys(keys) }

    AsyncFunction("readTerminal") { promise: Promise -> Terminal.readText { promise.resolve(it) } }

    AsyncFunction("codexPictures") Coroutine { -> withContext(Dispatchers.IO) { Codex.pictures(ctx()) } }

    AsyncFunction("saveCodexPicture") Coroutine { path: String -> withContext(Dispatchers.IO) { Codex.savePicture(ctx(), path) } }

    AsyncFunction("downloadUpdate") { url: String, version: String -> AppUpdate.download(ctx(), url, version) }

    AsyncFunction("installUpdate") { AppUpdate.install(ctx()) }

    AsyncFunction("cancelUpdate") { AppUpdate.cancel() }

    OnActivityEntersForeground { AgentAlerts.appOpen = true }
    OnActivityEntersBackground { AgentAlerts.appOpen = false }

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

    AsyncFunction("setAgentBusy") Coroutine { busy: Boolean ->
      withContext(Dispatchers.IO) {
        OpenCodeServerService.setAgentBusy(ctx(), busy)
        // The chat is done, so the bar over other apps has nothing left to show.
        if (!busy && AssistantConfig.phoneControl(ctx()) && Assistant.state.phase != Assistant.Phase.WORKING) Assistant.control(ctx(), JSONObject().put("do", "finish"))
      }
    }

    // --- Phone control ---

    AsyncFunction("getPhoneControl") Coroutine { ->
      withContext(Dispatchers.IO) { phoneControl() }
    }

    /** off, ask or always. Always also allows drawing over other apps, which the bar with the Stop button needs. */
    AsyncFunction("setPhoneControl") Coroutine { mode: String ->
      withContext(Dispatchers.IO) {
        val app = ctx()
        require(mode in listOf(ControlState.OFF, ControlState.ASK, ControlState.ALWAYS)) { "Unknown mode $mode" }
        if (mode == ControlState.ALWAYS) {
          check(AdbShellManager.ensureConnected()) { "Turn on phone access first" }
          Assistant.prepareBar(app)?.let { throw IllegalStateException(it) }
        }
        val reply = Assistant.control(app, JSONObject().put("do", if (mode == ControlState.OFF) "stop" else "resume").put("set", JSONObject().put("mode", mode)))
        check(mode != ControlState.ALWAYS || reply?.optBoolean("helper") == true) { "Phone access is still starting. Wait a few seconds and try again. If this stays, turn phone access off and on." }
        AssistantConfig.update(app) { it.put("phoneMode", mode) }
        phoneControl()
      }
    }

    /** Pay, delete and install without asking first. */
    AsyncFunction("setPhoneUnattended") Coroutine { on: Boolean ->
      withContext(Dispatchers.IO) {
        AssistantConfig.update(ctx()) { it.put("unattended", on) }
        phoneControl()
      }
    }

    /** Measure touches and timing on a page of our own. Takes the screen for some seconds. */
    AsyncFunction("calibratePhoneControl") Coroutine { ->
      withContext(Dispatchers.IO) {
        val app = ctx()
        val done = ShellHelper.calibrate(OpenCodeServerService.bridgeToken(app)) ?: throw IllegalStateException("Phone access is still starting. Wait a few seconds and try again.")
        if (done.has("error")) throw IllegalStateException(done.getString("error"))
        AssistantConfig.update(app) { it.put("tuning", done.getJSONObject("tuning")).put("skipAnimations", done.getBoolean("skipAnimations")) }
        phoneControl()
      }
    }

    /** Which model and project the assistant uses, and whether it talks. Only the given keys change. */
    AsyncFunction("setAssistantOptions") Coroutine { json: String ->
      withContext(Dispatchers.IO) {
        val change = JSONObject(json)
        AssistantConfig.update(ctx()) { saved -> listOf("model", "directory", "speak", "alerts", "skipApprovals", "quickThinking", "skipAnimations").filter { change.has(it) }.forEach { saved.put(it, change.get(it)) } }
      }
    }

    /**
     * A chat in the app is sending something, and may use the phone for it. An
     * earlier Stop is over, and this is the model to test. JSON with session,
     * directory, agent and model: enough to carry the chat on over other apps.
     */
    AsyncFunction("preparePhoneControl") Coroutine { json: String ->
      withContext(Dispatchers.IO) {
        val chat = JSONObject(json)
        val quick = chat.optString("quick").takeIf { it.isNotEmpty() && AssistantConfig.read(ctx()).optBoolean("quickThinking", true) }
        val sender = Assistant.Chat(chat.getString("session"), chat.optString("directory"), chat.optString("agent").ifEmpty { "build" }, chat.optJSONObject("model"), quick)
        Assistant.expect(sender)
        Assistant.control(ctx(), JSONObject().put("do", "resume").put("chat", sender.json).put("set", JSONObject().put("model", AssistantConfig.modelKey(chat)))) != null
      }
    }

    AsyncFunction("forgetPhoneVision") Coroutine { ->
      withContext(Dispatchers.IO) {
        Assistant.control(ctx(), JSONObject().put("set", JSONObject().put("forgetVision", true)))
        phoneControl()
      }
    }

    AsyncFunction("clearAlert") { session: String ->
      AgentAlerts.clear(ctx(), session)
    }

    AsyncFunction("openAssistant") { listen: Boolean ->
      AssistantActivity.open(ctx(), listen)
    }

    /** True when it is done. False when Android's own settings page was opened instead. */
    AsyncFunction("makeDefaultAssistant") Coroutine { ->
      withContext(Dispatchers.IO) {
        val app = ctx()
        if (Build.VERSION.SDK_INT >= 29 && AdbShellManager.ensureConnected()) {
          AdbShellManager.exec("cmd role add-role-holder $ASSISTANT_ROLE ${app.packageName}", 20)
          if (isDefaultAssistant(app)) return@withContext true
        }
        app.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        false
      }
    }

    /** Asks Android to add the quick settings button. False when this version can't. */
    AsyncFunction("addAssistantTile") {
      if (Build.VERSION.SDK_INT < 33) {
        false
      } else {
        val app = ctx()
        (app.getSystemService(Context.STATUS_BAR_SERVICE) as android.app.StatusBarManager).requestAddTileService(
          android.content.ComponentName(app, AssistantTile::class.java), app.getString(R.string.oc_assistant),
          android.graphics.drawable.Icon.createWithResource(app, R.drawable.oc_mic), app.mainExecutor,
        ) { }
        true
      }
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

    // --- What Android has to allow ---

    /** Keep a chat in a small window over other apps, and go back to the app that was open before. False when Android's permission is missing. */
    AsyncFunction("floatChat") { json: String ->
      val app = ctx()
      if (!Settings.canDrawOverlays(app)) {
        Assistant.openOverlaySettings(app)
        return@AsyncFunction false
      }
      FloatingChat.open(app, JSONObject(json))
      appContext.currentActivity?.let { a -> a.runOnUiThread { a.moveTaskToBack(true) } }
      true
    }

    AsyncFunction("getPermissions") {
      val app = ctx()
      mapOf(
        "notifications" to (app.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).areNotificationsEnabled(),
        "microphone" to (app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED),
        "overlay" to Settings.canDrawOverlays(app),
      )
    }

    AsyncFunction("openOverlaySettings") {
      Assistant.openOverlaySettings(ctx())
    }

    /** The phone's own voice pop-up, for when no voice service works from inside the app. Null when closed without a word. */
    AsyncFunction("dictate") { promise: Promise ->
      dictation?.resolve(null)
      dictation = promise
      val shown = runCatching { appContext.currentActivity!!.startActivityForResult(VoiceTyping.dialog(), VoiceTyping.REQUEST) }
      if (shown.isFailure) {
        dictation = null
        promise.reject("NO_VOICE", "This phone has no voice typing", shown.exceptionOrNull())
      }
    }

    OnActivityResult { _, (requestCode, _, data) ->
      if (requestCode == VoiceTyping.REQUEST) {
        dictation?.resolve(VoiceTyping.words(data))
        dictation = null
      }
    }

    AsyncFunction("installVoiceTyping") {
      VoiceTyping.install(ctx())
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

    AsyncFunction("saveMcpConfig") { name: String, type: String, target: String, enabled: Boolean, headers: Map<String, String>? ->
      val cleanName = name.trim()
      require(cleanName.isNotEmpty()) { "MCP name cannot be empty" }
      val file = File(OpenCodeServerService.configDir(ctx()), "opencode.json")
      val existing = if (file.isFile) file.readText() else null
      AgentEnvironment.writeAtomic(file, AgentEnvironment.upsertMcp(existing, cleanName, type, target, enabled, headers))
      true
    }

    AsyncFunction("saveProviderConfig") { id: String, json: String? ->
      require(Regex("pc-[a-z]+").matches(id)) { "Unknown provider $id" }
      val file = File(OpenCodeServerService.configDir(ctx()), "opencode.json")
      AgentEnvironment.writeAtomic(file, AgentEnvironment.upsertProvider(if (file.isFile) file.readText() else null, id, json?.let { JSONObject(it) }))
      true
    }

    AsyncFunction("getLocalProviders") {
      val file = File(OpenCodeServerService.configDir(ctx()), "opencode.json")
      AgentEnvironment.localProviders(if (file.isFile) file.readText() else null)
    }

    AsyncFunction("findOnNetwork") Coroutine { ports: List<Int> ->
      withContext(Dispatchers.IO) { LanScan.find(ports) }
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


    AsyncFunction("getDirectExitIp") Coroutine { timeoutMs: Int ->
      withContext(Dispatchers.IO) {
        ProxyProbe.getDirectExitIp(timeoutMs)
      }
    }

    AsyncFunction("findWorkingProxy") Coroutine { candidates: List<String>, excludedIps: List<String>, timeoutMs: Int ->
      withContext(Dispatchers.IO) {
        ProxyProbe.findWorkingProxy(candidates, excludedIps, timeoutMs)
      }
    }


    AsyncFunction("getEgressInfo") Coroutine { warpProxyUrl: String ->
      val context = ctx()
      withContext(Dispatchers.IO) {
        val warp = EgressManager.checkLocalWarpProxy(warpProxyUrl)
        mapOf(
          "isCellular" to EgressManager.isCellularActive(context),
          "deviceShellConnected" to AdbShellManager.isConnected(),
          "warpReachable" to (warp["reachable"] == true),
          "warpProxy" to warp["proxy"],
          "warpExitIp" to warp["exitIp"],
          "warpLatencyMs" to warp["latencyMs"],
        )
      }
    }

    AsyncFunction("cycleAirplaneMode") Coroutine { oldIp: String? ->
      withContext(Dispatchers.IO) {
        EgressManager.cycleAirplaneMode(oldIp)
      }
    }

    AsyncFunction("resetWarpRegistration") Coroutine { ->
      withContext(Dispatchers.IO) {
        EgressManager.resetWarpRegistration()
      }
    }

    AsyncFunction("restartWarpApp") Coroutine { ->
      withContext(Dispatchers.IO) {
        EgressManager.restartWarpApp()
      }
    }

    AsyncFunction("pullFileAdb") Coroutine { remotePath: String, localPath: String ->
      withContext(Dispatchers.IO) {
        AdbShellManager.pullFile(remotePath, localPath)
      }
    }
  }

  private companion object {
    const val ASSISTANT_ROLE = "android.app.role.ASSISTANT"
  }
}
