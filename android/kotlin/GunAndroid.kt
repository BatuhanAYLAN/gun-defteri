package __PKG__

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar

/**
 * Uygulamanın Android tarafı: widget'lar ve hatırlatma alarmları yedek.json'u okur.
 * yedek.json'u uygulama her kayıtta yazar; widget'ta işaretlenen görevler
 * widget-islemler.json'a eklenir ve uygulama açılınca ana veriye işlenir.
 */
object GunAndroid {
    const val CHANNEL = "hatirlatma"
    private const val PREFS = "gun-defteri-android"

    /** yedek.json'un bulunduğu klasör (uygulamanın Rust tarafı buraya yazar). */
    fun dir(context: Context): File {
        val candidates = listOfNotNull(
            if (Build.VERSION.SDK_INT >= 24) context.dataDir else null,
            context.filesDir,
            context.filesDir.parentFile
        )
        candidates.firstOrNull { File(it, "yedek.json").exists() }?.let { return it }
        // Bulunamazsa veri klasöründe iki kat aşağıya bakılır (önbellek ve WebView hariç).
        for (root in candidates) {
            root.listFiles()?.filter { it.isDirectory && it.name !in setOf("cache", "code_cache", "app_webview") }
                ?.forEach { sub -> if (File(sub, "yedek.json").exists()) return sub }
        }
        return candidates.first()
    }

    fun todayKey(offsetDays: Int = 0): String {
        val c = Calendar.getInstance()
        c.add(Calendar.DAY_OF_YEAR, offsetDays)
        return "%04d-%02d-%02d".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    }

    private fun readJson(file: File): String? = try { if (file.exists()) file.readText() else null } catch (e: Exception) { null }

    fun days(context: Context): JSONObject =
        try { JSONObject(readJson(File(dir(context), "yedek.json")) ?: "{}").optJSONObject("days") ?: JSONObject() }
        catch (e: Exception) { JSONObject() }

    /** Widget'ta yapılıp uygulamaya henüz işlenmemiş görev işaretleri. */
    fun pending(context: Context): JSONArray =
        try { JSONArray(readJson(File(dir(context), "widget-islemler.json")) ?: "[]") } catch (e: Exception) { JSONArray() }

    data class Task(val date: String, val id: String, val text: String, val done: Boolean)

    /**
     * Bugün görünen görevler, uygulamadaki listeyle aynı kurala göre:
     * bugünün görevleri ile önceki günlerden kalıp bugünden önce tamamlanmamış görevler.
     */
    fun tasks(context: Context): List<Task> {
        val today = todayKey()
        val days = days(context)
        val overrides = HashMap<String, Boolean>()
        val actions = pending(context)
        for (i in 0 until actions.length()) {
            val a = actions.optJSONObject(i) ?: continue
            overrides[a.optString("date") + "/" + a.optString("id")] = a.optBoolean("done")
        }
        val result = ArrayList<Task>()
        for (key in days.keys().asSequence().sorted()) {
            if (key > today) break
            val list = days.optJSONObject(key)?.optJSONArray("tasks") ?: continue
            for (i in 0 until list.length()) {
                val t = list.optJSONObject(i) ?: continue
                val id = t.optString("id")
                val override = overrides["$key/$id"]
                val completedOn = when {
                    override == true -> today
                    override == false -> null
                    t.optBoolean("done") -> t.optString("completedOn").ifEmpty { key }
                    else -> null
                }
                if (key == today || completedOn == null || completedOn >= today) {
                    result.add(Task(key, id, t.optString("text"), completedOn == today))
                }
            }
        }
        // Yapılmamışlar üstte kalır.
        return result.sortedBy { it.done }
    }

    fun toggle(context: Context, date: String, id: String, done: Boolean) {
        val actions = pending(context)
        actions.put(JSONObject().put("date", date).put("id", id).put("done", done).put("on", todayKey()))
        try { File(dir(context), "widget-islemler.json").writeText(actions.toString()) } catch (e: Exception) { }
    }

    /** Günün planları: önce genel not, sonra saat sırasıyla saatlik planlar. */
    fun plans(context: Context): List<Pair<String, String>> {
        val day = days(context).optJSONObject(todayKey()) ?: return emptyList()
        val result = ArrayList<Pair<String, String>>()
        val note = day.optString("note").trim()
        if (note.isNotEmpty()) result.add("Not" to note)
        val hours = day.optJSONObject("hours")
        if (hours != null) {
            for (time in hours.keys().asSequence().sorted()) {
                val text = hours.optString(time).trim()
                if (text.isNotEmpty()) result.add(time to text)
            }
        }
        return result
    }

    fun leads(context: Context): List<Int> =
        try {
            val a = JSONArray(readJson(File(dir(context), "hatirlatma.json")) ?: "[30,15]")
            (0 until a.length()).map { a.optInt(it) }.filter { it in 1..1440 }
        } catch (e: Exception) { listOf(30, 15) }

    /** Widget'ları ve hatırlatmaları günceller. */
    fun refresh(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        for (cls in listOf(TasksWidget::class.java, PlanWidget::class.java)) {
            val ids = manager.getAppWidgetIds(ComponentName(context, cls))
            if (ids.isEmpty()) continue
            context.sendBroadcast(Intent(context, cls).setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
            manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
        }
        scheduleReminders(context)
    }

    fun channel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Plan hatırlatmaları", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Saatlik plandan önce gelen bildirimler" })
        }
    }

    /**
     * Önümüzdeki 2 günün hatırlatmaları kurulur. Samsung dahil uyku modunda da
     * çalışsın diye izin varsa tam zamanlı (exact) alarm kullanılır.
     */
    fun scheduleReminders(context: Context) {
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        for (code in prefs.getStringSet("codes", emptySet())!!) {
            val old = PendingIntent.getBroadcast(context, code.toInt(), Intent(context, ReminderReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            if (old != null) { alarms.cancel(old); old.cancel() }
        }
        val codes = HashSet<String>()
        val now = System.currentTimeMillis()
        val leads = leads(context)
        val all = days(context)
        for (offset in 0..2) {
            val date = todayKey(offset)
            val hours = all.optJSONObject(date)?.optJSONObject("hours") ?: continue
            for (time in hours.keys()) {
                val text = hours.optString(time).trim()
                if (text.isEmpty()) continue
                val parts = time.split(":")
                val c = Calendar.getInstance()
                c.add(Calendar.DAY_OF_YEAR, offset)
                c.set(Calendar.HOUR_OF_DAY, parts[0].toInt()); c.set(Calendar.MINUTE, parts[1].toInt())
                c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
                for (lead in leads) {
                    val at = c.timeInMillis - lead * 60_000L
                    if (at <= now) continue
                    val code = (date + time + lead).hashCode() and 0x7fffffff
                    val intent = Intent(context, ReminderReceiver::class.java)
                        .putExtra("title", "$time · $lead dk sonra").putExtra("body", text).putExtra("id", code)
                    val pi = PendingIntent.getBroadcast(context, code, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
                    if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                    else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                    codes.add(code.toString())
                }
            }
        }
        prefs.edit().putStringSet("codes", codes).apply()
        // Gün değişince yeni günün alarmları kurulsun diye gece yarısından sonra bir yenileme.
        val midnight = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 1); set(Calendar.SECOND, 0)
        }
        val refreshPi = PendingIntent.getBroadcast(context, 1, Intent(context, BootReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, midnight.timeInMillis, refreshPi)
    }

    /** Tam zamanlı alarm izni yoksa (Android 12+, Samsung'da sık) bir kez ayar ekranı açılır. */
    fun askExactAlarm(context: Context) {
        if (Build.VERSION.SDK_INT < 31) return
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (alarms.canScheduleExactAlarms() || prefs.getBoolean("asked-exact", false)) return
        prefs.edit().putBoolean("asked-exact", true).apply()
        try {
            context.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                android.net.Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) { }
    }

    fun openApp(context: Context, code: Int): PendingIntent {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return PendingIntent.getActivity(context, code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
