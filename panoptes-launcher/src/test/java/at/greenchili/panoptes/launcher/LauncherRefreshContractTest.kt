package at.greenchili.panoptes.launcher

import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Paths

class LauncherRefreshContractTest {
    @Test fun slowLocalhostDoesNotQueueUnboundedRefreshes() {
        val source = MainQuelle.roh().replace("\r\n", "\n") // Windows-Checkout (autocrlf) wie LF lesen
        assertTrue(source.contains("internal val refreshInFlight = AtomicBoolean(false)"))
        assertTrue(source.contains("if (!refreshInFlight.compareAndSet(false, true)) return"))
        assertTrue(source.contains("finally {\n                refreshInFlight.set(false)"))
    }
}
