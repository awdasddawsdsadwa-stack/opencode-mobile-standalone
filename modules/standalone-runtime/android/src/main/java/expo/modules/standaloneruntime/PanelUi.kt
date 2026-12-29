package expo.modules.standaloneruntime

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.TextView

/** Colours and small views shared by the assistant panel and the control bar, matching the app. */
class PanelUi(val context: Context) {
  private val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
  val card = Color.parseColor(if (dark) "#262624" else "#FAF9F5")
  val field = Color.parseColor(if (dark) "#30302E" else "#FFFFFF")
  val line = Color.parseColor(if (dark) "#3E3E3A" else "#E3E1D8")
  val strong = Color.parseColor(if (dark) "#F5F4EE" else "#1F1E1B")
  val weak = Color.parseColor(if (dark) "#A8A69C" else "#6B6962")
  val accent = Color.parseColor(if (dark) "#D97757" else "#B8532E")

  fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

  fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
    stroke?.let { setStroke(dp(1), it) }
  }

  fun text(size: Float, color: Int = strong, bold: Boolean = false) = TextView(context).apply {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
    setTextColor(color)
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
  }

  private fun press(content: GradientDrawable) = RippleDrawable(ColorStateList.valueOf(Color.argb(40, 128, 128, 128)), content, null)

  fun button(label: String, primary: Boolean, onClick: () -> Unit) = text(15f, if (primary) Color.WHITE else strong, bold = true).apply {
    text = label
    gravity = Gravity.CENTER
    minHeight = dp(44)
    setPadding(dp(18), dp(8), dp(18), dp(8))
    background = press(if (primary) shape(accent, 22) else shape(field, 22, line))
    setOnClickListener { onClick() }
  }

  fun icon(res: Int, label: String, tint: Int = weak, fill: Int = Color.TRANSPARENT, onClick: () -> Unit) = ImageView(context).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(tint)
    contentDescription = label
    scaleType = ImageView.ScaleType.CENTER
    background = press(shape(fill, 24))
    isFocusable = true
    setOnClickListener { onClick() }
  }

  fun View.shown(yes: Boolean) { visibility = if (yes) View.VISIBLE else View.GONE }
}
