package expo.modules.standaloneruntime

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The page calibration measures on. It says where each touch landed in its own
 * description, which is how the helper reads every screen. Leaving it, for
 * example with Back, ends the calibration.
 */
class CalibrationActivity : Activity() {
  private val main = Handler(Looper.getMainLooper())
  private lateinit var page: View
  private val second get() = intent.getBooleanExtra(SECOND, false)

  override fun onCreate(saved: Bundle?) {
    super.onCreate(saved)
    if (intent.getBooleanExtra(DONE, false)) return finishAffinity()
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    setContentView(build(PanelUi(this)))
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    // Both pages, whichever is on top.
    if (intent.getBooleanExtra(DONE, false)) finishAffinity()
  }

  override fun onEnterAnimationComplete() {
    super.onEnterAnimationComplete()
    if (::page.isInitialized) page.contentDescription = "${Calibrator.MARK} ${Calibrator.SETTLED}"
  }

  private fun build(ui: PanelUi): View = LinearLayout(this).apply {
    page = this
    orientation = LinearLayout.VERTICAL
    setBackgroundColor(ui.card)
    setPadding(ui.dp(20), ui.dp(56), ui.dp(20), ui.dp(56))
    // Without this Android leaves a plain container out of what it reports.
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    contentDescription = Calibrator.MARK
    fun wide(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(top) }
    addView(ui.text(24f, bold = true).apply { text = "Measuring your phone"; gravity = Gravity.CENTER })
    addView(ui.text(15f, ui.weak).apply { text = "Don't touch the screen for a few seconds. This only uses this page. Press Back to stop."; gravity = Gravity.CENTER }, wide(8))
    if (!second) addView(Pad(ui), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = ui.dp(20) }) else addView(View(context), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    val counter = ui.text(14f, ui.weak).apply { text = "0"; gravity = Gravity.CENTER }
    addView(counter, wide(12))
    val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    addView(row, wide(12))
    fun add(label: String, name: String, onClick: () -> Unit) = row.addView(
      ui.button(label, false, onClick).apply { contentDescription = name },
      LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = ui.dp(6); marginEnd = ui.dp(6) },
    )
    if (second) add("Back", Calibrator.BACK) { finish() } else {
      add("Move", Calibrator.RUN) { move(counter, 0) }
      add("Next", Calibrator.NEXT) { startActivity(Intent(this@CalibrationActivity, CalibrationActivity::class.java).putExtra(SECOND, true)) }
    }
  }

  /** Something that keeps changing for most of a second, like a page filling in. */
  private fun move(counter: TextView, n: Int) {
    counter.text = n.toString()
    if (n < 55) main.postDelayed({ move(counter, n + 1) }, 16)
  }

  override fun onDestroy() {
    main.removeCallbacksAndMessages(null)
    super.onDestroy()
  }

  @SuppressLint("ViewConstructor")
  private inner class Pad(private val ui: PanelUi) : View(this) {
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ui.accent }
    private val hits = mutableListOf<Pair<Float, Float>>()

    init {
      background = ui.shape(ui.field, 24, ui.line)
      contentDescription = "${Calibrator.PAD} 0"
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
      if (e.actionMasked == MotionEvent.ACTION_UP) {
        hits.add(e.x to e.y)
        contentDescription = "${Calibrator.PAD} ${hits.size} at ${e.rawX.toInt()},${e.rawY.toInt()}"
        invalidate()
      }
      return true
    }

    override fun onDraw(canvas: Canvas) {
      hits.forEach { (x, y) -> canvas.drawCircle(x, y, ui.dp(9).toFloat(), dot) }
    }
  }

  companion object {
    private const val SECOND = "second"
    const val DONE = "done"
  }
}
