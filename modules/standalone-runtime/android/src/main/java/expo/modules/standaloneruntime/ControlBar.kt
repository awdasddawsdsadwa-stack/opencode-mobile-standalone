package expo.modules.standaloneruntime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The bar over other apps while the assistant uses the phone: what it is
 * doing, Stop, questions, and the reply at the end. The helper refuses to touch
 * the screen unless this keeps checking in.
 */
class ControlBar : Service() {
  private val main = Handler(Looper.getMainLooper())
  private val poll = Executors.newSingleThreadScheduledExecutor()
  private lateinit var ui: PanelUi
  private lateinit var windows: WindowManager
  private var view: LinearLayout? = null
  private var shown = ""
  private var dock = "top"
  @Volatile private var area: IntArray? = null
  @Volatile private var holdUntil = 0L
  @Volatile private var replyUntil = 0L
  @Volatile private var wasActive = false
  /** The agent is in the middle of something on the screen. */
  @Volatile var busy = false
    private set
  /** Until when the small chat button stays, for carrying on the conversation. */
  @Volatile private var chatUntil = 0L
  private var latestStart = 0
  private var closed = false
  /** Android is hiding our windows on the current screen. */
  private var barHidden = false
  private var heardAt = 0L
  private val onState: (Assistant.State) -> Unit = ::onAssistant

  override fun onBind(intent: Intent?): IBinder? = null

  /** Whether a reply appears here. If not, it has to be a notification. */
  val showsReplies get() = !closed && wasActive && !barHidden && Settings.canDrawOverlays(this)

  override fun onCreate() {
    super.onCreate()
    live = this
    ui = PanelUi(this)
    windows = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    Assistant.listen(onState)
    poll.scheduleWithFixedDelay({ runCatching { tick() } }, 0, 300, TimeUnit.MILLISECONDS)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> { stop(); return START_NOT_STICKY }
      ACTION_ANSWER -> { answer(intent.getIntExtra("id", 0), intent.getStringExtra("value").orEmpty()); return START_NOT_STICKY }
    }
    latestStart = startId
    heardAt = System.currentTimeMillis()
    wasActive = false
    // Up before the helper's first action, which waits for it.
    holdUntil = System.currentTimeMillis() + 4_000
    Assistant.panel?.finish()
    showStep("Starting", dock)
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    closed = true
    if (live === this) live = null
    poll.shutdownNow()
    Assistant.unlisten(onState)
    hide()
    notices.cancel(NOTICE)
    notices.cancel(QUESTION)
    super.onDestroy()
  }

  private fun tick() {
    val request = JSONObject().put("bar", area?.let { JSONArray(it.toList()) } ?: JSONObject.NULL)
    val state = Assistant.control(this, request)
    val now = System.currentTimeMillis()
    val question = state?.optJSONObject("question")?.takeUnless { it.optBoolean("access") }
    val active = state?.optBoolean("active") == true
    main.post {
      // Queued before the service closed: drawing now would leave a bar nobody can remove.
      if (closed) return@post
      if (state != null) busy = active || question != null
      if (state != null) {
        barHidden = state.optBoolean("hidden")
        heardAt = now
      } else if (now - heardAt < SILENCE_MS) {
        // A busy phone misses a check-in now and then. That is no reason to take Stop away.
        return@post
      }
      when {
        question != null -> { wasActive = true; showQuestion(question); askInShade(question, state.optBoolean("hidden")) }
        active -> {
          wasActive = true
          Assistant.adopt(this)
          // Opened by the user while it works: theirs to close. The agent waits meanwhile.
          if (Assistant.panel?.pinned != true) Assistant.panel?.finish()
          showStep(state!!.optString("step"), state.optString("dock", "top"))
          stepInShade(state.optString("step"), state.optBoolean("hidden"))
        }
        now < holdUntil && !wasActive -> Unit
        now < replyUntil && !AgentAlerts.onScreen() -> { clearShade(); showReply(Assistant.state.reply) }
        now < chatUntil && Assistant.state.session != null -> {
          clearShade()
          // The app and the panel have the conversation themselves.
          if (AgentAlerts.onScreen()) hide() else showChat()
        }
        else -> { hide(); clearShade(); stopSelf(latestStart) }
      }
    }
  }

  private fun onAssistant(s: Assistant.State) {
    val over = s.phase == Assistant.Phase.DONE || s.phase == Assistant.Phase.FAILED
    if (over && showsReplies && !Assistant.panelOpen) {
      val now = System.currentTimeMillis()
      replyUntil = now + 12_000 + s.reply.length * 60L
      chatUntil = now + CHAT_MS
      busy = false
      if (!AgentAlerts.onScreen()) showReply(s.reply)
    } else if (s.phase == Assistant.Phase.WORKING) {
      replyUntil = 0
      chatUntil = System.currentTimeMillis() + CHAT_MS
    }
  }

  // --- The notification shade. Android hides the bar on some of its own
  // screens, such as Settings, so Stop and questions are always here too. ---

  private val notices by lazy { getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }
  private var noticed = ""

  /** [loud] drops down over the screen. Only where the bar is hidden: both at once would cover each other's buttons. */
  private fun notice(what: String, id: Int, loud: Boolean, build: Notification.Builder.() -> Unit) {
    if ("$what/$loud" == noticed) return
    noticed = "$what/$loud"
    val channel = if (loud) CHANNEL else QUIET
    if (Build.VERSION.SDK_INT >= 26 && notices.getNotificationChannel(channel) == null) {
      val importance = if (loud) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_LOW
      notices.createNotificationChannel(
        NotificationChannel(channel, if (loud) "Phone control, when the bar is hidden" else "Phone control", importance).apply { setSound(null, null) },
      )
    }
    val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else @Suppress("DEPRECATION") Notification.Builder(this).setPriority(if (loud) Notification.PRIORITY_HIGH else Notification.PRIORITY_LOW)
    notices.notify(id, b.setSmallIcon(R.drawable.oc_chat).setColor(ui.accent).setOngoing(true).apply(build).build())
  }

  private fun button(label: String, request: Int, intent: Intent): Notification.Action {
    val tap = PendingIntent.getService(this, request, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    return Notification.Action.Builder(Icon.createWithResource(this, R.drawable.oc_stop), label, tap).build()
  }

  private val stopButton get() = button("Stop", 0, Intent(this, ControlBar::class.java).setAction(ACTION_STOP))

  private fun stepInShade(step: String, loud: Boolean) = notice("step:$step", NOTICE, loud) {
    notices.cancel(QUESTION)
    setContentTitle("Using your phone").setContentText(step).setOnlyAlertOnce(true).addAction(stopButton)
  }

  private fun askInShade(q: JSONObject, loud: Boolean) = notice("ask:${q.optInt("id")}", QUESTION, loud) {
    setContentTitle(q.optString("text")).setStyle(Notification.BigTextStyle().bigText("The assistant is waiting for your answer."))
    val options = q.optJSONArray("options") ?: JSONArray()
    // Android shows three buttons. The bar has them all.
    for (i in 0 until minOf(options.length(), 2)) {
      val value = options.optString(i)
      addAction(button(value, i + 1, Intent(this@ControlBar, ControlBar::class.java).setAction(ACTION_ANSWER).putExtra("id", q.optInt("id")).putExtra("value", value)))
    }
    addAction(stopButton)
  }

  private fun clearShade() {
    if (noticed.isEmpty()) return
    noticed = ""
    notices.cancel(NOTICE)
    notices.cancel(QUESTION)
  }

  // --- Drawing. Main thread only. ---

  private fun showStep(step: String, side: String) = draw("step:$step", side) {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(ui.dp(16), ui.dp(5), ui.dp(5), ui.dp(5))
    addView(View(context).apply { background = ui.shape(ui.accent, 5) }, LinearLayout.LayoutParams(ui.dp(9), ui.dp(9)))
    addView(
      ui.text(14f).apply { text = step; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = ui.dp(170); setOnClickListener { chat() } },
      LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ui.dp(10); marginEnd = ui.dp(2) },
    )
    addView(ui.icon(R.drawable.oc_chat, "Message the assistant") { chat() }, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)))
    addView(ui.button("Stop", true) { stop() })
  }

  private fun showQuestion(q: JSONObject) = draw("ask:${q.optInt("id")}", dock) {
    orientation = LinearLayout.VERTICAL
    setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(16))
    val question = q.optString("text")
    addView(ui.text(16f, bold = true).apply { text = question })
    val options = q.optJSONArray("options") ?: JSONArray()
    for (i in 0 until options.length()) {
      val option = options.optString(i)
      addView(ui.button(option, i == 0) { answer(q.optInt("id"), option) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(10) })
    }
    addView(ui.button("Stop", false) { stop() }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(10) })
    if (AssistantConfig.read(context).optBoolean("speak", true)) Assistant.say(context, question)
  }

  private fun showReply(reply: String) = draw("reply:$reply", dock) {
    orientation = LinearLayout.VERTICAL
    setPadding(ui.dp(18), ui.dp(14), ui.dp(14), ui.dp(12))
    val body = object : ScrollView(context) {
      override fun onMeasure(w: Int, h: Int) =
        super.onMeasure(w, MeasureSpec.makeMeasureSpec(resources.displayMetrics.heightPixels / 3, MeasureSpec.AT_MOST))
    }.apply { addView(ui.text(15f).apply { text = AssistantMarkdown.render(reply) }) }
    addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    addView(
      LinearLayout(context).apply {
        gravity = Gravity.END
        addView(ui.button("Close", false) { Assistant.hush(); replyUntil = 0; showChat() })
        addView(
          ui.button("Reply", true) { replyUntil = 0; hide(); AssistantActivity.open(context, listen = false, pinned = true) },
          LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ui.dp(8) },
        )
      },
      LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(12) },
    )
  }

  /** What is left when it is done: one tap to go on talking. */
  private fun showChat() = draw(CHAT, "bottom") {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(ui.dp(4), ui.dp(2), ui.dp(2), ui.dp(2))
    addView(ui.icon(R.drawable.oc_chat, "Message the assistant", ui.accent) { chat() }, LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)))
    addView(ui.icon(R.drawable.oc_close, "Close the chat") { chatUntil = 0; Assistant.leave(); hide() }, LinearLayout.LayoutParams(ui.dp(36), ui.dp(46)))
  }

  private fun chat() = AssistantActivity.open(this, listen = false, pinned = true)

  private fun stop() {
    showStep("Stopping", dock)
    Assistant.stop(this)
  }

  private fun answer(id: Int, value: String) {
    Assistant.hush()
    showStep("OK", dock)
    poll.execute { Assistant.control(this, JSONObject().put("answer", JSONObject().put("id", id).put("value", value))) }
  }

  private fun draw(what: String, side: String, fill: LinearLayout.() -> Unit) {
    if (closed || what == shown && (side == dock || what == CHAT)) return
    if (!Settings.canDrawOverlays(this)) { area = null; return }
    val wide = !what.startsWith("step:") && what != CHAT
    val params = WindowManager.LayoutParams(
      if (wide) resources.displayMetrics.widthPixels - ui.dp(24) else WRAP_CONTENT, WRAP_CONTENT,
      if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = (if (side == "top") Gravity.TOP else Gravity.BOTTOM) or if (what == CHAT) Gravity.END else Gravity.CENTER_HORIZONTAL
      // The chat button sits above where apps put their own buttons.
      y = ui.dp(if (what == CHAT) 150 else 6)
      x = ui.dp(if (what == CHAT) 6 else 0)
      title = "Assistant"
    }
    if (what != CHAT) dock = side
    shown = what
    val current = view
    if (current == null) {
      val v = LinearLayout(this).apply {
        background = ui.shape(ui.card, 26, ui.line)
        elevation = ui.dp(6).toFloat()
        fill()
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> measure() }
      }
      view = v
      runCatching { windows.addView(v, params) }.onFailure { view = null; shown = ""; area = null }
    } else {
      current.removeAllViews()
      current.fill()
      windows.updateViewLayout(current, params)
      // A move without a resize doesn't lay out again.
      main.postDelayed({ measure() }, 120)
    }
  }

  private fun measure() {
    val v = view?.takeIf { it.isAttachedToWindow && it.width > 0 } ?: return
    val at = IntArray(2).also { v.getLocationOnScreen(it) }
    area = intArrayOf(at[0], at[1], at[0] + v.width, at[1] + v.height)
  }

  private fun hide() {
    view?.let { runCatching { windows.removeView(it) } }
    view = null
    shown = ""
    area = null
  }

  companion object {
    @Volatile var live: ControlBar? = null
      private set
    private const val CHAT = "chat"
    private const val CHAT_MS = 10 * 60_000L
    private const val SILENCE_MS = 10_000L
    private const val CHANNEL = "phone_control"
    private const val QUIET = "phone_control_quiet"
    private const val NOTICE = 40962
    private const val QUESTION = 40963
    private const val ACTION_STOP = "expo.modules.standaloneruntime.control.STOP"
    private const val ACTION_ANSWER = "expo.modules.standaloneruntime.control.ANSWER"
  }
}
