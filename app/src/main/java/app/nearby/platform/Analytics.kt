package app.nearby.platform

import android.content.Context
import android.os.Bundle
import app.nearby.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Product analytics. Only the whitelisted events from the spec are sent, and parameters are restricted to
 * ids/categories/counts — never message contents or coordinates.
 */
@Singleton
class Analytics @Inject constructor(@ApplicationContext private val context: Context) {
    private val firebase: FirebaseAnalytics? by lazy {
        if (BuildConfig.HAS_FIREBASE && FirebaseApp.getApps(context).isNotEmpty()) FirebaseAnalytics.getInstance(context) else null
    }

    private val allowedEvents = setOf("app_opened", "onboarding_completed", "registration_completed", "location_permission_granted",
        "interest_selected", "event_viewed", "event_created", "event_saved", "event_joined", "event_shared", "activity_created", "activity_joined",
        "community_created", "community_joined", "message_sent", "subscription_started", "subscription_cancelled", "referral_shared", "search_performed")
    private val allowedParams = setOf("item_id", "category", "source", "status", "method", "count", "plan", "type", "radius_km")

    fun track(event: String, params: Map<String, Any?> = emptyMap()) {
        if (event !in allowedEvents) return
        val bundle = Bundle().apply {
            params.filterKeys { it in allowedParams }.forEach { (k, v) ->
                when (v) { is Int -> putInt(k, v); is Long -> putLong(k, v); is Double -> putDouble(k, v); null -> Unit; else -> putString(k, v.toString().take(100)) }
            }
        }
        firebase?.logEvent(event, bundle)
    }

    fun setUser(id: String?) {
        firebase?.setUserId(id)
        if (BuildConfig.HAS_FIREBASE && FirebaseApp.getApps(context).isNotEmpty()) FirebaseCrashlytics.getInstance().setUserId(id ?: "")
    }

    fun recordError(t: Throwable) {
        if (BuildConfig.HAS_FIREBASE && FirebaseApp.getApps(context).isNotEmpty()) FirebaseCrashlytics.getInstance().recordException(t)
    }
}
