package com.geminilive.translator.engine

import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.DisplayMode
import com.geminilive.translator.model.PageContext
import com.geminilive.translator.model.SessionStatusKind
import com.geminilive.translator.model.TestConnectionResult
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Dual-session OkHttp WebSocket state machine for Gemini 3.5 Live Translate.
 *
 * Implements complete browser v1.3.0 session resilience:
 * - Primary (`activeSession`) + pre-warming standby (`standbySession`) + tail-draining (`drainingSession`)
 * - 30s handshake timeout waiting for `setupComplete`
 * - Exponential backoff reconnect (600ms..8s ±20% jitter, max 8 attempts, halts on terminal errors)
 * - Watchdogs for server silence, speech without transcription, and stalled translation
 * - 9-minute preventive seamless rotation and server `goAway` early handover
 * - Urgent 1.5s standby retry when runtime mode/glossary/context changes mismatch active session
 * - Up to 30 chunks (3s) buffered audio during handshake/reconnect + 1MB WebSocket backpressure guard
 * - Standalone one-shot [testConnection] verifying `setupComplete` round-trip latency
 */
class GeminiLiveClient(
    private val glossaryEngine: GlossaryEngine,
    private val listener: Listener,
    private val hasPendingTranscript: () -> Boolean = { false },
    httpClient: OkHttpClient? = null
) {
    interface Listener {
        fun onStatusChanged(
            kind: SessionStatusKind,
            message: String,
            activeSessionNumber: Int = 0,
            reconnectAttempt: Int = 0,
            errorMessage: String? = null
        )

        fun onOriginalDelta(text: String)
        fun onTranslationDelta(text: String)
        fun onTurnComplete(isDrainingSession: Boolean)
        fun onInterrupted()
        fun onRotationFlushRequested(reason: String)
        fun onTerminalFailure(errorMessage: String)
    }

    private enum class SessionState {
        CONNECTING,
        READY,
        CLOSED
    }

    private class LiveSession(
        val id: Int,
        val reason: String,
        val createdAt: Long,
        val isStandbyRole: Boolean
    ) {
        var ws: WebSocket? = null
        var state: SessionState = SessionState.CONNECTING
        var openedAt: Long = 0L
        var readyAt: Long = 0L
        var lastServerMsgAt: Long = 0L
        var lastTranscriptionAt: Long = 0L
        var lastOrigAt: Long = 0L
        var firstOrigSinceOutAt: Long = 0L
        var lastOutAt: Long = 0L
        var connectTimer: ScheduledFuture<*>? = null
        var rotationTimer: ScheduledFuture<*>? = null
        var drainTimer: ScheduledFuture<*>? = null
        var intentionallyClosed: Boolean = false
        var urgent: Boolean = false
        var goAwayAt: Long = 0L
        var goAwayDeadlineAt: Long = 0L
        var hasEmittedTranscript: Boolean = false
        var rotationPriorityUrgent: Boolean = false
        var setupSignature: String = ""
    }

    private val ownsHttpClient: Boolean = httpClient == null
    private val okHttpClient: OkHttpClient = httpClient ?: createDefaultHttpClient()
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "GeminiLiveClientTimer").apply { isDaemon = true }
    }

    private val lock = Any()
    private var isDestroyed: Boolean = false
    private var isRunning: Boolean = false
    private var isNetworkOffline: Boolean = false
    private var isAudioPaused: Boolean = false

    private var currentConfig: AppConfig = AppConfig()
    private var currentPageCtx: PageContext = PageContext.EMPTY

    private var sessionSeq: Int = 0
    private var activeSession: LiveSession? = null
    private var standbySession: LiveSession? = null
    private var drainingSession: LiveSession? = null

    private var reconnectTimer: ScheduledFuture<*>? = null
    private var watchdogTimer: ScheduledFuture<*>? = null

    private var reconnectAttempts: Int = 0
    private var consecutiveFailures: Int = 0
    private var rapidFlapFailures: Int = 0
    private var lastErrorSummary: String = ""
    private var lastSpeechAtMs: Long = 0L
    private var lastAudioSentAtMs: Long = 0L

    private val audioSendQueue = ArrayDeque<String>(AUDIO_MAX_QUEUE_CHUNKS + 4)

    val isActive: Boolean
        get() = synchronized(lock) { isRunning }

    val activeSessionId: Int
        get() = synchronized(lock) { activeSession?.id ?: 0 }

    fun start(config: AppConfig, pageCtx: PageContext = config.toPageContext()) {
        val statusAction: (() -> Unit)?
        synchronized(lock) {
            if (isDestroyed) return
            currentConfig = config
            currentPageCtx = pageCtx
            if (isRunning) {
                updateConfigLocked(config, pageCtx)
                return
            }
            isRunning = true
            isAudioPaused = false
            reconnectAttempts = 0
            consecutiveFailures = 0
            rapidFlapFailures = 0
            lastErrorSummary = ""
            audioSendQueue.clear()
            startWatchdogLocked()

            if (isNetworkOffline) {
                statusAction = {
                    listener.onStatusChanged(
                        kind = SessionStatusKind.RECONNECTING,
                        message = "网络已断开，等待恢复…",
                        activeSessionNumber = 0,
                        reconnectAttempt = 0
                    )
                }
            } else {
                val session = createSessionLocked("start", isStandby = false)
                statusAction = connectSessionLocked(session)
            }
        }
        statusAction?.invoke()
    }

    fun stop(manual: Boolean = true) {
        val callbacks = ArrayList<() -> Unit>()
        synchronized(lock) {
            isRunning = false
            cancelTimer(reconnectTimer)
            reconnectTimer = null
            cancelTimer(watchdogTimer)
            watchdogTimer = null

            closeDrainingSessionLocked("client-stop")
            standbySession?.let {
                closeSessionLocked(it, "client-stop")
                standbySession = null
            }
            activeSession?.let {
                closeSessionLocked(it, "client-stop")
                activeSession = null
            }
            audioSendQueue.clear()
            if (manual) {
                callbacks.add {
                    listener.onStatusChanged(
                        kind = SessionStatusKind.IDLE,
                        message = "已停止",
                        activeSessionNumber = 0,
                        reconnectAttempt = 0
                    )
                }
            }
        }
        callbacks.forEach { it() }
    }

    fun reconnect(reason: String = "manual-restart") {
        val callbacks = ArrayList<() -> Unit>()
        synchronized(lock) {
            if (isDestroyed) return
            if (!isRunning) {
                isRunning = true
            }
            cancelTimer(reconnectTimer)
            reconnectTimer = null
            closeDrainingSessionLocked(reason)
            standbySession?.let {
                closeSessionLocked(it, reason)
                standbySession = null
            }
            activeSession?.let {
                closeSessionLocked(it, reason)
                activeSession = null
            }
            audioSendQueue.clear()
            reconnectAttempts = 0
            consecutiveFailures = 0
            rapidFlapFailures = 0
            lastErrorSummary = ""
            startWatchdogLocked()

            if (isNetworkOffline) {
                callbacks.add {
                    listener.onStatusChanged(
                        kind = SessionStatusKind.RECONNECTING,
                        message = "网络已断开，等待恢复…",
                        activeSessionNumber = 0,
                        reconnectAttempt = 0
                    )
                }
            } else {
                val session = createSessionLocked(reason, isStandby = false)
                connectSessionLocked(session)?.let { callbacks.add(it) }
            }
        }
        callbacks.forEach { it() }
    }

    /**
     * Updates runtime configuration and triggers seamless standby rotation when translation-affecting
     * settings (mode, glossary, preset packs, context, languages, model) change, without dropping audio.
     */
    fun updateConfig(newConfig: AppConfig, newPageCtx: PageContext = newConfig.toPageContext()) {
        val callbacks = ArrayList<() -> Unit>()
        synchronized(lock) {
            val prevHost = GeminiLiveProtocol.cleanInputString(currentConfig.apiHost)
            val prevKey = GeminiLiveProtocol.cleanInputString(currentConfig.apiKey)
            val nextHost = GeminiLiveProtocol.cleanInputString(newConfig.apiHost)
            val nextKey = GeminiLiveProtocol.cleanInputString(newConfig.apiKey)

            currentConfig = newConfig
            currentPageCtx = newPageCtx

            if (!isRunning || isDestroyed) return
            if (prevHost != nextHost || prevKey != nextKey) {
                // Endpoint credentials changed: full immediate reconnect
                cancelTimer(reconnectTimer)
                reconnectTimer = null
                closeDrainingSessionLocked("endpoint-updated")
                standbySession?.let {
                    closeSessionLocked(it, "endpoint-updated")
                    standbySession = null
                }
                activeSession?.let {
                    closeSessionLocked(it, "endpoint-updated")
                    activeSession = null
                }
                if (!isNetworkOffline) {
                    val session = createSessionLocked("endpoint-updated", isStandby = false)
                    connectSessionLocked(session)?.let { callbacks.add(it) }
                }
            } else {
                updateConfigLocked(newConfig, newPageCtx)?.let { callbacks.add(it) }
            }
        }
        callbacks.forEach { it() }
    }

    fun setAudioPaused(paused: Boolean) {
        synchronized(lock) {
            isAudioPaused = paused
            if (paused) {
                audioSendQueue.clear()
            }
        }
    }

    fun setNetworkOffline(offline: Boolean) {
        val callbacks = ArrayList<() -> Unit>()
        synchronized(lock) {
            if (isNetworkOffline == offline) return
            isNetworkOffline = offline
            if (!isRunning || isDestroyed) return
            if (offline) {
                cancelTimer(reconnectTimer)
                reconnectTimer = null
                callbacks.add {
                    listener.onStatusChanged(
                        kind = SessionStatusKind.RECONNECTING,
                        message = "网络已断开，等待恢复…",
                        activeSessionNumber = activeSession?.id ?: 0,
                        reconnectAttempt = reconnectAttempts
                    )
                }
            } else {
                val active = activeSession
                if (active == null || active.state == SessionState.CLOSED) {
                    reconnectAttempts = 0
                    val session = createSessionLocked("network-online", isStandby = false)
                    connectSessionLocked(session)?.let { callbacks.add(it) }
                }
            }
        }
        callbacks.forEach { it() }
    }

    /**
     * Sends a 100ms 16kHz signed 16-bit LE mono PCM audio chunk to the active WebSocket session.
     * Buffers up to 3s of chunks during handshake or transient reconnects so speech is never lost.
     */
    fun sendAudioChunk(pcm16LeBytes: ByteArray, isSpeechActive: Boolean = false) {
        if (pcm16LeBytes.isEmpty()) return
        var forceReconnectReason: String? = null

        synchronized(lock) {
            if (!isRunning || isDestroyed || isAudioPaused) return
            val nowMs = System.currentTimeMillis()
            if (isSpeechActive) {
                lastSpeechAtMs = nowMs
            }

            val payload = GeminiLiveProtocol.buildAudioChunkJson(pcm16LeBytes, currentConfig.audioFrameStyle)
            val s = activeSession
            val sock = s?.ws
            if (s != null && s.state == SessionState.READY && sock != null) {
                // Backpressure guard: drop current frame if OkHttp outbound buffer exceeds 1MB
                if (sock.queueSize() > MAX_WS_QUEUE_BYTES) {
                    return
                }
                val sent = try {
                    sock.send(payload)
                } catch (_: Throwable) {
                    false
                }
                if (sent) {
                    lastAudioSentAtMs = nowMs
                    return
                } else {
                    forceReconnectReason = "audio-send-error"
                }
            }

            if (audioSendQueue.size >= AUDIO_MAX_QUEUE_CHUNKS) {
                audioSendQueue.removeFirst()
            }
            audioSendQueue.addLast(payload)
        }

        if (forceReconnectReason != null) {
            forceReconnect(forceReconnectReason!!)
        }
    }

    fun shutdown() {
        stop(manual = false)
        synchronized(lock) {
            isDestroyed = true
        }
        scheduler.shutdownNow()
        if (ownsHttpClient) {
            runCatching { okHttpClient.dispatcher.executorService.shutdown() }
            runCatching { okHttpClient.connectionPool.evictAll() }
        }
    }

    /**
     * One-shot WebSocket handshake self-test verifying `setupComplete` and round-trip latency.
     */
    suspend fun testConnection(
        cfg: AppConfig,
        glossaryEngineOverride: GlossaryEngine = this.glossaryEngine,
        pageCtx: PageContext = cfg.toPageContext()
    ): TestConnectionResult {
        val rawHost = GeminiLiveProtocol.cleanInputString(cfg.apiHost)
        val cleanKey = GeminiLiveProtocol.cleanInputString(cfg.apiKey)
        val isOfficial = GeminiLiveProtocol.isOfficialApiHost(rawHost)

        if (!isOfficial && !GeminiLiveProtocol.isValidApiHost(rawHost)) {
            return TestConnectionResult(
                success = false,
                message = "请先填写完整的自定义代理节点域名。"
            )
        }
        if (isOfficial && cleanKey.isEmpty()) {
            return TestConnectionResult(
                success = false,
                message = "直连 Google 官方 API 需要先填写 API Key。"
            )
        }

        val wsUrl = try {
            GeminiLiveProtocol.buildWebSocketUrl(rawHost, cleanKey)
        } catch (t: Throwable) {
            return TestConnectionResult(
                success = false,
                message = "地址无效: ${GeminiLiveProtocol.sanitizeErrorMessage(t.message)}"
            )
        }

        val setupJson = try {
            GeminiLiveProtocol.buildSetupPayloadJson(cfg, glossaryEngineOverride, pageCtx)
        } catch (t: Throwable) {
            return TestConnectionResult(
                success = false,
                message = "构造 setup 帧失败: ${GeminiLiveProtocol.sanitizeErrorMessage(t.message)}"
            )
        }

        val normalizedModel = GeminiLiveProtocol.normalizeModelName(cfg.model).removePrefix("models/")
        val startNanos = System.nanoTime()

        return suspendCancellableCoroutine { cont ->
            val settled = AtomicBoolean(false)
            var testWs: WebSocket? = null
            var timeoutFuture: ScheduledFuture<*>? = null

            fun finish(result: TestConnectionResult) {
                if (!settled.compareAndSet(false, true)) return
                cancelTimer(timeoutFuture)
                timeoutFuture = null
                runCatching { testWs?.close(1000, "test-complete") }
                testWs = null
                if (cont.isActive) {
                    cont.resume(result)
                }
            }

            timeoutFuture = scheduler.schedule({
                finish(
                    TestConnectionResult(
                        success = false,
                        message = "35s 内未收到 setupComplete（网关握手超时/节点不可达）",
                        latencyMs = elapsedMs(startNanos)
                    )
                )
            }, TEST_CONNECTION_TIMEOUT_MS, TimeUnit.MILLISECONDS)

            val request = try {
                Request.Builder().url(wsUrl).build()
            } catch (t: Throwable) {
                finish(
                    TestConnectionResult(
                        success = false,
                        message = "地址无效: ${GeminiLiveProtocol.sanitizeErrorMessage(t.message)}"
                    )
                )
                return@suspendCancellableCoroutine
            }

            val wsListener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (settled.get()) {
                        runCatching { webSocket.close(1000, "cancelled") }
                        return
                    }
                    val ok = try {
                        webSocket.send(setupJson)
                    } catch (_: Throwable) {
                        false
                    }
                    if (!ok) {
                        finish(
                            TestConnectionResult(
                                success = false,
                                message = "发送 setup 帧失败",
                                latencyMs = elapsedMs(startNanos)
                            )
                        )
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleTestMessage(text, normalizedModel, startNanos, ::finish)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    handleTestMessage(bytes.utf8(), normalizedModel, startNanos, ::finish)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    runCatching { webSocket.close(code, reason) }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    val cleanReason = GeminiLiveProtocol.sanitizeErrorMessage(reason)
                    val suffix = if (cleanReason.isNotEmpty()) "，$cleanReason" else ""
                    finish(
                        TestConnectionResult(
                            success = false,
                            message = "连接被关闭 (code $code$suffix)",
                            latencyMs = elapsedMs(startNanos)
                        )
                    )
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val httpCode = response?.code
                    val detail = buildFailureDetail(httpCode, response?.message, t)
                    finish(
                        TestConnectionResult(
                            success = false,
                            message = "连接失败: $detail",
                            latencyMs = elapsedMs(startNanos),
                            details = detail
                        )
                    )
                }
            }

            testWs = okHttpClient.newWebSocket(request, wsListener)
            cont.invokeOnCancellation {
                settled.set(true)
                cancelTimer(timeoutFuture)
                runCatching { testWs?.cancel() }
            }
        }
    }

    private fun handleTestMessage(
        rawText: String,
        modelShort: String,
        startNanos: Long,
        finish: (TestConnectionResult) -> Unit
    ) {
        if (rawText.isBlank()) return
        val obj = parseJsonObjectOrNull(rawText) ?: return
        if (obj.has("setupComplete")) {
            val ms = elapsedMs(startNanos)
            finish(
                TestConnectionResult(
                    success = true,
                    message = "握手成功，setupComplete 往返 ${ms} ms（模型 $modelShort）",
                    latencyMs = ms,
                    details = "model=$modelShort"
                )
            )
            return
        }
        val errObj = obj.getAsJsonObjectOrNull("error")
        if (errObj != null) {
            val detail = GeminiLiveProtocol.sanitizeErrorMessage(
                extractServerErrorMessage(errObj)
            ).take(160)
            finish(
                TestConnectionResult(
                    success = false,
                    message = "服务端拒绝: $detail",
                    latencyMs = elapsedMs(startNanos),
                    details = detail
                )
            )
        }
    }

    private fun updateConfigLocked(newConfig: AppConfig, newPageCtx: PageContext): (() -> Unit)? {
        if (!isRunning || isDestroyed || isNetworkOffline) return null
        val desiredSig = GeminiLiveProtocol.computeSetupSignature(newConfig, glossaryEngine, newPageCtx)

        val active = activeSession
        if (active != null && active.state == SessionState.READY && active.setupSignature == desiredSig) {
            val sb = standbySession
            if (sb != null && sb.state != SessionState.CLOSED &&
                sb.reason != "rotation" && sb.reason != "go-away-rotation"
            ) {
                closeSessionLocked(sb, "reverted-to-active-setup")
                standbySession = null
            }
            return null
        }

        val sb = standbySession
        if (sb != null) {
            when {
                sb.state == SessionState.CLOSED -> standbySession = null
                sb.openedAt > 0L && sb.setupSignature != desiredSig -> {
                    closeSessionLocked(sb, "setup-superseded")
                    standbySession = null
                }
                sb.openedAt == 0L || sb.setupSignature == desiredSig -> {
                    return null
                }
            }
        }

        if (active != null && active.state == SessionState.READY) {
            val standby = createSessionLocked("context-rotation", isStandby = true)
            standby.urgent = true
            standbySession = standby
            return connectSessionLocked(standby)
        }

        if (active != null && active.state == SessionState.CONNECTING) {
            if (active.openedAt > 0L && active.setupSignature != desiredSig) {
                closeSessionLocked(active, "setup-updated-connecting")
                activeSession = null
                val next = createSessionLocked("context-update", isStandby = false)
                return connectSessionLocked(next)
            }
            return null
        }

        if (reconnectTimer == null) {
            val next = createSessionLocked("context-update", isStandby = false)
            return connectSessionLocked(next)
        }
        return null
    }

    private fun createSessionLocked(reason: String, isStandby: Boolean): LiveSession {
        return LiveSession(
            id = ++sessionSeq,
            reason = reason,
            createdAt = System.currentTimeMillis(),
            isStandbyRole = isStandby
        )
    }

    private fun clearSessionTimersLocked(session: LiveSession) {
        cancelTimer(session.connectTimer)
        session.connectTimer = null
        cancelTimer(session.rotationTimer)
        session.rotationTimer = null
        cancelTimer(session.drainTimer)
        session.drainTimer = null
    }

    private fun closeSessionLocked(session: LiveSession, reason: String) {
        session.intentionallyClosed = true
        clearSessionTimersLocked(session)
        val sock = session.ws
        session.ws = null
        session.state = SessionState.CLOSED
        if (sock != null) {
            runCatching { sock.close(1000, reason.take(60)) }
        }
    }

    private fun closeDrainingSessionLocked(reason: String) {
        val ds = drainingSession ?: return
        drainingSession = null
        closeSessionLocked(ds, reason)
    }

    private fun flushDrainingSessionLocked(reason: String, callbacks: MutableList<() -> Unit>) {
        if (drainingSession == null) return
        callbacks.add { listener.onRotationFlushRequested(reason) }
        closeDrainingSessionLocked(reason)
    }

    private fun hasPendingSetupMismatchLocked(session: LiveSession?): Boolean {
        if (session == null || session.state != SessionState.READY) return false
        val desiredSig = GeminiLiveProtocol.computeSetupSignature(currentConfig, glossaryEngine, currentPageCtx)
        return session.setupSignature != desiredSig
    }

    private fun connectSessionLocked(session: LiveSession): (() -> Unit)? {
        if (!isRunning || isDestroyed) return null
        val silent = session.isStandbyRole

        val rawHost = GeminiLiveProtocol.cleanInputString(currentConfig.apiHost)
        val cleanKey = GeminiLiveProtocol.cleanInputString(currentConfig.apiKey)
        val isOfficial = GeminiLiveProtocol.isOfficialApiHost(rawHost)

        if (!isOfficial && !GeminiLiveProtocol.isValidApiHost(rawHost)) {
            if (!silent) {
                val errMsg = "请在设置页填写完整的自定义代理节点地址"
                isRunning = false
                cancelTimer(watchdogTimer)
                watchdogTimer = null
                return {
                    listener.onStatusChanged(SessionStatusKind.ERROR, errMsg, 0, 0, errMsg)
                    listener.onTerminalFailure(errMsg)
                }
            }
            return null
        }

        val url = try {
            GeminiLiveProtocol.buildWebSocketUrl(rawHost, cleanKey)
        } catch (t: Throwable) {
            if (!silent) {
                val errMsg = "节点地址无效: ${GeminiLiveProtocol.sanitizeErrorMessage(t.message)}"
                isRunning = false
                cancelTimer(watchdogTimer)
                watchdogTimer = null
                return {
                    listener.onStatusChanged(SessionStatusKind.ERROR, errMsg, 0, 0, errMsg)
                    listener.onTerminalFailure(errMsg)
                }
            }
            return null
        }

        if (GeminiLiveProtocol.isOfficialApiHost(url) && cleanKey.isEmpty()) {
            if (!silent) {
                val errMsg = "官方 API 需要填写 Google API Key"
                isRunning = false
                cancelTimer(watchdogTimer)
                watchdogTimer = null
                return {
                    listener.onStatusChanged(SessionStatusKind.ERROR, errMsg, 0, 0, errMsg)
                    listener.onTerminalFailure(errMsg)
                }
            }
            return null
        }

        if (!silent) {
            activeSession?.let { old ->
                if (old !== session && old.state != SessionState.CLOSED) {
                    closeSessionLocked(old, "superseded")
                }
            }
            activeSession = session
        }

        val request = try {
            Request.Builder().url(url).build()
        } catch (t: Throwable) {
            closeSessionLocked(session, "construct-failed")
            if (silent || session === standbySession) {
                if (standbySession === session) standbySession = null
                scheduleStandbyRetryIfActiveReadyLocked("standby-construct-retry")
                return null
            }
            if (activeSession === session) activeSession = null
            lastErrorSummary = GeminiLiveProtocol.sanitizeErrorMessage(t.message).take(60)
            return scheduleReconnectLocked("construct-failed")
        }

        val wsListener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                handleSocketOpen(session, webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerMessage(session, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerMessage(session, bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                runCatching { webSocket.close(code, reason) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                handleSocketClosed(session, code, reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val httpCode = response?.code ?: 1006
                val detail = buildFailureDetail(response?.code, response?.message, t)
                handleSocketClosed(session, httpCode, detail)
            }
        }

        session.ws = okHttpClient.newWebSocket(request, wsListener)
        session.connectTimer = scheduler.schedule({
            handleConnectTimeout(session)
        }, CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)

        return if (!silent) {
            {
                listener.onStatusChanged(
                    kind = SessionStatusKind.CONNECTING,
                    message = "正在连接…",
                    activeSessionNumber = session.id,
                    reconnectAttempt = reconnectAttempts
                )
            }
        } else {
            {
                listener.onStatusChanged(
                    kind = SessionStatusKind.ROTATING,
                    message = "正在无缝预热新会话…",
                    activeSessionNumber = activeSession?.id ?: session.id,
                    reconnectAttempt = 0
                )
            }
        }
    }

    private fun handleConnectTimeout(session: LiveSession) {
        var callback: (() -> Unit)? = null
        synchronized(lock) {
            if (session.state != SessionState.CONNECTING) return
            val isStandby = session === standbySession || (session.isStandbyRole && session !== activeSession)
            closeSessionLocked(session, "handshake-timeout")
            if (isStandby) {
                if (standbySession === session) standbySession = null
                scheduleStandbyRetryIfActiveReadyLocked("standby-timeout-retry")
                return
            }
            lastErrorSummary = "握手超时"
            if (activeSession === session) activeSession = null
            callback = scheduleReconnectLocked("handshake-timeout")
        }
        callback?.invoke()
    }

    private fun handleSocketOpen(session: LiveSession, webSocket: WebSocket) {
        var callback: (() -> Unit)? = null
        synchronized(lock) {
            if (session.state == SessionState.CLOSED || !isRunning || isDestroyed || session.ws !== webSocket) {
                runCatching { webSocket.close(1000, "stale") }
                return
            }
            session.openedAt = System.currentTimeMillis()
            val setupJson: String
            try {
                setupJson = GeminiLiveProtocol.buildSetupPayloadJson(currentConfig, glossaryEngine, currentPageCtx)
                session.setupSignature = GeminiLiveProtocol.computeSetupSignature(
                    currentConfig,
                    glossaryEngine,
                    currentPageCtx
                )
            } catch (t: Throwable) {
                closeSessionLocked(session, "setup-error")
                if (session === standbySession) {
                    standbySession = null
                    return
                }
                if (activeSession === session) activeSession = null
                val errMsg = "会话配置构造失败: ${GeminiLiveProtocol.sanitizeErrorMessage(t.message)}"
                isRunning = false
                cancelTimer(watchdogTimer)
                watchdogTimer = null
                callback = {
                    listener.onStatusChanged(SessionStatusKind.ERROR, errMsg, 0, 0, errMsg)
                    listener.onTerminalFailure(errMsg)
                }
                return@synchronized
            }

            val sent = try {
                webSocket.send(setupJson)
            } catch (_: Throwable) {
                false
            }
            if (!sent) {
                val isStandby = session === standbySession || (session.isStandbyRole && session !== activeSession)
                closeSessionLocked(session, "setup-send-error")
                if (isStandby) {
                    if (standbySession === session) standbySession = null
                    scheduleStandbyRetryIfActiveReadyLocked("standby-send-retry")
                    return
                }
                if (activeSession === session) activeSession = null
                lastErrorSummary = "发送 setup 失败"
                callback = scheduleReconnectLocked("setup-send-error")
                return
            }

            if (session === activeSession && !session.isStandbyRole) {
                callback = {
                    listener.onStatusChanged(
                        kind = SessionStatusKind.CONNECTING,
                        message = "初始化会话…",
                        activeSessionNumber = session.id,
                        reconnectAttempt = reconnectAttempts
                    )
                }
            }
        }
        callback?.invoke()
    }

    private fun handleSocketClosed(session: LiveSession, code: Int, reason: String) {
        val callbacks = ArrayList<() -> Unit>()
        synchronized(lock) {
            if (session.state == SessionState.CLOSED) return
            clearSessionTimersLocked(session)
            val wasActive = session === activeSession
            val wasStandby = session === standbySession
            val wasDraining = session === drainingSession
            session.state = SessionState.CLOSED
            session.ws = null

            if (wasDraining) {
                drainingSession = null
                if (!session.intentionallyClosed &&
                    hasPendingTranscript() &&
                    (activeSession == null || activeSession?.hasEmittedTranscript == false)
                ) {
                    callbacks.add { listener.onRotationFlushRequested("rotation-drain-close") }
                }
                return@synchronized
            }

            if (session.intentionallyClosed) return

            if (wasStandby) {
                standbySession = null
                scheduleStandbyRetryIfActiveReadyLocked("standby-closed-retry")
                return
            }

            if (!wasActive) return
            activeSession = null
            if (!isRunning || isDestroyed) return

            if (GeminiLiveProtocol.isTerminalError(code, reason, currentConfig.apiHost)) {
                val errText = GeminiLiveProtocol.formatTerminalErrorMessage(code, reason)
                isRunning = false
                cancelTimer(reconnectTimer)
                reconnectTimer = null
                cancelTimer(watchdogTimer)
                watchdogTimer = null
                callbacks.add {
                    listener.onStatusChanged(SessionStatusKind.ERROR, errText, 0, 0, errText)
                    listener.onTerminalFailure(errText)
                }
                return@synchronized
            }

            lastErrorSummary = GeminiLiveProtocol.sanitizeErrorMessage(
                reason.ifBlank { "code $code" }
            ).take(60)
            if (session.readyAt > 0L) {
                val uptime = System.currentTimeMillis() - session.readyAt
                if (uptime < HEALTHY_SESSION_MIN_MS && !session.hasEmittedTranscript) {
                    rapidFlapFailures++
                } else if (uptime >= HEALTHY_SESSION_MIN_MS) {
                    rapidFlapFailures = 0
                    consecutiveFailures = 0
                }
            }

            val promoted = promoteStandbyOnActiveDropLocked(callbacks)
            if (!promoted) {
                scheduleReconnectLocked("close-$code")?.let { callbacks.add(it) }
            }
        }
        callbacks.forEach { it() }
    }

    private fun handleServerMessage(session: LiveSession, rawText: String) {
        if (rawText.isBlank()) return
        val msg = parseJsonObjectOrNull(rawText) ?: return
        val callbacks = ArrayList<() -> Unit>()

        synchronized(lock) {
            if (session.state == SessionState.CLOSED || isDestroyed) return
            val nowMs = System.currentTimeMillis()
            session.lastServerMsgAt = nowMs

            if (msg.has("setupComplete")) {
                session.state = SessionState.READY
                session.readyAt = nowMs
                cancelTimer(session.connectTimer)
                session.connectTimer = null
                reconnectAttempts = 0
                consecutiveFailures = 0
                lastErrorSummary = ""
                onSessionReadyLocked(session, callbacks)
                return@synchronized
            }

            val errObj = msg.getAsJsonObjectOrNull("error")
            if (errObj != null) {
                val errCode = errObj.get("code")?.takeIf { it.isJsonPrimitive }?.runCatching { asInt }?.getOrNull()
                val errMsg = extractServerErrorMessage(errObj)
                if (session === drainingSession) {
                    flushDrainingSessionLocked("drain-error", callbacks)
                    return@synchronized
                }
                if (session !== activeSession) {
                    closeSessionLocked(session, "standby-error")
                    if (session === standbySession) standbySession = null
                    scheduleStandbyRetryIfActiveReadyLocked("standby-err-retry")
                    return@synchronized
                }
                if (GeminiLiveProtocol.isTerminalError(errCode, errMsg, currentConfig.apiHost)) {
                    val errText = GeminiLiveProtocol.formatTerminalErrorMessage(errCode, errMsg)
                    closeSessionLocked(session, "terminal-error")
                    activeSession = null
                    isRunning = false
                    cancelTimer(reconnectTimer)
                    reconnectTimer = null
                    cancelTimer(watchdogTimer)
                    watchdogTimer = null
                    callbacks.add {
                        listener.onStatusChanged(SessionStatusKind.ERROR, errText, 0, 0, errText)
                        listener.onTerminalFailure(errText)
                    }
                    return@synchronized
                } else {
                    lastErrorSummary = GeminiLiveProtocol.sanitizeErrorMessage(errMsg).take(60)
                    if (session.readyAt > 0L) {
                        val uptime = nowMs - session.readyAt
                        if (uptime < HEALTHY_SESSION_MIN_MS && !session.hasEmittedTranscript) {
                            rapidFlapFailures++
                        } else if (uptime >= HEALTHY_SESSION_MIN_MS) {
                            rapidFlapFailures = 0
                            consecutiveFailures = 0
                        }
                    }
                    closeSessionLocked(session, "transient-server-error")
                    activeSession = null
                    if (!promoteStandbyOnActiveDropLocked(callbacks)) {
                        scheduleReconnectLocked("server-error")?.let { callbacks.add(it) }
                    }
                    return@synchronized
                }
            }

            val goAwayObj = msg.getAsJsonObjectOrNull("goAway")
            if (goAwayObj != null) {
                val timeLeftRaw = goAwayObj.get("timeLeft")?.takeIf { it.isJsonPrimitive }?.let { prim ->
                    if (prim.asJsonPrimitive.isNumber) prim.asDouble else prim.asString
                }
                val timeLeftSec = GeminiLiveProtocol.parseDurationSeconds(timeLeftRaw)
                if (session === activeSession) {
                    session.goAwayAt = nowMs
                    session.goAwayDeadlineAt = if (timeLeftSec > 0.0) {
                        nowMs + (timeLeftSec * 1000.0).roundToLong()
                    } else {
                        nowMs
                    }
                    val rotateDelay = if (timeLeftSec > 0.0) {
                        max(300L, (timeLeftSec * 1000.0).roundToLong() - GO_AWAY_LEAD_MS)
                    } else {
                        300L
                    }
                    scheduleRotationLocked(session, "go-away", rotateDelay)
                }
            }

            if (session !== activeSession && session !== drainingSession) return

            val sc = msg.getAsJsonObjectOrNull("serverContent") ?: return
            val origText = sc.getAsJsonObjectOrNull("inputTranscription")?.optString("text").orEmpty()
            val outTransText = sc.getAsJsonObjectOrNull("outputTranscription")?.optString("text").orEmpty()
            val outAudioTransText = sc.getAsJsonObjectOrNull("outputAudioTranscription")?.optString("text").orEmpty()
            val modelTurnTexts = ArrayList<String>()
            val modelTurnParts = sc.getAsJsonObjectOrNull("modelTurn")?.get("parts")
            if (modelTurnParts != null && modelTurnParts.isJsonArray) {
                for (partEl in modelTurnParts.asJsonArray) {
                    val partObj = partEl?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val pText = partObj.optString("text")
                    if (!pText.isNullOrEmpty()) modelTurnTexts.add(pText)
                }
            }

            val hasTranscriptSignal = origText.isNotEmpty() ||
                outTransText.isNotEmpty() ||
                outAudioTransText.isNotEmpty() ||
                modelTurnTexts.isNotEmpty()

            if (session === activeSession) {
                if (session.readyAt > 0L && (nowMs - session.readyAt) >= HEALTHY_SESSION_MIN_MS) {
                    rapidFlapFailures = 0
                }
                if (hasTranscriptSignal) {
                    rapidFlapFailures = 0
                    if (!session.hasEmittedTranscript) {
                        session.hasEmittedTranscript = true
                        if (drainingSession != null) {
                            flushDrainingSessionLocked("rotation-handoff", callbacks)
                        }
                    }
                }
            }

            if (sc.optBoolean("interrupted")) {
                callbacks.add { listener.onInterrupted() }
            }

            if (origText.isNotEmpty()) {
                session.lastTranscriptionAt = nowMs
                session.lastOrigAt = nowMs
                if (session.firstOrigSinceOutAt == 0L && origText.isNotBlank()) {
                    session.firstOrigSinceOutAt = nowMs
                }
                callbacks.add { listener.onOriginalDelta(origText) }
            }

            var handledTrans = false
            if (outTransText.isNotEmpty()) {
                session.lastTranscriptionAt = nowMs
                session.lastOutAt = nowMs
                session.firstOrigSinceOutAt = 0L
                callbacks.add { listener.onTranslationDelta(outTransText) }
                handledTrans = true
            }
            if (outAudioTransText.isNotEmpty()) {
                session.lastTranscriptionAt = nowMs
                session.lastOutAt = nowMs
                session.firstOrigSinceOutAt = 0L
                callbacks.add { listener.onTranslationDelta(outAudioTransText) }
                handledTrans = true
            }
            if (!handledTrans && modelTurnTexts.isNotEmpty()) {
                for (t in modelTurnTexts) {
                    session.lastTranscriptionAt = nowMs
                    session.lastOutAt = nowMs
                    session.firstOrigSinceOutAt = 0L
                    callbacks.add { listener.onTranslationDelta(t) }
                }
            }

            val turnDone = sc.optBoolean("turnComplete") || sc.optBoolean("generationComplete")
            if (turnDone) {
                val isDrain = session === drainingSession
                callbacks.add { listener.onTurnComplete(isDrain) }
                if (isDrain) {
                    closeDrainingSessionLocked("drain-settled")
                }
            } else if (session === drainingSession && !hasPendingTranscript()) {
                closeDrainingSessionLocked("drain-settled")
            }
        }

        callbacks.forEach { it() }
    }

    private fun onSessionReadyLocked(session: LiveSession, callbacks: MutableList<() -> Unit>) {
        cancelTimer(reconnectTimer)
        reconnectTimer = null

        val isStandby = session === standbySession
        if (isStandby) {
            if (drainingSession != null) {
                flushDrainingSessionLocked("drain-superseded", callbacks)
            }
            val old = activeSession
            activeSession = session
            standbySession = null
            session.rotationPriorityUrgent = false
            if (old != null && old.state != SessionState.CLOSED) {
                if (hasPendingTranscript()) {
                    drainingSession = old
                    old.drainTimer = scheduler.schedule({
                        val drainCallbacks = ArrayList<() -> Unit>()
                        synchronized(lock) {
                            if (drainingSession === old) {
                                flushDrainingSessionLocked("rotation-drain-timeout", drainCallbacks)
                            }
                        }
                        drainCallbacks.forEach { it() }
                    }, ROTATION_DRAIN_MS, TimeUnit.MILLISECONDS)
                } else {
                    closeSessionLocked(old, "rotated-out")
                }
            }
        } else {
            activeSession = session
        }

        flushAudioQueueLocked()
        scheduleRotationLocked(session, "periodic", SESSION_ROTATE_MS)

        // If config changed again while this session was connecting, kick off urgent rotation right away
        if (hasPendingSetupMismatchLocked(session)) {
            scheduleRotationLocked(session, "setup-post-ready-retry", STANDBY_URGENT_RETRY_MS)
        }

        val sessionId = session.id
        callbacks.add {
            listener.onStatusChanged(
                kind = SessionStatusKind.CONNECTED,
                message = "实时同传中",
                activeSessionNumber = sessionId,
                reconnectAttempt = 0
            )
        }
    }

    private fun flushAudioQueueLocked() {
        val s = activeSession ?: return
        val sock = s.ws ?: return
        if (s.state != SessionState.READY) return
        while (audioSendQueue.isNotEmpty() && sock.queueSize() <= MAX_WS_QUEUE_BYTES) {
            val payload = audioSendQueue.removeFirst()
            val ok = try {
                sock.send(payload)
            } catch (_: Throwable) {
                false
            }
            if (ok) {
                lastAudioSentAtMs = System.currentTimeMillis()
            } else {
                audioSendQueue.addFirst(payload)
                break
            }
        }
    }

    private fun scheduleStandbyRetryIfActiveReadyLocked(reason: String) {
        val active = activeSession ?: return
        if (active.state != SessionState.READY) return
        val isUrgent = active.goAwayDeadlineAt > 0L || hasPendingSetupMismatchLocked(active)
        val retryMs = if (isUrgent) STANDBY_URGENT_RETRY_MS else STANDBY_RETRY_MS
        scheduleRotationLocked(active, reason, retryMs)
    }

    private fun scheduleRotationLocked(session: LiveSession, reason: String, delayMs: Long) {
        if (session !== activeSession) return
        val isServerGoAway = reason == "go-away" || reason == "go-away-retry" || session.goAwayDeadlineAt > 0L
        val hasMismatch = hasPendingSetupMismatchLocked(session)
        val isUrgent = isServerGoAway || hasMismatch
        if (session.rotationTimer != null && session.rotationPriorityUrgent && !isUrgent) return

        cancelTimer(session.rotationTimer)
        session.rotationPriorityUrgent = isUrgent
        val safeDelay = max(300L, delayMs)

        session.rotationTimer = scheduler.schedule({
            var cb: (() -> Unit)? = null
            synchronized(lock) {
                session.rotationTimer = null
                session.rotationPriorityUrgent = false
                if (!isRunning || session !== activeSession || isNetworkOffline || isDestroyed) return@synchronized
                val nowMismatch = hasPendingSetupMismatchLocked(session)
                val nowGoAway = reason == "go-away" || reason == "go-away-retry" || session.goAwayDeadlineAt > 0L
                val nowUrgent = nowGoAway || nowMismatch

                if (!nowGoAway && !nowMismatch && hasMismatch) {
                    val elapsed = max(0L, System.currentTimeMillis() - (session.readyAt.takeIf { it > 0L } ?: System.currentTimeMillis()))
                    scheduleRotationLocked(session, "periodic", max(300L, SESSION_ROTATE_MS - elapsed))
                    return@synchronized
                }

                val existingStandby = standbySession
                if (existingStandby != null) {
                    when {
                        existingStandby.state == SessionState.CLOSED -> standbySession = null
                        existingStandby.state == SessionState.READY -> return@synchronized
                        !nowUrgent -> return@synchronized
                        else -> {
                            val age = System.currentTimeMillis() - existingStandby.createdAt
                            if (existingStandby.urgent && age < STANDBY_URGENT_FRESH_MS) {
                                return@synchronized
                            }
                            closeSessionLocked(existingStandby, "go-away-preempt")
                            standbySession = null
                        }
                    }
                }

                val standbyReason = when {
                    nowGoAway -> "go-away-rotation"
                    nowMismatch -> "setup-retry-rotation"
                    else -> "rotation"
                }
                val standby = createSessionLocked(standbyReason, isStandby = true)
                standby.urgent = nowUrgent
                standbySession = standby
                cb = connectSessionLocked(standby)
            }
            cb?.invoke()
        }, safeDelay, TimeUnit.MILLISECONDS)
    }

    private fun promoteStandbyOnActiveDropLocked(callbacks: MutableList<() -> Unit>): Boolean {
        val sb = standbySession ?: return false
        if (sb.state == SessionState.CLOSED) {
            standbySession = null
            return false
        }
        if (sb.state == SessionState.READY) {
            standbySession = null
            activeSession = sb
            sb.rotationPriorityUrgent = false
            cancelTimer(reconnectTimer)
            reconnectTimer = null
            reconnectAttempts = 0
            consecutiveFailures = 0
            flushAudioQueueLocked()
            scheduleRotationLocked(sb, "periodic", SESSION_ROTATE_MS)
            val id = sb.id
            callbacks.add {
                listener.onStatusChanged(SessionStatusKind.CONNECTED, "实时同传中", id, 0)
            }
            return true
        }
        if (sb.state == SessionState.CONNECTING) {
            standbySession = null
            activeSession = sb
            sb.rotationPriorityUrgent = false
            cancelTimer(reconnectTimer)
            reconnectTimer = null
            val id = sb.id
            callbacks.add {
                listener.onStatusChanged(SessionStatusKind.RECONNECTING, "主连接断开，正在切换备用连接…", id, reconnectAttempts)
            }
            return true
        }
        return false
    }

    private fun scheduleReconnectLocked(reason: String): (() -> Unit)? {
        if (!isRunning || isDestroyed) return null
        if (isNetworkOffline) {
            return {
                listener.onStatusChanged(
                    kind = SessionStatusKind.RECONNECTING,
                    message = "网络已断开，等待恢复…",
                    activeSessionNumber = 0,
                    reconnectAttempt = reconnectAttempts
                )
            }
        }
        val active = activeSession
        if (active != null && (active.state == SessionState.READY || active.state == SessionState.CONNECTING)) {
            return null
        }
        if (reconnectTimer != null) return null

        consecutiveFailures++
        reconnectAttempts++
        if (consecutiveFailures >= MAX_RECONNECT_FAILURES || rapidFlapFailures >= MAX_RECONNECT_FAILURES) {
            val detail = if (lastErrorSummary.isNotEmpty()) "（$lastErrorSummary）" else ""
            val msg = "连续重连失败已达 $MAX_RECONNECT_FAILURES 次$detail，请检查网络、代理或 API Key 后重试"
            isRunning = false
            cancelTimer(watchdogTimer)
            watchdogTimer = null
            return {
                listener.onStatusChanged(SessionStatusKind.ERROR, msg, 0, reconnectAttempts, msg)
                listener.onTerminalFailure(msg)
            }
        }

        val delay = GeminiLiveProtocol.calculateBackoffDelay(reconnectAttempts - 1)
        val attemptNum = reconnectAttempts
        val delaySec = String.format(Locale.US, "%.1f", delay / 1000.0)

        reconnectTimer = scheduler.schedule({
            var cb: (() -> Unit)? = null
            synchronized(lock) {
                reconnectTimer = null
                if (!isRunning || isDestroyed || isNetworkOffline) return@synchronized
                val cur = activeSession
                if (cur != null && (cur.state == SessionState.READY || cur.state == SessionState.CONNECTING)) {
                    return@synchronized
                }
                val promotedCallbacks = ArrayList<() -> Unit>()
                if (promoteStandbyOnActiveDropLocked(promotedCallbacks)) {
                    cb = { promotedCallbacks.forEach { it() } }
                    return@synchronized
                }
                val next = createSessionLocked("reconnect:$reason", isStandby = false)
                cb = connectSessionLocked(next)
            }
            cb?.invoke()
        }, delay, TimeUnit.MILLISECONDS)

        return {
            listener.onStatusChanged(
                kind = SessionStatusKind.RECONNECTING,
                message = "连接断开，${delaySec}s 后重连（第 $attemptNum 次）",
                activeSessionNumber = 0,
                reconnectAttempt = attemptNum
            )
        }
    }

    private fun startWatchdogLocked() {
        cancelTimer(watchdogTimer)
        watchdogTimer = scheduler.scheduleAtFixedRate({
            runWatchdogTick()
        }, WATCHDOG_INTERVAL_MS, WATCHDOG_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    private fun runWatchdogTick() {
        var reconnectReason: String? = null
        var statusCb: (() -> Unit)? = null

        synchronized(lock) {
            if (!isRunning || isDestroyed || isNetworkOffline) return
            val active = activeSession
            if (active == null || active.state == SessionState.CLOSED) {
                if (reconnectTimer == null) {
                    statusCb = scheduleReconnectLocked("watchdog-no-session")
                }
                return@synchronized
            }

            if (active.state == SessionState.READY && !isAudioPaused) {
                val nowMs = System.currentTimeMillis()
                val speechRecent = lastSpeechAtMs > 0L && (nowMs - lastSpeechAtMs) < RECENT_SPEECH_WINDOW_MS
                val lastServerAnchor = when {
                    active.lastServerMsgAt > 0L -> active.lastServerMsgAt
                    active.readyAt > 0L -> active.readyAt
                    else -> nowMs
                }
                val serverIdle = nowMs - lastServerAnchor

                if ((speechRecent && serverIdle > SERVER_SILENCE_RECONNECT_MS) ||
                    serverIdle > SERVER_SILENCE_RECONNECT_MS * 2
                ) {
                    reconnectReason = "server-silent"
                    return@synchronized
                }

                val lastTransAnchor = when {
                    active.lastTranscriptionAt > 0L -> active.lastTranscriptionAt
                    active.readyAt > 0L -> active.readyAt
                    else -> nowMs
                }
                val transcribeIdle = nowMs - lastTransAnchor
                if (speechRecent && transcribeIdle > NO_TRANSCRIPTION_RECONNECT_MS) {
                    reconnectReason = "no-transcription"
                    return@synchronized
                }

                if (currentConfig.displayMode != DisplayMode.ORIG_ONLY) {
                    val origActive = active.lastOrigAt > 0L && (nowMs - active.lastOrigAt) < 10_000L
                    val outWaitAnchor = if (active.firstOrigSinceOutAt > 0L) {
                        active.firstOrigSinceOutAt
                    } else {
                        active.lastOutAt
                    }
                    if (origActive && outWaitAnchor > 0L && (nowMs - outWaitAnchor) > NO_TRANSLATION_RECONNECT_MS) {
                        reconnectReason = "translation-stall"
                        return@synchronized
                    }
                }
            }
        }

        statusCb?.invoke()
        reconnectReason?.let { forceReconnect(it) }
    }

    private fun forceReconnect(reason: String) {
        var cb: (() -> Unit)? = null
        synchronized(lock) {
            if (!isRunning || isDestroyed) return
            closeDrainingSessionLocked("force-reconnect")
            standbySession?.let {
                closeSessionLocked(it, "force-reconnect-standby")
                standbySession = null
            }
            activeSession?.let {
                closeSessionLocked(it, "force-reconnect:$reason")
                activeSession = null
            }
            if (reconnectTimer == null) {
                cb = scheduleReconnectLocked(reason)
            }
        }
        cb?.invoke()
    }

    private fun cancelTimer(future: ScheduledFuture<*>?) {
        future?.cancel(false)
    }

    private fun elapsedMs(startNanos: Long): Long {
        return max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos))
    }

    private fun parseJsonObjectOrNull(raw: String): JsonObject? {
        return try {
            val el: JsonElement = JsonParser.parseString(raw)
            if (el.isJsonObject) el.asJsonObject else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun JsonObject.getAsJsonObjectOrNull(key: String): JsonObject? {
        val el = get(key) ?: return null
        return if (el.isJsonObject) el.asJsonObject else null
    }

    private fun JsonObject.optString(key: String): String? {
        val el = get(key) ?: return null
        if (!el.isJsonPrimitive) return null
        return runCatching { el.asString }.getOrNull()
    }

    private fun JsonObject.optBoolean(key: String): Boolean {
        val el = get(key) ?: return false
        if (!el.isJsonPrimitive) return false
        return runCatching { el.asBoolean }.getOrDefault(false)
    }

    private fun extractServerErrorMessage(errObj: JsonObject): String {
        val status = errObj.optString("status").orEmpty()
        val detail = errObj.optString("message") ?: errObj.toString()
        return if (status.isNotEmpty() && !detail.contains(status)) {
            "$status: $detail"
        } else {
            detail
        }
    }

    private fun buildFailureDetail(httpCode: Int?, responseMessage: String?, t: Throwable): String {
        val parts = ArrayList<String>(3)
        if (httpCode != null) parts.add("HTTP $httpCode")
        if (!responseMessage.isNullOrBlank()) parts.add(responseMessage)
        val exMsg = t.message
        if (!exMsg.isNullOrBlank()) parts.add(exMsg) else if (parts.isEmpty()) parts.add(t.javaClass.simpleName)
        return GeminiLiveProtocol.sanitizeErrorMessage(parts.joinToString(" - ")).take(160)
    }

    companion object {
        const val CONNECT_TIMEOUT_MS: Long = 30_000L
        const val TEST_CONNECTION_TIMEOUT_MS: Long = 35_000L
        const val WATCHDOG_INTERVAL_MS: Long = 2_500L
        const val RECENT_SPEECH_WINDOW_MS: Long = 8_000L
        const val SERVER_SILENCE_RECONNECT_MS: Long = 60_000L
        const val NO_TRANSCRIPTION_RECONNECT_MS: Long = 18_000L
        const val NO_TRANSLATION_RECONNECT_MS: Long = 20_000L
        const val SESSION_ROTATE_MS: Long = 9L * 60L * 1000L
        const val GO_AWAY_LEAD_MS: Long = 20_000L
        const val STANDBY_RETRY_MS: Long = 60_000L
        const val STANDBY_URGENT_RETRY_MS: Long = 1_500L
        const val STANDBY_URGENT_FRESH_MS: Long = 15_000L
        const val ROTATION_DRAIN_MS: Long = 1_800L
        const val MAX_RECONNECT_FAILURES: Int = 8
        const val HEALTHY_SESSION_MIN_MS: Long = 5_000L
        const val AUDIO_MAX_QUEUE_CHUNKS: Int = 30
        const val MAX_WS_QUEUE_BYTES: Long = 1_048_576L

        private fun createDefaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .pingInterval(25, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}
