package ai.near.inference.examples

import ai.near.inference.examples.utils.Terminal
import ai.near.inference.examples.utils.describeError
import ai.near.inference.examples.utils.parseEnvironment
import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ExamplesState(val output: String = "", val isRunning: Boolean = false)

/** Runs one example at a time and collects what it prints. */
class ExamplesViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(ExamplesState())
    val state: StateFlow<ExamplesState> = _state.asStateFlow()

    private var running: Job? = null

    /**
     * The key typed on the screen. It is kept here, in memory, so that turning the phone keeps it, and not in saved
     * state, which leaves the process: closing the app drops it.
     */
    var apiKey by mutableStateOf("")

    fun run(name: String, environment: Map<String, String>) = start { execute(name, environment) }

    /** A program started with `run.sh`, which left the environment in the app's private storage. It is read once and deleted. */
    fun runFromTerminal(name: String) = start {
        val environment = withContext(Dispatchers.IO) {
            val file = File(getApplication<Application>().filesDir, "environment")
            val text = if (file.exists()) file.readText() else ""
            file.delete()
            parseEnvironment(text)
        }
        execute(name, environment)
    }

    fun stop() {
        running?.cancel()
    }

    private fun start(block: suspend () -> Unit) {
        val previous = running
        running = viewModelScope.launch {
            previous?.cancelAndJoin()
            _state.value = ExamplesState(isRunning = true)
            try {
                block()
            } finally {
                _state.update { it.copy(isRunning = false) }
            }
        }
    }

    private suspend fun execute(name: String, environment: Map<String, String>) {
        val log = LogcatLines(secret = environment["NEARAI_API_KEY"].orEmpty())
        val terminal = Terminal(getApplication(), environment) { text ->
            _state.update { it.copy(output = it.output + text) }
            log.write(text)
        }
        val status = try {
            val program = programs[name] ?: error("No example is named $name")
            // A program reads files and encrypts like any main function, so it does not run on the main thread.
            withContext(Dispatchers.Default) { terminal.program() }
            0
        } catch (e: TimeoutCancellationException) {
            // The program's own time limit: a failure, although it is a CancellationException too.
            terminal.println("Error: ${e.message}")
            1
        } catch (e: CancellationException) {
            terminal.println("Stopped.")
            log.write("exit 130\n")
            throw e
        } catch (e: Exception) {
            terminal.println("Error: ${describeError(e)}")
            1
        }
        log.write("exit $status\n")
    }
}

/** The output in logcat, in debug builds only, a line at a time and never with [secret] in it. */
private class LogcatLines(private val secret: String) {
    private val line = StringBuilder()

    fun write(text: String) {
        if (!BuildConfig.DEBUG) return
        line.append(text)
        while (true) {
            val end = line.indexOf("\n")
            if (end < 0) return
            val whole = line.substring(0, end)
            Log.i("nearai-example", if (secret.isEmpty()) whole else whole.replace(secret, "[NEARAI_API_KEY]"))
            line.delete(0, end + 1)
        }
    }
}
