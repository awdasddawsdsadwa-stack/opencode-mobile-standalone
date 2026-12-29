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

  fun phoneControl(context: Context) = read(context).optBoolean("phoneControl")

  /** Names a model for the eyesight test, which is remembered per model. */
  fun modelKey(config: JSONObject): String =
    config.optJSONObject("model")?.let { "${it.optString("providerID")}/${it.optString("modelID")}" }.orEmpty()
}
