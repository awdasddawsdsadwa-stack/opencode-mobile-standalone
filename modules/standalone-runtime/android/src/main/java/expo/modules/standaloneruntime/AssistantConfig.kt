package expo.modules.standaloneruntime

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * What the assistant panel needs when the rest of the app isn't running: how
 * to reach (or start) the engine, and which model to use. Kept out of backups
 * because it holds the engine's local password.
 */
object AssistantConfig {
  private fun file(context: Context) = File(context.noBackupFilesDir, "assistant.json")

  @Synchronized
  fun read(context: Context): JSONObject = runCatching { JSONObject(file(context).readText()) }.getOrDefault(JSONObject())

  @Synchronized
  fun update(context: Context, change: (JSONObject) -> Unit) {
    AgentEnvironment.writeAtomic(file(context), read(context).apply(change).toString())
  }

  /** One of ControlState's modes. Older versions had only on and off, and off was the default nobody chose. */
  fun phoneMode(config: JSONObject): String = config.optString("phoneMode").ifEmpty { if (config.optBoolean("phoneControl")) ControlState.ALWAYS else ControlState.ASK }

  fun phoneControl(context: Context) = phoneMode(read(context)) != ControlState.OFF

  /** What the helper has to know. Its own copy goes missing when the phone's temporary folder is cleared. */
  fun controlSettings(config: JSONObject): JSONObject =
    JSONObject().put("mode", phoneMode(config)).put("unattended", config.optBoolean("unattended")).put("skipAnimations", config.optBoolean("skipAnimations"))
      .apply { config.optJSONObject("tuning")?.let { put("tuning", it) } }

  /** Names a model for the eyesight test, which is remembered per model. */
  fun modelKey(config: JSONObject): String =
    config.optJSONObject("model")?.let { "${it.optString("providerID")}/${it.optString("modelID")}" }.orEmpty()
}
