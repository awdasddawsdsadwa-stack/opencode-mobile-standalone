package expo.modules.standaloneruntime

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Notifications from the agent. The helper starts this for each one, which
 * also wakes the app if Android paused it. While there is no helper, the
 * engine service calls [post] itself.
 */
class AgentAlerts : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    fun text(name: String) = intent?.getStringExtra(name).orEmpty()
    val alert = Alert(text("kind"), text("session"), text("text"), text("directory"), text("request"))
    work.execute {
      runCatching { show(applicationContext, alert) }
      stopSelf(startId)
    }
    return START_NOT_STICKY
  }

  companion object {
    private const val CHANNEL = "agent_updates"
    private val work = Executors.newSingleThreadExecutor()
    private val recent = HashMap<String, Long>()

    /** For the helper: a command that hands [a] to this service. */
    fun command(packageName: String, a: Alert): String {
      val q = DeviceTools.Companion::quote
      return "am startservice -n ${q("$packageName/${AgentAlerts::class.java.name}")} --es kind ${q(a.kind)} --es session ${q(a.session)} " +
        (if (a.text.isEmpty()) "" else "--es text ${q(a.text)} ") + (if (a.directory.isEmpty()) "" else "--es directory ${q(a.directory)} ") + (if (a.request.isEmpty()) "" else "--es request ${q(a.request)}")
    }

    fun post(context: Context, a: Alert) {
      val app = context.applicationContext
      work.execute { runCatching { show(app, a) } }
    }

    /** Runs off the main thread: it asks the engine for the chat's title and reply. */
    private fun show(app: Context, a: Alert) {
      val config = AssistantConfig.read(app)
      HostedProgram.all.find { it.id == a.session }?.let { program ->
        if (config.optJSONObject("alerts")?.optBoolean(a.kind, true) == false || onScreen()) return
        if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val heading = when (a.kind) { "completed" -> "Finished"; "questions" -> "Question"; "permissions" -> "Needs your OK"; else -> "Something went wrong" }
        return notify(app, a.session, "$heading · ${program.title}", a.text.ifBlank { "Open the app to see it" }, program.id)
      }
      val client = AssistantClient("http://127.0.0.1:${config.optInt("port", 4096)}", config.optString("password"), a.directory)
      if (a.kind == "permissions" && config.optBoolean("skipApprovals") && a.request.isNotEmpty() && client.ready()) {
        // The app answers too when it is awake; whoever is second gets an error that means nothing.
        if (runCatching { client.approve(a.session, a.request) }.isSuccess) return
      }
      // The task is over, so the bar has nothing left to show and "allow this time" ends.
      if ((a.kind == "completed" || a.kind == "errors") && client.ready() && runCatching { client.idle() }.getOrDefault(false)) {
        Assistant.control(app, JSONObject().put("do", "finish"))
      }
      if (config.optJSONObject("alerts")?.optBoolean(a.kind, true) == false) return
      if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
      // The small window shows everything but the questions that have choices.
      if (onScreen() || a.kind != "questions" && FloatingChat.live?.shows(a.session) == true) return
      // The panel or the bar is already telling them.
      if (a.session == Assistant.state.session && (Assistant.panelOpen || a.kind == "completed" || a.kind == "errors")) return
      // The helper and the engine service can both report the same thing, and 1.x says "idle" twice.
      val key = "${a.kind}/${a.session}/${a.text}"
      val now = System.currentTimeMillis()
      if (now - (recent[key] ?: 0) < 5_000) return
      recent[key] = now

      val chat = if (client.ready()) runCatching { client.about(a.session) }.getOrNull() else null
      // The agent's own helpers finish all the time; only the chat itself is news.
      if (chat?.isSubagent == true && (a.kind == "completed" || a.kind == "errors")) return
      val title = chat?.title.orEmpty()
      var body = a.text
      if (a.kind == "completed") {
        val p = runCatching { client.progress(a.session) }.getOrNull()
        // Failed runs end too, and were already reported. Stopped ones need no news.
        if (p?.error != null || p?.done == false) return
        body = AssistantClient.speakable(p?.reply.orEmpty())
      }
      val heading = when (a.kind) {
        "completed" -> title.ifEmpty { "Finished" }
        "questions" -> "Question" + if (title.isEmpty()) "" else " · $title"
        "permissions" -> "Needs your OK" + if (title.isEmpty()) "" else " · $title"
        else -> "Something went wrong" + if (title.isEmpty()) "" else " · $title"
      }
      val fallback = when (a.kind) {
        "completed" -> "Finished"
        "questions" -> "The assistant has a question"
        "permissions" -> "A tool needs your approval"
        else -> "Open the chat to see what happened"
      }
      notify(app, a.session, heading, body.ifBlank { fallback })
    }

    /** The app itself is in front. Told by the app: Android's own answer lags behind and counts closing screens. */
    @Volatile var appOpen = false

    fun onScreen(): Boolean = appOpen || Assistant.panelOpen

    /** The assistant's answer, when neither its panel nor the bar can show it. */
    fun reply(app: Context, text: String) {
      val open = PendingIntent.getActivity(app, 1, AssistantActivity.intent(app, listen = false), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
      work.execute { runCatching { send(app, "assistant", "Assistant", text, open) } }
    }

    private fun notify(app: Context, session: String, title: String, body: String, page: String = "session/$session") {
      val open = Intent(Intent.ACTION_VIEW, Uri.parse("opencode://$page")).setPackage(app.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      send(app, session, title, body, PendingIntent.getActivity(app, session.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }

    private fun send(app: Context, tag: String, title: String, body: String, tap: PendingIntent) {
      val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL) == null) {
        manager.createNotificationChannel(
          NotificationChannel(CHANNEL, "Finished, questions and problems", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) },
        )
      }
      val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(app, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(app).setPriority(Notification.PRIORITY_HIGH)
      manager.notify(
        tag, 1,
        builder.setSmallIcon(R.drawable.oc_chat).setContentTitle(title).setContentText(body)
          .setStyle(Notification.BigTextStyle().bigText(body)).setColor(0xFFB8532E.toInt())
          .setContentIntent(tap).setAutoCancel(true)
          // Its own group, or Android folds it into the "running on this phone" notice.
          .setGroup(tag).setCategory(Notification.CATEGORY_MESSAGE).build(),
      )
    }

    /** The user is looking at this chat now. */
    fun clear(context: Context, session: String) =
      (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(session, 1)
  }
}
