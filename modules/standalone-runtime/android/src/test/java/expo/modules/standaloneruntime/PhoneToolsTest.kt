package expo.modules.standaloneruntime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Base64
import kotlin.concurrent.thread

class PhoneToolsTest {
  private class FakeScreen : PhoneScreen {
    val log = mutableListOf<String>()
    var pkg = "com.shop"
    var keyboard: Box? = null
    var locked = false
    var pictures = 0
    var nodes = listOf(
      UiNode("item", box = Box(0, 200, 720, 300), clickable = true, children = listOf(
        UiNode("view", "Wireless earbuds", box = Box(0, 200, 300, 300)), UiNode("view", "₱899", box = Box(300, 200, 700, 300)),
      )),
      UiNode("button", "Pay now", box = Box(0, 1400, 720, 1500), clickable = true),
      UiNode("field", hint = "Search", box = Box(0, 100, 720, 180), editable = true, clickable = true),
      UiNode("field", text = "hunter2", hint = "Password", box = Box(0, 500, 720, 580), editable = true, password = true),
      UiNode("switch", "Wi-Fi", box = Box(0, 600, 720, 700), checkable = true, checked = true, clickable = true),
      UiNode("view", "Free delivery today", box = Box(0, 720, 720, 760)),
    )
    override fun blocked() = if (locked) "The phone is locked." else null
    /** When set, a swipe up moves to the next page of nodes. */
    var pages: List<List<UiNode>>? = null
    var page = 0
    override fun snapshot() = Snapshot(720, 1612, listOf(ScreenWindow(pkg, UiNode("view", box = Box(0, 0, 720, 1612), children = pages?.let { listOf(UiNode("list", box = Box(0, 100, 720, 1500), scrollable = true, children = it[page])) } ?: nodes))), keyboard)
    override fun picture(scale: Double): Picture { pictures++; return Picture(byteArrayOf(1, 2, 3)) }
    override fun perform(gesture: Gesture) {
      pages?.let { p -> if (gesture.moveMs > 0) page = (page + if (gesture.paths[0][0].y > gesture.paths[0].last().y) 1 else -1).coerceIn(p.indices) }
      val move = if (gesture.moveMs > 0) "→" + gesture.paths.joinToString("|") { p -> p.last().let { "${it.x},${it.y}" } } else ""
      log.add("${gesture.paths.joinToString("|") { p -> p[0].let { "${it.x},${it.y}" } }}$move x${gesture.times}${if (gesture.holdBeforeMs > 100) " held" else ""}")
    }
    override fun click(node: UiNode): Boolean { log.add("click ${node.text}${node.hint}"); return true }
    override fun setText(node: UiNode, text: String): Boolean { log.add("text $text"); return true }
    override fun key(name: String): Boolean { log.add("key $name"); return true }
    /** A slow phone: the list moves only after this many looks. */
    var lag = 0
    override fun scroll(node: UiNode, forward: Boolean): Boolean {
      val p = pages ?: return false
      val next = page + if (forward) 1 else -1
      if (next !in p.indices) return false
      if (lag > 0) { lag--; return true }
      page = next
      return true
    }
    override fun submit(node: UiNode?): Boolean { log.add("submit"); return true }
    var installed = false
    override fun warm() = Unit
    override fun apps(refresh: Boolean) = (if (refresh) listOf(AppInfo("Brand New", "com.fresh", "com.fresh/.A")).also { installed = true } else emptyList()) + listOf(AppInfo("Clock", "com.clock", "com.clock/.A"), AppInfo("Messages", "com.sms", "com.sms/.A"), AppInfo("Messenger", "com.fb", "com.fb/.A"), AppInfo("OpenCode", "me", "me/.A"))
    override fun openApp(app: AppInfo) { log.add("open ${app.packageName}"); pkg = app.packageName }
    override fun openLink(url: String): String? { log.add("link $url"); return null }
    /** Something on screen that never stops changing, such as a video. */
    var restless = false
    override fun settle(quietMs: Long, timeoutMs: Long): Boolean { settles.add(timeoutMs); return !restless }
    val settles = mutableListOf<Long>()
    var tuned: Tuning? = null
    override fun tune(tuning: Tuning) { tuned = tuning }
    @Volatile var moving = true
    override fun animations(on: Boolean) { moving = on }
  }

  private val screen = FakeScreen()
  private val state = ControlState().apply { configure(JSONObject().put("mode", "always").put("model", "a/one")) }
  private var shown = 0
  @Volatile private var requests = 0
  private val tools = PhoneTools(screen, state, "me", { shown++; state.barSeen(Box(200, 40, 500, 100)) }, { requests++ })

  private fun raw(name: String, args: String = "{}") = tools.call(name, JSONObject(args))
  private fun text(r: JSONObject) = r.getJSONArray("content").getJSONObject(0).getString("text")
  private fun call(name: String, args: String = "{}") = text(raw(name, args))
  private fun images(r: JSONObject) = (0 until r.getJSONArray("content").length()).count { r.getJSONArray("content").getJSONObject(it).getString("type") == "image" }
  private fun ready(sees: Boolean = false) { state.setCanSee(sees); call("screen"); screen.log.clear() }

  /** Reads the code out of the test picture, the way a model with eyes would. */
  private fun readPicture(r: JSONObject): String {
    val png = Base64.getDecoder().decode(r.getJSONArray("content").getJSONObject(1).getString("data"))
    // Decoded by hand: Android's build has no javax.imageio.
    val file = java.nio.ByteBuffer.wrap(png).apply { position(8) }
    val packed = java.io.ByteArrayOutputStream()
    var width = 0
    while (file.hasRemaining()) {
      val data = ByteArray(file.int)
      val type = String(ByteArray(4).also { file.get(it) })
      file.get(data)
      file.int
      if (type == "IHDR") width = java.nio.ByteBuffer.wrap(data).int
      if (type == "IDAT") packed.write(data)
    }
    val pixels = java.util.zip.InflaterInputStream(ByteArrayInputStream(packed.toByteArray())).readBytes()
    fun ink(x: Int, y: Int) = (pixels[(y * 12 + 6) * (width + 1) + 1 + x * 12 + 6].toInt() and 0xff) < 128
    val known = (0..9).associateBy { d -> VisionTest.dots(d.toString()).drop(3).take(7).joinToString("") { row -> row.drop(3).take(5).joinToString("") { if (it) "1" else "0" } } }
    return (0 until (width / 12 - 6 + 2) / 7).joinToString("") { i -> known.getValue((0 until 7).joinToString("") { y -> (0 until 5).joinToString("") { x -> if (ink(3 + i * 7 + x, 3 + y)) "1" else "0" } }).toString() }
  }

  /** The request is shown by a thread of its own, which may come a moment after the question. */
  private fun assertRequests(count: Int) {
    val deadline = System.currentTimeMillis() + 5_000
    while (requests < count && System.currentTimeMillis() < deadline) Thread.sleep(5)
    assertEquals(count, requests)
  }

  /** The question being asked, however long a busy machine takes to get there. */
  private fun question(): JSONObject {
    val deadline = System.currentTimeMillis() + 10_000
    while (System.currentTimeMillis() < deadline) {
      state.describe().optJSONObject("question")?.let { return it }
      Thread.sleep(5)
    }
    throw AssertionError("nothing was asked")
  }

  // --- Eyesight ---

  @Test fun aModelThatReadsThePictureGetsScreenshots() {
    val test = raw("tap", """{"element":1}""")
    assertEquals(1, images(test))
    assertTrue(call("setup", """{"code":"${readPicture(test)}"}""").contains("You can see pictures"))
    assertEquals(1, images(raw("screen")))
    assertTrue("not asked twice", call("setup").contains("You can see pictures"))
  }

  @Test fun aModelThatCannotSeeGetsTextOnly() {
    raw("setup")
    assertTrue(call("setup", """{"code":"none"}""").contains("can't see pictures"))
    assertEquals(0, images(raw("screen")))
    assertEquals(0, screen.pictures)
  }

  @Test fun guessingFailsAfterOneRetry() {
    raw("setup")
    val again = raw("setup", """{"code":"00000"}""").let { if (images(it) == 0) return else it }
    val wrong = readPicture(again).map { if (it == '9') '0' else it + 1 }.joinToString("")
    assertTrue(call("setup", """{"code":"$wrong"}""").contains("can't see pictures"))
  }

  @Test fun otherAppsCannotWriteTheSettings() {
    val file = File.createTempFile("control", ".json")
    file.setWritable(true, false)
    ControlState(file).configure(JSONObject().put("mode", "off"))
    assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(file.toPath())))
  }

  @Test fun theResultBelongsToOneModelAndSurvivesARestart() {
    val file = File.createTempFile("control", ".json")
    ControlState(file).apply { configure(JSONObject().put("mode", "always").put("model", "a/one")); setCanSee(true) }
    val later = ControlState(file)
    assertEquals(true, later.canSee())
    later.configure(JSONObject().put("model", "b/two"))
    assertNull(later.canSee())
    later.configure(JSONObject().put("model", "a/one"))
    assertEquals(true, later.canSee())
  }

  // --- Seeing and touching ---

  @Test fun theScreenIsDescribedCompactly() {
    ready()
    val s = call("screen")
    assertTrue(s, s.contains("[1] item \"Wireless earbuds · ₱899\" @"))
    assertTrue(s, s.contains("[5] switch \"Wi-Fi\""))
    assertTrue(s, s.contains("(on)"))
    assertTrue(s, s.contains("\nFree delivery today"))
    assertFalse("a typed password is never shown", s.contains("hunter2"))
  }

  @Test fun tapsLandInTheRightPlace() {
    ready()
    call("tap", """{"element":1}""")
    call("tap", """{"element":"[1]","times":2}""")
    call("tap", """{"element":1,"hold":true}""")
    // Screenshot pixels, which are smaller than phone pixels here.
    call("tap", """{"x":${(360 * PhoneTools.PICTURE_SIDE / 1612.0).toInt()},"y":${(250 * PhoneTools.PICTURE_SIDE / 1612.0).toInt()}}""")
    assertEquals(listOf("360,250 x1", "360,250 x2", "360,250 x1 held"), screen.log.take(3))
    val (x, y) = screen.log[3].substringBefore(' ').split(',').map { it.toInt() }
    assertTrue("$x,$y", kotlin.math.abs(x - 360) <= 2 && kotlin.math.abs(y - 250) <= 2)
  }

  @Test fun gesturesUseSeveralFingers() {
    ready()
    call("gesture", """{"kind":"zoom_in"}""")
    call("gesture", """{"kind":"rotate","degrees":90}""")
    call("gesture", """{"kind":"swipe","x":100,"y":800,"to_x":100,"to_y":400,"count":3}""")
    call("gesture", """{"kind":"drag","element":1,"to_x":200,"to_y":600}""")
    call("gesture", """{"kind":"fingers","fingers":[[[50,600],[90,640]],[[200,600],[240,640]]]}""")
    assertEquals(listOf(2, 2, 3, 1, 2), screen.log.map { it.substringBefore('→').split('|').size })
    assertTrue(screen.log[3], screen.log[3].endsWith("held"))
    assertTrue(raw("gesture", """{"kind":"fingers","fingers":"x"}""").getBoolean("isError"))
    assertTrue(call("gesture", """{"kind":"drag","element":1,"to_x":5000,"to_y":10}""").contains("off the screen"))
  }

  @Test fun pinchingOutSpreadsAndPinchingInCloses() {
    fun gap(g: Gesture, t: Double) = g.at(0, t).let { a -> g.at(1, t).let { b -> kotlin.math.hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()) } }
    val area = Box(0, 0, 700, 1000)
    Gesture.pinch(area, 3.0).let { assertEquals(3.0, gap(it, 1.0) / gap(it, 0.0), 0.1) }
    Gesture.pinch(area, 1 / 3.0).let { assertEquals(1 / 3.0, gap(it, 1.0) / gap(it, 0.0), 0.05) }
    Gesture.rotate(area, 90.0).let { assertEquals("fingers stay the same distance apart", gap(it, 0.0), gap(it, 0.5), 6.0) }
  }

  @Test fun severalStepsInOneCall() {
    ready()
    val r = call("steps", """{"steps":[{"tool":"open","app":"clock"},{"tool":"phone.swipe","direction":"up"},{"tool":"key","name":"back"}]}""")
    assertEquals("open com.clock", screen.log[0])
    assertEquals("key back", screen.log[2])
    assertTrue(r, r.startsWith("App: com.clock"))
    screen.log.clear()
    assertTrue(call("steps", """{"steps":[{"tool":"key","name":"home"},{"tool":"tap","element":1}]}""").contains("older screen"))
    assertEquals(listOf("key home"), screen.log)
  }

  @Test fun appsAreFoundByNameAndAmbiguityIsReported() {
    ready()
    call("open", """{"app":"Messages"}""")
    assertEquals("open com.sms", screen.log.last())
    assertTrue(call("open", """{"app":"mess"}""").contains("Several apps"))
    assertTrue(call("open", """{"app":"Bank"}""").contains("No app called"))
    call("open", """{"app":"brand new"}""")
    assertEquals("one installed just now is found", "open com.fresh", screen.log.last())
    assertTrue(call("open", """{"url":"file:///data"}""").contains("Only https"))
  }

  @Test fun typingReplacesAppendsAndSubmits() {
    ready()
    call("type", """{"text":"héllo 🚀","element":3,"submit":true}""")
    assertEquals(listOf("click Search", "text héllo 🚀", "submit"), screen.log)
  }

  // --- What must never happen ---

  @Test fun payingWaitsForTheUser() {
    ready()
    for ((reply, taps) in listOf("Don't" to 0, "Allow" to 1)) {
      screen.log.clear()
      val t = thread { call("tap", """{"element":2}""") }
      val q = question()
      assertTrue(q.getString("text").contains("Pay now"))
      assertEquals("nothing happens before the answer", 0, screen.log.size)
      state.answer(q.getInt("id"), reply)
      t.join(3000)
      assertEquals(taps, screen.log.size)
    }
  }

  @Test fun aGestureCannotPressPayEither() {
    ready()
    val s = PhoneTools.PICTURE_SIDE / 1612.0
    val at = "[${(300 * s).toInt()},${(1450 * s).toInt()}]"
    val t = thread { call("gesture", """{"kind":"fingers","fingers":[[[50,300]],[$at]]}""") }
    val q = question()
    state.answer(q.getInt("id"), "Don't")
    t.join(3000)
    assertEquals(emptyList<String>(), screen.log)
  }

  @Test fun riskyLabelsAreRecognised() {
    for (s in listOf("Pay now", "PLACE ORDER", "Buy", "Send money", "Delete", "Uninstall", "Factory reset", "Install", "Оплатить", "删除", "購入")) assertTrue(s, ControlRules.needsApproval(s))
    for (s in listOf("Payments history and how they work in your country and elsewhere", "Display", "Send", "Search", "Next", "Add to cart", "Installed apps", "Deleted messages")) assertFalse(s, ControlRules.needsApproval(s))
  }

  @Test fun passwordsPermissionPromptsAndThisAppAreOffLimits() {
    ready()
    assertTrue(call("type", """{"text":"x","element":4}""").contains("password"))
    screen.pkg = "com.google.android.permissioncontroller"; call("screen")
    assertTrue(call("tap", """{"element":1}""").contains("Only the user may answer"))
    assertTrue(call("gesture", """{"kind":"drag","element":1,"to_x":100,"to_y":100}""").contains("Only the user"))
    screen.pkg = "me"
    assertTrue(call("screen").contains("the app you run in"))
    assertTrue(call("tap", """{"element":1}""").contains("can't control the app"))
    assertTrue(call("tap", """{"x":100,"y":100}""").contains("can't control the app"))
    assertTrue(call("open", """{"app":"OpenCode"}""").contains("can't control the app"))
    assertEquals(emptyList<String>(), screen.log)
  }

  @Test fun nothingHappensWithoutTheBar() {
    val quiet = ControlState().apply { configure(JSONObject().put("mode", "always")); setCanSee(false); begin("x") }
    var asked = 0
    assertFalse(quiet.waitForBar(50) { asked++ })
    assertEquals(1, asked)
    assertTrue(quiet.waitForBar(2_000) { thread { Thread.sleep(30); quiet.barSeen(Box(0, 0, 10, 10)) } })
    quiet.barSeen(null)
    assertFalse("a hidden bar does not count", quiet.waitForBar(50) { })
    // The bar of the last task is closing. Its final report must not vouch for the next one.
    quiet.barSeen(Box(0, 0, 10, 10))
    quiet.finish()
    quiet.barSeen(Box(0, 0, 10, 10))
    quiet.begin("next task")
    assertFalse("left over from the last task", quiet.waitForBar(50) { })
  }

  @Test fun aQuestionBringsTheBarBack() {
    ready()
    var now = 1_000_000L
    val s = ControlState(now = { now }).apply { configure(JSONObject().put("mode", "always")); begin("x"); barSeen(Box(0, 0, 9, 9)) }
    val back = java.util.concurrent.CountDownLatch(1)
    now += 5_000
    val t = thread { s.ask("Sure?", listOf("Yes")) { back.countDown() } }
    assertTrue(back.await(2, java.util.concurrent.TimeUnit.SECONDS))
    s.stop()
    t.join(1000)
  }

  @Test fun stopWorksAtOnceAndHolds() {
    ready()
    val t = thread { call("wait", """{"seconds":20}""") }
    Thread.sleep(50)
    state.stop()
    t.join(1500)
    assertFalse("stop interrupts a running action", t.isAlive)
    assertTrue(call("tap", """{"element":1}""").contains("pressed Stop"))
    assertEquals(emptyList<String>(), screen.log)
    state.resume()
    call("tap", """{"element":1}""")
    assertEquals(1, screen.log.size)
  }

  @Test fun stopAlsoEndsAQuestion() {
    ready()
    var out = ""
    val t = thread { out = call("tap", """{"element":2}""") }
    while (state.describe().isNull("question")) Thread.sleep(5)
    state.stop()
    t.join(1500)
    assertTrue(out, out.contains("pressed Stop"))
    assertEquals(emptyList<String>(), screen.log)
  }

  @Test fun offAndLockedAreExplained() {
    ready()
    screen.locked = true
    assertTrue(call("screen").contains("locked"))
    state.configure(JSONObject().put("mode", "off"))
    assertTrue(call("setup").contains("turn on Settings > Phone control"))
    assertTrue(text(PhoneTools(null, state, "me", { }).call("setup", JSONObject())).contains("phone access"))
  }

  @Test fun theBarMovesOutOfTheWay() {
    ready()
    screen.nodes = listOf(UiNode("button", "Menu", box = Box(250, 50, 400, 90), clickable = true))
    call("screen")
    val t = thread { while (state.describe().getString("dock") == "top") Thread.sleep(5); state.barSeen(Box(200, 1500, 500, 1560)) }
    call("tap", """{"element":1}""")
    t.join(1000)
    assertEquals(listOf("325,70 x1"), screen.log)
  }

  @Test fun somethingUnderTheKeyboardIsPressedDirectly() {
    ready()
    screen.keyboard = Box(0, 1000, 720, 1612)
    screen.nodes = listOf(UiNode("button", "Next", box = Box(0, 1400, 720, 1500), clickable = true))
    call("screen")
    call("tap", """{"element":1}""")
    assertEquals(listOf("click Next"), screen.log)
  }

  @Test fun theShellCannotTapBehindTheUsersBack() {
    for (c in listOf("input tap 1 2", "sleep 1; input swipe 1 2 3 4", "sh -c 'input text hi'", "/system/bin/input keyevent 4", "input -d 0 tap 1 1", "input touchscreen tap 1 1")) assertTrue(c, DeviceTools.injectsInput(c))
    for (c in listOf("dumpsys input", "cat input.txt", "echo input text", "ls | grep input", "pm list packages")) if (c != "echo input text") assertFalse(c, DeviceTools.injectsInput(c))
  }

  @Test fun arraysSayWhatTheyHold() {
    for (i in 0 until tools.definitions().length()) {
      val props = tools.definitions().getJSONObject(i).getJSONObject("inputSchema").getJSONObject("properties")
      props.keys().forEach { k -> if (props.getJSONObject(k).getString("type") == "array") assertTrue(k, props.getJSONObject(k).getJSONObject("items").has("type")) }
    }
  }

  // --- The panel's side ---

  @Test fun repliesAreReadFromBothEngineVersions() {
    val v2 = JSONArray("""[{"type":"assistant","time":{"completed":2},"content":[{"type":"text","text":"Alarm set."}]},{"type":"assistant","time":{"completed":1},"content":[{"type":"text","text":"Let me look."}]},{"type":"user","text":"hi"}]""")
    assertEquals("Alarm set.", AssistantClient.readV2(v2, false).reply)
    assertTrue(AssistantClient.readV2(v2, false).done)
    assertFalse("still working", AssistantClient.readV2(v2, true).done)
    assertFalse("an old reply is not the answer", AssistantClient.readV2(JSONArray("""[{"type":"user"},{"type":"assistant","time":{"completed":1},"content":[]}]"""), false).done)
    val v1 = JSONArray("""[{"info":{"role":"user"},"parts":[]},{"info":{"role":"assistant","time":{"completed":2},"error":{"name":"APIError","data":{"message":"No credit"}}},"parts":[]}]""")
    assertEquals("No credit", AssistantClient.readV1(v1, false).error)
  }

  @Test fun spokenRepliesHaveNoMarkup() {
    assertEquals("Saved to /host_sdcard now", AssistantClient.speakable("_Saved_ to `/host_sdcard` __now__"))
    assertEquals("Done. See the docs\nFirst\nSecond", AssistantClient.speakable("**Done.** See [the docs](https://x.y)\n\n- First\n- `Second`\n```\ncode\n```"))
    assertTrue(AssistantClient.speakable("One sentence here. ".repeat(100)).let { it.length <= 500 && it.endsWith(".") })
  }

  @Test fun theToolsAreRegisteredOnlyWhileOn() {
    fun merge(s: String?, url: String?) = (AgentEnvironment.mergeConfig(s, "http://127.0.0.1:4097/mcp", "t", url) as? AgentEnvironment.ConfigResult.Write)?.content
    val on = merge("""{"provider":{"x":1}}""", "http://127.0.0.1:4097/phone")!!
    assertEquals("http://127.0.0.1:4097/phone", JSONObject(on).getJSONObject("mcp").getJSONObject("phone").getString("url"))
    assertNull("no needless rewrite", merge(on, "http://127.0.0.1:4097/phone"))
    val off = merge(on, null)!!
    assertFalse(JSONObject(off).getJSONObject("mcp").has("phone"))
    assertTrue(JSONObject(off).has("provider"))
    val theirs = """{"mcp":{"phone":{"type":"remote","url":"https://example.com/mcp"}}}"""
    assertTrue(JSONObject(merge(theirs, null)!!).getJSONObject("mcp").has("phone"))
    assertTrue(AgentEnvironment.phoneAgent().startsWith("---\n"))
  }

  // --- Notifications ---

  @Test fun engineEventsBecomeAlerts() {
    fun read(s: String) = AgentWatcher.read(JSONObject(s))
    assertEquals(Alert("completed", "s1", "", "/w"), read("""{"directory":"/w","payload":{"type":"session.idle","properties":{"sessionID":"s1"}}}"""))
    assertEquals(Alert("completed", "s2", "", "/w"), read("""{"type":"session.execution.succeeded","location":{"directory":"/w"},"data":{"sessionID":"s2"}}"""))
    assertEquals("No credit", read("""{"type":"session.execution.failed","data":{"sessionID":"s","error":{"message":"No credit"}}}""")!!.text)
    assertNull("Stop is not an error", read("""{"payload":{"type":"session.error","properties":{"sessionID":"s","error":{"name":"MessageAbortedError","data":{"message":"aborted"}}}}}"""))
    assertEquals("Which colour?", read("""{"payload":{"type":"question.asked","properties":{"id":"q","sessionID":"s","questions":[{"question":"Which colour?"}]}}}""")!!.text)
    assertEquals("Which one?", read("""{"type":"form.created","data":{"form":{"id":"f","sessionID":"s","fields":[{"key":"a","description":"Which one?"}]}}}""")!!.text)
    assertEquals("bash: ls *", read("""{"payload":{"type":"permission.asked","properties":{"sessionID":"s","permission":"bash","patterns":["ls *"]}}}""")!!.text)
    assertEquals("p1", read("""{"payload":{"type":"permission.asked","properties":{"id":"p1","sessionID":"s","permission":"bash","patterns":[]}}}""")!!.request)
    assertNull(read("""{"type":"session.text.delta","data":{"sessionID":"s","delta":"session.idle"}}"""))
  }

  @Test fun theWatcherFollowsBothEngineVersionsAndReconnects() {
    for ((path, line) in listOf("/api/event" to """{"type":"session.execution.succeeded","data":{"sessionID":"s"}}""", "/global/event" to """{"payload":{"type":"session.idle","properties":{"sessionID":"s"}}}""")) {
      val seen = java.util.concurrent.LinkedBlockingQueue<Alert>()
      val socket = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
      thread(isDaemon = true) {
        while (true) {
          val c = runCatching { socket.accept() }.getOrNull() ?: break
          val request = c.getInputStream().bufferedReader().readLine()
          // Like opencode 1.19: both event addresses exist, and only the right one has the news.
          val sse = request.contains("/event ")
          val news = request.contains(" $path ")
          val body = if (request.contains(" /api/info ")) (if (path == "/api/event") "{\"version\":\"2\"}" else "<html>") else if (news) "data: $line\n\n" else ""
          c.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: ${if (sse) "text/event-stream" else "text/html"}\r\nConnection: close\r\n\r\n" + body).toByteArray())
          c.close()
        }
      }
      AgentWatcher { seen.add(it) }.watch(socket.localPort, "pw")
      assertEquals(path, "completed", seen.poll(5, java.util.concurrent.TimeUnit.SECONDS)?.kind)
      assertNotNull("$path again after the stream ended", seen.poll(8, java.util.concurrent.TimeUnit.SECONDS))
      socket.close()
    }
  }

  @Test fun alertTextStaysOneArgument() {
    val text = "it's; echo OUTSIDE \$HOME `id`"
    val out = LocalShell.run("/bin/sh", "am() { for a in \"\$@\"; do printf '<%s>\\n' \"\$a\"; done; }; ${AgentAlerts.command("me", Alert("questions", "s", text, ""))}", File("/tmp"), emptyMap(), 5).stdout
    assertTrue(out, out.lines().contains("<$text>"))
  }

  // --- Any chat may ask ---

  private fun ask(answer: String?, call: () -> Unit) {
    val t = thread { call() }
    val q = question()
    assertTrue(q.getBoolean("access"))
    assertEquals("nothing happens before the answer", emptyList<String>(), screen.log)
    if (answer == null) state.stop() else state.answer(q.getInt("id"), answer)
    t.join(3000)
  }

  @Test fun theFirstUseAsksAndThisTimeEndsWithTheTask() {
    ready()
    state.configure(JSONObject().put("mode", "ask"))
    ask("once") { call("key", """{"name":"home"}""") }
    assertEquals(listOf("key home"), screen.log)
    call("key", """{"name":"back"}""")
    assertRequests(1)
    state.finish()
    screen.log.clear()
    ask("no") { assertTrue(call("setup").contains("said no")) }
    assertRequests(2)
    assertEquals(emptyList<String>(), screen.log)
  }

  @Test fun alwaysIsRememberedAndOffIsOff() {
    ready()
    state.configure(JSONObject().put("mode", "ask"))
    ask("always") { call("key", """{"name":"home"}""") }
    state.finish()
    call("key", """{"name":"back"}""")
    assertRequests(1)
    state.configure(JSONObject().put("mode", "off"))
    assertTrue(call("setup").contains("turn on Settings"))
    assertRequests(1)
  }

  @Test fun stopAnswersTheRequestToo() {
    ready()
    state.configure(JSONObject().put("mode", "ask"))
    ask(null) { assertTrue(call("setup").contains("pressed Stop")) }
  }

  @Test fun oldSettingsKeepTheirMeaning() {
    fun mode(json: String) = File.createTempFile("control", ".json").let { it.writeText(json); ControlState(it).describe().getString("mode") }
    assertEquals("always", mode("""{"enabled":true}"""))
    assertEquals("ask", mode("""{"enabled":false}"""))
    assertEquals("off", mode("""{"mode":"off"}"""))
  }

  // --- By name ---

  private fun row(label: String, y: Int) = UiNode("item", label, box = Box(0, y, 720, y + 90), clickable = true)

  @Test fun thingsAreFoundByNameAcrossPages() {
    ready()
    screen.pages = listOf(listOf(row("Network", 200), row("Battery", 300)), listOf(row("Sound", 200)), listOf(row("Display", 700), row("Display size", 800)))
    call("tap", """{"text":"display"}""")
    assertEquals("exact name beats a longer one", "360,745 x1", screen.log.last())
    screen.log.clear()
    call("tap", """{"text":"Battery"}""")
    assertEquals("also back up", "360,345 x1", screen.log.last())
    assertTrue(call("tap", """{"text":"Bluetooth"}""").contains("scrolling didn't find it"))
    screen.page = 0
    screen.lag = 1
    screen.log.clear()
    call("tap", """{"text":"Sound"}""")
    assertEquals("one scroll that shows nothing yet is not the end", "360,245 x1", screen.log.last())
  }

  @Test fun aRowIsFoundByItsTitleAndTwinsAreReported() {
    ready()
    assertFalse(raw("tap", """{"text":"Wireless earbuds"}""").getBoolean("isError"))
    screen.nodes = listOf(row("Delete later", 200), row("Open", 300), row("Open", 500))
    call("screen"); screen.log.clear()
    assertTrue(call("tap", """{"text":"Open"}""").contains("Several things match"))
    assertEquals(emptyList<String>(), screen.log)
  }

  @Test fun aWholeJobGoesInOneCall() {
    ready()
    screen.pages = listOf(listOf(row("Network", 200)), listOf(row("Display", 700)))
    val r = raw("steps", """{"steps":[{"tool":"open","app":"Clock"},{"tool":"tap","text":"Display"},{"tool":"key","name":"back"}]}""")
    assertFalse(text(r), r.getBoolean("isError"))
    assertEquals(listOf("open com.clock", "key back"), listOf(screen.log.first(), screen.log.last()))
    val stuck = raw("steps", """{"steps":[{"tool":"tap","text":"Nowhere"},{"tool":"key","name":"home"}]}""")
    assertTrue(text(stuck).startsWith("Step 1 (tap) failed"))
    assertEquals("nothing after the wrong guess", "key back", screen.log.last { it.startsWith("key") })
  }

  @Test fun namedFieldsAndWaiting() {
    ready()
    call("type", """{"text":"shoes","into":"Search"}""")
    assertEquals("text shoes", screen.log.last())
    val t0 = System.currentTimeMillis()
    assertTrue(call("wait", """{"text":"Free delivery"}""").startsWith("App:"))
    assertTrue(System.currentTimeMillis() - t0 < 1_000)
    assertTrue(call("wait", """{"text":"Nope","seconds":1}""").contains("didn't show up"))
  }

  @Test fun picturesOnlyWhenTheyHelp() {
    ready(sees = true)
    assertEquals("same app, clear text", 0, images(raw("tap", """{"element":1}""")))
    assertEquals("asked for", 1, images(raw("screen", """{"picture":true}""")))
    screen.pkg = "com.other"
    assertEquals("a new app", 1, images(raw("screen")))
    assertEquals(0, images(raw("screen")))
    screen.nodes = List(6) { UiNode("item", box = Box(0, 200 + it * 100, 720, 290 + it * 100), clickable = true) }
    assertEquals("nothing but unnamed icons", 1, images(raw("screen")))
  }

  @Test fun skippingApprovalsIsExplicitAndKeepsTheHardLimits() {
    ready()
    state.configure(JSONObject().put("unattended", true))
    assertTrue(call("tap", """{"text":"Pay now"}""").startsWith("App:"))
    assertEquals("360,1450 x1", screen.log.last())
    assertTrue(call("type", """{"text":"x","element":4}""").contains("password"))
    screen.pkg = "com.google.android.permissioncontroller"; call("screen")
    assertTrue(call("tap", """{"text":"Pay now"}""").contains("Only the user may answer"))
  }

  // --- Talking to it while it works ---

  @Test fun nothingIsTouchedWhileTheUserWrites() {
    ready()
    state.pause()
    val t = thread { call("tap", """{"element":1}""") }
    Thread.sleep(400)
    assertEquals("the agent waits", emptyList<String>(), screen.log)
    state.unpause()
    t.join(2000)
    assertEquals(1, screen.log.size)
  }

  @Test fun aClosedPanelCannotHoldTheAgentForever() {
    var now = 1_000_000L
    val s = ControlState(now = { now }).apply { pause() }
    now += 6_000
    s.checkStopped()
    s.pause()
    s.stop()
    assertThrows(ControlState.Stopped::class.java) { s.checkStopped() }
  }

  @Test fun theConversationReadsLikeOne() {
    val v2 = JSONArray("""[{"type":"assistant","content":[{"type":"text","text":"Done."}]},{"type":"assistant","content":[{"type":"tool"}]},{"type":"assistant","content":[{"type":"text","text":"On it."}]},{"type":"user","text":"Dark mode please"},{"type":"idle"}]""")
    assertEquals(listOf(AssistantClient.Turn(true, "Dark mode please"), AssistantClient.Turn(false, "On it.\n\nDone.")), AssistantClient.turnsV2(v2))
    val v1 = JSONArray("""[{"info":{"role":"user"},"parts":[{"type":"text","text":"Hi"}]},{"info":{"role":"assistant"},"parts":[{"type":"text","text":"Hello"}]}]""")
    assertEquals(listOf(AssistantClient.Turn(true, "Hi"), AssistantClient.Turn(false, "Hello")), AssistantClient.turnsV1(v1))
  }

  @Test fun everyVoiceServiceGetsATry() {
    val all = listOf("com.maker.voice", "com.google.android.tts", "com.google.android.googlequicksearchbox")
    assertEquals(listOf(null, all[2], all[1], all[0]), VoiceTyping.order(true, all) { it })
    assertEquals("no default set", listOf(all[2], all[1], all[0]), VoiceTyping.order(false, all) { it })
    assertEquals(emptyList<String?>(), VoiceTyping.order(false, emptyList<String>()) { it })
    assertFalse("silence is not a broken service", VoiceTyping.isServiceProblem(android.speech.SpeechRecognizer.ERROR_NO_MATCH))
    assertTrue(VoiceTyping.isServiceProblem(android.speech.SpeechRecognizer.ERROR_CLIENT))
  }

  // --- Speed ---

  @Test fun aKnownModelStartsWithoutSetup() {
    state.setCanSee(false)
    assertTrue(call("steps", """{"steps":[{"tool":"open","app":"Clock"}]}""").startsWith("App: com.clock"))
  }

  @Test fun anUnknownModelGetsTheTestAtOnce() {
    val r = raw("open", """{"app":"Clock"}""")
    assertEquals(1, images(r))
    assertTrue("nothing happened yet", screen.log.isEmpty())
    assertTrue(call("setup", """{"code":"${readPicture(r)}"}""").startsWith("Ready"))
  }

  @Test fun aRestlessScreenIsNotWaitedOutInFull() {
    ready()
    screen.restless = true
    val from = System.currentTimeMillis()
    assertTrue(call("screen").contains("Wi-Fi"))
    assertTrue("${System.currentTimeMillis() - from}", System.currentTimeMillis() - from < 700)
  }

  @Test fun aSpinnerIsWaitedFor() {
    ready()
    val nodes = screen.nodes
    screen.nodes = listOf(UiNode("view", box = Box(300, 700, 400, 800), loading = true))
    Thread { Thread.sleep(300); screen.nodes = nodes }.start()
    assertTrue(call("screen").contains("Wi-Fi"))
  }

  @Test fun theNextThingIsTappedAsSoonAsItHoldsStill() {
    ready()
    screen.restless = true
    assertTrue(call("steps", """{"steps":[{"tool":"tap","text":"Wireless earbuds"},{"tool":"tap","text":"Wi-Fi"}]}""").startsWith("App:"))
    assertEquals(listOf("360,250 x1", "360,650 x1"), screen.log)
  }

  @Test fun animationsComeBackWhenTheTaskEnds() {
    ready()
    state.configure(JSONObject().put("skipAnimations", true))
    call("screen")
    fun until(want: Boolean) { val end = System.currentTimeMillis() + 5_000; while (screen.moving != want && System.currentTimeMillis() < end) Thread.sleep(10); assertEquals(want, screen.moving) }
    until(false)
    state.stop()
    until(true)
  }

  @Test fun theStopwatchKeepsThinkingAndPhoneApart() {
    var now = 1_000L
    val s = ControlState(now = { now })
    s.timed { now += 300 }
    now += 5_000
    s.timed { now += 700 }
    val speed = s.describe().getJSONObject("speed")
    assertEquals(listOf(2, 5_000, 1_000), listOf("turns", "aiMs", "phoneMs").map { speed.getInt(it) })
    s.finish()
    now += 2_000
    s.timed { now += 100 }
    assertEquals("a new task starts from zero", 0, s.describe().getJSONObject("speed").getInt("aiMs"))
  }

  @Test fun calibrationSurvivesARestart() {
    val file = java.io.File.createTempFile("control", ".json")
    ControlState(file).configure(JSONObject().put("tuning", Tuning(quietMs = 90, at = 5).toJson()).put("skipAnimations", true))
    val again = ControlState(file)
    assertEquals(90, again.tuning().quietMs)
    assertTrue(again.skipsAnimations())
    file.delete()
  }

  @Test fun damagedCalibrationIsHarmless() {
    val t = Tuning.from(JSONObject("""{"quietMs":-5,"reactionMaxMs":9999999,"scaleX":0,"scaleY":"x","offsetX":1e9}"""))
    assertTrue(t.straight)
    assertEquals(60, t.quietMs)
    assertEquals(2_000, t.reactionMaxMs)
  }

  @Test fun anAppThatIsStillOpeningIsWaitedFor() {
    ready()
    val nodes = screen.nodes
    screen.nodes = emptyList()
    Thread { Thread.sleep(400); screen.nodes = nodes }.start()
    assertTrue(call("steps", """{"steps":[{"tool":"open","app":"Clock"},{"tool":"tap","text":"Wi-Fi"}]}""").contains("Wi-Fi"))
    assertEquals(listOf("open com.clock", "360,650 x1"), screen.log)
  }

  @Test fun aGameWithNothingToReadIsWaitedForOnce() {
    ready()
    screen.nodes = emptyList()
    call("screen")
    val from = System.currentTimeMillis()
    call("screen")
    assertTrue(System.currentTimeMillis() - from < 1_000)
  }

  @Test fun anAppIsPicturedOnceWhileSwitching() {
    ready(sees = true)
    call("open", """{"app":"Clock"}""")
    call("open", """{"app":"Messages"}""")
    val before = screen.pictures
    call("open", """{"app":"Clock"}""")
    assertEquals(before, screen.pictures)
  }

  @Test fun goingBackIsTriedAgain() {
    val said = java.util.concurrent.LinkedBlockingQueue<String>()
    var busy = 1
    val q = QuickThinking { _, _, variant -> said.add("$variant"); variant != "max" || busy-- <= 0 }
    q.expect(JSONObject("""{"session":"s","quick":"low","model":{"providerID":"p","modelID":"m","variant":"max"}}"""))
    q.phoneUsed(); q.ready(); q.ended("s")
    assertEquals(listOf("low", "max", "max"), (1..3).map { said.poll(4, java.util.concurrent.TimeUnit.SECONDS) })
    assertNull(said.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS))
  }

  @Test fun aChatThinksLightlyOnlyWhileItUsesThePhone() {
    val said = java.util.concurrent.LinkedBlockingQueue<String>()
    val q = QuickThinking { session, _, variant -> said.add("$session $variant"); true }
    fun next() = said.poll(2, java.util.concurrent.TimeUnit.SECONDS)
    fun chat(quick: String, variant: String) = JSONObject("""{"session":"s","quick":"$quick","model":{"providerID":"p","modelID":"m","variant":"$variant"}}""")
    q.expect(chat("low", "max"))
    q.ended("s")
    repeat(3) { q.phoneUsed() }
    assertEquals("once, however many taps", "s low", next())
    q.ended("another chat")
    q.ended("s")
    assertEquals("s max", next())
    q.phoneUsed()
    assertEquals("the next message from the overlay", "s low", next())
    q.ended()
    assertEquals("s max", next())
    q.expect(chat("low", ""))
    q.phoneUsed(); q.ended()
    assertEquals(listOf("s low", "s null"), listOf(next(), next()))
    for (nothing in listOf(chat("low", "low"), chat("", "max"), JSONObject())) { q.expect(nothing); q.phoneUsed(); q.ended() }
    assertNull(said.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS))
  }

  @Test fun onlyServersOfAppsOnThisPhoneAreTriedAgainAndAgain() {
    val config = """{"mcp":{"studio":{"type":"remote","url":"http://127.0.0.1:8090/mcp"},"six":{"type":"remote","url":"http://[::1]:1/x"},"off":{"type":"remote","url":"http://localhost:1/x","enabled":false},"web":{"type":"remote","url":"https://localhost.evil.com/mcp"},"cmd":{"type":"local","command":["a"]}}}"""
    assertEquals(setOf("studio", "six"), AgentEnvironment.localMcps(config))
    assertEquals(emptySet<String>(), AgentEnvironment.localMcps(null))
  }

  @Test fun anAccessTokenIsKeptWhenAServerIsSwitchedOff() {
    val saved = AgentEnvironment.upsertMcp(null, "a", "remote", "https://x.io/mcp", true, mapOf("Authorization" to "Bearer t"))
    val off = JSONObject(AgentEnvironment.upsertMcp(saved, "a", "remote", "https://x.io/mcp", false)).getJSONObject("mcp").getJSONObject("a")
    assertEquals("Bearer t", off.getJSONObject("headers").getString("Authorization"))
    assertEquals(false, off.getBoolean("enabled"))
  }

  @Test fun requestsReadTheSameFromBothEngines() {
    assertEquals("bash: ls, pwd", AssistantClient.readRequest(JSONObject("""{"id":"1","action":"bash","resources":["ls","pwd"]}""")).what)
    assertEquals("edit: a.lua", AssistantClient.readRequest(JSONObject("""{"id":"1","permission":"edit","patterns":["a.lua"]}""")).what)
    assertEquals("Run a script?", AssistantClient.readRequest(JSONObject("""{"id":"1","action":"mcp","resources":[],"message":"Run a script?"}""")).what)
  }

  @Test fun aPcIsAddedAndRemovedWithoutTouchingOtherSettings() {
    val before = """{"model":"a/b","provider":{"mine":{"name":"Mine"}}}"""
    val pc = JSONObject("""{"options":{"baseURL":"http://192.168.1.20:11434/v1"},"models":{"q":{},"r":{}}}""")
    val with = AgentEnvironment.upsertProvider(before, "pc-ollama", pc)
    assertEquals(listOf(mapOf("id" to "pc-ollama", "address" to "http://192.168.1.20:11434", "models" to 2)), AgentEnvironment.localProviders(with))
    val after = JSONObject(AgentEnvironment.upsertProvider(with, "pc-ollama", null))
    assertEquals("a/b", after.getString("model"))
    assertEquals(listOf("mine"), after.getJSONObject("provider").keys().asSequence().toList())
  }

  @Test fun theSearchFindsOpenPortsOnTheSameNetworkOnly() {
    assertEquals(253, LanScan.hosts("192.168.1.7").size)
    assertTrue("192.168.1.7" !in LanScan.hosts("192.168.1.7"))
    val socket = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
    assertEquals(listOf("http://127.0.0.1:${socket.localPort}"), LanScan.find(listOf(socket.localPort), listOf("127.0.0.9"), 500))
    socket.close()
    assertEquals(emptyList<String>(), LanScan.find(listOf(1), emptyList()))
  }
}
