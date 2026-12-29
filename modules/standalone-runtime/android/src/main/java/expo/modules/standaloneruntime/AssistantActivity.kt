package expo.modules.standaloneruntime

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.Executors

/** The assistant panel: talk or type, over whatever app is open. Closes itself when the agent starts using the screen. */
class AssistantActivity : Activity() {
  private lateinit var ui: PanelUi
  private lateinit var status: TextView
  private lateinit var request: TextView
  private lateinit var talk: LinearLayout
  private lateinit var talkBox: ScrollView
  private var reply: TextView? = null
  private var drawn: List<AssistantClient.Turn>? = null
  private lateinit var input: EditText
  private lateinit var action: ImageView
  private lateinit var openApp: ImageView
  private lateinit var fix: TextView
  private var recognizer: SpeechRecognizer? = null
  private var listening = false
  private var voices: List<android.content.ComponentName?> = emptyList()
  private var voiceAt = 0
  private var byVoice = false
  private var askedForMic = false

  /** Opened by the user over a running task, or to go on with a chat. The agent keeps its hands off the screen until it closes. */
  var pinned = false
    private set
  private val main = Handler(Looper.getMainLooper())
  private val work = Executors.newSingleThreadExecutor()
  private val holding = Runnable { hold() }
  private val onState: (Assistant.State) -> Unit = ::render

  override fun onCreate(saved: Bundle?) {
    super.onCreate(saved)
    ui = PanelUi(this)
    setContentView(build())
    Assistant.openPanel()
    Assistant.listen(onState)
    if (saved == null) begin(intent)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    Assistant.openPanel()
    begin(intent)
  }

  override fun onStart() {
    super.onStart()
    Assistant.panel = this
    AgentAlerts.clear(this, "assistant")
  }

  override fun onStop() {
    if (Assistant.panel === this) Assistant.panel = null
    release()
    stopListening()
    super.onStop()
  }

  override fun onDestroy() {
    Assistant.unlisten(onState)
    recognizer?.destroy()
    work.shutdown()
    super.onDestroy()
  }

  private fun begin(intent: Intent) {
    pinned = intent.getBooleanExtra(PINNED, false)
    hold()
    render(Assistant.state)
    if (!AssistantConfig.phoneControl(this)) {
      status.text = "Phone control is off"
      fix.visibility = View.VISIBLE
      return
    }
    fix.visibility = View.GONE
    if (Assistant.state.phase != Assistant.Phase.WORKING && intent.getBooleanExtra(LISTEN, true)) listen()
  }

  /** Repeated while the panel is open; the helper goes on by itself soon after it stops. */
  private fun hold() {
    main.removeCallbacks(holding)
    if (!pinned || isFinishing) return
    work.execute { Assistant.control(applicationContext, JSONObject().put("do", "pause")) }
    main.postDelayed(holding, 1_500)
  }

  private fun release() {
    main.removeCallbacks(holding)
    if (!pinned) return
    pinned = false
    work.execute { Assistant.control(applicationContext, JSONObject().put("do", "unpause")) }
  }

  /** The message is on its way. If the agent is using the screen, get out of its way. */
  private fun sent() {
    val busy = ControlBar.live?.busy == true
    release()
    if (busy) finish()
  }

  // --- Layout ---

  private fun build(): View {
    val card = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      background = ui.shape(ui.card, 28, ui.line)
      setPadding(ui.dp(18), ui.dp(10), ui.dp(10), ui.dp(12))
      isClickable = true
    }
    status = ui.text(14f, ui.weak).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    openApp = ui.icon(R.drawable.oc_open, "Open this chat in the app") { openInApp() }
    card.addView(
      LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(status, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(openApp, square())
        addView(ui.icon(R.drawable.oc_close, "Close") { finish() }, square())
      },
    )
    request = ui.text(18f, bold = true).apply { setPadding(0, ui.dp(2), ui.dp(8), ui.dp(6)) }
    card.addView(request)
    talk = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    talkBox = object : ScrollView(this) {
      override fun onMeasure(w: Int, h: Int) =
        super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(resources.displayMetrics.heightPixels * 2 / 5, View.MeasureSpec.AT_MOST))
    }.apply { addView(talk); setPadding(0, 0, ui.dp(8), ui.dp(8)) }
    card.addView(talkBox)
    fix = ui.button("Turn on phone control", true) {
      startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("opencode://phone-control")).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      finish()
    }.apply { visibility = View.GONE }
    card.addView(fix, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ui.dp(10); marginEnd = ui.dp(8) })

    input = EditText(this).apply {
      hint = "Ask, or tell me what to do"
      setTextColor(ui.strong)
      setHintTextColor(ui.weak)
      textSize = 16f
      background = null
      maxLines = 4
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
      setRawInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
      imeOptions = EditorInfo.IME_ACTION_SEND
      setPadding(ui.dp(16), ui.dp(10), ui.dp(4), ui.dp(10))
      setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { submit(); true } else false }
      setOnFocusChangeListener { _, focused -> if (focused) stopListening() }
      addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(s: android.text.Editable?) = refresh()
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
      })
    }
    action = ui.icon(R.drawable.oc_mic, "Talk", Color.WHITE, ui.accent) { act() }
    card.addView(
      LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = ui.shape(ui.field, 26, ui.line)
        addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(action, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)).apply { setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)) })
      },
      LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { marginEnd = ui.dp(8) },
    )

    return FrameLayout(this).apply {
      setOnClickListener { finish() }
      addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8)) })
      // Above the keyboard and the navigation bar, on every version.
      setOnApplyWindowInsetsListener { v, insets ->
        if (Build.VERSION.SDK_INT >= 30) {
          val i = insets.getInsets(WindowInsets.Type.ime() or WindowInsets.Type.systemBars())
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

  private fun square() = LinearLayout.LayoutParams(ui.dp(44), ui.dp(44))

  private fun bubble(turn: AssistantClient.Turn) = ui.text(16f).apply {
    setTextIsSelectable(true)
    setLineSpacing(ui.dp(3).toFloat(), 1f)
    text = if (turn.mine) turn.text else AssistantMarkdown.render(turn.text)
    if (turn.mine) {
      background = ui.shape(ui.field, 18, ui.line)
      setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8))
    }
  }

  private fun add(turn: AssistantClient.Turn): TextView {
    val view = bubble(turn)
    val width = if (turn.mine) WRAP_CONTENT else MATCH_PARENT
    talk.addView(view, LinearLayout.LayoutParams(width, WRAP_CONTENT).apply {
      topMargin = ui.dp(8)
      if (turn.mine) { gravity = Gravity.END; marginStart = ui.dp(48) }
    })
    return view
  }

  private fun render(s: Assistant.State) {
    if (!listening) request.text = ""
    request.visibility = if (request.text.isEmpty()) View.GONE else View.VISIBLE
    // Only what changed: text being selected would otherwise be lost with every new word.
    val isNew = s.turns !== drawn
    if (isNew) {
      talk.removeAllViews()
      reply = null
      s.turns.forEach { add(it) }
      drawn = s.turns
    }
    val existing = reply
    if (s.reply.isEmpty()) {
      existing?.let { talk.removeView(it) }
      reply = null
    } else if (existing == null) {
      reply = add(AssistantClient.Turn(false, s.reply))
    } else {
      existing.text = AssistantMarkdown.render(s.reply)
    }
    talkBox.visibility = if (talk.childCount == 0 || listening) View.GONE else View.VISIBLE
    if (isNew || existing?.text?.length != reply?.text?.length || existing == null) talkBox.post { talkBox.fullScroll(View.FOCUS_DOWN) }
    if (!listening) {
      status.text = when (s.phase) {
        Assistant.Phase.IDLE -> "How can I help?"
        Assistant.Phase.WORKING -> if (pinned) "Waiting while you write" else "Working…"
        Assistant.Phase.DONE -> "Assistant"
        Assistant.Phase.FAILED -> "That didn't work"
      }
    }
    openApp.visibility = if (s.session == null) View.GONE else View.VISIBLE
    refresh()
  }

  /** One round button: send what is typed, stop what is running, else talk. */
  private fun refresh() {
    val (icon, label) = when {
      input.text.isNotBlank() -> R.drawable.oc_send to "Send"
      listening || Assistant.state.phase == Assistant.Phase.WORKING && !pinned -> R.drawable.oc_stop to "Stop"
      else -> R.drawable.oc_mic to "Talk"
    }
    action.setImageResource(icon)
    action.contentDescription = label
  }

  private fun act() {
    when {
      input.text.isNotBlank() -> submit()
      listening -> { recognizer?.stopListening() }
      Assistant.state.phase == Assistant.Phase.WORKING && !pinned -> Assistant.stop(this)
      else -> listen()
    }
  }

  private fun submit() {
    val text = input.text.toString().trim()
    if (text.isEmpty()) return
    byVoice = false
    input.setText("")
    (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
    input.clearFocus()
    Assistant.send(this, text, aloud = false)
    sent()
  }

  private fun openInApp() {
    val session = Assistant.state.session ?: return
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("opencode://session/$session")).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    finish()
  }

  // --- Voice ---

  private fun listen() {
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
      if (askedForMic) say("Allow the microphone to talk, or type instead") else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
      askedForMic = true
      return
    }
    Assistant.hush()
    if (voices.isEmpty()) voices = VoiceTyping.services(this)
    hear()
  }

  /** Listen with the current voice service, or with the phone's own pop-up once none are left. */
  private fun hear() {
    recognizer?.destroy()
    recognizer = null
    if (voiceAt >= voices.size) return askPhone()
    listening = true
    byVoice = true
    request.text = ""
    request.visibility = View.GONE
    talkBox.visibility = View.GONE
    status.text = "Listening…"
    refresh()
    val service = voices[voiceAt]
    val started = runCatching {
      val r = if (service == null) SpeechRecognizer.createSpeechRecognizer(this) else SpeechRecognizer.createSpeechRecognizer(this, service)
      recognizer = r
      r.setRecognitionListener(ears)
      r.startListening(VoiceTyping.dialog().putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true))
    }
    if (started.isFailure) nextVoice()
  }

  private fun nextVoice() {
    voiceAt++
    // The one that failed is still telling us so; let it finish first.
    main.post { if (!isFinishing) hear() }
  }

  private fun askPhone() {
    listening = false
    voiceAt = 0
    render(Assistant.state)
    if (runCatching { startActivityForResult(VoiceTyping.dialog(), VoiceTyping.REQUEST) }.isSuccess) return
    say("This phone has no voice typing. Install Google's from the Play Store, or type instead")
    fix.text = "Install voice typing"
    fix.setOnClickListener { VoiceTyping.install(this); finish() }
    fix.visibility = View.VISIBLE
  }

  override fun onActivityResult(code: Int, result: Int, data: Intent?) {
    super.onActivityResult(code, result, data)
    if (code != VoiceTyping.REQUEST) return
    val words = VoiceTyping.words(data) ?: return
    Assistant.send(this, words, aloud = true)
    sent()
  }

  private fun say(message: String) {
    status.text = message
  }

  private fun stopListening() {
    if (!listening) return
    listening = false
    action.scaleX = 1f
    action.scaleY = 1f
    recognizer?.cancel()
    render(Assistant.state)
  }

  override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
    if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) listen() else say("You can type instead")
  }

  private val ears = object : RecognitionListener {
    private fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    override fun onPartialResults(partial: Bundle?) {
      val words = best(partial)
      if (words.isEmpty() || !listening) return
      request.text = words
      request.visibility = View.VISIBLE
    }

    override fun onResults(results: Bundle?) {
      if (!listening) return
      val words = best(results)
      listening = false
      action.scaleX = 1f
      action.scaleY = 1f
      if (words.isBlank()) { render(Assistant.state); say("I didn't catch that"); return }
      Assistant.send(this@AssistantActivity, words, aloud = byVoice)
      sent()
    }

    override fun onError(error: Int) {
      if (!listening) return
      if (VoiceTyping.isServiceProblem(error) && request.text.isEmpty()) return nextVoice()
      stopListening()
      say(
        when (error) {
          SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "I didn't hear anything. Tap the microphone to try again"
          SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Voice typing needs internet right now. You can type instead"
          SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Voice typing isn't allowed to use the microphone"
          else -> "Voice typing stopped. Tap the microphone to try again"
        },
      )
    }

    override fun onRmsChanged(rms: Float) {
      if (!listening) return
      val scale = 1f + (rms.coerceIn(0f, 10f) / 10f) * 0.15f
      action.scaleX = scale
      action.scaleY = scale
    }

    override fun onReadyForSpeech(p: Bundle?) = Unit
    override fun onBeginningOfSpeech() = Unit
    override fun onBufferReceived(b: ByteArray?) = Unit
    override fun onEndOfSpeech() = Unit
    override fun onEvent(type: Int, p: Bundle?) = Unit
  }

  companion object {
    private const val LISTEN = "listen"
    private const val PINNED = "pinned"

    fun intent(context: Context, listen: Boolean, pinned: Boolean = false): Intent =
      Intent(context, AssistantActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(LISTEN, listen).putExtra(PINNED, pinned)

    fun open(context: Context, listen: Boolean = true, pinned: Boolean = false) = context.startActivity(intent(context, listen, pinned))
  }
}
