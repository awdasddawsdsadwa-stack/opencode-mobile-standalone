package expo.modules.standaloneruntime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.views.ExpoView

/** The place on a screen where the [Terminal] shows. */
@SuppressLint("ViewConstructor")
class TerminalView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
  /** Whose terminal it is. */
  var program = ""
    set(value) { field = value; if (isAttachedToWindow) Terminal.showIn(this, value) }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    if (program.isNotEmpty()) Terminal.showIn(this, program)
  }

  override fun onDetachedFromWindow() {
    Terminal.hideFrom(this)
    super.onDetachedFromWindow()
  }
}

/**
 * Draws the terminal of a [HostedProgram], with xterm.js from this app's own
 * files. There is one, and it lives on while another screen is open, so it
 * always has the whole picture of the program it showed last. Use it on the
 * main thread.
 */
@SuppressLint("StaticFieldLeak", "SetJavaScriptEnabled")
object Terminal {
  private val main = Handler(Looper.getMainLooper())
  private var web: WebView? = null
  private var ready = false
  private var place: ViewGroup? = null
  private var colors = "{}"

  @Volatile private var program: HostedProgram = ClaudeCode
  @Volatile private var size: Pair<Int, Int>? = null

  fun showIn(view: ViewGroup, id: String) {
    place = view
    val next = HostedProgram.of(id)
    if (next !== program) {
      program.screenGone()
      program = next
      size?.let { (rows, cols) -> next.resize(rows, cols) }
      if (ready) next.screenReady()
    }
    put(web ?: create(view.context.applicationContext))
  }

  fun hideFrom(view: ViewGroup) {
    if (place !== view) return
    place = null
    web?.let { view.removeView(it) }
  }

  private fun put(page: WebView) {
    val into = place ?: return
    if (page.parent === into) return
    (page.parent as? ViewGroup)?.removeView(page)
    into.addView(page, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
  }

  fun setColors(json: String) {
    colors = json
    if (ready) web?.evaluateJavascript("colors($json)", null)
  }

  /** From any thread. */
  fun print(bytes: ByteArray) {
    val text = Base64.encodeToString(bytes, Base64.NO_WRAP)
    main.post { web?.evaluateJavascript("write('$text')", null) }
  }

  /** Everything on the screen and above it, as text. */
  fun readText(done: (String) -> Unit) {
    main.post {
      val page = web?.takeIf { ready } ?: return@post done("")
      page.evaluateJavascript("allText()") { json ->
        done(runCatching { org.json.JSONArray("[$json]").optString(0) }.getOrDefault(""))
      }
    }
  }

  private fun create(app: Context): WebView {
    ready = false
    val page = WebView(app).apply {
      settings.javaScriptEnabled = true
      settings.allowContentAccess = false
      settings.textZoom = 100
      isVerticalScrollBarEnabled = false
      overScrollMode = View.OVER_SCROLL_NEVER
      // The page shows whatever a program prints, so it can go nowhere and load nothing.
      settings.blockNetworkLoads = true
      webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

        /** Android ends it when memory runs out. Without this the whole app would go too. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
          (view.parent as? ViewGroup)?.removeView(view)
          view.destroy()
          if (web === view) {
            web = null
            ready = false
            program.screenGone()
            recover(app)
          }
          return true
        }
      }
    }
    web = page
    page.addJavascriptInterface(Bridge(app, page), "Phone")
    page.loadUrl("file:///android_asset/terminal/index.html")
    return page
  }

  private val ends = ArrayDeque<Long>()

  /** Start over, unless it keeps ending: then the phone's WebView is broken, and trying forever drains it. */
  private fun recover(app: Context) {
    val now = System.currentTimeMillis()
    ends.addLast(now)
    while (now - ends.first() > 60_000) ends.removeFirst()
    val into = place ?: return
    if (ends.size < 3) return put(create(app))
    into.addView(
      TextView(app).apply {
        text = "The terminal can't be shown on this phone right now. Update “Android System WebView” in the Play Store, then open this page again."
        setPadding(48, 48, 48, 48)
        setTextColor(Color.GRAY)
        textSize = 15f
      },
      ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
    )
  }

  private class Bridge(private val app: Context, private val page: WebView) {
    @JavascriptInterface
    fun ready() {
      main.post {
        if (web !== page) return@post
        ready = true
        page.evaluateJavascript("colors($colors)", null)
        program.screenReady()
      }
    }

    @JavascriptInterface
    fun input(data: String) = program.keys(data)

    @JavascriptInterface
    fun size(rows: Int, cols: Int) {
      size = rows to cols
      program.resize(rows, cols)
    }

    @JavascriptInterface
    fun open(url: String) = program.open(app, url)
  }
}
