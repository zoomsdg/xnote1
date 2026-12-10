package com.example.xnote.review

import android.content.Context
import android.content.SharedPreferences

/**
 * 锁屏回顾的用户设置与调度状态。
 *
 * 用普通 SharedPreferences 而不是 SecureConfigStorage：这里只是开关、间隔、时间点，
 * 不含任何纪事内容；而且开机广播 / 闹钟回调里要读它，不想为此去初始化 Keystore。
 */
object ReviewSettings {

    private const val PREFS = "review_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_INTERVAL_DAYS = "interval_days"
    private const val KEY_HOUR = "hour"
    private const val KEY_MINUTE = "minute"
    private const val KEY_PRIVACY = "privacy"
    private const val KEY_LAST_FIRED_AT = "last_fired_at"
    private const val KEY_CURRENT_NOTE_ID = "current_note_id"

    /** 锁屏上显示多少内容 */
    enum class Privacy(val value: Int) {
        /** 只提示「有一条回忆」，不出现任何纪事内容 */
        HIDDEN(0),
        /** 标题 + 日期 */
        TITLE(1),
        /** 标题 + 日期 + 正文摘要 */
        FULL(2);

        companion object {
            fun of(value: Int) = values().firstOrNull { it.value == value } ?: TITLE
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context) = prefs(context).getBoolean(KEY_ENABLED, false)
    fun intervalDays(context: Context) = prefs(context).getInt(KEY_INTERVAL_DAYS, 2).coerceIn(1, 30)
    fun hour(context: Context) = prefs(context).getInt(KEY_HOUR, 8)
    fun minute(context: Context) = prefs(context).getInt(KEY_MINUTE, 30)
    fun privacy(context: Context) = Privacy.of(prefs(context).getInt(KEY_PRIVACY, Privacy.TITLE.value))
    fun lastFiredAt(context: Context) = prefs(context).getLong(KEY_LAST_FIRED_AT, 0L)
    fun currentNoteId(context: Context): String? = prefs(context).getString(KEY_CURRENT_NOTE_ID, null)

    fun save(
        context: Context,
        enabled: Boolean,
        intervalDays: Int,
        hour: Int,
        minute: Int,
        privacy: Privacy
    ) {
        prefs(context).edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putInt(KEY_INTERVAL_DAYS, intervalDays)
            .putInt(KEY_HOUR, hour)
            .putInt(KEY_MINUTE, minute)
            .putInt(KEY_PRIVACY, privacy.value)
            .apply()
    }

    fun setPrivacy(context: Context, privacy: Privacy) {
        prefs(context).edit().putInt(KEY_PRIVACY, privacy.value).apply()
    }

    fun setLastFiredAt(context: Context, time: Long) {
        prefs(context).edit().putLong(KEY_LAST_FIRED_AT, time).apply()
    }

    fun setCurrentNoteId(context: Context, noteId: String?) {
        prefs(context).edit().putString(KEY_CURRENT_NOTE_ID, noteId).apply()
    }
}
