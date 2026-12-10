package com.example.xnote.review

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.xnote.data.NoteDatabase
import com.example.xnote.utils.SecurityLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 应用内部的回顾广播：闹钟到点、通知上的「换一条」「不再回顾」。
 * 不导出，只接收本应用 PendingIntent 发来的显式广播。
 */
class ReviewReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_FIRE = "com.example.xnote.review.FIRE"
        const val ACTION_NEXT = "com.example.xnote.review.NEXT"
        const val ACTION_REMOVE = "com.example.xnote.review.REMOVE"
        const val EXTRA_NOTE_ID = "note_id"
        private const val TAG = "ReviewReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    ACTION_FIRE -> {
                        if (ReviewSettings.isEnabled(appCtx)) {
                            ReviewNotifier.showNext(appCtx)
                            // 列表为空也记一次，避免下一次立刻又排到「已过期→一分钟后」
                            ReviewSettings.setLastFiredAt(appCtx, System.currentTimeMillis())
                        }
                        ReviewScheduler.reschedule(appCtx)
                    }
                    ACTION_NEXT -> ReviewNotifier.showNext(appCtx)
                    ACTION_REMOVE -> {
                        val noteId = intent.getStringExtra(EXTRA_NOTE_ID)
                        if (noteId != null) {
                            NoteDatabase.getDatabase(appCtx).reviewDao().remove(noteId)
                        }
                        ReviewNotifier.cancel(appCtx)
                    }
                }
            } catch (e: Exception) {
                SecurityLog.e(TAG, "review broadcast failed: " + intent.action, e)
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * 系统广播：开机、应用升级、改系统时间/时区后重排闹钟（闹钟在这些情况下会丢失或错位）。
 * 必须导出才能收到系统广播；这些 action 都是受保护广播，第三方应用发不了，
 * 而且这里只做「按设置重排」，不读也不展示任何纪事内容。
 */
class ReviewBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> ReviewScheduler.reschedule(context.applicationContext)
        }
    }
}
