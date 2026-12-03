package com.example.pauseplay.ecobee.ws

import android.os.SystemClock
import android.util.Log
import com.example.pauseplay.ecobee.model.BridgeConnectionStatus
import com.example.pauseplay.ecobee.model.BridgeProtocol
import com.example.pauseplay.ecobee.model.IncomingBridgeMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Outbound Cloudflare Worker WebSocket client implementing:
 * - Bearer auth header
 * - JSON hello / welcome / command / ack protocol
 * - 25s application-level plain-text "ping" keepalive (Cloudflare WebSocket Hibernation auto-pong)
 * - Pong/activity freshness watchdog to catch silently dead Wi-Fi sockets
 * - Exponential backoff reconnect (2s -> 30s)
 * - Command ID deduplication for replayed commands
 */
class CloudflareBridgeClient(
    private val scope: CoroutineScope,
    private val onStatusChange: (BridgeConnectionStatus, String) -> Unit,
    private val onWorkerInfo: (unit: String?, state: String?) -> Unit,
    private val onCommand: suspend (IncomingBridgeMessage.Command) -> Pair<Boolean, String>,
) {
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // WebSocket stays open indefinitely
        .writeTimeout(10, TimeUnit.SECONDS)
        .pingInterval(0, TimeUnit.MILLISECONDS) // Explicit text "ping" used instead of RFC 6455 ping frames
        .build()

    @Volatile
    private var activeSocket: WebSocket? = null

    @Volatile
    private var desiredConnected: Boolean = false

    @Volatile
    private var currentBaseUrl: String = ""

    @Volatile
    private var currentBridgeId: String = ""

    @Volatile
    private var currentToken: String = ""

    private val reconnectAttempt = AtomicInteger(0)
    private val lastActivityElapsedMs = AtomicLong(0L)
    private val socketGeneration = AtomicInteger(0)

    private var keepaliveJob: Job? = null
    private var reconnectJob: Job? = null

    private val completedCommandIds = LinkedHashMap<String, String>()

    fun connect(
        workerBaseUrl: String,
        bridgeId: String,
        token: String,
        resetBackoff: Boolean = true,
    ) {
        currentBaseUrl = workerBaseUrl
        currentBridgeId = bridgeId
        currentToken = token
        desiredConnected = true
        if (resetBackoff) {
            reconnectAttempt.set(0)
        }
        reconnectJob?.cancel()
        openSocketNow()
    }

    fun disconnect(
        status: BridgeConnectionStatus = BridgeConnectionStatus.STOPPED,
        detail: String = "Bridge disconnected",
    ) {
        desiredConnected = false
        reconnectJob?.cancel()
        keepaliveJob?.cancel()
        socketGeneration.incrementAndGet()
        activeSocket?.close(1000, "Client stopping")
        activeSocket = null
        onStatusChange(status, detail)
    }

    fun shutdown() {
        disconnect()
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }

    suspend fun checkHealth(workerBaseUrl: String, token: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = BridgeProtocol.buildHealthUrl(workerBaseUrl)
                val request = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()

                val healthClient = httpClient.newBuilder()
                    .readTimeout(10, TimeUnit.SECONDS)
                    .build()

                healthClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty().trim()
                    if (!response.isSuccessful) {
                        error("HTTP ${response.code}: ${body.take(120)}")
                    }
                    "HTTP ${response.code} OK${if (body.isNotEmpty()) " — ${body.take(120)}" else ""}"
                }
            }
        }

    private fun openSocketNow() {
        if (!desiredConnected) return

        keepaliveJob?.cancel()
        activeSocket?.cancel()
        activeSocket = null

        val generation = socketGeneration.incrementAndGet()
        val wsUrl = BridgeProtocol.buildWebSocketUrl(currentBaseUrl, currentBridgeId)
        Log.d(TAG, "Opening WebSocket (gen=$generation): $wsUrl")
        onStatusChange(BridgeConnectionStatus.CONNECTING, "Connecting to Cloudflare Worker…")

        val request = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $currentToken")
            .build()

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (generation != socketGeneration.get()) {
                    webSocket.close(1000, "Superseded")
                    return
                }
                Log.d(TAG, "WebSocket opened (gen=$generation)")
                reconnectAttempt.set(0)
                lastActivityElapsedMs.set(SystemClock.elapsedRealtime())
                onStatusChange(BridgeConnectionStatus.CONNECTED, "Connected to Worker")

                webSocket.send(BridgeProtocol.buildHelloJson(currentBridgeId))
                startKeepaliveLoop(webSocket, generation)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (generation != socketGeneration.get()) return
                lastActivityElapsedMs.set(SystemClock.elapsedRealtime())

                when (val msg = BridgeProtocol.parseIncoming(text)) {
                    IncomingBridgeMessage.Pong -> Unit
                    is IncomingBridgeMessage.Welcome -> {
                        Log.d(TAG, "Worker welcome: unit=${msg.unit}, state=${msg.state}")
                        onWorkerInfo(msg.unit, msg.state)
                        onStatusChange(
                            BridgeConnectionStatus.CONNECTED,
                            "Connected (${msg.unit ?: "ecobee"} • ${msg.state ?: "idle"})",
                        )
                    }
                    is IncomingBridgeMessage.HelloAck -> {
                        onWorkerInfo(null, msg.state)
                    }
                    is IncomingBridgeMessage.Command -> {
                        handleCommandAsync(webSocket, msg)
                    }
                    is IncomingBridgeMessage.Unknown -> {
                        Log.d(TAG, "Ignoring unknown WS frame: ${msg.rawText.take(100)}")
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (generation != socketGeneration.get()) return
                Log.w(TAG, "WebSocket closed (gen=$generation, code=$code, reason=$reason)")
                keepaliveJob?.cancel()
                activeSocket = null
                scheduleReconnect("Connection closed ($code)")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (generation != socketGeneration.get()) return
                keepaliveJob?.cancel()
                activeSocket = null

                val httpCode = response?.code
                Log.w(TAG, "WebSocket failure (gen=$generation, http=$httpCode): ${t.message}")

                if (httpCode == 401 || httpCode == 403) {
                    desiredConnected = false
                    onStatusChange(
                        BridgeConnectionStatus.AUTH_ERROR,
                        "Auth rejected (HTTP $httpCode) — verify Bearer token",
                    )
                    return
                }

                val detail = httpCode?.let { "HTTP $it" } ?: (t.message ?: "network error")
                scheduleReconnect(detail)
            }
        }

        activeSocket = httpClient.newWebSocket(request, listener)
    }

    private fun startKeepaliveLoop(webSocket: WebSocket, generation: Int) {
        keepaliveJob?.cancel()
        keepaliveJob = scope.launch(Dispatchers.IO) {
            while (isActive && desiredConnected && generation == socketGeneration.get()) {
                delay(BridgeProtocol.PING_INTERVAL_MS)
                if (!desiredConnected || generation != socketGeneration.get()) break

                val staleMs = SystemClock.elapsedRealtime() - lastActivityElapsedMs.get()
                if (staleMs > BridgeProtocol.PONG_TIMEOUT_MS) {
                    Log.w(TAG, "No pong/activity for ${staleMs}ms; forcing WebSocket reconnect")
                    webSocket.cancel()
                    break
                }

                val sent = webSocket.send(BridgeProtocol.PING_TEXT)
                if (!sent) {
                    Log.w(TAG, "Failed to enqueue text ping; reconnecting")
                    webSocket.cancel()
                    break
                }
            }
        }
    }

    private fun handleCommandAsync(
        webSocket: WebSocket,
        command: IncomingBridgeMessage.Command,
    ) {
        scope.launch(Dispatchers.IO) {
            val cachedDetail = synchronized(completedCommandIds) {
                completedCommandIds[command.id]
            }
            if (cachedDetail != null) {
                Log.d(TAG, "Command ${command.id} already executed; re-sending ACK")
                webSocket.send(
                    BridgeProtocol.buildAckJson(
                        commandId = command.id,
                        ok = true,
                        detail = "$cachedDetail:dedup",
                    ),
                )
                return@launch
            }

            val (ok, detail) = try {
                onCommand(command)
            } catch (e: Exception) {
                Log.e(TAG, "Unhandled error executing command ${command.id}", e)
                false to (e.message ?: "unexpected error")
            }

            if (ok) {
                synchronized(completedCommandIds) {
                    completedCommandIds[command.id] = detail
                    while (completedCommandIds.size > MAX_DEDUP_IDS) {
                        val oldestKey = completedCommandIds.keys.first()
                        completedCommandIds.remove(oldestKey)
                    }
                }
            }

            val ackJson = BridgeProtocol.buildAckJson(
                commandId = command.id,
                ok = ok,
                detail = detail,
            )
            val targetSocket = activeSocket ?: webSocket
            val ackSent = targetSocket.send(ackJson)
            Log.d(TAG, "Sent ACK for ${command.id} (ok=$ok, sent=$ackSent): $detail")
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (!desiredConnected) return
        val attempt = reconnectAttempt.getAndIncrement()
        val delayMs = BridgeProtocol.backoffDelayMs(attempt)
        val delaySec = delayMs / 1000L
        onStatusChange(
            BridgeConnectionStatus.RECONNECTING,
            "Reconnecting in ${delaySec}s ($reason)",
        )

        reconnectJob?.cancel()
        reconnectJob = scope.launch(Dispatchers.IO) {
            delay(delayMs)
            if (desiredConnected) {
                openSocketNow()
            }
        }
    }

    companion object {
        private const val TAG = "CloudflareBridge"
        private const val MAX_DEDUP_IDS = 32
    }
}
