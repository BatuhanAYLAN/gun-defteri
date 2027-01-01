package __PKG__

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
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

    /** Gönderimler tek sırada çalışır: eski bir dokunuş yenisinin üzerine yazamaz. */
    val sender: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun writeActions(context: Context, actions: JSONArray) {
        try { File(dir(context), "widget-islemler.json").writeText(actions.toString()) } catch (e: Exception) { }
    }

    /** İşareti dosyaya ekler; dönen numarayla sonradan "gönderildi" diye işaretlenir. */
    @Synchronized
    fun toggle(context: Context, date: String, id: String, done: Boolean): Long {
        val stamp = System.nanoTime()
        val actions = pending(context)
        actions.put(JSONObject().put("date", date).put("id", id).put("done", done).put("on", todayKey()).put("n", stamp))
        writeActions(context, actions)
        return stamp
    }

    /** Uygulama dosyayı bu arada aldıysa yapılacak bir şey yoktur. */
    @Synchronized
    fun markPushed(context: Context, stamp: Long) {
        val actions = pending(context)
        for (i in 0 until actions.length()) {
            val action = actions.optJSONObject(i) ?: continue
            if (action.optLong("n") != stamp) continue
            action.put("pushed", true)
            writeActions(context, actions)
        }
    }

    /** Uygulamada seçili renkler (uygulama tema.json'a yazar); dosya yoksa varsayılan koyu tema. */
    class Colors(val bg: Int, val ink: Int, val accent: Int, val muted: Int)

    fun colors(context: Context): Colors {
        val json = try { JSONObject(readJson(File(dir(context), "tema.json")) ?: "{}") } catch (e: Exception) { JSONObject() }
        fun pick(key: String, fallback: String) =
            try { android.graphics.Color.parseColor(json.optString(key)) } catch (e: Exception) { android.graphics.Color.parseColor(fallback) }
        return Colors(pick("bg", "#14111C"), pick("ink", "#F4EEFB"), pick("accent", "#CBB2FF"), pick("muted", "#C3B9D0"))
    }

    private fun request(base: String, key: String, body: JSONObject?): JSONObject? = try {
        val c = java.net.URL("$base/sync").openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 5000
        c.requestMethod = if (body == null) "GET" else "PUT"
        c.setRequestProperty("Authorization", "Bearer $key")
        c.setRequestProperty("Content-Type", "application/json")
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toString().toByteArray()) } }
        when (c.responseCode) {
            409 -> JSONObject().put("conflict", true)
            in 200..299 -> JSONObject(c.inputStream.bufferedReader().readText())
            else -> null
        }
    } catch (e: Exception) { null }

    /**
     * Widget'ta yapılan işareti uygulamayı açmadan sunucuya da yazar (esitleme.json'daki adres ve şifreyle),
     * böylece bilgisayar hemen görür. Ayar ya da bağlantı yoksa sessizce bırakılır: işaret
     * widget-islemler.json'da durur, uygulama açılınca eşitlenir.
     * shortcut: başarısız gönderim yeniden denenmez, uygulama açılışına bırakılır.
     */
    fun pushToggle(context: Context, date: String, id: String, done: Boolean): Boolean {
        val config = try { JSONObject(readJson(File(dir(context), "esitleme.json")) ?: "{}") } catch (e: Exception) { return false }
        val url = config.optString("url")
        val key = config.optString("key")
        if (url.isEmpty() || key.isEmpty() || id.isEmpty()) return false
        val on = todayKey()
        repeat(5) {
            val remote = request(url, key, null) ?: return false
            val data = remote.optJSONObject("data") ?: return false
            val tasks = data.optJSONObject("days")?.optJSONObject(date)?.optJSONArray("tasks") ?: return false
            var text: String? = null
            for (i in 0 until tasks.length()) {
                val task = tasks.optJSONObject(i) ?: continue
                if (task.optString("id") != id) continue
                text = task.optString("text")
                task.put("done", done)
                if (done) task.put("completedOn", on) else task.remove("completedOn")
            }
            if (text == null) return false
            // Uygulamadaki applyWidgetActions ile aynı kural: geçmişten çıkarılır, yapıldıysa yeniden eklenir.
            val history = JSONArray()
            val old = data.optJSONArray("history") ?: JSONArray()
            for (i in 0 until old.length()) {
                val entry = old.optJSONObject(i)
                if (entry != null && entry.optString("id") != id) history.put(entry)
            }
            if (done) history.put(JSONObject().put("id", id).put("text", text).put("date", on))
            data.put("history", history)
            val result = request(url, key, JSONObject().put("rev", remote.optLong("rev")).put("data", data)) ?: return false
            if (!result.optBoolean("conflict")) return true
        }
        return false
    }

    private fun readObject(context: Context, name: String): JSONObject =
        try { JSONObject(readJson(File(dir(context), name)) ?: "{}") } catch (e: Exception) { JSONObject() }

    /**
     * Sunucudaki son hali sunucu.json'a indirir ve alarmları yeniden kurar. yedek.json'a dokunmaz:
     * asıl eşitlemeyi uygulama açılınca kendisi yapar. Ağ kullanır, ana iş parçacığında çağrılmaz.
     */
    fun pull(context: Context) {
        val config = readObject(context, "esitleme.json")
        val url = config.optString("url")
        val key = config.optString("key")
        if (url.isEmpty() || key.isEmpty()) return
        val remote = request(url, key, null) ?: return
        try {
            val temp = File(dir(context), "sunucu.tmp")
            temp.writeText(remote.put("url", url).toString())
            if (!temp.renameTo(File(dir(context), "sunucu.json"))) return
        } catch (e: Exception) { return }
        scheduleReminders(context)
    }

    /**
     * Günün saatlik planları (saat -> metin). Arka planda indirilen sunucu hali daha yeniyse
     * uygulamadaki mergeLines ile aynı kuralla, satır satır üç yönlü birleştirilir.
     */
    private fun hoursByDate(context: Context): (String) -> Map<String, String> {
        val mine = days(context)
        val url = readObject(context, "esitleme.json").optString("url")
        val base = readObject(context, "ortak.json").takeIf { it.optString("url") == url }
        val remote = readObject(context, "sunucu.json").takeIf {
            url.isNotEmpty() && it.optString("url") == url && it.optLong("rev") > (base?.optLong("rev") ?: -1L)
        }?.optJSONObject("data")?.optJSONObject("days")
        val common = base?.optJSONObject("data")?.optJSONObject("days")
        fun hours(days: JSONObject?, date: String) = days?.optJSONObject(date)?.optJSONObject("hours") ?: JSONObject()
        fun lines(hours: JSONObject, time: String) = hours.optString(time).split("\n").filter { it.isNotBlank() }
        return { date ->
            val m = hours(mine, date)
            val t = if (remote == null) m else hours(remote, date)
            val b = hours(common, date)
            (t.keys().asSequence() + m.keys().asSequence()).toSet().associateWith { time ->
                val (bl, ml, tl) = listOf(b, m, t).map { lines(it, time) }
                (tl.filter { it in ml || it !in bl } + ml.filter { it !in tl && it !in bl }).joinToString("\n").trim()
            }
        }
    }

    /**
     * shortcut: Android en sık 15 dakikada bir çalıştırır, uyku modunda daha seyrek;
     * anında ulaşması istenirse sunucudan push (FCM) gerekir.
     */
    private fun schedulePull(context: Context) {
        val jobs = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        // Kuruluysa dokunulmaz; yeniden kurmak süreyi baştan başlatır.
        if (jobs.allPendingJobs.any { it.id == 7301 }) return
        jobs.schedule(JobInfo.Builder(7301, ComponentName(context, SyncJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(15 * 60_000L)
            .setPersisted(true)
            .build())
    }

    /** Günün planları: önce genel not, sonra saat sırasıyla saatlik planlar. */
    fun plans(context: Context): List<Pair<String, String>> {
        val day = days(context).optJSONObject(todayKey()) ?: return emptyList()
        val result = ArrayList<Pair<String, String>>()
        val note = day.optString("note").trim()
        if (note.isNotEmpty()) result.add("Not" to note)
        val hours = day.optJSONObject("hours")
        if (hours != null) {
            // Uygulamadaki gibi 01'den başlar, 00 ile biter.
            for (time in hours.keys().asSequence().sortedBy { if (it.startsWith("00")) "24" + it.drop(2) else it }) {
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
        schedulePull(context)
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
    @Synchronized
    fun scheduleReminders(context: Context) {
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val codes = HashSet<String>()
        val now = System.currentTimeMillis()
        val leads = leads(context)
        val hoursOf = hoursByDate(context)
        // -1: dünün 00:xx planı bu gece çalar (gece yarısı yenilemesinde kurulur).
        for (offset in -1..2) {
            val date = todayKey(offset)
            for ((time, text) in hoursOf(date)) {
                if (text.isEmpty()) continue
                val parts = time.split(":")
                val c = Calendar.getInstance()
                // 00:xx listede günün sonunda durur: o günün gecesi, yani ertesi takvim günü.
                c.add(Calendar.DAY_OF_YEAR, offset + if (parts[0] == "00") 1 else 0)
                c.set(Calendar.HOUR_OF_DAY, parts[0].toInt()); c.set(Calendar.MINUTE, parts[1].toInt())
                c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
                for (lead in leads) {
                    val at = c.timeInMillis - lead * 60_000L
                    val code = (date + time + lead).hashCode() and 0x7fffffff
                    // Zamanı geçen yeniden kurulmaz ama iptal de edilmez: geciken alarm hâlâ çalabilir.
                    codes.add(code.toString())
                    if (at <= now) continue
                    val intent = Intent(context, ReminderReceiver::class.java)
                        .putExtra("title", "$time · $lead dk sonra").putExtra("body", text).putExtra("id", code)
                    val pi = PendingIntent.getBroadcast(context, code, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
                    if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                    else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                }
            }
        }
        // Silinen planların alarmları kaldırılır.
        for (code in prefs.getStringSet("codes", emptySet())!! - codes) {
            val old = PendingIntent.getBroadcast(context, code.toInt(), Intent(context, ReminderReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            if (old != null) { alarms.cancel(old); old.cancel() }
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

    /** Tam zamanlı alarm izni yoksa (Android 12; 13+ izni kurulumda verir) bir kez ayar ekranı açılır. */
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
