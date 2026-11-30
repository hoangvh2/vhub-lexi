package com.vh.lexi.remind

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.vh.lexi.LexiApp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The reminder alarm ([Reminders.schedule]): shows the slot's word and sets the next alarm, with the app closed too. */
class RemindAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Reminders.ACTION_ALARM) return
        val app = ctx.applicationContext as LexiApp
        val target = intent.getLongExtra(Reminders.EXTRA_TARGET, 0)
        val done = goAsync()
        app.scope.launch {
            try {
                // Well under the system's limit for a background broadcast; the data is read from the phone (Room).
                withTimeoutOrNull(30_000) { Reminders.onAlarm(app, target) }
            } finally {
                done.finish()
            }
        }
    }
}

/**
 * Alarms are lost on a reboot and a force stop, and a clock or time zone change moves the slots: these broadcasts start
 * the app (LexiApp runs [Reminders.start]) and the alarm is set again. Also when "Báo thức và lời nhắc" is allowed,
 * so the next alarm becomes exact. Only system broadcasts are acted on.
 */
class RemindSystemReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val app = ctx.applicationContext as LexiApp
        Reminders.settings.value = Reminders.loadSettings(app)
        Reminders.schedule(app, checkNow = true)
    }

    companion object {
        val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED", // AlarmManager constant, Android 12+
        )
    }
}
