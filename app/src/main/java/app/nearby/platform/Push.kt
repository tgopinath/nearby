package app.nearby.platform

import com.baniantree.lang.tr
import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.*
import app.nearby.BuildConfig
import app.nearby.MainActivity
import app.nearby.R
import app.nearby.core.data.local.CacheDao
import app.nearby.core.data.repository.AuthRepository
import app.nearby.core.data.repository.MessagingRepository
import app.nearby.core.data.repository.SocialRepository
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** FCM entry point. Server-side `push` function already applied the user's toggles and daily cap. */
@AndroidEntryPoint
class NearbyMessagingService : FirebaseMessagingService() {
    @Inject lateinit var social: SocialRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) { scope.launch { social.registerDevice(token) } }

    override fun onMessageReceived(message: RemoteMessage) {
        val type = message.data["type"].orEmpty()
        val itemId = message.data["item_id"].orEmpty()
        val itemType = message.data["item_type"].orEmpty()
        val link = when (itemType) { "event" -> "nearby://e/$itemId"; "activity" -> "nearby://a/$itemId"; "community" -> "nearby://c/$itemId"
            "conversation" -> "nearby://chat/$itemId"; "user" -> "nearby://u/$itemId"; else -> "nearby://notifications/all" }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link), this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(this, link.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, if (type == "message") "messages" else "activity")
            .setSmallIcon(R.drawable.ic_notification).setColor(0xFF8B5CF6.toInt())
            .setContentTitle(tr(message.notification?.title ?: "Nearby")).setContentText(tr(message.notification?.body.orEmpty()))
            .setAutoCancel(true).setContentIntent(pi).setGroup(type).build()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED || android.os.Build.VERSION.SDK_INT < 33)
            NotificationManagerCompat.from(this).notify(link.hashCode(), n)
    }
}

/**
 * Periodic background sync: uploads the FCM token, retries unsent messages, prunes stale cache.
 * Runs only on an unmetered-or-any connection with battery not low.
 */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val auth: AuthRepository,
    private val social: SocialRepository,
    private val messaging: MessagingRepository,
    private val cache: CacheDao,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (auth.userId == null) auth.restore()
        if (auth.userId == null) return Result.success()
        if (BuildConfig.HAS_FIREBASE && FirebaseApp.getApps(applicationContext).isNotEmpty()) {
            runCatching { FirebaseMessaging.getInstance().token.await() }.getOrNull()?.let { social.registerDevice(it) }
        }
        val sent = runCatching { messaging.retryAllPending() }.getOrDefault(false)
        cache.prune(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(14))
        return if (sent) Result.success() else Result.retry()
    }

    companion object {
        private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("nearby-sync", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS).setConstraints(constraints).build())
        }
        fun runNow(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("nearby-sync-now", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
        }
    }
}
