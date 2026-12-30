package expo.modules.standaloneruntime

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/**
 * One conversation with the assistant. It outlives the panel: the panel closes
 * so the agent can use the screen, and the bar takes over showing progress.
 */
object Assistant {
  enum class Phase { IDLE, WORKING, DONE, FAILED }

  /**
   * [turns] is the conversation so far, without the [reply] being written. A
   * chat from the app that started using the phone is [chat]; without one this
   * is the assistant's own conversation.
   */
  class State(
    val phase: Phase = Phase.IDLE,
    val turns: List<AssistantClient.Turn> = emptyList(),
    val reply: String = "",
    val session: String? = null,
    val chat: Chat? = null,
  )

  /** A chat in the app: which one, and how it talks. */
  class Chat(val session: String, val directory: String, val agent: String, val model: JSONObject?, /** Its lightest thinking, if it may use that. */ val quick: String? = null) {
    val json get() = JSONObject().put("session", session).put("model", model ?: JSONObject.NULL).put("quick", quick.orEmpty())
  }

  @Volatile var state = State()
    private set

  /** The panel while it is on screen. */
  @Volatile var panel: AssistantActivity? = null

  /** A closing panel can stay around for ten seconds before Android tells it. It shows nothing by then. */
  val panelOpen get() = panel?.isFinishing == false

  private val main = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private val calls = Executors.newCachedThreadPool()
  private val listeners = LinkedHashSet<(State) -> Unit>()
  @Volatile private var client: AssistantClient? = null
  /** The chat that last sent something, which is the one that may start using the phone. */
  @Volatile private var candidate: Chat? = null
  @Volatile private var run = 0
  private var lastUsedAt = 0L
  private var voice: TextToSpeech? = null
  private var voiceReady = false

  fun listen(l: (State) -> Unit) { listeners.add(l); l(state) }
  fun unlisten(l: (State) -> Unit) { listeners.remove(l) }

  private fun set(next: State) {
    state = next
    main.post { listeners.toList().forEach { it(next) } }
  }

  /** Start over, unless the last exchange was moments ago and this is probably a follow-up. */
  fun openPanel() {
    hush()
    if (state.phase != Phase.WORKING && System.currentTimeMillis() - lastUsedAt > FOLLOW_UP_MS) set(State())
  }

  /** The user closed the chat pill: next time is a new conversation. */
  fun leave() {
    hush()
    if (state.phase != Phase.WORKING) set(State())
  }

  fun expect(chat: Chat) {
    candidate = chat
  }

  /**
   * The phone is in use. If that is a chat from the app, carry it on here, so
   * the user can follow it and talk to it from wherever they are.
   */
  fun adopt(context: Context) {
    val chat = candidate ?: return
    candidate = null
    if (state.phase == Phase.WORKING) return
    val app = context.applicationContext
    val mine = ++run
    set(State(Phase.WORKING, emptyList(), "", chat.session, chat))
    worker.execute {
      follow(app, mine, false) { c ->
        // What is being written now shows as the reply, not as part of the past.
        val said = c.transcript(chat.session)
        set(State(Phase.WORKING, if (said.lastOrNull()?.mine == false) said.dropLast(1) else said, "", chat.session, chat))
        chat.session
      }
    }
  }

  fun send(context: Context, text: String, aloud: Boolean) {
    val app = context.applicationContext
    val mine = ++run
    val before = state
    hush()
    val said = before.turns + listOfNotNull(before.reply.takeIf { it.isNotBlank() && before.phase != Phase.FAILED }?.let { AssistantClient.Turn(false, it) })
    set(State(Phase.WORKING, said + AssistantClient.Turn(true, text), "", before.session, before.chat))
    worker.execute {
      follow(app, mine, aloud) { c ->
        val config = AssistantConfig.read(app)
        val model = before.chat?.model ?: config.optJSONObject("model")
        control(
          app,
          JSONObject().put("do", "resume").put("set", JSONObject().put("model", AssistantConfig.modelKey(JSONObject().put("model", model ?: JSONObject.NULL))))
            // The assistant's own conversation always thinks lightly.
            .put("chat", before.chat?.json ?: JSONObject()),
        )
        val session = before.session ?: c.create(model)
        set(State(Phase.WORKING, state.turns, "", session, before.chat))
        c.send(session, text, model, before.chat?.agent ?: AssistantClient.AGENT)
        session
      }
    }
  }

  /** Get something going with [start], then keep [state] up to date until it is done. */
  private fun follow(app: Context, mine: Int, aloud: Boolean, start: (AssistantClient) -> String) {
    try {
      val reply = exchange(app, mine, start) ?: return
      set(State(Phase.DONE, state.turns, reply, state.session, state.chat))
      deliver(app, reply)
      if (aloud && AssistantConfig.read(app).optBoolean("speak", true)) say(app, AssistantClient.speakable(reply))
    } catch (t: Throwable) {
      if (mine == run) {
        val problem = t.message ?: "Something went wrong."
        set(State(Phase.FAILED, state.turns, problem, state.session, state.chat))
        deliver(app, problem)
      }
    } finally {
      lastUsedAt = System.currentTimeMillis()
      if (mine == run) {
        control(app, JSONObject().put("do", "finish"))
        OpenCodeServerService.setAgentBusy(app, false)
      }
    }
  }

  /** Whoever asked may be anywhere by now: the panel or the bar shows the reply, else it is a notification. */
  private fun deliver(app: Context, reply: String) {
    // Looking at the chat itself, they see the reply already.
    main.post { if (!panelOpen && !AgentAlerts.onScreen() && ControlBar.live?.showsReplies != true && FloatingChat.live?.shows(state.session.orEmpty()) != true) AgentAlerts.reply(app, AssistantClient.speakable(reply)) }
  }

  private fun exchange(app: Context, mine: Int, start: (AssistantClient) -> String): String? {
    val config = AssistantConfig.read(app)
    if (AssistantConfig.phoneMode(config) == ControlState.OFF) throw AssistantClient.Failed("Phone control is off. Turn it on in Settings > Phone control.")
    OpenCodeServerService.setAgentBusy(app, true)
    val c = connect(app, config, state.chat?.directory, mine) ?: return null
    client = c
    val session = start(c)

    var quietSince = System.currentTimeMillis()
    var failures = 0
    while (mine == run) {
      // Often enough to read along; slower when nobody does, to leave the phone to the task.
      Thread.sleep(if (panelOpen || ControlBar.live?.talking == true) 250 else 700)
      val p = try {
        c.progress(session).also { failures = 0 }
      } catch (t: Throwable) {
        if (++failures > 20) throw t
        continue
      }
      if (mine != run) return null
      if (p.error != null && p.done) throw AssistantClient.Failed(p.error)
      if (p.done) return p.reply.ifEmpty { "Done." }
      if (p.reply != state.reply) {
        quietSince = System.currentTimeMillis()
        set(State(Phase.WORKING, state.turns, p.reply, session, state.chat))
      }
      if (System.currentTimeMillis() - quietSince > GIVE_UP_MS) throw AssistantClient.Failed("No answer after 10 minutes, so I stopped waiting.")
    }
    return null
  }

  /** Reach the engine, starting it when the app isn't running. */
  private fun connect(app: Context, config: JSONObject, directory: String?, mine: Int): AssistantClient? {
    val port = config.optInt("port", 4096)
    val c = AssistantClient("http://127.0.0.1:$port", config.optString("password"), directory ?: config.optString("directory").ifEmpty { config.optString("workDir") })
    if (c.ready()) return c
    if (config.optString("password").isEmpty()) throw AssistantClient.Failed("Open the app once first, so it can set up the engine.")
    val intent = Intent(app, OpenCodeServerService::class.java).setAction(OpenCodeServerService.ACTION_START)
      .putExtra(OpenCodeServerService.EXTRA_PORT, port)
      .putExtra(OpenCodeServerService.EXTRA_WORKDIR, config.optString("workDir"))
      .putExtra(OpenCodeServerService.EXTRA_PROXY, config.optString("proxy"))
      .putExtra(OpenCodeServerService.EXTRA_USE_ADB, config.optBoolean("useAdb"))
      .putExtra(OpenCodeServerService.EXTRA_SERVER_PASSWORD, config.optString("password"))
    if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
    val deadline = System.currentTimeMillis() + 90_000
    while (mine == run && System.currentTimeMillis() < deadline) {
      if (c.ready()) return c
      Thread.sleep(400)
    }
    if (mine != run) return null
    throw AssistantClient.Failed("The engine didn't start. Open the app to see why.")
  }

  /** The Stop button: the tools stop at once, then the model is told. */
  fun stop(context: Context) {
    val app = context.applicationContext
    run++
    hush()
    val session = state.session
    val c = client
    val was = state
    calls.execute {
      control(app, JSONObject().put("do", "stop"))
      if (session != null) runCatching { c?.stop(session) }
      OpenCodeServerService.setAgentBusy(app, false)
    }
    lastUsedAt = System.currentTimeMillis()
    if (was.phase == Phase.WORKING) set(State(Phase.DONE, was.turns, "Stopped.", session, was.chat))
  }

  fun control(context: Context, request: JSONObject): JSONObject? = ShellHelper.control(OpenCodeServerService.bridgeToken(context), request)

  /**
   * What the bar with the Stop button needs: drawing over other apps, which the
   * shell can allow, and notifications for the screens where Android hides it.
   * Null when all is well, else what is missing.
   */
  fun prepareBar(app: Context): String? {
    val notices = app.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
    if (!notices.areNotificationsEnabled()) return "Allow notifications for this app first. On some screens that is the only place Android lets the Stop button show."
    if (Settings.canDrawOverlays(app)) return null
    // Works whether the tools run in the helper or in the app. Some makers ignore it without a word.
    runCatching { AdbShellManager.exec("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow", 20) }
      .onSuccess { if (it.exitCode != 0) OpenCodeServerService.appendLog("[phone] Overlay not allowed by the shell: ${DeviceTools.formatResult(it).trim().take(300)}") }
      .onFailure { OpenCodeServerService.appendLog("[phone] Overlay not allowed by the shell: ${it.message}") }
    // The setting takes a moment to reach this process.
    repeat(10) { if (Settings.canDrawOverlays(app)) return null; Thread.sleep(100) }
    openOverlaySettings(app)
    return "Your phone wants you to allow this yourself. On the page that just opened, turn on “Display over other apps” for OpenCode, then come back and try again. " +
      "If the switch is greyed out, open the app's info page, tap the three dots and choose “Allow restricted settings”."
  }

  /** Android's own switch. Newer versions show the list of apps, not this app's page. */
  fun openOverlaySettings(app: Context): Boolean = listOf(
    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${app.packageName}")),
    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${app.packageName}")),
  ).any { runCatching { app.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }

  // --- Voice ---

  /** The last things said out loud, to tell the user's voice from our own. */
  @Volatile var spoken = ""
    private set
  private val waiting = mutableListOf<String>()

  /** Main thread only. */
  val speaking get() = waiting.isNotEmpty() || voiceReady && runCatching { voice?.isSpeaking }.getOrNull() == true

  private var amplifier: LoudnessEnhancer? = null
  private var voiceSession = 0

  /** Speech engines are quiet next to music, and full volume is all Android offers them. This amplifies the voice alone, without distorting it. */
  private fun loud(context: Context): Bundle {
    if (amplifier == null) runCatching {
      voiceSession = (context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager).generateAudioSessionId()
      amplifier = LoudnessEnhancer(voiceSession).apply { setTargetGain(BOOST_MB); enabled = true }
    }
    return Bundle().apply {
      putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f)
      if (amplifier != null) putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, voiceSession)
    }
  }

  /** [after] waits for what is being said now, instead of replacing it. */
  fun say(context: Context, text: String, after: Boolean = false) {
    if (text.isBlank()) return
    main.post {
      spoken = "$spoken $text".takeLast(1_500)
      if (voiceReady) { voice?.speak(text, if (after) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH, loud(context), "reply"); return@post }
      if (!after) waiting.clear()
      waiting.add(text)
      if (voice != null) return@post
      // Without a speech engine this fails before the constructor returns.
      var failed = false
      val made = TextToSpeech(context.applicationContext) { status ->
        voiceReady = status == TextToSpeech.SUCCESS
        if (voiceReady) voice?.apply { language = Locale.getDefault(); waiting.forEach { speak(it, TextToSpeech.QUEUE_ADD, loud(context), "reply") } } else { failed = true; voice = null }
        waiting.clear()
      }
      if (failed) runCatching { made.shutdown() } else voice = made
    }
  }

  fun hush() {
    main.post { waiting.clear(); runCatching { voice?.stop() } }
  }

  /** In hundredths of a decibel: about twice as loud to the ear. */
  private const val BOOST_MB = 1_000
  private const val FOLLOW_UP_MS = 10 * 60_000L
  private const val GIVE_UP_MS = 10 * 60_000L
}
