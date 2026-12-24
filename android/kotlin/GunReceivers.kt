package __PKG__

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobParameters
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.core.app.NotificationCompat

/** Zamanı gelen hatırlatmayı gösterir. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        GunAndroid.channel(context)
        val id = intent.getIntExtra("id", 0)
        val body = intent.getStringExtra("body") ?: return
        val notification = NotificationCompat.Builder(context, GunAndroid.CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(intent.getStringExtra("title"))
            .setContentText(body.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(GunAndroid.openApp(context, 2))
            .setAutoCancel(true)
            .build()
        try { (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(id, notification) }
        catch (e: SecurityException) { /* bildirim izni verilmemiş */ }
    }
}

/** Telefon yeniden başlayınca, saat/tarih değişince ve gece yarısı alarmlar yeniden kurulur. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = GunAndroid.refresh(context)
}

/** Uygulama kapalıyken sunucudaki planları indirip alarmları günceller. */
class SyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        GunAndroid.sender.execute {
            try { GunAndroid.pull(applicationContext) } finally { jobFinished(params, false) }
        }
        return true
    }
    override fun onStopJob(params: JobParameters) = false
}

private fun listViews(context: Context, id: Int, title: String, kind: String): RemoteViews {
    val views = RemoteViews(context.packageName, R.layout.widget_list)
    views.setTextViewText(R.id.widget_title, title)
    // Renkler uygulamada seçilen temadan gelir; arka plan hafif saydam kalır.
    val colors = GunAndroid.colors(context)
    views.setInt(R.id.widget_bg, "setColorFilter", colors.bg)
    views.setInt(R.id.widget_bg, "setImageAlpha", 238)
    views.setTextColor(R.id.widget_title, colors.accent)
    views.setTextColor(R.id.widget_empty, colors.muted)
    views.setOnClickPendingIntent(R.id.widget_title, GunAndroid.openApp(context, 3))
    val service = Intent(context, WidgetService::class.java)
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra("kind", kind)
        // Her güncellemede farklı adres: Samsung başlatıcısı eski listeyi önbellekten göstermesin.
        .putExtra("an", System.currentTimeMillis())
    service.data = Uri.parse(service.toUri(Intent.URI_INTENT_SCHEME))
    views.setRemoteAdapter(R.id.widget_list, service)
    views.setEmptyView(R.id.widget_list, R.id.widget_empty)
    return views
}

/** Bugünün yapılacakları; satıra basınca görev işaretlenir ya da işareti kalkar. */
class TasksWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) {
            val views = listViews(context, id, "Yapılacaklar", "tasks")
            views.setTextViewText(R.id.widget_empty, "Bugün için görev yok.")
            val toggle = Intent(context, TasksWidget::class.java).setAction(ACTION_TOGGLE)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            views.setPendingIntentTemplate(R.id.widget_list, PendingIntent.getBroadcast(context, 4, toggle, flags))
            manager.updateAppWidget(id, views)
        }
        manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TOGGLE) {
            val date = intent.getStringExtra("date") ?: return
            val id = intent.getStringExtra("id") ?: return
            val done = intent.getBooleanExtra("done", true)
            val stamp = GunAndroid.toggle(context, date, id, done)
            val manager = AppWidgetManager.getInstance(context)
            manager.notifyAppWidgetViewDataChanged(
                manager.getAppWidgetIds(android.content.ComponentName(context, TasksWidget::class.java)), R.id.widget_list)
            // Ağ ana iş parçacığında kullanılamaz; goAsync ile alıcı, gönderim bitene kadar canlı tutulur.
            val pending = goAsync()
            GunAndroid.sender.execute {
                try {
                    if (GunAndroid.pushToggle(context, date, id, done)) GunAndroid.markPushed(context, stamp)
                } finally { pending.finish() }
            }
            return
        }
        super.onReceive(context, intent)
    }

    companion object { const val ACTION_TOGGLE = "gundefteri.TOGGLE_TASK" }
}

/** Bugünün planı: yalnızca gösterir, basınca uygulama açılır. */
class PlanWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) {
            val views = listViews(context, id, "Günlük plan", "plans")
            views.setTextViewText(R.id.widget_empty, "Bugün için plan yok.")
            views.setPendingIntentTemplate(R.id.widget_list, GunAndroid.openApp(context, 5))
            manager.updateAppWidget(id, views)
        }
        manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
    }
}

class WidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(applicationContext, intent.getStringExtra("kind") ?: "tasks")

    private class Factory(val context: Context, val kind: String) : RemoteViewsFactory {
        private var tasks: List<GunAndroid.Task> = emptyList()
        private var plans: List<Pair<String, String>> = emptyList()
        private var colors = GunAndroid.colors(context)

        override fun onCreate() {}
        override fun onDestroy() {}
        override fun onDataSetChanged() {
            colors = GunAndroid.colors(context)
            if (kind == "tasks") tasks = GunAndroid.tasks(context) else plans = GunAndroid.plans(context)
        }
        override fun getCount() = if (kind == "tasks") tasks.size else plans.size
        override fun getViewAt(position: Int): RemoteViews {
            val row = RemoteViews(context.packageName, R.layout.widget_item)
            if (kind == "tasks") {
                val task = tasks.getOrNull(position) ?: return row
                row.setTextViewText(R.id.item_mark, if (task.done) "☑" else "☐")
                row.setTextViewText(R.id.item_text, task.text)
                // Yapılanlar soluk görünür (setTextColor widget'larda her sürümde desteklenir).
                row.setTextColor(R.id.item_mark, colors.accent)
                row.setTextColor(R.id.item_text, if (task.done) (colors.muted and 0xFFFFFF) or 0x99000000.toInt() else colors.ink)
                row.setOnClickFillInIntent(R.id.item_row, Intent()
                    .putExtra("date", task.date).putExtra("id", task.id).putExtra("done", !task.done))
            } else {
                val (time, text) = plans.getOrNull(position) ?: return row
                row.setTextViewText(R.id.item_mark, time)
                row.setTextViewText(R.id.item_text, text)
                row.setTextColor(R.id.item_mark, colors.accent)
                row.setTextColor(R.id.item_text, colors.ink)
                row.setOnClickFillInIntent(R.id.item_row, Intent())
            }
            return row
        }
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 1
        override fun getItemId(position: Int) = position.toLong()
        override fun hasStableIds() = false
    }
}
