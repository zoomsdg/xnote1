package com.example.xnote.review

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.xnote.utils.SecurityLog
import java.util.Calendar

/**
 * 用 AlarmManager 的非精确闹钟排下一次推送。
 *
 * 不用精确闹钟：那要 SCHEDULE_EXACT_ALARM 权限，而回顾晚几分钟到无所谓。
 * setAndAllowWhileIdle 在 Doze 下也能触发（系统会适当延后）。
 * 每次只排「下一次」，触发后由 [ReviewReceiver] 再排下一次；
 * 开机、改时间、应用升级、应用启动时都会重新排一遍，自愈被清掉的闹钟。
 */
object ReviewScheduler {

    private const val TAG = "ReviewScheduler"
    private const val REQUEST_CODE = 7301

    /** 按当前设置重新排下一次；未开启则取消 */
    fun reschedule(context: Context) {
        if (!ReviewSettings.isEnabled(context)) {
            cancel(context)
            return
        }
        val now = System.currentTimeMillis()
        val triggerAt = nextTriggerAt(context, now)
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = firePendingIntent(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        } else {
            am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
        SecurityLog.d(TAG, "next review in " + ((triggerAt - now) / 60000) + " min")
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(firePendingIntent(context))
    }

    /**
     * 下一次触发时间：
     * - 从没推送过：最近一个「设定时刻」（今天还没到就今天，否则明天）；
     * - 推送过：上次推送那天 + 间隔天数，在设定时刻；
     * - 算出来已经过了（关机、被杀错过了）：一分钟后补推。
     */
    internal fun nextTriggerAt(context: Context, now: Long): Long {
        val hour = ReviewSettings.hour(context)
        val minute = ReviewSettings.minute(context)
        val lastFired = ReviewSettings.lastFiredAt(context)

        val cal = Calendar.getInstance()
        if (lastFired <= 0L) {
            cal.timeInMillis = now
            cal.atTimeOfDay(hour, minute)
            if (cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_YEAR, 1)
            return cal.timeInMillis
        }

        cal.timeInMillis = lastFired
        cal.atTimeOfDay(hour, minute)
        cal.add(Calendar.DAY_OF_YEAR, ReviewSettings.intervalDays(context))
        val next = cal.timeInMillis
        return if (next <= now) now + 60_000L else next
    }

    private fun Calendar.atTimeOfDay(hour: Int, minute: Int) {
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    private fun firePendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, ReviewReceiver::class.java).setAction(ReviewReceiver.ACTION_FIRE)
        return PendingIntent.getBroadcast(
            context, REQUEST_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
