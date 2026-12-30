package expo.modules.standaloneruntime

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.hypot

/**
 * A chat in a small window over any app. Android stops an app nobody can see,
 * so for something that has to stay open while the agent works with it, the
 * chat comes to that app instead. A window and not a screen of ours: a screen
 * would pause the app underneath.
 */
class FloatingChat : Service() {
  private val main = Handler(Looper.getMainLooper())
  private val work = Executors.newSingleThreadExecutor()
  private val calls = Executors.newCachedThreadPool()
  private lateinit var ui: PanelUi
  private lateinit var windows: WindowManager
  private var chat: Assistant.Chat? = null
  private var title = ""

  private var root: FrameLayout? = null
  private var params: WindowManager.LayoutParams? = null
  private var small = false
  private var closed = false
  private var shown = false

  private var talk: LinearLayout? = null
  private var scroller: ScrollView? = null
  private var status: TextView? = null
  private var input: EditText? = null
  private var ask: LinearLayout? = null
  private var stopButton: View? = null
  private var replyView: TextView? = null
  private var drawn: List<AssistantClient.Turn>? = null
  private var askedFor = ""

  // Written by the worker, read on the main thread.
  @Volatile private var turns: List<AssistantClient.Turn> = emptyList()
  @Volatile private var reply = ""
  @Volatile private var busy = false
  @Volatile private var problem = ""
  @Volatile private var request: AssistantClient.Request? = null
  @Volatile private var fresh = false
  /** Until the engine has the message, it would still report the state before it. */
  @Volatile private var sending = false
  private var checked = ""
  @Volatile private var client: AssistantClient? = null

  private val spot by lazy { getSharedPreferences("floating_chat", Context.MODE_PRIVATE) }

  /** The user can read this chat right now. */
  fun shows(session: String) = shown && !small && chat?.session == session

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    live = this
    ui = PanelUi(this)
    windows = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    main.post(place)
    work.execute { follow() }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val json = intent?.getStringExtra(CHAT)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return START_NOT_STICKY.also { if (chat == null) stopSelf() }
    chat = Assistant.Chat(json.getString("session"), json.optString("directory"), json.optString("agent").ifEmpty { "build" }, json.optJSONObject("model"), json.optString("quick").ifEmpty { null })
    title = json.optString("title").ifEmpty { "OpenCode" }
    turns = emptyList()
    reply = ""
    request = null
    problem = ""
    client = null
    fresh = false
    small = false
    remove()
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    closed = true
    if (live === this) live = null
    main.removeCallbacksAndMessages(null)
    work.shutdownNow()
    remove()
    super.onDestroy()
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    ui = PanelUi(this)
    remove()
  }

  // --- Following the chat ---

  private fun follow() {
    while (!closed) {
      val c = chat
      if (c != null) runCatching { look(c) }.onFailure { if (!closed) problem = "Waiting for the engine…" }
      main.post { if (!closed) render() }
      // Nobody reads along in the small button, and the app in front needs the phone more.
      runCatching { Thread.sleep(if (small || !shown) 1_500 else if (busy) 500 else 1_000) }.onFailure { return }
    }
  }

  private fun look(c: Assistant.Chat) {
    if (sending) return
    val api = client ?: run {
      val config = AssistantConfig.read(this)
      AssistantClient("http://127.0.0.1:${config.optInt("port", 4096)}", config.optString("password"), c.directory).also { check(it.ready()) { "not ready" }; client = it }
    }
    if (!fresh) {
      val all = api.transcript(c.session)
      if (chat !== c) return
      turns = all
      reply = ""
      fresh = true
    }
    val p = api.progress(c.session)
    val asked = api.asked(c.session)
    if (chat !== c || sending) return
    request = asked
    problem = p.error.orEmpty()
    val was = busy
    busy = !p.done && turns.isNotEmpty()
    if (busy) {
      // Being written now, so it is not part of the past yet.
      if (turns.lastOrNull()?.mine == false && p.reply.isNotEmpty() && turns.last().text.endsWith(p.reply)) turns = turns.dropLast(1)
      reply = p.reply
    } else if (was || p.reply != checked) {
      // Done, or something happened in the app meanwhile.
      checked = p.reply
      fresh = false
    }
  }

  private fun send() {
    val c = chat ?: return
    val text = input?.text?.toString()?.trim().orEmpty()
    if (text.isEmpty()) return
    input?.setText("")
    leaveKeyboard()
    val before = turns + listOfNotNull(reply.takeIf { it.isNotBlank() }?.let { AssistantClient.Turn(false, it) })
    turns = before + AssistantClient.Turn(true, text)
    reply = ""
    busy = true
    sending = true
    render()
    calls.execute {
      runCatching {
        Assistant.expect(c)
        Assistant.control(this, JSONObject().put("do", "resume").put("chat", c.json).put("set", JSONObject().put("model", AssistantConfig.modelKey(JSONObject().put("model", c.model ?: JSONObject.NULL)))))
        client!!.send(c.session, text, c.model, c.agent)
      }.onFailure {
        problem = "That didn't send. Try again."
        main.post { if (!closed && input?.text.isNullOrEmpty()) input?.setText(text) }
        fresh = false
      }
      sending = false
    }
  }

  private fun decide(r: AssistantClient.Request, decision: String) {
    val c = chat ?: return
    request = null
    render()
    calls.execute { runCatching { client?.decide(c.session, r.id, decision) } }
  }

  // --- The window ---

  /** Out of the way while the chat itself is open, and while the agent touches the screen, which has a bar of its own. */
  private val place = object : Runnable {
    override fun run() {
      if (closed) return
      val wanted = chat != null && !AgentAlerts.appOpen && ControlBar.live?.busy != true && Settings.canDrawOverlays(this@FloatingChat)
      if (wanted && root == null) add() else if (!wanted && root != null) remove()
      main.postDelayed(this, 300)
    }
  }

  private val screen get() = resources.displayMetrics

  private fun add() {
    val p = WindowManager.LayoutParams(
      WRAP_CONTENT, WRAP_CONTENT,
      if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
      IDLE_FLAGS, PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START; title = "OpenCode chat" }
    val frame = object : FrameLayout(this) {
      override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP) { leaveKeyboard(); return true }
        return super.dispatchKeyEvent(e)
      }

      @SuppressLint("ClickableViewAccessibility")
      override fun onTouchEvent(e: MotionEvent): Boolean {
        // Touching the app underneath gives it the keyboard back.
        if (e.action == MotionEvent.ACTION_OUTSIDE) leaveKeyboard()
        return super.onTouchEvent(e)
      }
    }
    params = p
    root = frame
    fill()
    if (runCatching { windows.addView(frame, p) }.isFailure) { root = null; return }
    shown = true
    render()
  }

  private fun remove() {
    root?.let { runCatching { windows.removeView(it) } }
    root = null
    shown = false
    talk = null
    scroller = null
    status = null
    input = null
    ask = null
    stopButton = null
    replyView = null
    drawn = null
    askedFor = ""
  }

  private fun fill() {
    val frame = root ?: return
    val p = params ?: return
    frame.removeAllViews()
    drawn = null
    replyView = null
    askedFor = ""
    if (small) {
      status = null; talk = null; input = null; ask = null; scroller = null; stopButton = null
      p.width = ui.dp(56)
      p.height = ui.dp(56)
      p.x = spot.getInt("bx", screen.widthPixels - ui.dp(62)).coerceIn(0, maxOf(0, screen.widthPixels - p.width))
      p.y = spot.getInt("by", screen.heightPixels / 3).coerceIn(0, maxOf(0, screen.heightPixels - p.height))
      val button = ui.icon(R.drawable.oc_chat, "Open the chat", Color.WHITE, ui.accent) {}.apply { background = ui.shape(ui.accent, 28); elevation = ui.dp(6).toFloat() }
      movable(button, "b") { small = false; refill() }
      frame.addView(button, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { setMargins(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3)) })
      return
    }
    p.width = spot.getInt("w", minOf(screen.widthPixels * 92 / 100, ui.dp(420))).coerceIn(ui.dp(220), screen.widthPixels)
    p.height = spot.getInt("h", screen.heightPixels * 42 / 100).coerceIn(ui.dp(200), screen.heightPixels * 85 / 100)
    p.x = spot.getInt("x", (screen.widthPixels - p.width) / 2).coerceIn(0, maxOf(0, screen.widthPixels - p.width))
    p.y = spot.getInt("y", screen.heightPixels * 48 / 100).coerceIn(0, maxOf(0, screen.heightPixels - p.height))
    frame.addView(window(), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)) })
    frame.addView(corner(), FrameLayout.LayoutParams(ui.dp(30), ui.dp(30), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, ui.dp(5), ui.dp(5)) })
  }

  private fun refill() {
    leaveKeyboard()
    fill()
    root?.let { runCatching { windows.updateViewLayout(it, params) } }
    render()
  }

  private fun window(): View {
    val card = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      background = ui.shape(ui.card, 20, ui.line)
      elevation = ui.dp(6).toFloat()
      clipToOutline = true
    }
    val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(14), ui.dp(6), ui.dp(4), 0) }
    val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    names.addView(ui.text(14f, bold = true).apply { text = title; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
    status = ui.text(12f, ui.weak).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    names.addView(status)
    movable(names, "") {}
    head.addView(names, LinearLayout.LayoutParams(0, ui.dp(44), 1f))
    fun icon(res: Int, label: String, onClick: () -> Unit) = ui.icon(res, label, onClick = onClick).also { head.addView(it, LinearLayout.LayoutParams(ui.dp(40), ui.dp(44))) }
    stopButton = icon(R.drawable.oc_stop, "Stop") { chat?.let { c -> calls.execute { runCatching { client?.stop(c.session) }; fresh = false } } }
    icon(R.drawable.oc_minimize, "Make it a small button") { small = true; refill() }
    icon(R.drawable.oc_open, "Open this chat in the app") { open() }
    icon(R.drawable.oc_close, "Close") { stopSelf() }
    card.addView(head)

    talk = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(8)) }
    scroller = ScrollView(this).apply { addView(talk) }
    card.addView(scroller, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    ask = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(6)); visibility = View.GONE }
    card.addView(ask)

    val field = EditText(this).apply {
      hint = "Message"
      setTextColor(ui.strong)
      setHintTextColor(ui.weak)
      textSize = 15f
      background = null
      maxLines = 3
      setRawInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
      imeOptions = EditorInfo.IME_ACTION_SEND
      setPadding(ui.dp(14), ui.dp(8), ui.dp(4), ui.dp(8))
      setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { send(); true } else false }
      @SuppressLint("ClickableViewAccessibility")
      setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_UP) takeKeyboard(); false }
    }
    input = field
    card.addView(
      LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = ui.shape(ui.field, 22, ui.line)
        addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(ui.icon(R.drawable.oc_send, "Send", Color.WHITE, ui.accent) { send() }, LinearLayout.LayoutParams(ui.dp(38), ui.dp(38)).apply { setMargins(ui.dp(4), ui.dp(3), ui.dp(3), ui.dp(3)) })
      },
      LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(ui.dp(10), 0, ui.dp(26), ui.dp(10)) },
    )
    return card
  }

  private fun open() {
    val c = chat ?: return
    val link = Uri.parse("opencode://session/${Uri.encode(c.session)}").buildUpon().apply { if (c.directory.isNotEmpty()) appendQueryParameter("directory", c.directory) }.build()
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, link).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
  }

  // --- Drawing. Main thread only. ---

  private fun render() {
    val list = talk ?: return
    status?.text = when {
      request != null -> "Needs your OK"
      problem.isNotEmpty() -> problem
      busy -> "Working…"
      else -> "Ready"
    }
    stopButton?.visibility = if (busy) View.VISIBLE else View.GONE
    val box = scroller!!
    // Someone reading further up isn't pulled down by every new word.
    val atEnd = box.scrollY + box.height >= list.height - ui.dp(60)
    var changed = false
    if (turns !== drawn) {
      list.removeAllViews()
      replyView = null
      turns.forEach { add(it) }
      drawn = turns
      changed = true
    }
    if (reply.isEmpty()) {
      replyView?.let { list.removeView(it) }
      replyView = null
    } else {
      val view = replyView ?: add(AssistantClient.Turn(false, "")).also { replyView = it }
      val next = AssistantMarkdown.render(reply)
      if (view.text.toString() != next.toString()) { view.text = next; changed = true }
    }
    if (changed && atEnd) box.post { box.fullScroll(View.FOCUS_DOWN) }
    renderRequest()
  }

  private fun add(turn: AssistantClient.Turn): TextView {
    val view = ui.text(14f).apply {
      setLineSpacing(ui.dp(2).toFloat(), 1f)
      text = if (turn.mine) turn.text else AssistantMarkdown.render(turn.text)
      if (turn.mine) { background = ui.shape(ui.field, 16, ui.line); setPadding(ui.dp(12), ui.dp(7), ui.dp(12), ui.dp(7)) }
    }
    talk!!.addView(view, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
      gravity = if (turn.mine) Gravity.END else Gravity.START
      topMargin = ui.dp(8)
      if (turn.mine) marginStart = ui.dp(32)
    })
    return view
  }

  private fun renderRequest() {
    val area = ask ?: return
    val r = request
    if (askedFor == r?.id.orEmpty()) return
    askedFor = r?.id.orEmpty()
    area.removeAllViews()
    area.visibility = if (r == null) View.GONE else View.VISIBLE
    if (r == null) return
    area.addView(ui.text(14f, bold = true).apply { text = r.what; maxLines = 4; ellipsize = TextUtils.TruncateAt.END })
    val row = LinearLayout(this)
    fun choice(label: String, primary: Boolean, decision: String) =
      row.addView(ui.button(label, primary) { decide(r, decision) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ui.dp(8) })
    choice("Allow", true, "once")
    choice("Don't", false, "reject")
    area.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(8) })
  }

  // --- Keyboard. The window only has it while the user types here; otherwise the app underneath keeps everything. ---

  private fun takeKeyboard() {
    val view = root ?: return
    val p = params ?: return
    if (p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0) return
    p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
    // Android doesn't move windows like this one for the keyboard.
    p.y = minOf(p.y, maxOf(0, screen.heightPixels * 52 / 100 - p.height), screen.heightPixels * 8 / 100)
    runCatching { windows.updateViewLayout(view, p) }
    main.postDelayed({
      input?.requestFocus()
      (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }, 120)
  }

  private fun leaveKeyboard() {
    val view = root ?: return
    val p = params ?: return
    if (p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0) return
    (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(view.windowToken, 0)
    input?.clearFocus()
    p.flags = IDLE_FLAGS
    if (!small) p.y = spot.getInt("y", screen.heightPixels * 48 / 100).coerceIn(0, maxOf(0, screen.heightPixels - p.height))
    runCatching { windows.updateViewLayout(view, p) }
  }

  // --- Moving and resizing ---

  /** Dragging [handle] moves the window; a touch that doesn't move is a tap. */
  @SuppressLint("ClickableViewAccessibility")
  private fun movable(handle: View, key: String, onTap: () -> Unit) {
    val slop = ViewConfiguration.get(this).scaledTouchSlop
    var fromX = 0f; var fromY = 0f; var startX = 0; var startY = 0; var moved = false
    handle.setOnTouchListener { _, e ->
      val p = params ?: return@setOnTouchListener false
      when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> { fromX = e.rawX; fromY = e.rawY; startX = p.x; startY = p.y; moved = false }
        MotionEvent.ACTION_MOVE -> {
          if (!moved && hypot(e.rawX - fromX, e.rawY - fromY) < slop) return@setOnTouchListener true
          moved = true
          p.x = (startX + (e.rawX - fromX).toInt()).coerceIn(0, maxOf(0, screen.widthPixels - p.width))
          p.y = (startY + (e.rawY - fromY).toInt()).coerceIn(0, maxOf(0, screen.heightPixels - p.height))
          root?.let { runCatching { windows.updateViewLayout(it, p) } }
        }
        MotionEvent.ACTION_UP -> if (moved) spot.edit().putInt("${key}x", p.x).putInt("${key}y", p.y).apply() else onTap()
      }
      true
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun corner() = ui.icon(R.drawable.oc_resize, "Drag to resize") {}.apply {
    // Above the card, which casts a shadow and would cover it.
    elevation = ui.dp(8).toFloat()
    outlineProvider = null
    var fromX = 0f; var fromY = 0f; var w = 0; var h = 0
    setOnTouchListener { _, e ->
      val p = params ?: return@setOnTouchListener false
      when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> { fromX = e.rawX; fromY = e.rawY; w = p.width; h = p.height }
        MotionEvent.ACTION_MOVE -> {
          p.width = (w + (e.rawX - fromX).toInt()).coerceIn(ui.dp(220), screen.widthPixels - p.x)
          p.height = (h + (e.rawY - fromY).toInt()).coerceIn(ui.dp(200), maxOf(ui.dp(200), minOf(screen.heightPixels * 85 / 100, screen.heightPixels - p.y)))
          root?.let { runCatching { windows.updateViewLayout(it, p) } }
        }
        MotionEvent.ACTION_UP -> spot.edit().putInt("w", p.width).putInt("h", p.height).apply()
      }
      true
    }
  }

  companion object {
    @Volatile var live: FloatingChat? = null
      private set
    private const val CHAT = "chat"
    private const val IDLE_FLAGS =
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH

    fun open(context: Context, chat: JSONObject) {
      context.startService(Intent(context, FloatingChat::class.java).putExtra(CHAT, chat.toString()))
    }
  }
}
