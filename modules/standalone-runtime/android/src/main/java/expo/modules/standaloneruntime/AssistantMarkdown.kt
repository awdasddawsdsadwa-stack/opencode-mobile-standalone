package expo.modules.standaloneruntime

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/** Bold, code and bullets, which is all a short spoken-style reply uses. The app shows the full thing. */
object AssistantMarkdown {
  private val SPANS = Regex("""\*\*(.+?)\*\*|`([^`\n]+)`""")

  fun render(markdown: String): CharSequence {
    val text = markdown.trim()
      .replace(Regex("(?m)^#{1,6}\\s+(.+)$"), "**$1**")
      .replace(Regex("(?m)^(\\s*)[-*]\\s+"), "$1• ")
      .replace(Regex("""\[([^\]]+)]\(([^)]*)\)"""), "$1 ($2)")
    val out = SpannableStringBuilder()
    var last = 0
    for (m in SPANS.findAll(text)) {
      out.append(text, last, m.range.first)
      val bold = m.groupValues[1].isNotEmpty()
      val start = out.length
      out.append(if (bold) m.groupValues[1] else m.groupValues[2])
      out.setSpan(if (bold) StyleSpan(Typeface.BOLD) else TypefaceSpan("monospace"), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      last = m.range.last + 1
    }
    return out.append(text, last, text.length)
  }
}
