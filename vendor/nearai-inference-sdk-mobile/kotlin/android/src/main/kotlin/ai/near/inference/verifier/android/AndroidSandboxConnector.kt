package ai.near.inference.verifier.android

import ai.near.inference.verifier.JsSandboxEngine
import ai.near.inference.verifier.PendingSandbox
import ai.near.inference.verifier.Sandbox
import ai.near.inference.verifier.SandboxConnector
import ai.near.inference.verifier.SandboxFacts
import ai.near.inference.verifier.SandboxFailure
import ai.near.inference.verifier.SandboxFeature
import ai.near.inference.verifier.SandboxIsolate
import ai.near.inference.verifier.VerifierEngine
import android.content.Context
import android.os.Looper
import android.webkit.WebView
import androidx.javascriptengine.EvaluationFailedException
import androidx.javascriptengine.EvaluationResultSizeLimitExceededException
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.IsolateTerminatedException
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.MemoryLimitExceededException
import androidx.javascriptengine.SandboxDeadException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** One engine per process. The first call is slow, so call `warmUp` early and off the main thread. */
public object AndroidVerifierEngine {
    @Volatile private var shared: VerifierEngine? = null

    /** Never blocks and never touches the sandbox. */
    @JvmStatic
    public fun create(context: Context): VerifierEngine = shared ?: synchronized(this) {
        shared ?: VerifierEngine.of(JsSandboxEngine.create(AndroidSandboxConnector.of(context.applicationContext))).also { shared = it }
    }
}

internal class AndroidSandboxConnector private constructor(private val context: Context) : SandboxConnector {
    companion object {
        @JvmSynthetic
        internal fun of(context: Context) = AndroidSandboxConnector(context)
    }

    override fun facts(): SandboxFacts {
        val webView = WebView.getCurrentWebViewPackage()
        return SandboxFacts(JavaScriptSandbox.isSupported(), webView?.packageName, webView?.versionName)
    }

    override fun connect(): PendingSandbox = AndroidPendingSandbox(JavaScriptSandbox.createConnectedInstanceAsync(context))

    override fun isMainThread(): Boolean = Looper.getMainLooper().thread === Thread.currentThread()
}

private class AndroidPendingSandbox(private val future: Future<JavaScriptSandbox>) : PendingSandbox {
    override fun await(timeoutMillis: Long): Sandbox {
        val sandbox = try {
            future.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
        return AndroidSandbox(sandbox)
    }
}

private class AndroidSandbox(private val sandbox: JavaScriptSandbox) : Sandbox {
    override val features: Set<SandboxFeature> = SandboxFeature.entries.filter { sandbox.isFeatureSupported(platformName(it)) }.toSet()

    override fun createIsolate(maxHeapBytes: Long, maxEvaluationReturnBytes: Int): SandboxIsolate {
        val parameters = IsolateStartupParameters()
        parameters.maxHeapSizeBytes = maxHeapBytes
        parameters.maxEvaluationReturnSizeBytes = maxEvaluationReturnBytes
        return AndroidIsolate(sandbox.createIsolate(parameters))
    }

    override fun classify(failure: Throwable): SandboxFailure = when (failure) {
        is MemoryLimitExceededException -> SandboxFailure.MEMORY_LIMIT
        is SandboxDeadException -> SandboxFailure.SANDBOX_DEAD
        is IsolateTerminatedException -> SandboxFailure.ISOLATE_TERMINATED
        is EvaluationResultSizeLimitExceededException -> SandboxFailure.RESULT_TOO_LARGE
        is EvaluationFailedException -> SandboxFailure.EVALUATION_FAILED
        else -> SandboxFailure.UNKNOWN
    }

    override fun close() = sandbox.close()

    private fun platformName(feature: SandboxFeature): String = when (feature) {
        SandboxFeature.WASM_COMPILATION -> JavaScriptSandbox.JS_FEATURE_WASM_COMPILATION
        SandboxFeature.PROVIDE_CONSUME_ARRAY_BUFFER -> JavaScriptSandbox.JS_FEATURE_PROVIDE_CONSUME_ARRAY_BUFFER
        SandboxFeature.PROMISE_RETURN -> JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN
        SandboxFeature.ISOLATE_MAX_HEAP_SIZE -> JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE
        SandboxFeature.ISOLATE_TERMINATION -> JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION
        SandboxFeature.EVALUATE_WITHOUT_TRANSACTION_LIMIT -> JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT
    }
}

private class AndroidIsolate(private val isolate: JavaScriptIsolate) : SandboxIsolate {
    override fun provide(name: String, bytes: ByteArray) {
        isolate.provideNamedData(name, bytes)
    }

    override fun evaluate(source: String): Future<String> = isolate.evaluateJavaScriptAsync(source)

    override fun close() = isolate.close()
}
