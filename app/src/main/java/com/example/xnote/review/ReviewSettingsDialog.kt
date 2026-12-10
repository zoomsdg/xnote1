package com.example.xnote.review

import android.app.TimePickerDialog
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.xnote.R
import com.example.xnote.databinding.DialogReviewSettingsBinding
import com.example.xnote.repository.NoteRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 锁屏回顾设置对话框。
 *
 * @param requestNotificationPermission 由 Activity 提供（权限请求要在 Activity 里注册），
 *        回调参数为是否已获授权。
 */
class ReviewSettingsDialog(
    private val activity: AppCompatActivity,
    private val repository: NoteRepository,
    private val requestNotificationPermission: (onResult: (Boolean) -> Unit) -> Unit
) {

    private companion object {
        const val PREVIEW_DELAY_MS = 10_000L
    }

    private val ctx = activity.applicationContext
    private val binding = DialogReviewSettingsBinding.inflate(activity.layoutInflater)
    private var hour = ReviewSettings.hour(ctx)
    private var minute = ReviewSettings.minute(ctx)

    private val intervalIds = mapOf(
        1 to R.id.rbInterval1, 2 to R.id.rbInterval2, 3 to R.id.rbInterval3, 7 to R.id.rbInterval7
    )
    private val privacyIds = mapOf(
        ReviewSettings.Privacy.HIDDEN to R.id.rbPrivacyHidden,
        ReviewSettings.Privacy.TITLE to R.id.rbPrivacyTitle,
        ReviewSettings.Privacy.FULL to R.id.rbPrivacyFull
    )

    fun show() {
        binding.switchEnabled.isChecked = ReviewSettings.isEnabled(ctx)
        binding.rgInterval.check(intervalIds[ReviewSettings.intervalDays(ctx)] ?: R.id.rbInterval2)
        binding.rgPrivacy.check(privacyIds.getValue(ReviewSettings.privacy(ctx)))
        updateTimeText()

        binding.btnTime.setOnClickListener {
            TimePickerDialog(activity, { _, h, m ->
                hour = h
                minute = m
                updateTimeText()
            }, hour, minute, true).show()
        }
        binding.btnPreview.setOnClickListener { previewNow() }
        binding.btnNotifSettings.setOnClickListener { openNotificationSettings() }

        activity.lifecycleScope.launch {
            val n = withContext(Dispatchers.IO) { repository.reviewCount() }
            val countText = if (n == 0) {
                "回顾列表还是空的：长按纪事进入多选，点底部「回顾」加入"
            } else {
                "回顾列表共 $n 条（列表里带书签标记的），轮流推送"
            }
            binding.tvCount.text = if (ReviewNotifier.hiddenOnLockScreen(ctx)) {
                "$countText\n⚠ 系统已设置本应用的回顾通知「锁屏不显示」，请点下方「通知设置」打开"
            } else countText
        }

        AlertDialog.Builder(activity)
            .setTitle("锁屏回顾")
            .setView(binding.root)
            .setPositiveButton("保存") { _, _ -> save() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun selectedInterval() =
        intervalIds.entries.firstOrNull { it.value == binding.rgInterval.checkedRadioButtonId }?.key ?: 2

    private fun selectedPrivacy() =
        privacyIds.entries.firstOrNull { it.value == binding.rgPrivacy.checkedRadioButtonId }?.key
            ?: ReviewSettings.Privacy.TITLE

    private fun updateTimeText() {
        binding.btnTime.text = String.format("%02d:%02d", hour, minute)
    }

    private fun save() {
        val enabled = binding.switchEnabled.isChecked
        val oldInterval = ReviewSettings.intervalDays(ctx)
        val oldHour = ReviewSettings.hour(ctx)
        val oldMinute = ReviewSettings.minute(ctx)
        val wasEnabled = ReviewSettings.isEnabled(ctx)

        ReviewSettings.save(ctx, enabled, selectedInterval(), hour, minute, selectedPrivacy())

        if (!enabled) {
            ReviewScheduler.cancel(ctx)
            ReviewNotifier.cancel(ctx)
            Toast.makeText(activity, "已关闭锁屏回顾", Toast.LENGTH_SHORT).show()
            return
        }
        // 刚打开、或改了时间点 / 间隔：从下一个设定时刻重新起算，
        // 否则沿用上次推送时间（比如只改了隐私档位，不该打乱节奏）
        if (!wasEnabled || oldInterval != selectedInterval() || oldHour != hour || oldMinute != minute) {
            ReviewSettings.setLastFiredAt(ctx, 0L)
        }
        ReviewNotifier.ensureChannel(ctx)
        requestNotificationPermission { granted ->
            ReviewScheduler.reschedule(ctx)
            val msg = if (granted) {
                "已开启，下次推送：" + describeNext()
            } else {
                "已开启，但通知权限未授予，锁屏上不会出现"
            }
            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun describeNext(): String {
        val t = ReviewScheduler.nextTriggerAt(ctx, System.currentTimeMillis())
        return java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA).format(java.util.Date(t))
    }

    /** 立刻按当前选中的显示档位推一条，方便锁屏看效果 */
    private fun previewNow() {
        ReviewSettings.setPrivacy(ctx, selectedPrivacy())
        requestNotificationPermission { granted ->
            if (!granted) {
                Toast.makeText(activity, "需要通知权限才能推送", Toast.LENGTH_SHORT).show()
            } else {
                // 延迟推送：亮着屏推送的通知会被系统记为「已看过」，
                // 而很多系统锁屏只显示没看过的新通知——那样永远测不出锁屏效果。
                // 不绑在界面生命周期上：锁屏后 Activity 进入后台，协程仍要跑完。
                Toast.makeText(activity, "10 秒后推送，请现在锁屏，稍后亮屏查看", Toast.LENGTH_LONG).show()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    delay(PREVIEW_DELAY_MS)
                    val result = ReviewNotifier.showNext(ctx)
                    if (result != ReviewNotifier.Result.POSTED) withContext(Dispatchers.Main) {
                        showPreviewFailure(result)
                    }
                }
            }
        }
    }

    /** 推送成功时手机多半已锁屏，不提示；只有失败才提示（用户解锁回来能看到） */
    private fun showPreviewFailure(result: ReviewNotifier.Result) {
        val msg = when (result) {
            ReviewNotifier.Result.POSTED -> return
            ReviewNotifier.Result.EMPTY -> "回顾列表为空：长按纪事进入多选，点底部「回顾」加入"
            ReviewNotifier.Result.NOTIFICATIONS_OFF -> "通知被关闭了，请到「通知设置」里打开"
        }
        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
    }

    private fun openNotificationSettings() {
        ReviewNotifier.ensureChannel(ctx)
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, ReviewNotifier.CHANNEL_ID)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.fromParts("package", ctx.packageName, null))
        }
        runCatching { activity.startActivity(intent) }
            .onFailure { Toast.makeText(activity, "无法打开系统设置", Toast.LENGTH_SHORT).show() }
    }
}
