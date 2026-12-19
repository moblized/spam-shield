package app.spamshield.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.spamshield.MainActivity
import app.spamshield.R
import app.spamshield.SpamShieldApp
import app.spamshield.core.Action
import app.spamshield.core.PhoneNumbers
import app.spamshield.core.RingWarning
import app.spamshield.core.Rule
import app.spamshield.core.Verdict
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object Notifier {
    const val CHANNEL_ID = "blocked_calls"
    const val WARNING_CHANNEL_ID = "ringing_warnings"
    const val EXTRA_NUMBER = "number"
    const val EXTRA_NOTIFICATION_ID = "notification_id"

    /** A silenced call usually goes to voicemail within about 30 seconds, so the warning clears itself after that. */
    private const val WARNING_TIMEOUT_MS = 60_000L

    fun createChannel(context: Context) {
        val blocked = NotificationChannel(CHANNEL_ID, "Blocked calls", NotificationManager.IMPORTANCE_LOW).apply {
            description = "A quiet note each time Spam Shield hangs up on a call"
        }
        // High importance so it pops up over the call screen, but with no sound or buzz:
        // the call was silenced on purpose.
        val warnings = NotificationChannel(
            WARNING_CHANNEL_ID,
            "Spam warnings while ringing",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Pops up who's calling and why while a silenced call rings"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannels(listOf(blocked, warnings))
    }

    @SuppressLint("MissingPermission")
    fun blocked(context: Context, number: String?, verdict: Verdict) {
        if (!canNotify(context)) return

        val id = (number ?: "hidden").hashCode()
        val title = if (number == null) "Blocked a private number" else "Blocked ${PhoneNumbers.display(number)}"
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(title)
            .setContentText(verdict.reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(verdict.reason))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)

        if (number != null) builder.addAction(0, "Not spam", notSpamIntent(context, number, id))
        NotificationManagerCompat.from(context).notify(id, builder.build())
    }

    /** Shows the pop-up warning while a silenced call is ringing. Does nothing for other calls. */
    @SuppressLint("MissingPermission")
    fun ringing(context: Context, number: String?, verdict: Verdict, sample: Boolean = false) {
        if (!canNotify(context)) return
        val warning = RingWarning.of(number, verdict) ?: return

        val id = "ringing:${number ?: "hidden"}".hashCode()
        val text = if (sample) "This is how a warning looks while a silenced call rings." else warning.text
        val builder = NotificationCompat.Builder(context, WARNING_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(if (sample) "Sample · ${warning.title}" else warning.title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(context))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(WARNING_TIMEOUT_MS)

        if (number != null && !sample) {
            builder.addAction(0, "Block", blockIntent(context, number, id))
            builder.addAction(0, "Not spam", notSpamIntent(context, number, id))
        }
        NotificationManagerCompat.from(context).notify(id, builder.build())
    }

    /** The sample behind "Show a sample warning" in Settings. 555-0100 is a fictional number. */
    fun sampleWarning(context: Context) = ringing(
        context,
        number = "2125550100",
        verdict = Verdict(Action.SILENCE, Rule.NEIGHBOR, "Looks like your number (212-555-…)"),
        sample = true,
    )

    private fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notSpamIntent(context: Context, number: String, id: Int) =
        numberIntent(context, NotSpamReceiver::class.java, number, id)

    private fun blockIntent(context: Context, number: String, id: Int) =
        numberIntent(context, BlockReceiver::class.java, number, id)

    private fun numberIntent(context: Context, receiver: Class<*>, number: String, id: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            id,
            Intent(context, receiver)
                .putExtra(EXTRA_NUMBER, number)
                .putExtra(EXTRA_NOTIFICATION_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}

/** "Not spam" on a notification: adds the number to the allow list. */
class NotSpamReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) =
        handleNumberAction(context, intent, { "$it will always ring" }) { app, number -> app.repository.allowNumber(number) }
}

/** "Block" on a ringing warning: adds the number to the block list, so its next call is hung up. */
class BlockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) =
        handleNumberAction(context, intent, { "Calls from $it will be blocked from now on" }) { app, number ->
            app.repository.blockNumber(number)
        }
}

private fun BroadcastReceiver.handleNumberAction(
    context: Context,
    intent: Intent,
    confirmation: (displayNumber: String) -> String,
    action: suspend (SpamShieldApp, String) -> Unit,
) {
    val number = intent.getStringExtra(Notifier.EXTRA_NUMBER) ?: return
    val id = intent.getIntExtra(Notifier.EXTRA_NOTIFICATION_ID, 0)
    val app = SpamShieldApp.get(context)
    val pending = goAsync()
    app.scope.launch {
        try {
            action(app, number)
            NotificationManagerCompat.from(context).cancel(id)
            withContext(Dispatchers.Main) {
                Toast.makeText(context, confirmation(PhoneNumbers.display(number)), Toast.LENGTH_SHORT).show()
            }
        } finally {
            pending.finish()
        }
    }
}
