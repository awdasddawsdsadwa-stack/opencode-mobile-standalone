package expo.modules.standaloneruntime

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.hypot
import org.json.JSONArray
import org.json.JSONObject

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

  // --- Talking hands-free ---
  private var talk: LiveVoice? = null
  val talking get() = talk != null
  private val sentences = LiveTalk.Sentences()
  private var aloud = true
  /** The user cut in, so the rest of this answer stays unsaid. */
  private var cutOff = false
  private var spokeAt = 0L
  private var turnsSeen = 0
  private var asking: JSONObject? = null
  private var caption: TextView? = null
  private var captionText = ""

  override fun onBind(intent: Intent?): IBinder? = null

  /** The chat has a window of its own, so it needs neither a reply card nor a button here. */
  private val floating get() = !talking && FloatingChat.live != null

  /** Whether a reply appears here. If not, it has to be a notification. */
  val showsReplies get() = !closed && !floating && (wasActive && !barHidden || talking) && Settings.canDrawOverlays(this)

  override fun onCreate() {
    super.onCreate()
    live = this
    ui = PanelUi(this)
    windows = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    Assistant.listen(onState)
    poll.scheduleWithFixedDelay({ runCatching { tick() } }, 0, 300, TimeUnit.MILLISECONDS)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    latestStart = startId
    when (intent?.action) {
      ACTION_LISTEN -> { startTalk(); return START_NOT_STICKY }
      ACTION_MUTE -> { stopTalk(); return START_NOT_STICKY }
      ACTION_STOP -> { stop(); return START_NOT_STICKY }
      ACTION_ANSWER -> { answer(intent.getIntExtra("id", 0), intent.getStringExtra("value").orEmpty()); return START_NOT_STICKY }
    }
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
    main.removeCallbacks(keepTalking)
    talk?.stop()
    talk = null
    if (live === this) live = null
    poll.shutdownNow()
    Assistant.unlisten(onState)
    hide()
    notices.cancel(NOTICE)
    notices.cancel(QUESTION)
    super.onDestroy()
  }

  @Volatile private var program = ""

  private fun tick() {
    val request = JSONObject().put("bar", area?.let { JSONArray(it.toList()) } ?: JSONObject.NULL)
    val state = Assistant.control(this, request)
    val now = System.currentTimeMillis()
    val question = state?.optJSONObject("question")?.takeUnless { it.optBoolean("access") }
    val active = state?.optBoolean("active") == true
    if (state != null) program = state.optString("program")
    main.post {
      // Queued before the service closed: drawing now would leave a bar nobody can remove.
      if (closed) return@post
      asking = question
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
        now < replyUntil && !floating && !AgentAlerts.onScreen() -> { clearShade(); showReply(Assistant.state.reply) }
        talking || !floating && now < chatUntil && Assistant.state.session != null -> {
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
    if (talking) {
      // A message typed in the panel counts as a new turn too.
      if (s.turns.size != turnsSeen) { turnsSeen = s.turns.size; sentences.fresh(); cutOff = false }
      val next = sentences.take(s.reply, over)
      if (aloud && !cutOff && !AgentAlerts.onScreen()) Assistant.say(this, next, after = true)
      if (s.reply.isNotBlank()) caption(AssistantClient.speakable(s.reply)) else if (s.phase == Assistant.Phase.WORKING) caption("Thinking…")
      chatUntil = System.currentTimeMillis() + CHAT_MS
      if (over) busy = false
      return
    }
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

  private fun showStep(step: String, side: String) = draw("step:$talking:$step", side) {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(ui.dp(16), ui.dp(5), ui.dp(5), ui.dp(5))
    addView(View(context).apply { background = ui.shape(ui.accent, 5) }, LinearLayout.LayoutParams(ui.dp(9), ui.dp(9)))
    addView(
      ui.text(14f).apply { text = step; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = ui.dp(120); setOnClickListener { chat() } },
      LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ui.dp(10); marginEnd = ui.dp(8) },
    )
    addView(mic(), LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)))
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
  private fun showChat() = draw(if (talking) CHAT_LIVE else CHAT, "bottom") {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(ui.dp(4), ui.dp(2), ui.dp(2), ui.dp(2))
    addView(mic(), LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)))
    if (talking) {
      // A fixed width: a bar that grows with every word is hard to look at.
      val words = ui.text(13f).apply { text = captionText; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setOnClickListener { chat() } }
      caption = words
      addView(words, LinearLayout.LayoutParams(ui.dp(150), WRAP_CONTENT).apply { marginStart = ui.dp(10) })
    }
    addView(ui.icon(R.drawable.oc_chat, "Message the assistant", ui.accent) { chat() }, LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)))
    addView(ui.icon(R.drawable.oc_close, "Close the chat") { stopTalk(); chatUntil = 0; Assistant.leave(); hide() }, LinearLayout.LayoutParams(ui.dp(36), ui.dp(46)))
  }

  private fun mic() =
    if (talking) ui.icon(R.drawable.oc_mic, "Turn the microphone off", Color.WHITE, ui.accent) { stopTalk() }
    else ui.icon(R.drawable.oc_mic, "Talk hands-free", ui.accent) { startActivity(Intent(this, MicActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

  // --- Talking hands-free: the microphone stays on until it is switched off. ---

  private val keepTalking = object : Runnable {
    override fun run() {
      val t = talk ?: return
      if (Assistant.speaking) spokeAt = System.currentTimeMillis()
      // The app and the panel have microphones of their own.
      t.pause(AgentAlerts.onScreen())
      main.postDelayed(this, 150)
    }
  }

  private fun startTalk() {
    if (talking || closed) return
    val foreground = runCatching {
      if (Build.VERSION.SDK_INT >= 26 && notices.getNotificationChannel(VOICE) == null) {
        notices.createNotificationChannel(NotificationChannel(VOICE, "Hands-free talking", NotificationManager.IMPORTANCE_LOW))
      }
      val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, VOICE) else @Suppress("DEPRECATION") Notification.Builder(this)
      val note = b.setSmallIcon(R.drawable.oc_mic).setColor(ui.accent).setOngoing(true)
        .setContentTitle("The microphone is on").setContentText("Just talk. The assistant answers when you pause.")
        .addAction(button("Turn off", 9, Intent(this, ControlBar::class.java).setAction(ACTION_MUTE))).build()
      if (Build.VERSION.SDK_INT >= 30) startForeground(LISTENING, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(LISTENING, note)
    }
    foreground.exceptionOrNull()?.let {
      OpenCodeServerService.appendLog("[phone] Hands-free talking could not start: ${it.message}")
      Toast.makeText(this, "Android didn't allow the microphone here", Toast.LENGTH_LONG).show()
      return
    }
    Assistant.hush()
    Assistant.panel?.finish()
    aloud = AssistantConfig.read(this).optBoolean("speak", true)
    cutOff = false
    replyUntil = 0
    chatUntil = System.currentTimeMillis() + CHAT_MS
    // What was answered before is not news.
    sentences.reset()
    sentences.take(Assistant.state.reply, true)
    sentences.fresh()
    turnsSeen = Assistant.state.turns.size
    captionText = "Listening…"
    talk = LiveVoice(this, ::hearing, ::said) { problem ->
      stopTalk()
      Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
    }
    talk?.start()
    main.post(keepTalking)
    if (talking && !busy && !AgentAlerts.onScreen()) showChat()
  }

  private fun stopTalk() {
    val t = talk ?: return
    talk = null
    main.removeCallbacks(keepTalking)
    t.stop()
    Assistant.hush()
    caption = null
    @Suppress("DEPRECATION") stopForeground(true)
    if (!busy && !closed && shown.startsWith(CHAT)) showChat()
  }

  private fun caption(text: String) {
    captionText = text
    caption?.text = text
  }

  /** What the user is saying, without the assistant's own voice from the speaker. */
  private fun user(text: String): String? =
    if (Assistant.speaking || System.currentTimeMillis() - spokeAt < 1_500) LiveTalk.withoutEcho(text, Assistant.spoken) else text

  private fun hearing(text: String) {
    val words = user(text) ?: return
    if (Assistant.speaking) {
      if (!LiveTalk.interrupts(words)) return
      cutOff = true
      Assistant.hush()
    }
    caption(words)
    // Not waiting for the pause: this one is urgent.
    if (LiveTalk.isStop(words) && Assistant.state.phase == Assistant.Phase.WORKING) stop()
  }

  private fun said(text: String) {
    val words = user(text) ?: return
    if (Assistant.speaking && !LiveTalk.interrupts(words)) return
    val question = asking
    when {
      LiveTalk.isMicOff(words) -> stopTalk()
      LiveTalk.isStop(words) -> { cutOff = true; Assistant.hush(); if (Assistant.state.phase == Assistant.Phase.WORKING) stop() else caption("Listening…") }
      question != null -> {
        val options = question.optJSONArray("options") ?: JSONArray()
        LiveTalk.answer(words, (0 until options.length()).map { options.optString(it) })?.let { asking = null; answer(question.optInt("id"), it) }
      }
      else -> {
        cutOff = false
        sentences.reset()
        caption(words)
        Assistant.send(this, words, aloud = false)
      }
    }
  }

  private fun chat() = AssistantActivity.open(this, listen = false, pinned = true)

  private fun stop() {
    showStep("Stopping", dock)
    // Esc is how they are interrupted.
    if (program.isNotEmpty()) runCatching { HostedProgram.of(program).keys("\u001b") }
    Assistant.stop(this)
  }

  private fun answer(id: Int, value: String) {
    Assistant.hush()
    showStep("OK", dock)
    poll.execute { Assistant.control(this, JSONObject().put("answer", JSONObject().put("id", id).put("value", value))) }
  }

  private fun draw(what: String, side: String, fill: LinearLayout.() -> Unit) {
    val small = what.startsWith(CHAT)
    if (closed || what == shown && (side == dock || small)) return
    if (!Settings.canDrawOverlays(this)) { area = null; return }
    val wide = !what.startsWith("step:") && !small
    val params = WindowManager.LayoutParams(
      if (wide) resources.displayMetrics.widthPixels - ui.dp(24) else WRAP_CONTENT, WRAP_CONTENT,
      if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
      PixelFormat.TRANSLUCENT,
    ).apply {
      if (small) {
        gravity = Gravity.BOTTOM or if (place.left) Gravity.START else Gravity.END
        y = place.up.coerceIn(0, maxOf(0, resources.displayMetrics.heightPixels - ui.dp(60)))
        x = ui.dp(6)
      } else {
        gravity = (if (side == "top") Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        y = ui.dp(6)
      }
      title = "Assistant"
    }
    if (!small) dock = side
    caption = null
    shown = what
    val current = view
    if (current == null) {
      val v = Movable(this).apply {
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

  // --- Dragging the chat button ---

  /** Where the chat button was left: at which side, and how far up. */
  private class Place(var left: Boolean, var up: Int)

  private val spot by lazy { getSharedPreferences("control_bar", Context.MODE_PRIVATE) }
  // The first time, above where apps put their own buttons.
  private val place by lazy { Place(spot.getBoolean("left", false), spot.getInt("up", ui.dp(150))) }

  /** Follows a finger that moves, and leaves taps to the buttons inside. */
  private inner class Movable(context: Context) : LinearLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var fromX = 0f
    private var fromY = 0f
    private var startX = 0
    private var startY = 0

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
      if (!shown.startsWith(CHAT)) return false
      if (e.actionMasked == MotionEvent.ACTION_DOWN) grab(e)
      return e.actionMasked == MotionEvent.ACTION_MOVE && hypot(e.rawX - fromX, e.rawY - fromY) > slop
    }

    private fun grab(e: MotionEvent) {
      val p = layoutParams as WindowManager.LayoutParams
      fromX = e.rawX; fromY = e.rawY; startX = p.x; startY = p.y
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
      if (!shown.startsWith(CHAT)) return super.onTouchEvent(e)
      val p = layoutParams as WindowManager.LayoutParams
      val screen = resources.displayMetrics
      when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> grab(e)
        MotionEvent.ACTION_MOVE -> {
          val across = (e.rawX - fromX).toInt()
          p.x = (startX + if (place.left) across else -across).coerceIn(0, maxOf(0, screen.widthPixels - width))
          p.y = (startY - (e.rawY - fromY).toInt()).coerceIn(0, maxOf(0, screen.heightPixels - height))
          runCatching { windows.updateViewLayout(this, p) }
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
          // To the nearer side, out of the way.
          val at = IntArray(2).also { getLocationOnScreen(it) }
          place.left = at[0] + width / 2 < screen.widthPixels / 2
          place.up = p.y
          p.gravity = Gravity.BOTTOM or if (place.left) Gravity.START else Gravity.END
          p.x = ui.dp(6)
          runCatching { windows.updateViewLayout(this, p) }
          spot.edit().putBoolean("left", place.left).putInt("up", place.up).apply()
          main.postDelayed({ measure() }, 120)
        }
      }
      return true
    }
  }

  private fun measure() {
    val v = view?.takeIf { it.isAttachedToWindow && it.width > 0 } ?: return
    val at = IntArray(2).also { v.getLocationOnScreen(it) }
    area = intArrayOf(at[0], at[1], at[0] + v.width, at[1] + v.height)
  }

  private fun hide() {
    caption = null
    view?.let { runCatching { windows.removeView(it) } }
    view = null
    shown = ""
    area = null
  }

  companion object {
    @Volatile var live: ControlBar? = null
      private set
    private const val CHAT = "chat"
    private const val CHAT_LIVE = "chat:live"
    private const val VOICE = "voice_chat"
    private const val LISTENING = 40964
    const val ACTION_LISTEN = "expo.modules.standaloneruntime.control.LISTEN"
    private const val ACTION_MUTE = "expo.modules.standaloneruntime.control.MUTE"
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
