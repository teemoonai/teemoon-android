package ai.teemoon.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.PendingIntent
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry

// allow(fixed-wait): moved from UserJourneysTest; a phone's own animations have no idle signal
fun settle(ms: Long) = Thread.sleep(ms)
fun passTime() = Unit
fun closePopup() = Espresso.pressBack()
fun onlyOnADevice(@Suppress("UNUSED_PARAMETER") reason: String) = Unit
fun tapNotification(open: PendingIntent) = open.send()
const val homeBarDp = 24
const val pullSecondsToWatch = 30

private fun shell(command: String): String = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    .let { out -> ParcelFileDescriptor.AutoCloseInputStream(out).bufferedReader().use { it.readText() } }
fun forgetAppLog() { shell("logcat -c") }
fun appLog(): List<String> = shell("logcat -d -s teemoon").lines()

fun testAsset(path: String): ByteArray = InstrumentationRegistry.getInstrumentation().context.assets.open(path).use { it.readBytes() }

object TheBrowser {
    private val ua get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    fun forget() = ua.executeShellCommand("am force-stop org.chromium.webview_shell").close()

    fun opensAt(host: String): Boolean {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline && host !in shows()) settle(300)
        return host in shows()
    }

    fun shows(): String {
        val out = StringBuilder()
        fun walk(n: AccessibilityNodeInfo?) { if (n == null) return; n.text?.let { out.append(it).append('\n') }; for (i in 0 until n.childCount) walk(n.getChild(i)) }
        ua.serviceInfo = ua.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        ua.windows.filter { it.root?.packageName != InstrumentationRegistry.getInstrumentation().targetContext.packageName }.forEach { walk(it.root) }
        return out.toString()
    }
}
