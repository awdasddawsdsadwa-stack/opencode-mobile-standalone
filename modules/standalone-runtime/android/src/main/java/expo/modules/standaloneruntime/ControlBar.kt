package expo.modules.standaloneruntime

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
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
  private val onState: (Assistant.State) -> Unit = ::onAssistant

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    ui = PanelUi(this)
    windows = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    Assistant.listen(onState)
    poll.scheduleWithFixedDelay({ runCatching { tick() } }, 0, 300, TimeUnit.MILLISECONDS)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    // Up before the helper's first action, which waits for it.
    holdUntil = System.currentTimeMillis() + 10_000
    Assistant.panel?.finish()
    showStep("Starting", dock)
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    poll.shutdownNow()
    Assistant.unlisten(onState)
    hide()
    super.onDestroy()
  }

  private fun tick() {
    val request = JSONObject().put("bar", area?.let { JSONArray(it.toList()) } ?: JSONObject.NULL)
    val state = Assistant.control(this, request)
    val now = System.currentTimeMillis()
    val question = state?.optJSONObject("question")
    val active = state?.optBoolean("active") == true
    main.post {
      when {
        question != null -> { wasActive = true; showQuestion(question) }
        active -> { wasActive = true; Assistant.panel?.finish(); showStep(state!!.optString("step"), state.optString("dock", "top")) }
        now < holdUntil && !wasActive -> Unit
        now < replyUntil -> Unit
        else -> { hide(); stopSelf() }
      }
    }
  }

  private fun onAssistant(s: Assistant.State) {
    val over = s.phase == Assistant.Phase.DONE || s.phase == Assistant.Phase.FAILED
    if (over && wasActive && Assistant.panel == null) {
      replyUntil = System.currentTimeMillis() + 12_000 + s.reply.length * 60L
      showReply(s.reply)
    } else if (s.phase == Assistant.Phase.WORKING) {
      replyUntil = 0
    }
  }

  // --- Drawing. Main thread only. ---

  private fun showStep(step: String, side: String) = draw("step:$step", side) {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(ui.dp(16), ui.dp(5), ui.dp(5), ui.dp(5))
    addView(View(context).apply { background = ui.shape(ui.accent, 5) }, LinearLayout.LayoutParams(ui.dp(9), ui.dp(9)))
    addView(
      ui.text(14f).apply { text = step; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = ui.dp(200) },
      LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ui.dp(10); marginEnd = ui.dp(12) },
    )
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
    val body = ScrollView(context).apply { addView(ui.text(15f).apply { text = AssistantClient.speakable(reply) }) }
    addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    addView(
      LinearLayout(context).apply {
        gravity = Gravity.END
        addView(ui.button("Close", false) { Assistant.hush(); replyUntil = 0; hide() })
        addView(
          ui.button("Reply", true) { replyUntil = 0; hide(); AssistantActivity.open(context) },
          LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ui.dp(8) },
        )
      },
      LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(12) },
    )
  }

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
    if (what == shown && side == dock) return
    if (!Settings.canDrawOverlays(this)) { area = null; return }
    val wide = !what.startsWith("step:")
    val params = WindowManager.LayoutParams(
      if (wide) resources.displayMetrics.widthPixels - ui.dp(24) else WRAP_CONTENT, WRAP_CONTENT,
      if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = (if (side == "top") Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
      y = ui.dp(6)
      title = "Assistant"
    }
    dock = side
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
}
