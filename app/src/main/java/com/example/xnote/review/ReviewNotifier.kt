package com.example.xnote.review

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.TaskStackBuilder
import com.example.xnote.MainActivity
import com.example.xnote.NoteEditActivity
import com.example.xnote.R
import com.example.xnote.data.NoteDatabase
import com.example.xnote.data.ReviewCandidate
import com.example.xnote.utils.SecurityLog
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 从回顾列表里挑一条纪事，发成锁屏可见的通知。
 *
 * 锁屏上同一时间只挂一条（固定通知 id，新的覆盖旧的），用户处理前一直留着，
 * 所以每次亮屏都能看到——不需要监听亮屏广播。
 * 原生锁屏上点通知会提示「再点按一次即可打开」，第二下解锁后进入该纪事。
 */
object ReviewNotifier {

    const val CHANNEL_ID = "note_review"
    private const val NOTIFICATION_ID = 7301
    private const val TAG = "ReviewNotifier"
    private const val SNIPPET_MAX = 280

    enum class Result { POSTED, EMPTY, NOTIFICATIONS_OFF }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        // DEFAULT 而不是 LOW：不少系统默认把「静默通知」从锁屏上藏掉。
        // 去掉声音和振动，DEFAULT 也不会弹横幅（那是 HIGH 才有的），只安静地出现在锁屏和通知栏。
        val channel = NotificationChannel(CHANNEL_ID, "纪事回顾", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "每隔几天在锁屏上展示一条你标记过的旧纪事"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    /** 用户或系统（部分国产 ROM 对新装应用默认如此）把本渠道设成了「锁屏不显示」 */
    fun hiddenOnLockScreen(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val ch = context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(CHANNEL_ID) ?: return false
        return ch.lockscreenVisibility == android.app.Notification.VISIBILITY_SECRET
    }

    fun notificationsEnabled(context: Context): Boolean {
        val nmc = NotificationManagerCompat.from(context)
        if (!nmc.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_ID)
            if (ch != null && ch.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        return true
    }

    /** 挑下一条并发出。必须在后台线程调用（读数据库）。 */
    @SuppressLint("MissingPermission") // notificationsEnabled() 已覆盖 POST_NOTIFICATIONS 检查
    suspend fun showNext(context: Context): Result {
        val dao = NoteDatabase.getDatabase(context).reviewDao()
        val candidates = dao.candidates()
        val picked = pick(candidates, ReviewSettings.currentNoteId(context), System.currentTimeMillis())
            ?: run {
                cancel(context)
                return Result.EMPTY
            }

        ensureChannel(context)
        if (!notificationsEnabled(context)) return Result.NOTIFICATIONS_OFF

        val snippet = buildSnippet(dao.textsOf(picked.noteId))
        val notification = buildNotification(context, picked, snippet, ReviewSettings.privacy(context))
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            SecurityLog.w(TAG, "notify denied: " + e.message)
            return Result.NOTIFICATIONS_OFF
        }
        dao.markShown(picked.noteId, System.currentTimeMillis())
        ReviewSettings.setCurrentNoteId(context, picked.noteId)
        return Result.POSTED
    }

    fun cancel(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        ReviewSettings.setCurrentNoteId(context, null)
    }

    /** 某条纪事被删除 / 移出回顾时，如果锁屏上正挂着它就撤掉 */
    fun cancelIfShowing(context: Context, noteId: String) {
        if (ReviewSettings.currentNoteId(context) == noteId) cancel(context)
    }

    /**
     * 选取规则：
     * 1. 「那年今日」优先：往年同月同日创建、且近 30 天没推过的；
     * 2. 否则在最久没推送的前 3 条里随机一条——保证一轮基本看完才重复，又不至于顺序死板；
     * 3. 多于一条时避开当前正挂着的那条（「换一条」要真的换）。
     */
    internal fun pick(all: List<ReviewCandidate>, currentId: String?, now: Long): ReviewCandidate? {
        if (all.isEmpty()) return null
        val pool = if (all.size > 1) all.filter { it.noteId != currentId } else all

        val today = Calendar.getInstance().apply { timeInMillis = now }
        val created = Calendar.getInstance()
        val anniversary = pool.firstOrNull {
            created.timeInMillis = it.createdAt
            created.get(Calendar.YEAR) < today.get(Calendar.YEAR) &&
                created.get(Calendar.MONTH) == today.get(Calendar.MONTH) &&
                created.get(Calendar.DAY_OF_MONTH) == today.get(Calendar.DAY_OF_MONTH) &&
                now - it.lastShownAt > 30L * 24 * 3600 * 1000
        }
        if (anniversary != null) return anniversary

        // pool 已按 lastShownAt 升序
        return pool.take(3).random()
    }

    private fun buildSnippet(texts: List<String?>): String {
        val joined = texts.filterNotNull()
            .joinToString(" ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (joined.length > SNIPPET_MAX) joined.take(SNIPPET_MAX) + "…" else joined
    }

    private fun dateLine(createdAt: Long, now: Long): String {
        val date = SimpleDateFormat("yyyy年M月d日", Locale.CHINA).format(Date(createdAt))
        val days = ((now - createdAt) / (24L * 3600 * 1000)).coerceAtLeast(0)
        val ago = when {
            days >= 365 -> "${days / 365} 年前"
            days >= 30 -> "${days / 30} 个月前"
            days >= 1 -> "$days 天前"
            else -> "今天"
        }
        return "$date · $ago"
    }

    private fun buildNotification(
        context: Context,
        note: ReviewCandidate,
        snippet: String,
        privacy: ReviewSettings.Privacy
    ) = NotificationCompat.Builder(context, CHANNEL_ID).apply {
        val title = note.title.ifBlank { snippet.take(20).ifBlank { "无标题纪事" } }
        val date = dateLine(note.createdAt, System.currentTimeMillis())

        setSmallIcon(R.drawable.ic_stat_review)
        setColor(context.getColor(R.color.accent_color))
        setCategory(NotificationCompat.CATEGORY_REMINDER)
        setPriority(NotificationCompat.PRIORITY_DEFAULT)
        // 不调 setSilent(true)：渠道本身已无声无振动；setSilent 会让部分系统把它归为
        // 「静默通知」，而锁屏默认隐藏静默通知
        setOnlyAlertOnce(true)
        setAutoCancel(true)
        setShowWhen(false)
        setContentIntent(openNoteIntent(context, note.noteId, note.notebookId))

        val generic = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_review)
            .setColor(context.getColor(R.color.accent_color))
            .setContentTitle("回顾一条旧纪事")
            .setContentText("点按打开，重温当时的记录")
            .build()

        when (privacy) {
            ReviewSettings.Privacy.HIDDEN -> {
                setContentTitle("回顾一条旧纪事")
                setContentText("点按打开，重温当时的记录")
                setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            }
            ReviewSettings.Privacy.TITLE -> {
                setContentTitle(title)
                setContentText(date)
                // 系统开了「锁屏隐藏敏感内容」时，锁屏上改显示 generic 版本
                setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                setPublicVersion(generic)
            }
            ReviewSettings.Privacy.FULL -> {
                setContentTitle(title)
                setContentText(if (snippet.isNotEmpty()) snippet else date)
                setStyle(NotificationCompat.BigTextStyle().bigText(
                    if (snippet.isNotEmpty()) "$date\n$snippet" else date
                ))
                setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                setPublicVersion(generic)
            }
        }

        addAction(0, "换一条", broadcast(context, ReviewReceiver.ACTION_NEXT, null, 1))
        addAction(0, "不再回顾", broadcast(context, ReviewReceiver.ACTION_REMOVE, note.noteId, 2))
    }.build()

    private fun openNoteIntent(context: Context, noteId: String, notebookId: String): PendingIntent {
        // 垫一个首页在下面：从纪事返回时回到列表而不是直接退出应用。
        // 这个首页是新建的，默认会显示第一个标签页；带上 notebookId，
        // 让它停在这条纪事所在的标签页，否则返回后在列表里找不到它。
        val main = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_NOTEBOOK_ID, notebookId)
        val open = Intent(context, NoteEditActivity::class.java)
            .putExtra(NoteEditActivity.EXTRA_NOTE_ID, noteId)
        return TaskStackBuilder.create(context)
            .addNextIntent(main)
            .addNextIntent(open)
            .getPendingIntent(
                NOTIFICATION_ID,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )!!
    }

    private fun broadcast(context: Context, action: String, noteId: String?, requestCode: Int): PendingIntent {
        val intent = Intent(context, ReviewReceiver::class.java).setAction(action)
        if (noteId != null) intent.putExtra(ReviewReceiver.EXTRA_NOTE_ID, noteId)
        return PendingIntent.getBroadcast(
            context, NOTIFICATION_ID * 10 + requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
