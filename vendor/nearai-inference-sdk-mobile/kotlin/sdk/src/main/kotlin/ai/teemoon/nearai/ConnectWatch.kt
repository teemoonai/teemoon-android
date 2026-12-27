package ai.teemoon.nearai

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket
import kotlin.time.Duration

internal class ConnectWatch(private val scope: CoroutineScope, private val limit: Duration) {
    private val state = AtomicInteger(CONNECTING)
    private val lock = Any()
    private var sockets = listOf<Socket>()
    private var aborted = false

    @Volatile
    var replacementExpired = false
        private set

    // Use real time, whatever dispatcher the caller runs on.
    private val timer: Job = scope.launch(Dispatchers.Default) {
        delay(limit)
        if (state.compareAndSet(CONNECTING, EXPIRED)) closeSockets()
    }

    val expired: Boolean get() = state.get() == EXPIRED

    val connecting: Boolean get() = state.get() != CONNECTED

    fun connected() {
        if (!state.compareAndSet(CONNECTING, CONNECTED)) throw SocketTimeoutException("connecting ran past its limit")
        timer.cancel()
    }

    fun handshaking(raw: Socket, tls: SSLSocket) {
        val replacement = state.get() == CONNECTED
        val refused = synchronized(lock) {
            sockets = listOf(raw, tls)
            aborted || expired
        }
        if (refused) {
            closeSockets()
            throw SocketTimeoutException("connecting ran past its limit")
        }
        if (!replacement) return
        val own = scope.launch(Dispatchers.Default) {
            delay(limit)
            replacementExpired = true
            closeSockets()
        }
        tls.addHandshakeCompletedListener { own.cancel() }
    }

    fun abort() {
        timer.cancel()
        synchronized(lock) { aborted = true }
        if (state.get() == CONNECTING) closeSockets()
    }

    private fun closeSockets() {
        for (socket in synchronized(lock) { sockets }) try { socket.close() } catch (e: IOException) { }
    }

    companion object {
        private const val CONNECTING = 0
        private const val CONNECTED = 1
        private const val EXPIRED = 2
        private val onThisThread = ThreadLocal<ConnectWatch?>()

        val current: ConnectWatch? get() = onThisThread.get()

        inline fun <T> during(watch: ConnectWatch, block: () -> T): T {
            set(watch)
            try { return block() } finally { set(null) }
        }

        fun set(watch: ConnectWatch?) = if (watch == null) onThisThread.remove() else onThisThread.set(watch)
    }
}
