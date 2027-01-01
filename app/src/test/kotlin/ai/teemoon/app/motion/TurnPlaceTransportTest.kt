// 1.2.0 whole review, area 1 (the seal and send path), relayed by release 2026-12-09; also in 1.1.1: AppState.transportFor
// took the endpoint and model from the TURN but the key, auth header, params and effort from `selected` at build time.
// A self-hosted server's first send awaits its kind probe (FirstSendKindProbe.beforeSend, up to ~2 s) between the turn's
// start and the transport's build; a provider switch in that window sent the NEW provider's key to the FIRST provider's
// server, possibly over plain http. The transport now takes the turn's own place, and nothing on it reads `selected`.
//
// Wired as MainActivity wires a chat (provider read at send, app::credentialFor, app::transportFor); the probe window is
// the beforeSend seam, which switches the selection the way a tap on the Where sheet would while the probe runs.
package ai.teemoon.app.motion

import ai.teemoon.app.*
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import ai.teemoon.providers.Provider
import ai.teemoon.providers.SecretCipher
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class TurnPlaceTransportTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val dispatcher = StandardTestDispatcher()
    private lateinit var server: HttpServer
    /** Every header map a request to the home server carried, lower-cased names. */
    private val sent = CopyOnWriteArrayList<Map<String, String>>()

    /** The JVM has no AndroidKeyStore: the keys sit in the test's files dir as they are, which is all this test needs. */
    private object PlainCipher : SecretCipher {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(blob: ByteArray) = blob
    }

    @Before fun up() {
        Dispatchers.setMain(dispatcher)
        context.applicationInfo.nativeLibraryDir = context.cacheDir.path   // AppState reads it at construction; Robolectric leaves it null
        File(context.filesDir, "providers.json").delete()
        File(context.filesDir, "keys").deleteRecursively()
        context.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE).edit().clear().commit()
        // A home server in clear on loopback: it records the headers and answers one streamed line.
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                sent += ex.requestHeaders.entries.associate { (k, v) -> k.lowercase() to v.joinToString(",") }
                ex.requestBody.readBytes()
                val body = ("data: {\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"hi\"}}]}\n\n" +
                    "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n").toByteArray()
                ex.responseHeaders.add("Content-Type", "text/event-stream")
                ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
            }
            start()
        }
    }

    @After fun down() { server.stop(0); Dispatchers.resetMain() }

    private fun home(keyed: Boolean) = Provider(id = "home", name = "home box", endpoint = "http://127.0.0.1:${server.address.port}/v1",
        model = "gemma4:e4b", requiresAPIKey = keyed, equippedModels = listOf("gemma4:e4b"))

    /** Starts a turn on [a], switches to [b] while the probe is in flight, and returns the headers of what reached [a]'s server. */
    private fun sendThenSwitch(a: Provider, keyA: String, b: Provider, keyB: String): Map<String, String> {
        val app = AppState(context, keyCipher = PlainCipher)
        assertNull(app.addProvider(b, keyB)); assertNull(app.addProvider(a, keyA))
        app.select(a.id)
        val vm = ChatViewModel(provider = { app.providers.value.firstOrNull { it.id == app.selectedId.value } }, credential = app::credentialFor,
            makeTransport = app::transportFor, reasoningControl = app::reasoningControl,
            // the first-send kind probe's window: the user picks the other provider before the transport is built
            beforeSend = { app.select(b.id) })
        runTest(dispatcher) {
            vm.send("hello")
            repeat(2_000) {
                advanceUntilIdle()
                if (sent.isNotEmpty() && !vm.state.value.isStreaming) return@runTest
                Thread.sleep(5)
            }
            fail("no request reached the home server: streaming ${vm.state.value.isStreaming}, error ${vm.state.value.error}")
        }
        assertEquals("the selection did move during the probe", b.id, app.selectedId.value)
        assertEquals("one request, to the turn's own server", 1, sent.size)
        return sent.single()
    }

    @Test fun aKeyedHomeServerGetsItsOwnKeyNeverTheOneSelectedDuringTheProbe() {
        val headers = sendThenSwitch(home(keyed = true), "KA-home-key", Provider.fireworks.copy(id = "fw"), "KB-fireworks-key")
        assertFalse("the switched-to provider's key reached the home server: $headers", headers.values.any { "KB-fireworks-key" in it })
        assertEquals("Bearer KA-home-key", headers["authorization"])
    }

    @Test fun aKeylessHomeServerGetsNoKeyNeverTheOneSelectedDuringTheProbe() {
        val headers = sendThenSwitch(home(keyed = false), "", Provider.fireworks.copy(id = "fw"), "KB-fireworks-key")
        assertFalse("the switched-to provider's key reached the home server: $headers", headers.values.any { "KB-fireworks-key" in it })
        assertNull("a keyless server is sent no auth header", headers["authorization"])
    }
}
