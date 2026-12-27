package ai.teemoon.app.sdkvectors

import org.junit.Assert

// What near.ai's shared SDK's own vector tests (CryptoTest.kt) use of kotlin.test, over JUnit 4: `copySdkVectorTests` in
// app/build.gradle.kts copies the file and points its imports here, so the device runs it as the SDK wrote them.
typealias Test = org.junit.Test
fun <T> assertEquals(expected: T, actual: T, message: String? = null) = Assert.assertEquals(message, expected, actual)
fun assertTrue(actual: Boolean, message: String? = null) = Assert.assertTrue(message, actual)
fun assertFalse(actual: Boolean, message: String? = null) = Assert.assertFalse(message, actual)
fun <T : Any> assertNotNull(actual: T?, message: String? = null): T { Assert.assertNotNull(message, actual); return actual!! }
fun assertNull(actual: Any?, message: String? = null) = Assert.assertNull(message, actual)
fun assertContentEquals(expected: ByteArray?, actual: ByteArray?, message: String? = null) = Assert.assertArrayEquals(message, expected, actual)
