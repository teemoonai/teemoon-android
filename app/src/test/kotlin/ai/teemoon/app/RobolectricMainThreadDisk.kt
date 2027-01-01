// Android-only, test-only (1.2.2): MainThreadDiskGuard for the Robolectric suite.
package ai.teemoon.app

import android.os.Looper
import android.os.StrictMode
import java.io.File
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import org.junit.runners.model.FrameworkMethod
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.internal.bytecode.InstrumentationConfiguration
import org.robolectric.internal.bytecode.Interceptor
import org.robolectric.internal.bytecode.MethodRef
import org.robolectric.internal.bytecode.MethodSignature
import org.robolectric.shadows.ShadowContextImpl
import org.robolectric.util.Function
import org.robolectric.util.ReflectionHelpers

/** The Robolectric form of [MainThreadDiskRule]: the test thread is the main thread, and the main looper is drained before the check. */
fun robolectricMainThreadDisk(): MainThreadDiskRule =
    MainThreadDiskRule(onMain = { it() }, drain = { Shadows.shadowOf(Looper.getMainLooper()).idle() })

/**
 * What the instrumented runner does at process start, on the JVM (TeemoonTestRunner.callApplicationOnCreate): the
 * application's onCreate has already run under the app's own policy (Robolectric creates the application before the
 * test, as a phone does before the first test), then the guard's policy replaces it. StrictMode hands a main-thread
 * violation to the listener from a posted message, so one made in onCreate reaches the policy set AFTER it: that is how
 * a device run dies on disk work in Application.onCreate, and how [MainThreadDiskRule] sees it here when the looper is
 * drained. A test class that names the real application (`@Config(application = TeemoonApplication::class)`) and runs
 * under [MainThreadDiskRunner] with this rule is the process-start check.
 */

/**
 * The JVM has no BlockGuard in java.io, so plain Robolectric reports only what the framework reports by hand (SQLite,
 * SharedPreferences' wait for its load). This runner closes the gap for the app's own code and for the one framework
 * call the app start makes:
 *
 * - the app's classes (`ai.teemoon.`, tests left out) are instrumented, and their calls to java.io.File's disk methods,
 *   kotlin.io's file helpers and java.nio.file.Files go through [DiskCalls], which reports to the thread's BlockGuard
 *   policy exactly as libcore does on a phone (read or write), then makes the call;
 * - `ContextImpl.ensurePrivateDirExists` reports a read ([DiskAwareContextImpl]): on a phone every directory getter
 *   (filesDir, noBackupFilesDir, getDatabasePath …) and the first getSharedPreferences of a name check that the directory
 *   exists on the caller's thread, through a java.io.File call inside the framework that the JVM cannot see.
 *
 * What it still cannot see: a stream opened by its constructor (FileInputStream, FileOutputStream, RandomAccessFile:
 * Robolectric intercepts method calls, not `new`), and file work inside a library (okio, Room's own files). A device run
 * sees those.
 */
class MainThreadDiskRunner(testClass: Class<*>) : RobolectricTestRunner(testClass) {
    override fun findInterceptors(): Collection<Interceptor> = super.findInterceptors() + DiskCalls()

    override fun createClassLoaderConfig(method: FrameworkMethod): InstrumentationConfiguration {
        val builder = InstrumentationConfiguration.Builder(super.createClassLoaderConfig(method))
        builder.addInstrumentedPackage("ai.teemoon.").addInstrumentedPackage("ai.near.")
        // A test's own file work (a fixture written in @Before) is the test thread's, which only Robolectric makes the
        // main thread; on a device it is the instrumentation thread. The guard's own classes are left alone too.
        val tests = """ai\.teemoon\..*(Test|Tests|TestKt)(\$.*)?|ai\.teemoon\.app\.(DiskCalls|DiskAwareContextImpl|MainThreadDisk|ComposeDispatcherRelease).*"""
        builder.setDoNotInstrumentClassRegex(listOfNotNull(builder.classesToNotInstrumentRegex?.let { "($it)" }, "($tests)").joinToString("|"))
        return builder.build()
    }
}

/** The disk calls of instrumented classes: each reports to BlockGuard (StrictMode's hook), then runs. Loaded again inside the sandbox by Robolectric. */
class DiskCalls : Interceptor(
    *(FILE_READS + FILE_WRITES).map { MethodRef(File::class.java, it) }.toTypedArray(),
    *(KOTLIN_READS + KOTLIN_WRITES).map { MethodRef("kotlin.io.FilesKt", it) }.toTypedArray(),
    MethodRef(java.nio.file.Files::class.java, "*"),
) {
    override fun handle(signature: MethodSignature): Function<Any, Any>? = null

    override fun getMethodHandle(methodName: String, type: MethodType): MethodHandle {
        val lookup = MethodHandles.lookup()
        // File's are instance methods (the receiver leads the call site's type); the other two classes' are static
        val isFile = type.parameterCount() > 0 && type.parameterType(0) == File::class.java && (methodName in FILE_READS || methodName in FILE_WRITES) &&
            runCatching { File::class.java.getMethod(methodName, *type.dropParameterTypes(0, 1).parameterArray()) }.isSuccess
        val (target, write) = when {
            isFile -> lookup.findVirtual(File::class.java, methodName, type.dropParameterTypes(0, 1)) to (methodName in FILE_WRITES)
            methodName in KOTLIN_READS || methodName in KOTLIN_WRITES ->
                runCatching { lookup.findStatic(Class.forName("kotlin.io.FilesKt"), methodName, type) to (methodName in KOTLIN_WRITES) }
                    .getOrElse { lookup.findStatic(java.nio.file.Files::class.java, methodName, type) to !NIO_READ.containsMatchIn(methodName) }
            else -> lookup.findStatic(java.nio.file.Files::class.java, methodName, type) to !NIO_READ.containsMatchIn(methodName)
        }
        val report = lookup.findStatic(DiskCalls::class.java, if (write) "write" else "read", MethodType.methodType(Void.TYPE))
        return MethodHandles.foldArguments(target, report)
    }

    companion object {
        val FILE_READS = setOf("exists", "isFile", "isDirectory", "isHidden", "length", "lastModified", "list", "listFiles", "canRead", "canWrite",
            "canExecute", "getTotalSpace", "getFreeSpace", "getUsableSpace")
        val FILE_WRITES = setOf("mkdir", "mkdirs", "delete", "renameTo", "createNewFile", "setLastModified", "setReadOnly", "setReadable",
            "setWritable", "setExecutable")
        // walk*: the walk reads the directory when it is iterated, inside kotlin.io; asking for one is counted as the read
        val KOTLIN_READS = setOf("readText", "readBytes", "readLines", "forEachLine", "forEachBlock", "useLines", "walk", "walkTopDown", "walkBottomUp")
        val KOTLIN_WRITES = setOf("writeText", "writeBytes", "appendText", "appendBytes", "copyTo", "copyRecursively", "deleteRecursively")
        private val NIO_READ = Regex("^(read|exists|notExists|is|size|list|walk|find|lines|newInputStream|newBufferedReader|newDirectoryStream|getLastModifiedTime|getAttribute|getOwner|getPosixFilePermissions|getFileStore|probeContentType)")

        private val policy by lazy { Class.forName("dalvik.system.BlockGuard").getMethod("getThreadPolicy") }
        @JvmStatic fun read() { policy.invoke(null).let { it.javaClass.getMethod("onReadFromDisk").apply { isAccessible = true }.invoke(it) } }
        @JvmStatic fun write() { policy.invoke(null).let { it.javaClass.getMethod("onWriteToDisk").apply { isAccessible = true }.invoke(it) } }
    }
}

/**
 * The framework's check that an app directory exists, reported as the read it is on a phone (see [MainThreadDiskRunner]).
 * Every ContextImpl directory getter and the first getSharedPreferences of a name go through it, on the caller's thread.
 */
@Implements(className = ShadowContextImpl.CLASS_NAME)
class DiskAwareContextImpl : ShadowContextImpl() {
    companion object {
        @Implementation @JvmStatic protected fun ensurePrivateDirExists(file: File, mode: Int, gid: Int, xattr: String?): File {
            DiskCalls.read()
            return ReflectionHelpers.callStaticMethod(Class.forName(ShadowContextImpl.CLASS_NAME), "\$\$robo\$\$android_app_ContextImpl\$ensurePrivateDirExists",
                ReflectionHelpers.ClassParameter.from(File::class.java, file), ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, mode),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, gid), ReflectionHelpers.ClassParameter.from(String::class.java, xattr))
        }
    }
}
