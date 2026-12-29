package expo.modules.standaloneruntime

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * "May I use your phone?" A chat asks the first time it wants to. Started by
 * the shell helper, which waits for the answer. A screen of its own, because
 * drawing over other apps is one of the things being allowed.
 */
class PhoneRequestActivity : Activity() {
  private val main = Handler(Looper.getMainLooper())
  private val work = Executors.newSingleThreadExecutor()
  private lateinit var note: TextView
  private lateinit var buttons: LinearLayout
  private var question = 0
  private var chosen: String? = null
  private var answered = false

  override fun onCreate(saved: Bundle?) {
    super.onCreate(saved)
    setContentView(build())
    follow()
  }

  /** Learn which question this is, and close when it is over: answered elsewhere, stopped, or timed out. */
  private fun follow() {
    if (isFinishing || isDestroyed) return
    work.execute {
      val state = Assistant.control(this, JSONObject())
      val q = state?.optJSONObject("question")?.takeIf { it.optBoolean("access") }
      main.post {
        if (state != null && q == null && chosen == null) finish()
        if (q != null) question = q.getInt("id")
        main.postDelayed(::follow, 700)
      }
    }
  }

  private fun build(): View {
    val ui = PanelUi(this)
    val wide = { LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(10) } }
    note = ui.text(14f, ui.weak).apply { setLineSpacing(ui.dp(2).toFloat(), 1f) }
    buttons = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      addView(ui.button("Allow this time", true) { choose("once") }, wide())
      addView(ui.button("Always allow", false) { choose("always") }, wide())
      addView(ui.button("Don't allow", false) { choose("no") }, wide())
    }
    note.text = "It will see your screen, which is sent to the AI model you chose, and tap, type and scroll in other apps. " +
      "A bar with a Stop button stays on top while it works."
    val card = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      background = ui.shape(ui.card, 28, ui.line)
      setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(16))
      isClickable = true
      addView(ui.text(19f, bold = true).apply { text = "Let the assistant use your phone?" })
      addView(note, wide())
      addView(buttons, wide())
    }
    return FrameLayout(this).apply {
      // A tap beside the card is too easily an accident to count as an answer.
      isClickable = true
      addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8)) })
      setOnApplyWindowInsetsListener { v, insets ->
        if (Build.VERSION.SDK_INT >= 30) {
          val i = insets.getInsets(WindowInsets.Type.systemBars())
          v.setPadding(i.left, i.top, i.right, i.bottom)
        } else {
          @Suppress("DEPRECATION")
          v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        }
        insets
      }
      if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
    }
  }

  private fun choose(answer: String) {
    chosen = answer
    if (answer != "no" && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
      return
    }
    send(answer)
  }

  override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
    chosen?.let { send(it) }
  }

  private fun send(answer: String) {
    buttons.visibility = View.INVISIBLE
    work.execute {
      val problem = if (answer == "no") null else Assistant.prepareBar(applicationContext)
      if (problem != null) {
        main.post { note.text = problem; buttons.visibility = View.VISIBLE; chosen = null }
        return@execute
      }
      if (answer == "always") AssistantConfig.update(applicationContext) { it.put("phoneMode", ControlState.ALWAYS) }
      reply(answer)
      main.post { finish() }
    }
  }

  private fun reply(answer: String) {
    answered = true
    Assistant.control(applicationContext, JSONObject().put("answer", JSONObject().put("id", question).put("value", answer)))
  }

  @Deprecated("Deprecated in Java")
  override fun onBackPressed() = choose("no")

  override fun onDestroy() {
    main.removeCallbacksAndMessages(null)
    // Swiped away without an answer.
    if (isFinishing && !answered && question != 0) work.execute { reply("no") }
    work.shutdown()
    super.onDestroy()
  }
}
