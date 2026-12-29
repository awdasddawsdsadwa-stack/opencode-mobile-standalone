package expo.modules.standaloneruntime

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The real screen, through the connection Android gives UI tests to its shell
 * user. Only works inside the helper. The connection stays open while it is in
 * use, so an action takes milliseconds; the `input` and `uiautomator` commands
 * start a new process every time.
 */
class AndroidScreen(private val shell: DeviceShell, private val ownPackage: String) : PhoneScreen {
  private var ui: UiAutomation? = null
  private var usedAt = 0L

  /** When the screen last said it changed, and when we last did something to it. */
  @Volatile private var changedAt = 0L
  private var actedAt = 0L
  private var reaction = 130L
  /** The app that should make way for another one. */
  private var leaving: String? = null
  private val idle = Executors.newSingleThreadScheduledExecutor { Thread(it, "screen-idle").apply { isDaemon = true } }

  init {
    // Other apps can tell that something reads the screen, and it costs battery. Let go when unused.
    idle.scheduleWithFixedDelay({ runCatching { release() } }, 30, 30, TimeUnit.SECONDS)
  }

  @Synchronized
  private fun release() {
    val current = ui ?: return
    if (SystemClock.uptimeMillis() - usedAt < IDLE_MS) return
    ui = null
    runCatching { UiAutomation::class.java.getMethod("disconnect").invoke(current) }
  }

  @Synchronized
  private fun automation(): UiAutomation {
    usedAt = SystemClock.uptimeMillis()
    ui?.let { return it }
    val looper = HandlerThread("screen").apply { start() }.looper
    val connection = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor().newInstance()
    val type = Class.forName("android.app.IUiAutomationConnection")
    val made = UiAutomation::class.java.getDeclaredConstructor(Looper::class.java, type)
      .apply { isAccessible = true }.newInstance(looper, connection) as UiAutomation
    try {
      // 1: leave the user's own accessibility services (a screen reader, say) running.
      UiAutomation::class.java.getMethod("connect", Int::class.javaPrimitiveType).invoke(made, 1)
    } catch (t: Throwable) {
      looper.quit()
      throw IllegalStateException("Another tool is already reading the screen (${(t.cause ?: t).message})")
    }
    made.serviceInfo = made.serviceInfo.apply {
      flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
    }
    made.setOnAccessibilityEventListener { changedAt = SystemClock.uptimeMillis() }
    ui = made
    return made
  }

  /** A context for asking the system things. Some phones break it, so everything has a fallback. */
  private val context: Context? by lazy {
    runCatching {
      if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
      val type = Class.forName("android.app.ActivityThread")
      val thread = type.getMethod("systemMain").invoke(null)
      type.getMethod("getSystemContext").invoke(thread) as Context
    }.getOrNull()
  }

  /** Must run on the helper's main thread, before the server starts. */
  fun prepare() {
    context
  }

  override fun blocked(): String? {
    if (!isAwake()) {
      key(KeyEvent.KEYCODE_WAKEUP)
      SystemClock.sleep(700)
    }
    return if (isLocked()) "The phone is locked. Only the user can unlock it. Stop here and tell them." else null
  }

  private fun isAwake(): Boolean = runCatching { (context!!.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive }
    .getOrElse { shell.exec("dumpsys power | grep -q 'mWakefulness=Awake'", 10).exitCode == 0 }

  private fun isLocked(): Boolean = runCatching { (context!!.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked }
    .getOrElse { shell.exec("dumpsys window | grep -qE 'mDreamingLockscreen=true|isKeyguardShowing=true|mShowingLockscreen=true'", 10).exitCode == 0 }

  // --- Looking ---

  override fun snapshot(): Snapshot {
    val a = automation()
    // Android keeps what it last read, and a changed screen can come back stale
    // or with parts missing. Setting the service info is what empties it on
    // versions before 14, which have no call for it.
    runCatching { if (Build.VERSION.SDK_INT >= 34) a.clearCache() else a.serviceInfo = a.serviceInfo }
    var keyboard: Box? = null
    var barSeen = false
    val found = mutableListOf<ScreenWindow>()
    val all = runCatching { a.windows }.getOrDefault(emptyList()).sortedByDescending { it.layer }
    val size = displaySize(all)
    val budget = intArrayOf(MAX_NODES)
    for (w in all) {
      val box = Rect().also { w.getBoundsInScreen(it) }.toBox()
      if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) { keyboard = box; continue }
      if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION && w.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
      // The status and navigation bars. The open notification shade is much taller.
      if (w.type == AccessibilityWindowInfo.TYPE_SYSTEM && box.height < size.second * 3 / 10) {
        val root = rootOf(w)
        if (root?.packageName == ownPackage) barSeen = true
        if (root == null || root.packageName == "com.android.systemui") continue
      }
      val root = rootOf(w) ?: continue
      val pkg = root.packageName?.toString().orEmpty()
      // Our own bar with the Stop button.
      if (pkg == ownPackage && w.type == AccessibilityWindowInfo.TYPE_SYSTEM) { barSeen = true; continue }
      found.add(ScreenWindow(pkg, convert(root, budget, 0) ?: continue))
      // Whatever is behind a full-screen window can't be seen or touched.
      if (box.width >= size.first * 95 / 100 && box.height >= size.second * 85 / 100) break
    }
    if (found.isEmpty()) {
      a.rootInActiveWindow?.let { root -> convert(root, budget, 0)?.let { found.add(ScreenWindow(root.packageName?.toString().orEmpty(), it)) } }
    }
    return Snapshot(size.first, size.second, found, keyboard, barHidden = !barSeen)
  }

  /** One request for the whole window where Android can (13 and later), instead of one per few nodes. */
  private fun rootOf(w: AccessibilityWindowInfo): AccessibilityNodeInfo? =
    if (Build.VERSION.SDK_INT >= 33) w.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID) else w.root

  private fun displaySize(windows: List<AccessibilityWindowInfo>): Pair<Int, Int> {
    runCatching {
      val m = android.util.DisplayMetrics()
      @Suppress("DEPRECATION")
      (context!!.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager).getDisplay(0).getRealMetrics(m)
      if (m.widthPixels > 0) return m.widthPixels to m.heightPixels
    }
    val r = Rect()
    windows.forEach { w -> r.union(Rect().also { w.getBoundsInScreen(it) }) }
    return r.right.coerceAtLeast(1) to r.bottom.coerceAtLeast(1)
  }

  private fun Rect.toBox() = Box(left, top, right, bottom)

  private fun convert(n: AccessibilityNodeInfo, budget: IntArray, depth: Int): UiNode? {
    if (budget[0]-- <= 0 || depth > MAX_DEPTH || !n.isVisibleToUser) return null
    val children = (0 until n.childCount).mapNotNull { i -> n.getChild(i)?.let { convert(it, budget, depth + 1) } }
    val hintShown = Build.VERSION.SDK_INT >= 26 && n.isShowingHintText
    val text = n.text?.toString().orEmpty()
    return UiNode(
      role = role(n),
      text = if (hintShown) "" else text,
      description = n.contentDescription?.toString().orEmpty(),
      hint = (if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString() else null) ?: if (hintShown) text else "",
      viewId = n.viewIdResourceName.orEmpty(),
      box = Rect().also { n.getBoundsInScreen(it) }.toBox(),
      clickable = n.isClickable,
      longClickable = n.isLongClickable,
      scrollable = n.isScrollable,
      editable = n.isEditable,
      checkable = n.isCheckable,
      checked = @Suppress("DEPRECATION") n.isChecked,
      selected = n.isSelected,
      focused = n.isFocused,
      password = n.isPassword,
      enabled = n.isEnabled,
      children = children,
      handle = n,
    )
  }

  private fun role(n: AccessibilityNodeInfo): String {
    val type = n.className?.toString()?.substringAfterLast('.').orEmpty()
    return when {
      n.isEditable -> "field"
      type.contains("Switch") || type.contains("Toggle") -> "switch"
      type.contains("CheckBox") -> "checkbox"
      type.contains("RadioButton") -> "radio"
      type.contains("Button") -> "button"
      type.contains("SeekBar") -> "slider"
      n.isScrollable -> "list"
      type.contains("Image") -> "image"
      n.isClickable -> "item"
      else -> "view"
    }
  }

  override fun picture(scale: Double): Picture? {
    val shot = automation().takeScreenshot() ?: return null
    val soft = if (shot.config == Bitmap.Config.HARDWARE) shot.copy(Bitmap.Config.ARGB_8888, false) else shot
    val small = Bitmap.createScaledBitmap(soft, (shot.width * scale).toInt().coerceAtLeast(1), (shot.height * scale).toInt().coerceAtLeast(1), true)
    val out = ByteArrayOutputStream(96 * 1024)
    small.compress(Bitmap.CompressFormat.JPEG, 72, out)
    return Picture(out.toByteArray())
  }

  override fun warm() {
    automation()
    apps()
  }

  private fun acted(switchesApp: Boolean = false) {
    leaving = if (switchesApp) front() else null
    actedAt = SystemClock.uptimeMillis()
  }

  private fun front() = automation().rootInActiveWindow?.packageName?.toString()

  override fun settle(quietMs: Long, timeoutMs: Long) {
    // First let the action take effect: right after a tap the old screen is still quiet.
    if (actedAt != 0L) {
      val from = leaving
      val until = actedAt + if (from != null) SWITCH_MS else (reaction * 3).coerceIn(REACT_MIN_MS, REACT_MAX_MS)
      while (SystemClock.uptimeMillis() < until && (changedAt < actedAt || from != null && front() == from)) SystemClock.sleep(25)
      // Learn how quick this phone is, so a tap that changes nothing isn't waited on for long.
      if (changedAt >= actedAt) reaction = (reaction * 3 + (changedAt - actedAt)) / 4
      actedAt = 0
      leaving = null
    }
    // A video or a blinking cursor never goes quiet; the limit is the normal way out then.
    try {
      automation().waitForIdle(quietMs, timeoutMs)
    } catch (_: TimeoutException) {
    }
  }

  // --- Acting ---

  override fun perform(gesture: Gesture) {
    val a = automation()
    acted()
    val fingers = gesture.paths.size
    val ids = Array(fingers) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
    val spots = Array(fingers) { MotionEvent.PointerCoords().apply { pressure = 1f; size = 1f } }
    fun place(progress: Double) = spots.forEachIndexed { i, c -> gesture.at(i, progress).let { c.x = it.x.toFloat(); c.y = it.y.toFloat() } }

    repeat(gesture.times) { round ->
      // Within Android's double-tap window, but not so close that it looks like one touch.
      if (round > 0) SystemClock.sleep(90)
      val down = SystemClock.uptimeMillis()
      fun send(action: Int, count: Int) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, count, ids, spots, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        // Waiting for the app after every move would make movement jerky and slow.
        val ok = a.injectInputEvent(event, action != MotionEvent.ACTION_MOVE)
        event.recycle()
        check(ok) { "Android refused the touch" }
      }
      fun extra(action: Int, finger: Int) = action or (finger shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

      place(0.0)
      send(MotionEvent.ACTION_DOWN, 1)
      for (i in 1 until fingers) send(extra(MotionEvent.ACTION_POINTER_DOWN, i), i + 1)
      SystemClock.sleep(gesture.holdBeforeMs)
      if (gesture.moveMs > 0 && gesture.paths.any { it.size > 1 }) {
        val started = SystemClock.uptimeMillis()
        while (true) {
          val t = ((SystemClock.uptimeMillis() - started).toDouble() / gesture.moveMs).coerceAtMost(1.0)
          place(t)
          send(MotionEvent.ACTION_MOVE, fingers)
          if (t >= 1.0) break
          SystemClock.sleep(8)
        }
        SystemClock.sleep(gesture.holdAfterMs)
        send(MotionEvent.ACTION_MOVE, fingers)
      }
      for (i in fingers - 1 downTo 1) send(extra(MotionEvent.ACTION_POINTER_UP, i), i + 1)
      send(MotionEvent.ACTION_UP, 1)
    }
  }

  private fun handle(node: UiNode) = node.handle as? AccessibilityNodeInfo

  override fun click(node: UiNode): Boolean {
    acted()
    return handle(node)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
  }

  override fun scroll(node: UiNode, forward: Boolean): Boolean {
    val n = handle(node) ?: return false
    // Up and down where the list says so: "forward" can also mean the next tab of a pager.
    val vertical = if (forward) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
    val either = if (forward) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD
    val offered = n.actionList
    val action = when {
      vertical in offered -> vertical
      either in offered && !offered.any { it == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT || it == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT } -> either
      else -> return false
    }
    acted()
    return n.performAction(action.id)
  }

  override fun setText(node: UiNode, text: String): Boolean {
    acted()
    val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
    val target = automation().findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable && !it.isPassword } ?: handle(node) ?: return false
    return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
  }

  override fun submit(node: UiNode?): Boolean {
    acted()
    if (Build.VERSION.SDK_INT >= 30) {
      val target = automation().findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: node?.let { handle(it) }
      if (target?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) == true) return true
    }
    return key(KeyEvent.KEYCODE_ENTER)
  }

  private fun key(code: Int): Boolean {
    val at = SystemClock.uptimeMillis()
    return listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).all { action ->
      automation().injectInputEvent(KeyEvent(at, SystemClock.uptimeMillis(), action, code, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), true)
    }
  }

  override fun key(name: String): Boolean {
    acted(switchesApp = name == "home" || name == "recents")
    return press(name)
  }

  private fun press(name: String): Boolean = when (name) {
    "back" -> automation().performGlobalAction(1)
    "home" -> automation().performGlobalAction(2)
    "recents" -> automation().performGlobalAction(3)
    "notifications" -> automation().performGlobalAction(4)
    "quick_settings" -> automation().performGlobalAction(5)
    "enter" -> key(KeyEvent.KEYCODE_ENTER)
    "volume_up" -> key(KeyEvent.KEYCODE_VOLUME_UP)
    "volume_down" -> key(KeyEvent.KEYCODE_VOLUME_DOWN)
    "mute" -> key(KeyEvent.KEYCODE_VOLUME_MUTE)
    "play_pause" -> key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
    "next_track" -> key(KeyEvent.KEYCODE_MEDIA_NEXT)
    "previous_track" -> key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    "camera" -> key(KeyEvent.KEYCODE_CAMERA)
    "lock" -> key(KeyEvent.KEYCODE_SLEEP)
    "delete" -> key(KeyEvent.KEYCODE_DEL)
    "tab" -> key(KeyEvent.KEYCODE_TAB)
    else -> false
  }

  // --- Apps ---

  private var appsAt = 0L
  private var appList: List<AppInfo> = emptyList()

  @Synchronized
  override fun apps(refresh: Boolean): List<AppInfo> {
    if (!refresh && appList.isNotEmpty() && SystemClock.uptimeMillis() - appsAt < 5 * 60_000) return appList
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    appList = runCatching {
      val pm = context!!.packageManager
      pm.queryIntentActivities(intent, 0).map {
        AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName, "${it.activityInfo.packageName}/${it.activityInfo.name}")
      }
    }.getOrDefault(emptyList()).ifEmpty {
      // Without names, match on the package: "com.whatsapp" still answers to "whatsapp".
      shell.exec("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER", 20).stdout.lines()
        .map { it.trim() }.filter { '/' in it && ' ' !in it }
        .map { AppInfo(it.substringBefore('/').substringAfterLast('.'), it.substringBefore('/'), it) }
    }
    appsAt = SystemClock.uptimeMillis()
    return appList
  }

  override fun openApp(app: AppInfo) {
    acted()
    // The flags a launcher uses, so an app that is already open comes back as it was.
    val res = shell.exec("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n ${DeviceTools.quote(app.component)}", 20)
    check(res.exitCode == 0 && "Error" !in res.stdout + res.stderr) { "Could not open ${app.label}: ${DeviceTools.formatResult(res).trim().take(200)}" }
  }

  override fun openLink(url: String): String? {
    acted()
    val res = shell.exec("am start -W -a android.intent.action.VIEW -d ${DeviceTools.quote(url)}", 20)
    return if (res.exitCode == 0 && "Error" !in res.stdout + res.stderr) null else "Nothing on this phone could open that link."
  }

  private companion object {
    const val IDLE_MS = 90_000L
    /** How long something may take to react before it counts as having done nothing. */
    const val REACT_MIN_MS = 250L
    const val REACT_MAX_MS = 1_000L
    const val SWITCH_MS = 1_500L
    const val MAX_NODES = 1_500
    const val MAX_DEPTH = 50
  }
}
