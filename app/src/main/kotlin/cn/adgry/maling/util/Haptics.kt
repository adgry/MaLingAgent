package cn.adgry.maling.util

import android.content.Context
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * 轻量语义化触觉反馈工具（零额外权限，仅使用 View.performHapticFeedback）。
 * 用户可在「设置 -> 对话与运行 -> 触觉反馈」随时开关。
 */
object Haptics {

    private const val PREFS_NAME = "ui_prefs"
    private const val KEY_ENABLED = "haptics_enabled"

    @Volatile
    private var cachedEnabled: Boolean? = null

    fun isEnabled(context: Context): Boolean {
        cachedEnabled?.let { return it }
        val enabled = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true)
        }.getOrDefault(true)
        cachedEnabled = enabled
        return enabled
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        cachedEnabled = enabled
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        }
    }

    /** 轻触确认（发送、复制、切换开关等轻量操作） */
    fun tick(view: View) {
        perform(view, HapticFeedbackConstants.CLOCK_TICK)
    }

    /** 积极完成（审批通过、任务完成、保存成功） */
    fun confirm(view: View) {
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.KEYBOARD_TAP
        }
        perform(view, code)
    }

    /** 拒绝 / 失败 / 警告反馈 */
    fun reject(view: View) {
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        perform(view, code)
    }

    /** 长按呼出菜单反馈 */
    fun longPress(view: View) {
        perform(view, HapticFeedbackConstants.LONG_PRESS)
    }

    private fun perform(view: View, constant: Int) {
        val ctx = view.context ?: return
        if (!isEnabled(ctx)) return
        runCatching { view.performHapticFeedback(constant) }
    }
}
