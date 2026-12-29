package expo.modules.standaloneruntime

/** What is on screen, in a form that is easy to test and to describe to a model. No Android APIs. */

data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
  val cx get() = (left + right) / 2
  val cy get() = (top + bottom) / 2
  val width get() = right - left
  val height get() = bottom - top
  fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
}

class UiNode(
  val role: String,
  val text: String = "",
  /** Spoken label, for things without text such as icons. */
  val description: String = "",
  val hint: String = "",
  val viewId: String = "",
  val box: Box,
  val clickable: Boolean = false,
  val longClickable: Boolean = false,
  val scrollable: Boolean = false,
  val editable: Boolean = false,
  val checkable: Boolean = false,
  val checked: Boolean = false,
  val selected: Boolean = false,
  val focused: Boolean = false,
  val password: Boolean = false,
  val enabled: Boolean = true,
  /** A spinner: more is coming. */
  val loading: Boolean = false,
  val children: List<UiNode> = emptyList(),
  /** The platform's own node, for acting on it. */
  val handle: Any? = null,
) {
  val actionable get() = clickable || longClickable || scrollable || editable || checkable
}

class ScreenWindow(val packageName: String, val root: UiNode, val id: Int = 0)

class Snapshot(
  val width: Int,
  val height: Int,
  /** Front to back. */
  val windows: List<ScreenWindow>,
  val keyboard: Box? = null,
  /** Android hides windows like our bar on some of its own screens, without telling us. */
  val barHidden: Boolean = false,
) {
  val packageName get() = windows.firstOrNull()?.packageName.orEmpty()

  val loading: Boolean get() {
    fun spins(n: UiNode): Boolean = n.loading || n.children.any(::spins)
    return windows.any { spins(it.root) }
  }
}

/** A line of the description. Things that can be acted on have a [ref]. */
class Element(val ref: Int?, val label: String, val node: UiNode, val packageName: String)

class ScreenText(val snapshot: Snapshot, val elements: List<Element>, val cut: Boolean, private val scale: Double) {
  fun byRef(ref: Int): Element? = elements.firstOrNull { it.ref == ref }

  /** The smallest thing that can be acted on at a point, in phone pixels. */
  fun at(x: Int, y: Int): Element? =
    elements.filter { it.ref != null && it.node.box.contains(x, y) }.minByOrNull { it.node.box.width.toLong() * it.node.box.height }

  fun labels() = elements.map { it.label }

  /**
   * What a person means by [wanted]. The best kind of match wins: the exact
   * name, then the title of a row, then the start, then anywhere. Several of
   * the best kind are all returned, for the model to choose.
   */
  fun match(wanted: String, fields: Boolean = false, anything: Boolean = false): List<Element> {
    val w = wanted.trim().lowercase()
    if (w.isEmpty()) return emptyList()
    val kinds: List<(String) -> Boolean> = listOf(
      { it == w }, { it.substringBefore(" · ") == w }, { it.split(" · ").contains(w) }, { it.startsWith(w) }, { it.contains(w) },
    )
    // Plain text counts only when nothing touchable fits: a heading often repeats a button's name.
    val pools = if (fields) listOf(elements.filter { it.node.editable }) else listOf(elements.filter { it.ref != null && !it.node.scrollable }, elements.filter { it.ref == null })
    for (pool in pools) for (kind in kinds) {
      val found = pool.filter { kind(it.label.lowercase()) || fields && kind(it.node.hint.lowercase()) }
      if (found.isNotEmpty()) return if (anything) found else found.distinctBy { it.node.box }
    }
    return emptyList()
  }

  fun render(): String {
    if (elements.isEmpty()) return "(nothing readable on this screen)"
    val lines = elements.map { e ->
      if (e.ref == null) return@map e.label
      val n = e.node
      val traits = buildList {
        if (n.checkable) add(if (n.checked) "on" else "off")
        if (n.selected) add("selected")
        if (n.focused && n.editable) add("focused")
        if (n.scrollable) add("scrolls")
        if (n.password) add("password, the user fills this in")
        if (!n.enabled) add("disabled")
      }
      val name = if (e.label.isEmpty()) "(no label)" else "\"${e.label}\""
      val at = "@${(n.box.cx * scale).toInt()},${(n.box.cy * scale).toInt()}"
      "[${e.ref}] ${n.role} $name $at" + if (traits.isEmpty()) "" else " (${traits.joinToString()})"
    }
    return lines.joinToString("\n") + if (cut) "\n(more on this screen was left out; scroll to see it)" else ""
  }

  companion object {
    private const val MAX_ELEMENTS = 140
    private const val MAX_LABEL = 160

    fun of(snapshot: Snapshot, scale: Double): ScreenText {
      val out = mutableListOf<Element>()
      var next = 1
      var cut = false

      fun visit(node: UiNode, pkg: String, inside: Boolean) {
        if (out.size >= MAX_ELEMENTS) { cut = true; return }
        if (node.box.width <= 0 || node.box.height <= 0) return
        val own = ownLabel(node)
        if (node.actionable) {
          // A row is often a clickable box around plain text. Name it after that text.
          val merged = !node.scrollable && !node.editable
          val label = if (own.isNotEmpty() || !merged) own else gather(node).ifEmpty { idLabel(node.viewId) }
          val extra = if (merged && own.isNotEmpty()) gather(node, skip = own) else ""
          out.add(Element(next++, clean(listOf(label, extra).filter { it.isNotEmpty() }.joinToString(" · ")), node, pkg))
          node.children.forEach { visit(it, pkg, inside = merged) }
          return
        }
        if (own.isNotEmpty() && !inside) out.add(Element(null, own, node, pkg))
        node.children.forEach { visit(it, pkg, inside) }
      }

      snapshot.windows.forEach { visit(it.root, it.packageName, false) }
      return ScreenText(snapshot, out, cut, scale)
    }

    private fun ownLabel(n: UiNode): String = clean(
      when {
        n.password -> n.hint.ifEmpty { n.description }
        n.text.isNotBlank() -> n.text
        n.description.isNotBlank() -> n.description
        else -> n.hint
      },
    )

    /** Text of everything inside [node] that isn't itself something to act on. */
    private fun gather(node: UiNode, skip: String = ""): String {
      val parts = linkedSetOf<String>()
      fun walk(n: UiNode) {
        for (c in n.children) {
          if (c.actionable) continue
          ownLabel(c).takeIf { it.isNotEmpty() && it != skip }?.let { parts.add(it) }
          walk(c)
        }
      }
      walk(node)
      return parts.joinToString(" · ")
    }

    private fun idLabel(id: String) = id.substringAfterLast('/').replace('_', ' ')

    private fun clean(s: String): String {
      val one = s.replace(Regex("\\s+"), " ").trim()
      return if (one.length > MAX_LABEL) one.take(MAX_LABEL - 1) + "…" else one
    }
  }
}

/** Which taps need the user, whatever the model thinks. */
object ControlRules {
  /** Android's own permission and install prompts. Saying yes to these is the user's job. */
  private val PROMPTS = Regex("""(permissioncontroller|packageinstaller)$""")

  private val COSTS_OR_DESTROYS = listOf(
    Regex("""\b(pay|pay now|buy|buy now|purchase|check ?out|place (the |my )?order|order now|confirm (order|payment|purchase|transfer)|subscribe|start (free )?trial|send money|transfer|donate|withdraw|cash (in|out)|top[ -]?up|bid)\b""", RegexOption.IGNORE_CASE),
    Regex("""\b(delete|erase|uninstall|factory reset|reset (phone|all|settings)|clear (data|storage|all data)|format|empty (trash|bin)|close account|deactivate)\b""", RegexOption.IGNORE_CASE),
    Regex("""\b(install|update all)\b""", RegexOption.IGNORE_CASE),
    Regex("""支付|付款|购买|立即购买|下单|转账|删除|卸载|清除数据|支払|購入|注文を確定|送金|削除|アンインストール|初期化|[Оо]платить|[Кк]упить|[Оо]формить заказ|[Пп]еревести|[Уу]далить|[Сс]бросить"""),
  )

  fun isSystemPrompt(packageName: String) = PROMPTS.containsMatchIn(packageName)

  /** Long labels are content (a headline, a message), not a button. */
  fun needsApproval(label: String): Boolean = label.length <= 48 && COSTS_OR_DESTROYS.any { it.containsMatchIn(label) }
}
