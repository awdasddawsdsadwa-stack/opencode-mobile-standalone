package expo.modules.standaloneruntime

import android.content.Context
import android.content.Intent
import android.os.Build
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

  class State(val phase: Phase = Phase.IDLE, val request: String = "", val reply: String = "", val session: String? = null)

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

  fun send(context: Context, text: String, aloud: Boolean) {
    val app = context.applicationContext
    val mine = ++run
    val session = state.session
    hush()
    set(State(Phase.WORKING, text, "", session))
    worker.execute {
      try {
        val reply = exchange(app, text, session, mine) ?: return@execute
        set(State(Phase.DONE, text, reply, state.session))
        deliver(app, reply)
        if (aloud && AssistantConfig.read(app).optBoolean("speak", true)) say(app, AssistantClient.speakable(reply))
      } catch (t: Throwable) {
        if (mine == run) {
          val problem = t.message ?: "Something went wrong."
          set(State(Phase.FAILED, text, problem, state.session))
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
  }

  /** Whoever asked may be anywhere by now: the panel or the bar shows the reply, else it is a notification. */
  private fun deliver(app: Context, reply: String) {
    main.post { if (!panelOpen && ControlBar.live?.showsReplies != true) AgentAlerts.reply(app, AssistantClient.speakable(reply)) }
  }

  private fun exchange(app: Context, text: String, previous: String?, mine: Int): String? {
    val config = AssistantConfig.read(app)
    if (AssistantConfig.phoneMode(config) == ControlState.OFF) throw AssistantClient.Failed("Phone control is off. Turn it on in Settings > Phone control.")
    val model = config.optJSONObject("model")
    OpenCodeServerService.setAgentBusy(app, true)
    val c = connect(app, config, mine) ?: return null
    client = c
    control(app, JSONObject().put("do", "resume").put("set", JSONObject().put("model", AssistantConfig.modelKey(config))))
    val session = previous ?: c.create(model)
    set(State(Phase.WORKING, text, "", session))
    c.send(session, text, model)

    var quietSince = System.currentTimeMillis()
    var failures = 0
    while (mine == run) {
      Thread.sleep(250)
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
        set(State(Phase.WORKING, text, p.reply, session))
      }
      if (System.currentTimeMillis() - quietSince > GIVE_UP_MS) throw AssistantClient.Failed("No answer after 10 minutes, so I stopped waiting.")
    }
    return null
  }

  /** Reach the engine, starting it when the app isn't running. */
  private fun connect(app: Context, config: JSONObject, mine: Int): AssistantClient? {
    val port = config.optInt("port", 4096)
    val c = AssistantClient("http://127.0.0.1:$port", config.optString("password"), config.optString("directory").ifEmpty { config.optString("workDir") })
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
    if (was.phase == Phase.WORKING) set(State(Phase.DONE, was.request, "Stopped.", session))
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
    val res = runCatching { ShellHelper.exec(OpenCodeServerService.bridgeToken(app), "appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow", 20) }
    // The setting takes a moment to reach this process.
    repeat(10) { if (Settings.canDrawOverlays(app)) return null; Thread.sleep(100) }
    return "Android didn't allow drawing over other apps. ${res.getOrNull()?.let { DeviceTools.formatResult(it).trim() }.orEmpty()}"
  }

  // --- Voice ---

  fun say(context: Context, text: String) {
    if (text.isBlank()) return
    main.post {
      if (voiceReady) { voice?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply"); return@post }
      if (voice != null) return@post
      voice = TextToSpeech(context.applicationContext) { status ->
        voiceReady = status == TextToSpeech.SUCCESS
        if (voiceReady) voice?.apply { language = Locale.getDefault(); speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply") } else voice = null
      }
    }
  }

  fun hush() {
    main.post { runCatching { voice?.stop() } }
  }

  private const val FOLLOW_UP_MS = 10 * 60_000L
  private const val GIVE_UP_MS = 10 * 60_000L
}
