// Android-only, test-only (1.2.2): the process-start path under MainThreadDiskGuard, on the JVM.
//
// A device run of the 1.2.2 line died at app start in every test: TeemoonApplication.onCreate opened a preferences file
// on the main thread, and the instrumented runner's guard fails the run on that. The cloud gate had no test that started
// the real application under the guard, so it stayed green. This is that test: Robolectric creates TeemoonApplication
// and runs its onCreate before the test, as a phone does before the first test, and the rule then sets the guard's
// policy and drains the looper, as TeemoonTestRunner.callApplicationOnCreate does.
package ai.teemoon.app

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(MainThreadDiskRunner::class)
@Config(application = TeemoonApplication::class, shadows = [DiskAwareContextImpl::class])
class ProcessStartDiskTest {
    @get:Rule val mainThreadDisk = robolectricMainThreadDisk()

    @Test fun theApplicationStartsWithoutDiskWorkOnTheMainThread() {
        assertTrue("the real application must be the one under test", ApplicationProvider.getApplicationContext<android.content.Context>() is TeemoonApplication)
    }
}
