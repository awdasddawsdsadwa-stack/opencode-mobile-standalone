package expo.modules.standaloneruntime

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Finding a voice service that works. The phone's default can be missing, or
 * broken, or unset by choosing another assistant, while a good one is installed.
 */
object VoiceTyping {
  const val REQUEST = 7311
  private const val GOOGLE_SPEECH = "com.google.android.tts"
  private val PREFERRED = listOf("com.google.android.googlequicksearchbox", GOOGLE_SPEECH)

  /** What to try, in order. Null stands for the phone's default. */
  fun services(context: Context): List<ComponentName?> {
    val all = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
      .mapNotNull { it.serviceInfo }.map { ComponentName(it.packageName, it.name) }
    return order(SpeechRecognizer.isRecognitionAvailable(context), all) { it.packageName }
  }

  fun <T> order(hasDefault: Boolean, all: List<T>, packageOf: (T) -> String): List<T?> =
    (if (hasDefault) listOf(null) else emptyList()) +
      all.sortedBy { PREFERRED.indexOf(packageOf(it)).let { i -> if (i < 0) PREFERRED.size else i } }

  /** Worth trying another service. Not when the user was simply silent. */
  fun isServiceProblem(error: Int): Boolean = error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT

  fun dialog(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)

  fun words(result: Intent?): String? = result?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }

  fun install(context: Context): Boolean = listOf("market://details?id=$GOOGLE_SPEECH", "https://play.google.com/store/apps/details?id=$GOOGLE_SPEECH")
    .any { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
}
