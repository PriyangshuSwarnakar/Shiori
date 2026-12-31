package app.shiori.data

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch

/**
 * Tells about new episodes. An alarm goes off when the next one airs, and a few times a day the phone lets us ask
 * AniList whether anything has moved. Neither keeps the app running.
 */
object Reminders {
    /** The small icon, which lives in the app and not in this library. */
    var icon = 0
    /** What a tapped notification carries to the app. */
    const val TITLE = "title"
    private const val CHANNEL = "episodes"
    private const val JOB = 1
    private val context get() = appContext
    private val notes get() = context.getSystemService(NotificationManager::class.java)
    private val memory get() = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun wanted() = SettingsStore(configFolder()).value.reminders
    private fun slots() = Schedule.at(dataFolder()).plan.worthTelling(ProfileStore(configFolder(), scope).value)

    @Synchronized
    fun arrange() {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val jobs = context.getSystemService(JobScheduler::class.java)
        val ring = PendingIntent.getBroadcast(context, 0, Intent(context, ReminderReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (!wanted()) {
            alarms.cancel(ring); jobs.cancel(JOB); memory.edit().remove("told").apply()
            return
        }
        // From here on, not about what came out before anybody asked.
        if (!memory.contains("told")) memory.edit().putLong("told", nowSeconds()).apply()
        if (jobs.getPendingJob(JOB) == null) jobs.schedule(
            JobInfo.Builder(JOB, ComponentName(context, ReminderJob::class.java)).setPeriodic(8 * 3600_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build(),
        )
        val told = memory.getLong("told", 0)
        val next = slots().firstOrNull { it.at > told }
        if (next == null) alarms.cancel(ring) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.at * 1000, ring)
    }

    /** Shows what came out since the last time and sets the alarm for the next. */
    @Synchronized
    fun tell() {
        if (wanted() && memory.contains("told")) {
            val now = nowSeconds()
            // After a week without power nobody needs all of it at once.
            val since = maxOf(memory.getLong("told", now), now - 2 * 24 * 3600)
            val new = slots().filter { it.at in since + 1..now }.groupBy { it.uid }
            if (new.isNotEmpty()) notes.createNotificationChannel(NotificationChannel(CHANNEL, "New episodes", NotificationManager.IMPORTANCE_DEFAULT))
            for ((uid, episodes) in new) show(uid, episodes.last())
            memory.edit().putLong("told", now).apply()
        }
        arrange()
    }

    private fun show(uid: String, slot: Slot) {
        val id = slot.media.toInt()
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)!!.putExtra(TITLE, uid)
        notes.notify(
            id,
            Notification.Builder(context, CHANNEL).setSmallIcon(icon).setContentTitle(slot.title.ifEmpty { "New episode" }).setContentText("Episode ${slot.number} is out")
                .setWhen(slot.at * 1000).setShowWhen(true).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build(),
        )
    }
}

/** For the alarm, and for a restart or an update, both of which take the alarm away. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch { try { Reminders.tell() } finally { pending.finish() } }
    }
}

class ReminderJob : JobService() {
    private val work = Job()
    override fun onStartJob(params: JobParameters): Boolean {
        CoroutineScope(work + Dispatchers.IO).launch { Schedule.at(dataFolder()).again(); Reminders.tell(); jobFinished(params, false) }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean { work.cancelChildren(); return false }
}
