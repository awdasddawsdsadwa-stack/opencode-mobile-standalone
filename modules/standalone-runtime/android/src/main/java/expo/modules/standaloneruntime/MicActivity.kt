package expo.modules.standaloneruntime

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast

/**
 * Invisible. Android lets an app use the microphone over other apps only when
 * that began on a screen of its own, and only a screen can ask for permission.
 */
class MicActivity : Activity() {
  private val main = Handler(Looper.getMainLooper())

  override fun onCreate(saved: Bundle?) {
    super.onCreate(saved)
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
    else if (saved == null) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
  }

  override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
    if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) return begin()
    if (results.isNotEmpty() && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
      Toast.makeText(this, "Allow the microphone for OpenCode here", Toast.LENGTH_LONG).show()
      runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }
    finish()
  }

  private fun begin() {
    val started = runCatching { startService(Intent(this, ControlBar::class.java).setAction(ControlBar.ACTION_LISTEN)) }
    if (started.isFailure) return finish()
    // Stay until the service has the microphone.
    val until = System.currentTimeMillis() + 2_000
    main.post(object : Runnable {
      override fun run() {
        if (ControlBar.live?.talking == true || System.currentTimeMillis() > until) finish() else main.postDelayed(this, 60)
      }
    })
  }

  override fun onDestroy() {
    main.removeCallbacksAndMessages(null)
    super.onDestroy()
  }
}
