package expo.modules.standaloneruntime

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * A microphone that stays on. Android's voice typing hears one sentence and
 * quits, so this starts it again each time, and decides for itself when the
 * user has paused. Main thread only.
 */
class LiveVoice(
  private val context: Context,
  private val onHearing: (String) -> Unit,
  private val onSaid: (String) -> Unit,
  private val onTrouble: (String) -> Unit,
) {
  private val main = Handler(Looper.getMainLooper())
  private var services: List<ComponentName?> = emptyList()
  private var at = 0
  private var recognizer: SpeechRecognizer? = null
  private var running = false
  private var paused = false
  /** Counts the listening sessions, so a late word from an old one is ignored. */
  private var session = 0
  private var heard = ""
  private var heardAt = 0L
  private var aliveAt = 0L
  /** This service has understood us, or at least the silence, before. */
  private var worked = false
  private var failures = 0
  /** Android 13 can listen on through silences, without a start-up sound each time. */
  private var segmented = Build.VERSION.SDK_INT >= 33

  private val open = Runnable { listen() }
  private val watch = object : Runnable {
    override fun run() {
      if (!running) return
      val now = SystemClock.elapsedRealtime()
      if (!paused) {
        if (heard.isNotEmpty() && now - heardAt > PAUSE_MS) {
          val text = heard
          quit()
          again(60)
          onSaid(text)
        } else if (now - aliveAt > DEAD_MS) {
          again(0, fresh = true)
        }
      }
      main.postDelayed(this, 150)
    }
  }

  fun start() {
    if (running) return
    services = VoiceTyping.services(context)
    if (services.isEmpty()) return onTrouble(NOTHING)
    running = true
    again(0)
    main.postDelayed(watch, 150)
  }

  fun stop() {
    running = false
    main.removeCallbacks(open)
    main.removeCallbacks(watch)
    quit()
    drop()
  }

  /** Lets go of the microphone, for the app or the panel to use. */
  fun pause(yes: Boolean) {
    if (!running || paused == yes) return
    paused = yes
    if (yes) { main.removeCallbacks(open); quit(); drop() } else again(200)
  }

  private fun quit() {
    session++
    heard = ""
    runCatching { recognizer?.cancel() }
  }

  private fun drop() {
    recognizer?.let { runCatching { it.destroy() } }
    recognizer = null
  }

  private fun again(delay: Long, fresh: Boolean = false) {
    session++
    heard = ""
    aliveAt = SystemClock.elapsedRealtime() + delay
    main.removeCallbacks(open)
    // Not from inside its own callback.
    if (fresh) main.post { drop(); if (running && !paused) main.postDelayed(open, delay) }
    else main.postDelayed(open, delay)
  }

  private fun listen() {
    if (!running || paused) return
    val mine = ++session
    aliveAt = SystemClock.elapsedRealtime()
    val started = runCatching {
      val service = services[at]
      val r = recognizer ?: (if (service == null) SpeechRecognizer.createSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context, service)).also { recognizer = it }
      r.setRecognitionListener(Ears(mine))
      val intent = VoiceTyping.dialog().putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
      if (segmented) {
        intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS)
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 60_000)
      }
      r.startListening(intent)
    }
    if (started.isFailure) failed(SpeechRecognizer.ERROR_CLIENT)
  }

  private fun failed(error: Int) {
    when {
      !VoiceTyping.isServiceProblem(error) -> { ok(); again(50) }
      error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS && at == services.size - 1 -> trouble("Voice typing isn't allowed to use the microphone")
      error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY && ++failures < 8 -> again(500, fresh = true)
      segmented && !worked -> { segmented = false; again(100, fresh = true) }
      worked && ++failures < 6 -> again(300L shl failures, fresh = true)
      worked -> trouble(if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) "Voice typing needs internet right now" else "Voice typing keeps stopping")
      at < services.size - 1 -> { at++; failures = 0; segmented = Build.VERSION.SDK_INT >= 33; again(100, fresh = true) }
      else -> trouble(NOTHING)
    }
  }

  private fun ok() {
    worked = true
    failures = 0
  }

  private fun trouble(message: String) {
    stop()
    onTrouble(message)
  }

  private fun words(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

  private inner class Ears(private val mine: Int) : RecognitionListener {
    private fun live(): Boolean {
      if (mine != session || !running) return false
      aliveAt = SystemClock.elapsedRealtime()
      return true
    }

    private fun finish(b: Bundle?, next: Boolean) {
      val text = words(b).ifEmpty { heard }
      ok()
      heard = ""
      if (next) again(50)
      if (text.isNotEmpty()) onSaid(text)
    }

    override fun onPartialResults(b: Bundle?) {
      if (!live()) return
      val text = words(b)
      if (text.isEmpty() || text == heard) return
      ok()
      heard = text
      heardAt = SystemClock.elapsedRealtime()
      onHearing(text)
    }

    override fun onResults(b: Bundle?) { if (live()) finish(b, next = true) }
    override fun onSegmentResults(b: Bundle) { if (live()) finish(b, next = false) }
    override fun onEndOfSegmentedSession() { if (live()) again(50) }

    override fun onError(error: Int) {
      if (!live()) return
      val text = heard
      if (text.isNotEmpty()) { ok(); again(100, fresh = true); onSaid(text) } else failed(error)
    }

    override fun onReadyForSpeech(b: Bundle?) { live() }
    override fun onRmsChanged(rms: Float) { live() }
    override fun onBeginningOfSpeech() { live() }
    override fun onBufferReceived(b: ByteArray?) = Unit
    override fun onEndOfSpeech() { live() }
    override fun onEvent(type: Int, b: Bundle?) = Unit
  }

  private companion object {
    /** A silence this long after the last word means it is the assistant's turn. */
    const val PAUSE_MS = 1_100L
    const val DEAD_MS = 75_000L
    const val NOTHING = "No voice typing on this phone works here"
  }
}
