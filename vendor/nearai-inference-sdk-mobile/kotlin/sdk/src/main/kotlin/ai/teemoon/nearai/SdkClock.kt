package ai.teemoon.nearai

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

@SdkClockApi
public interface SdkClock {
    public fun now(): Instant
    public fun monotonicNanos(): Long
    public suspend fun delay(duration: Duration)

    public suspend fun awaitMonotonic(nanos: Long) {
        while (true) {
            val left = nanos - monotonicNanos()
            if (left <= 0) return
            delay(left.nanoseconds)
        }
    }

    public companion object {
        @JvmField
        public val system: SdkClock = SystemClock()
    }
}

@RequiresOptIn(level = RequiresOptIn.Level.ERROR, message = "The SDK's clock is for tests: an app's environment runs on the device's clocks.")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.CONSTRUCTOR)
public annotation class SdkClockApi

internal class SystemClock(private val monotonic: () -> Long = MonotonicSource.device) : SdkClock {
    override fun now(): Instant = Instant.ofEpochMilli(System.currentTimeMillis())
    override fun monotonicNanos(): Long = monotonic()
    override suspend fun delay(duration: Duration) = kotlinx.coroutines.delay(duration)
}

internal object MonotonicSource {
    val device: () -> Long = choose(System.getProperty("java.runtime.name")) { Class.forName(it) }

    fun choose(runtime: String?, find: (String) -> Class<*>): () -> Long {
        if (runtime != "Android Runtime") return System::nanoTime
        return try {
            val method = find("android.os.SystemClock").getMethod("elapsedRealtimeNanos")
            val read = { method.invoke(null) as Long }
            read()
            read
        } catch (e: Exception) {
            System::nanoTime
        } catch (e: LinkageError) {
            System::nanoTime
        }
    }
}
