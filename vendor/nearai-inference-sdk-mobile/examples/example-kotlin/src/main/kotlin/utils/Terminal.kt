package ai.teemoon.nearai.examples.utils

import android.content.Context

/**
 * What a terminal gives a program, for programs that run inside an app: environment variables and standard output.
 * Each example is an extension of it, so the `println` in an example is this one and prints to the app's screen.
 */
class Terminal(val context: Context, private val environment: Map<String, String>, private val write: (String) -> Unit) {
    fun print(text: Any?) = write(text.toString())

    fun println(text: Any? = "") = write("$text\n")

    /** An environment variable. An empty one counts as unset. */
    fun variable(name: String): String? = environment[name]?.ifEmpty { null }
}

/** Reads `NAME=value` lines, as `env` prints them. */
fun parseEnvironment(text: String): Map<String, String> =
    text.lines().filter { '=' in it }.associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
