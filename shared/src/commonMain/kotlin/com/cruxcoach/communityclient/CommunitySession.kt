package com.cruxcoach.communityclient

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** Connection state of the community relay session. */
sealed interface SessionState {
    data object Idle : SessionState
    data object Connecting : SessionState
    data object Authenticating : SessionState

    /** Authenticated; subscriptions and publishing work. */
    data object Ready : SessionState

    /** The relay knows the key but it is not a member of the community. No retry. */
    data class NotMember(val message: String) : SessionState

    /**
     * Lost or failed; at most [retryInSeconds] until the next attempt, null if none is planned:
     * stopped, the phone has no network ([PhoneNetwork.None]) and the session waits for one, or the
     * user did not sign the sign-in ([signer]) and [CommunitySession.retryNow] is theirs.
     */
    data class Offline(val reason: String, val retryInSeconds: Long?, val signer: SignerProblem? = null) : SessionState
}

/** Why the sign-in was not signed: the user's answer in the external signer, or none. */
enum class SignerProblem { REFUSED, NO_ANSWER }

/** The phone's network for the app, as Android reports it ([CommunitySession.network]). */
sealed interface PhoneNetwork {
    /** Nothing reports it (the app is not on screen): the session keeps to its own waits. */
    data object Unknown : PhoneNetwork

    /** No network, or the app may not use it: offline at once, and nothing is tried until one is back. */
    data object None : PhoneNetwork

    /** The default network [id]; [validated] once Android found that it reaches the internet. */
    data class Up(val id: Long, val validated: Boolean) : PhoneNetwork
}

/** What a subscription delivers. */
sealed interface SubscriptionItem {
    data class Event(val event: CommunityEvent) : SubscriptionItem

    /** End of stored events: everything after this is live. */
    data object Eose : SubscriptionItem

    /** The relay ended the subscription. */
    data class Closed(val reason: String) : SubscriptionItem
}

/** Outcome of publishing one event. */
data class PublishResult(val event: CommunityEvent, val accepted: Boolean, val message: String)

/**
 * The start of [PublishResult.message] for an event that never left the phone (no connection when
 * it was handed over): the relay cannot have it. Other `offline:` answers come from a connection
 * that dropped after the event went out, so the relay may have it after all.
 */
const val PUBLISH_NOT_SENT = "offline: not sent"

/** A message's error when the external signer (Amber) never answered: nothing was signed or sent. */
const val SIGNER_NO_ANSWER = "signer-timeout: no answer"

/**
 * The most filters the Buzz relay takes in one REQ (`MAX_FILTERS_PER_REQ`, protocol.rs at d676c7b).
 * It answers a REQ with more only with a NOTICE, never EOSE or CLOSED, so the request would hang.
 */
const val MAX_FILTERS_PER_REQ = 10

class CommunityException(message: String) : Exception(message)

/**
 * One authenticated WebSocket session with the community relay.
 *
 * - Answers the relay's NIP-42 challenge with a signed kind:22242 before anything else.
 * - Keeps subscriptions across reconnects (the REQ is sent again after re-auth).
 * - Verifies every event's signature, and that relay-only kinds come from the relay key.
 * - When the relay rate-limits a request (`rate-limited:`), sends it again after the wait the
 *   relay names, a few times. An event is sent again only if that fits in the time its sender
 *   waits; otherwise the sender gets the reason at once, and nothing is sent after it gave up.
 * - Spreads the waits between tries at random, up to a quarter shorter.
 * - Waits as long as the signer does for the sign-in's signature, and tries nothing on its own once
 *   the user declined it: each try would bring the external signer up again.
 * - Follows the phone's network while the app reports it ([network]): offline at once without one,
 *   connected again moments after one is back.
 *
 * All state lives in one actor coroutine; socket callbacks only post messages to it.
 */
class CommunitySession(
    private val endpoint: CommunityEndpoint,
    private val socketFactory: CommunitySocketFactory,
    private val signer: CommunitySigner,
    private val verifier: EventVerifier,
    private val clock: UnixClock,
    private val scope: CoroutineScope,
    private val retryDelaysSeconds: List<Long> = listOf(1, 2, 5, 10, 30, 60),
    private val authChallengeTimeoutMs: Long = 10_000,
    /** Spreads the waits before a new connection, so phones that lost the relay together do not come back together. */
    private val random: Random = Random.Default,
    /** Measures the gap between the tries a network brings on ([NETWORK_TRY_GAP_MS]). */
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    /**
     * The relay's own key (NIP-11 `self`). Relay-signed kinds count only when this key
     * signed them; while it is unknown they are dropped.
     */
    @kotlin.concurrent.Volatile
    var relayPubkey: String? = null

    /**
     * How often the session signed in (NIP-42) so far. A new count is a new connection: what the
     * relay sent between the two was not seen.
     */
    @kotlin.concurrent.Volatile
    var signIns: Int = 0
        private set

    private sealed interface Msg {
        data object Start : Msg
        data object Stop : Msg
        data class Opened(val gen: Int) : Msg
        data class Text(val gen: Int, val text: String) : Msg
        data class Lost(val gen: Int, val reason: String) : Msg
        data class AuthSigned(val gen: Int, val event: CommunityEvent) : Msg
        data class AuthSignFailed(val gen: Int, val reason: String, val signer: SignerProblem?) : Msg
        data class AuthTimeout(val gen: Int) : Msg
        data class Retry(val gen: Int) : Msg
        data object RetryNow : Msg
        data class Network(val now: PhoneNetwork) : Msg
        data class NetworkTry(val gen: Int) : Msg
        data class Subscribe(val id: String, val filters: List<RelayFilter>, val out: (SubscriptionItem) -> Unit) : Msg
        data class Unsubscribe(val id: String) : Msg
        data class Publish(val event: CommunityEvent, val result: CompletableDeferred<PublishResult>, val deadline: TimeMark) : Msg
        data class Resend(val gen: Int, val eventId: String) : Msg
        data class Forget(val eventId: String) : Msg
        data class Resubscribe(val gen: Int, val id: String) : Msg
    }

    private class Sub(val filters: List<RelayFilter>, val out: (SubscriptionItem) -> Unit)

    private val inbox = Channel<Msg>(Channel.UNLIMITED)
    private var actor: Job? = null

    // Actor-owned state.
    private var socket: CommunitySocket? = null
    private var generation = 0
    private var running = false
    private var attempt = 0
    private var authEventId: String? = null
    private val subs = LinkedHashMap<String, Sub>()
    private val pendingOk = HashMap<String, CompletableDeferred<PublishResult>>()
    private val pendingEvents = HashMap<String, CommunityEvent>()
    // When each pending event's sender stops waiting.
    private val pendingDeadlines = HashMap<String, TimeMark>()
    // Rate-limited sends so far, per event id and per subscription id.
    private val eventRetries = HashMap<String, Int>()
    private val subRetries = HashMap<String, Int>()
    private var timerJob: Job? = null

    /** The user declined the sign-in's signature: only they start the next try ([retryNow], [start]). */
    private var declined = false

    // What Android reported last, the network the socket was opened on (null: not known then), the
    // try a network brought on, waiting for its moment, and when the last one began.
    private var network: PhoneNetwork = PhoneNetwork.Unknown
    private var socketNetwork: Long? = null
    private var networkJob: Job? = null
    private var lastNetworkTry: TimeMark? = null

    /** Connects and keeps the session up until [stop]. */
    fun start() {
        ensureActor()
        inbox.trySend(Msg.Start)
    }

    /** While offline: connects now instead of waiting for the next retry. Nothing otherwise. */
    fun retryNow() {
        ensureActor()
        inbox.trySend(Msg.RetryNow)
    }

    /**
     * The phone's network, as Android reports it while the app is on screen. Without one the session
     * goes offline at once and tries nothing until one is back. Once one is back, or another one took
     * over, it connects after a short random wait ([NETWORK_SPREAD_MS]), at most once per
     * [NETWORK_TRY_GAP_MS] however often the network comes and goes.
     */
    fun network(now: PhoneNetwork) {
        ensureActor()
        inbox.trySend(Msg.Network(now))
    }

    /** Disconnects; [start] connects again and resends the open subscriptions. */
    fun stop() {
        inbox.trySend(Msg.Stop)
    }

    /** Disconnects for good and ends the session's coroutine. The session cannot be started again. */
    fun close() {
        inbox.trySend(Msg.Stop)
        inbox.close()
    }

    /**
     * Subscribes with [filters]. Stored events come first, then [SubscriptionItem.Eose],
     * then live events until the collector stops or the relay closes the subscription.
     */
    fun subscribe(filters: List<RelayFilter>): Flow<SubscriptionItem> = callbackFlow {
        ensureActor()
        val id = newSubscriptionId()
        inbox.trySend(Msg.Subscribe(id, filters) { trySend(it) })
        awaitClose { inbox.trySend(Msg.Unsubscribe(id)) }
    }.buffer(Channel.UNLIMITED)

    /**
     * [subscribe] for a view that stays open: a subscription the relay ends (an error of its own, its
     * limits) is asked for again after a wait that grows ([FOLLOW_WAITS_SECONDS]) and starts over once
     * one stood for a while. Each end is passed on as [SubscriptionItem.Closed]; the filters say from
     * when on, so what came meanwhile follows. A refusal ([REFUSALS]) stays one.
     */
    fun follow(filters: List<RelayFilter>): Flow<SubscriptionItem> = flow {
        var ends = 0
        while (true) {
            var openSince: TimeMark? = null
            val closed = subscribe(filters)
                .onEach { item ->
                    if (item == SubscriptionItem.Eose) openSince = timeSource.markNow()
                    emit(item)
                }
                .first { it is SubscriptionItem.Closed } as SubscriptionItem.Closed
            if (relayReasonPrefix(closed.reason) in REFUSALS) awaitCancellation()
            if ((openSince?.elapsedNow()?.inWholeSeconds ?: 0) >= FOLLOW_WAITS_SECONDS.last()) ends = 0
            val waitMs = FOLLOW_WAITS_SECONDS[minOf(ends, FOLLOW_WAITS_SECONDS.lastIndex)] * 1000
            ends++
            // Up to a quarter longer, at random: phones whose subscriptions ended together spread out.
            delay(waitMs + random.nextLong(waitMs / 4 + 1))
        }
    }

    /**
     * Stored events matching [filters], up to EOSE. Throws [CommunityException] if the relay
     * closes the request or does not finish it in time (a plain exception, not a cancellation,
     * so callers running queries side by side see it as a failure). More than
     * [MAX_FILTERS_PER_REQ] filters go as several requests side by side.
     */
    suspend fun query(filters: List<RelayFilter>, timeoutMs: Long = 20_000): List<CommunityEvent> {
        if (filters.size > MAX_FILTERS_PER_REQ) {
            return coroutineScope {
                filters.chunked(MAX_FILTERS_PER_REQ).map { part -> async { query(part, timeoutMs) } }.awaitAll().flatten()
            }
        }
        val events = ArrayList<CommunityEvent>()
        withTimeoutOrNull(timeoutMs) {
            subscribe(filters).first { item ->
                when (item) {
                    is SubscriptionItem.Event -> { events += item.event; false }
                    SubscriptionItem.Eose -> true
                    is SubscriptionItem.Closed -> throw CommunityException("closed: ${item.reason}")
                }
            }
        } ?: throw CommunityException("timeout: no answer from the relay")
        return events
    }

    /** Signs and sends [event]; waits for the relay's OK. */
    suspend fun publish(event: UnsignedEvent, timeoutMs: Long = 15_000): PublishResult {
        ensureActor()
        return publishSigned(signer.sign(event), timeoutMs)
    }

    /**
     * Sends an event signed before, e.g. a message the user sends again after a failure (the
     * same id, so the relay keeps it once); waits for the relay's OK.
     */
    suspend fun publishSigned(signed: CommunityEvent, timeoutMs: Long = 15_000): PublishResult {
        ensureActor()
        val result = CompletableDeferred<PublishResult>()
        inbox.trySend(Msg.Publish(signed, result, TimeSource.Monotonic.markNow() + timeoutMs.milliseconds))
        return withTimeoutOrNull(timeoutMs) { result.await() }
            ?: PublishResult(signed, false, "timeout: no answer from the relay").also { inbox.trySend(Msg.Forget(signed.id)) }
    }

    private fun ensureActor() {
        if (actor != null) return
        actor = scope.launch {
            for (msg in inbox) handle(msg)
        }
    }

    private fun handle(msg: Msg) {
        when (msg) {
            Msg.Start -> if (!running) {
                running = true
                declined = false
                attempt = 0
                connect()
            }
            Msg.Stop -> {
                running = false
                networkJob?.cancel()
                disconnect("stopped")
                _state.value = SessionState.Idle
            }
            is Msg.Opened -> if (msg.gen == generation) {
                _state.value = SessionState.Authenticating
                expectAuthWithin(authChallengeTimeoutMs)
            }
            is Msg.Text -> if (msg.gen == generation) onFrame(msg.text)
            is Msg.Lost -> if (msg.gen == generation) onLost(msg.reason)
            is Msg.AuthSigned -> if (msg.gen == generation && _state.value == SessionState.Authenticating) {
                authEventId = msg.event.id
                // From here on the relay is asked, not the user.
                expectAuthWithin(authChallengeTimeoutMs)
                socket?.send(ClientFrames.auth(msg.event))
            }
            is Msg.AuthSignFailed -> if (msg.gen == generation && _state.value == SessionState.Authenticating) {
                // Close this socket for good, so its later close is not counted as a second loss.
                disconnect(msg.reason)
                if (msg.signer == null) {
                    scheduleRetry(msg.reason)
                } else {
                    declined = true
                    _state.value = SessionState.Offline(msg.reason, null, msg.signer)
                }
            }
            is Msg.AuthTimeout -> if (msg.gen == generation && _state.value == SessionState.Authenticating) {
                disconnect("no authentication from the relay")
                scheduleRetry("no authentication from the relay")
            }
            is Msg.Retry -> if (msg.gen == generation && running) connect()
            // The user asked: start the waits from the shortest again.
            Msg.RetryNow -> if (running && _state.value is SessionState.Offline) {
                timerJob?.cancel()
                attempt = 0
                declined = false
                connect()
            }
            is Msg.Network -> onNetwork(msg.now)
            is Msg.NetworkTry -> if (msg.gen == generation) tryOnNetwork()
            is Msg.Subscribe -> {
                subs[msg.id] = Sub(msg.filters, msg.out)
                if (_state.value == SessionState.Ready) socket?.send(ClientFrames.req(msg.id, msg.filters))
            }
            is Msg.Unsubscribe -> {
                subRetries.remove(msg.id)
                if (subs.remove(msg.id) != null && _state.value == SessionState.Ready) socket?.send(ClientFrames.close(msg.id))
            }
            is Msg.Resend -> if (msg.gen == generation && _state.value == SessionState.Ready) {
                pendingEvents[msg.eventId]?.let { socket?.send(ClientFrames.event(it)) }
            }
            // The sender gave up: never send this event again, so a send shown as failed is not posted later.
            is Msg.Forget -> {
                pendingOk.remove(msg.eventId)
                pendingEvents.remove(msg.eventId)
                pendingDeadlines.remove(msg.eventId)
                eventRetries.remove(msg.eventId)
            }
            is Msg.Resubscribe -> if (msg.gen == generation && _state.value == SessionState.Ready) {
                subs[msg.id]?.let { socket?.send(ClientFrames.req(msg.id, it.filters)) }
            }
            is Msg.Publish -> {
                if (_state.value != SessionState.Ready || socket?.send(ClientFrames.event(msg.event)) != true) {
                    msg.result.complete(PublishResult(msg.event, false, "$PUBLISH_NOT_SENT, not connected to the community"))
                } else {
                    pendingOk[msg.event.id] = msg.result
                    pendingEvents[msg.event.id] = msg.event
                    pendingDeadlines[msg.event.id] = msg.deadline
                }
            }
        }
    }

    private fun connect() {
        generation++
        val gen = generation
        authEventId = null
        socketNetwork = (network as? PhoneNetwork.Up)?.id
        _state.value = SessionState.Connecting
        socket = try {
            socketFactory.open(endpoint.relayUrl, object : CommunitySocketListener {
                override fun onOpen() { inbox.trySend(Msg.Opened(gen)) }
                override fun onMessage(text: String) { inbox.trySend(Msg.Text(gen, text)) }
                override fun onClosed(error: Throwable?) {
                    inbox.trySend(Msg.Lost(gen, error?.message ?: "connection closed"))
                }
            })
        } catch (e: Exception) {
            inbox.trySend(Msg.Lost(gen, e.message ?: "cannot connect"))
            null
        }
    }

    /** The sign-in must get its next step within [ms], else the connection is tried anew. */
    private fun expectAuthWithin(ms: Long) {
        val gen = generation
        timerJob?.cancel()
        timerJob = scope.launch {
            delay(ms)
            inbox.trySend(Msg.AuthTimeout(gen))
        }
    }

    private fun disconnect(reason: String) {
        generation++
        timerJob?.cancel()
        socket?.close()
        socket = null
        // Pending events failed with the connection, whatever ended it.
        failPending("offline: $reason")
    }

    private fun onLost(reason: String) {
        socket = null
        timerJob?.cancel()
        failPending("offline: $reason")
        if (_state.value is SessionState.NotMember) return
        if (running) scheduleRetry(reason) else _state.value = SessionState.Idle
    }

    private fun scheduleRetry(reason: String) {
        timerJob?.cancel()
        // Without a network nothing is tried until one is back ([network]).
        if (network == PhoneNetwork.None) {
            _state.value = SessionState.Offline(reason, null)
            return
        }
        val delaySeconds = retryDelaysSeconds[minOf(attempt, retryDelaysSeconds.lastIndex)]
        attempt++
        _state.value = SessionState.Offline(reason, delaySeconds)
        val gen = generation
        // Up to a quarter shorter, at random, never longer: phones that lost the relay together spread out.
        val waitMs = delaySeconds * 1000 - random.nextLong(delaySeconds * 1000 / 4 + 1)
        timerJob = scope.launch {
            delay(waitMs)
            inbox.trySend(Msg.Retry(gen))
        }
    }

    private fun onNetwork(now: PhoneNetwork) {
        val before = network
        network = now
        if (!running || declined || _state.value is SessionState.NotMember) return
        when (now) {
            PhoneNetwork.None -> {
                // The socket cannot reach the relay now, and no try can: offline at once, until a network is back.
                networkJob?.cancel()
                disconnect("no network")
                _state.value = SessionState.Offline("no network", null)
            }
            // Nobody reports any more (the app left the screen): the session's own waits again. A try on
            // the network that came goes with the reports; offline with none planned (it waited for a
            // network, or for that try), the next wait starts now.
            PhoneNetwork.Unknown -> {
                networkJob?.cancel()
                val offline = _state.value as? SessionState.Offline
                if (offline != null && timerJob?.isActive != true) scheduleRetry(offline.reason)
            }
            is PhoneNetwork.Up -> when (_state.value) {
                // Back, another network, or this one reaches the internet now.
                is SessionState.Offline -> if (before != now) tryOnNetworkSoon()
                // The socket is on the network it was opened on; on another one it may be dead without a sign.
                SessionState.Connecting, SessionState.Authenticating, SessionState.Ready -> when (socketNetwork) {
                    null -> socketNetwork = now.id
                    now.id -> Unit
                    else -> tryOnNetworkSoon()
                }
                else -> Unit
            }
        }
    }

    /** A try on the network that came: after a random moment, not sooner than [NETWORK_TRY_GAP_MS] after the last one. */
    private fun tryOnNetworkSoon() {
        if (networkJob?.isActive == true) return
        val gen = generation
        val gap = lastNetworkTry?.let { NETWORK_TRY_GAP_MS - it.elapsedNow().inWholeMilliseconds }?.coerceAtLeast(0) ?: 0
        val waitMs = gap + random.nextLong(NETWORK_SPREAD_MS + 1)
        networkJob = scope.launch {
            delay(waitMs)
            inbox.trySend(Msg.NetworkTry(gen))
        }
    }

    private fun tryOnNetwork() {
        val now = network as? PhoneNetwork.Up ?: return
        if (!running || _state.value is SessionState.NotMember) return
        if (_state.value !is SessionState.Offline) {
            if (socketNetwork == now.id) return
            disconnect("the phone changed networks")
        }
        timerJob?.cancel()
        lastNetworkTry = timeSource.markNow()
        attempt = 0
        connect()
    }

    private fun failPending(reason: String) {
        pendingOk.forEach { (id, deferred) ->
            pendingEvents[id]?.let { deferred.complete(PublishResult(it, false, reason)) }
        }
        pendingOk.clear()
        pendingEvents.clear()
        pendingDeadlines.clear()
        eventRetries.clear()
        subRetries.clear()
    }

    private fun onFrame(text: String) {
        when (val frame = RelayFrame.parse(text) ?: return) {
            is RelayFrame.Auth -> {
                if (_state.value != SessionState.Authenticating && _state.value != SessionState.Ready) return
                val gen = generation
                val template = CommunityEventTemplates.auth(endpoint.relayUrl, frame.challenge, clock.nowSeconds())
                // The user may have to approve it in Amber: the relay's time to answer starts after that.
                expectAuthWithin(maxOf(authChallengeTimeoutMs, SIGNER_WAIT_MS))
                scope.launch {
                    val answer = runCatching { signer.sign(template) }.fold(
                        onSuccess = { Msg.AuthSigned(gen, it) },
                        onFailure = { Msg.AuthSignFailed(gen, "the sign-in was not signed", signerProblemOf(it)) },
                    )
                    inbox.trySend(answer)
                }
            }
            is RelayFrame.Ok -> {
                if (frame.eventId == authEventId) {
                    authEventId = null
                    timerJob?.cancel()
                    when {
                        frame.accepted -> onAuthenticated()
                        relayReasonPrefix(frame.message) == "restricted" -> {
                            running = false
                            _state.value = SessionState.NotMember(frame.message)
                            disconnect(frame.message)
                        }
                        else -> {
                            disconnect(frame.message)
                            scheduleRetry(frame.message.ifBlank { "sign-in refused" })
                        }
                    }
                    return
                }
                if (!frame.accepted &&
                    retryLater(frame.message, eventRetries, frame.eventId, MAX_EVENT_RETRY_WAIT_SECONDS, pendingDeadlines[frame.eventId]) { gen -> Msg.Resend(gen, frame.eventId) }
                ) {
                    return
                }
                eventRetries.remove(frame.eventId)
                pendingDeadlines.remove(frame.eventId)
                val deferred = pendingOk.remove(frame.eventId) ?: return
                val event = pendingEvents.remove(frame.eventId) ?: return
                deferred.complete(PublishResult(event, frame.accepted, frame.message))
            }
            is RelayFrame.Event -> {
                val sub = subs[frame.subscriptionId] ?: return
                if (!accepts(frame.event)) return
                sub.out(SubscriptionItem.Event(frame.event))
            }
            is RelayFrame.Eose -> {
                subRetries.remove(frame.subscriptionId)
                subs[frame.subscriptionId]?.out?.invoke(SubscriptionItem.Eose)
            }
            is RelayFrame.Closed -> {
                val id = frame.subscriptionId
                if (id in subs && retryLater(frame.reason, subRetries, id, MAX_RATE_LIMIT_WAIT_SECONDS) { gen -> Msg.Resubscribe(gen, id) }) return
                subRetries.remove(id)
                subs.remove(id)?.out?.invoke(SubscriptionItem.Closed(frame.reason))
            }
            is RelayFrame.Notice -> Unit
        }
    }

    /**
     * For a `rate-limited:` answer, schedules [again] after the wait the relay names, unless that
     * wait is longer than [maxWaitSeconds], [key] was retried [MAX_RATE_LIMIT_RETRIES] times, or
     * the resend and the relay's answer would come after [deadline], when the sender stops waiting.
     * A random extra second spreads the requests the relay refused together.
     */
    private fun retryLater(
        reason: String,
        retries: HashMap<String, Int>,
        key: String,
        maxWaitSeconds: Long,
        deadline: TimeMark? = null,
        again: (Int) -> Msg,
    ): Boolean {
        if (relayReasonPrefix(reason) != "rate-limited") return false
        val tries = retries[key] ?: 0
        val seconds = RETRY_IN.find(reason)?.groupValues?.get(1)?.toLongOrNull() ?: 1
        if (tries >= MAX_RATE_LIMIT_RETRIES || seconds > maxWaitSeconds || !pendingOrOpen(key)) return false
        val waitMs = seconds.coerceAtLeast(1) * 1000 + Random.nextLong(1_000)
        if (deadline != null && (deadline - (waitMs + ANSWER_MARGIN_MS).milliseconds).hasPassedNow()) return false
        retries[key] = tries + 1
        val gen = generation
        scope.launch {
            delay(waitMs)
            inbox.trySend(again(gen))
        }
        return true
    }

    private fun pendingOrOpen(key: String): Boolean = key in pendingEvents || key in subs

    private fun onAuthenticated() {
        attempt = 0
        signIns++
        _state.value = SessionState.Ready
        subs.forEach { (id, sub) -> socket?.send(ClientFrames.req(id, sub.filters)) }
    }

    private fun accepts(event: CommunityEvent): Boolean {
        if (event.kind in CommunityKinds.RELAY_SIGNED && event.pubkey != relayPubkey) return false
        return runCatching { verifier.verify(event) }.getOrDefault(false)
    }

    private fun newSubscriptionId(): String =
        "c" + Random.nextLong().toULong().toString(16) + Random.nextInt().toUInt().toString(16)
}

/** Waits before a subscription the relay ended is asked for again ([CommunitySession.follow]). */
internal val FOLLOW_WAITS_SECONDS = listOf(5L, 15L, 30L, 60L)

/** Reasons (NIP-01 prefixes) that would only be repeated: the relay does not want this request. */
private val REFUSALS = setOf("restricted", "auth-required", "blocked", "invalid", "unsupported")

private const val MAX_RATE_LIMIT_RETRIES = 3
private const val MAX_RATE_LIMIT_WAIT_SECONDS = 10L

/** Two retries of this wait still fit in [CommunitySession.publish]'s 15 seconds. */
private const val MAX_EVENT_RETRY_WAIT_SECONDS = 5L

/** Time left for the relay's answer to a resent event before its sender stops waiting. */
private const val ANSWER_MARGIN_MS = 2_000L
private val RETRY_IN = Regex("""retry in (\d+)\s*s""")

/** The most a session waits, at random, before it connects on a network that came. */
internal const val NETWORK_SPREAD_MS = 750L

/** A network that comes and goes brings on at most one try in this time. */
internal const val NETWORK_TRY_GAP_MS = 5_000L

/** Longer than any signer waits for its user (the app gives Amber two minutes), so the signer's own answer comes first. */
internal const val SIGNER_WAIT_MS = 130_000L

private fun signerProblemOf(e: Throwable): SignerProblem? = when (e) {
    is SignerNoAnswerException -> SignerProblem.NO_ANSWER
    is SignerRefusedException -> SignerProblem.REFUSED
    else -> null
}
