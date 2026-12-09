package app.nearby.core.data.supabase

import app.nearby.core.data.remote.LiveEvent
import app.nearby.core.model.AppNotification
import app.nearby.core.model.Message
import app.nearby.core.model.NearbyJson
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal Supabase Realtime (Phoenix channels) client for postgres_changes. RLS applies to every change event,
 * so users only receive rows they are allowed to read. Reconnects with exponential backoff.
 */
class RealtimeClient(private val config: SupabaseConfig, private val http: OkHttpClient) {
    private val ref = AtomicInteger(0)

    fun subscribe(userId: String, conversationId: String?, token: () -> String?): Flow<LiveEvent> = callbackFlow {
        val url = config.url.replaceFirst("http", "ws").trimEnd('/') + "/realtime/v1/websocket?apikey=${config.anonKey}&vsn=1.0.0"
        val topic = "realtime:nearby-$userId-${conversationId ?: "inbox"}"
        val changes = buildJsonArray {
            add(buildJsonObject { put("event", "INSERT"); put("schema", "public"); put("table", "notifications"); put("filter", "user_id=eq.$userId") })
            if (conversationId != null) add(buildJsonObject { put("event", "INSERT"); put("schema", "public"); put("table", "messages"); put("filter", "conversation_id=eq.$conversationId") })
        }
        fun msg(topic: String, event: String, payload: JsonObject) = buildJsonObject {
            put("topic", topic); put("event", event); put("payload", payload); put("ref", ref.incrementAndGet().toString())
        }.toString()

        val socket = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(msg(topic, "phx_join", buildJsonObject {
                    put("config", buildJsonObject { put("postgres_changes", changes) })
                    token()?.let { put("access_token", it) }
                }))
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val o = runCatching { NearbyJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                if (o["event"]?.jsonPrimitive?.content != "postgres_changes") return
                val data = o["payload"]?.jsonObject?.get("data")?.jsonObject ?: return
                val record = data["record"] ?: return
                when (data["table"]?.jsonPrimitive?.content) {
                    "messages" -> runCatching { NearbyJson.decodeFromJsonElement(Message.serializer(), record) }.getOrNull()?.let { trySend(LiveEvent.NewMessage(it)) }
                    "notifications" -> runCatching { NearbyJson.decodeFromJsonElement(AppNotification.serializer(), record) }.getOrNull()?.let { trySend(LiveEvent.NewNotification(it)) }
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { close(t) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { close() }
        })
        val heartbeat = launch {
            while (isActive) {
                delay(25_000)
                socket.send(msg("phoenix", "heartbeat", JsonObject(emptyMap())))
                token()?.let { socket.send(msg(topic, "access_token", buildJsonObject { put("access_token", it) })) }
            }
        }
        awaitClose { heartbeat.cancel(); socket.close(1000, null) }
    }.retryWhen { _, attempt -> delay((1_000L shl attempt.toInt().coerceAtMost(5)).coerceAtMost(30_000)); true }
}
