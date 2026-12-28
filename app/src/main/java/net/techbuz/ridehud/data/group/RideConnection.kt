package net.techbuz.ridehud.data.group

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.techbuz.ridehud.data.map.online.NetworkState
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.atomic.AtomicInteger

internal sealed interface ConnectionEnd {
    // The server closed it, with one of the codes of the contract.
    class Closed(val code: Int) : ConnectionEnd

    // The server or this phone's sign-in did not let it open.
    class Refused(val why: RideFailure) : ConnectionEnd

    // No signal, a server update, or an answer that cannot be true.
    data object Lost : ConnectionEnd
}

// Goes on at once when Android reports a network, because waiting any longer would be pointless.
internal suspend fun StateFlow<NetworkState>.waitForNetwork(atMostMs: Long) {
    withTimeoutOrNull(atMostMs) { drop(1).first { it.online } }
}

// One connection from opening to its end. Each has its own queue, so nothing from a replaced one can arrive late.
internal class RideConnection(private val client: RideServerClient, private val network: StateFlow<NetworkState>) {
    private sealed interface Signal {
        data object Opened : Signal

        class Text(val text: String) : Signal

        class Ended(val end: ConnectionEnd) : Signal
    }

    // [onEvent] answers false when the event cannot be true. Without a hello the phone knows nothing, so it then starts again.
    suspend fun run(rideId: RideId, onEvent: suspend (RideEvent) -> Boolean): ConnectionEnd = coroutineScope {
        val signals = Channel<Signal>(Channel.UNLIMITED)
        val heard = AtomicInteger()
        val socket = when (val opened = client.openLive(rideId, Listener(signals, heard))) {
            is RideResult.Failed -> return@coroutineScope ConnectionEnd.Refused(opened.why)
            is RideResult.Done -> opened.value
        }
        val pings = launch(start = CoroutineStart.LAZY) { keepAlive(socket, heard, signals) }
        var isOpen = false
        var hasHello = false
        try {
            for (signal in signals) {
                when (signal) {
                    Signal.Opened -> {
                        isOpen = true
                        pings.start()
                    }
                    is Signal.Text -> {
                        val event = RideEvent.parse(signal.text)
                        // It is always the first event. Later ones that the phone cannot read are from a newer server.
                        if (!hasHello && event !is RideEvent.Hello) return@coroutineScope ConnectionEnd.Lost
                        hasHello = true
                        if (event != null && !onEvent(event)) return@coroutineScope ConnectionEnd.Lost
                    }
                    is Signal.Ended -> return@coroutineScope signal.end
                }
            }
            ConnectionEnd.Lost
        } finally {
            pings.cancel()
            // Closing tells the server at once that this phone is gone. Before it is open there is nobody to tell.
            if (!isOpen || !socket.close(CLOSE_NORMAL, null)) socket.cancel()
        }
    }

    // The server takes a leader for gone after 15 minutes without a "ping", and a dead connection looks open to the phone until it asks.
    private suspend fun keepAlive(socket: WebSocket, heard: AtomicInteger, signals: SendChannel<Signal>) {
        var before = 0
        while (true) {
            // The first round waits for the hello, every other one for the "pong".
            delay(ANSWER_WAIT_MS)
            if (heard.get() == before) {
                signals.trySend(Signal.Ended(ConnectionEnd.Lost))
                return
            }
            network.waitForNetwork(PING_EVERY_MS)
            before = heard.get()
            socket.send("ping")
        }
    }

    private class Listener(private val signals: SendChannel<Signal>, private val heard: AtomicInteger) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            signals.trySend(Signal.Opened)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            heard.incrementAndGet()
            if (text != "pong") signals.trySend(Signal.Text(text))
        }

        // The TCP connection may stay open for some seconds longer, so this does not wait for onClosed.
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            signals.trySend(Signal.Ended(ConnectionEnd.Closed(code)))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            signals.trySend(Signal.Ended(if (response == null || response.code == SWITCHING_PROTOCOLS) ConnectionEnd.Lost else ConnectionEnd.Refused(response.failure())))
        }
    }

    companion object {
        private const val CLOSE_NORMAL = 1000
        private const val SWITCHING_PROTOCOLS = 101

        // Together less than the 5 minutes of the contract.
        const val PING_EVERY_MS = 4 * 60_000L
        const val ANSWER_WAIT_MS = 30_000L
    }
}
