package app.amphora.sdk.internal.session

import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionLockTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `missing lock file is not held and does not create the file`() {
        val file = File(temp.root, "sessions/current.lock")
        val lock = SessionLock(file)

        assertFalse(lock.heldByOther())
        assertFalse(file.exists())
    }

    @Test
    fun `a lock held in a child process reports alive until the process dies`() {
        val file = File(temp.root, "sessions/current.lock")
        val probe = SessionLock(file)

        val javaBin = File(System.getProperty("java.home"), "bin/java").path
        val cp = System.getProperty("java.class.path")
        // Keep stderr separate so JVM notices (e.g. JAVA_TOOL_OPTIONS) do not pollute stdout.
        val child =
            ProcessBuilder(javaBin, "-cp", cp, SessionLockHolder::class.java.name, file.path)
                .start()
        try {
            val ready =
                CompletableFuture
                    .supplyAsync { child.inputStream.bufferedReader().readLine() }
                    .get(5, TimeUnit.SECONDS)
            assertEquals("LOCKED", ready)
            assertTrue("held by child process", probe.heldByOther())

            child.destroyForcibly()
            assertTrue("child terminated", child.waitFor(5, TimeUnit.SECONDS))
            assertFalse("kernel released lock on SIGKILL", probe.heldByOther())
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
    }
}

/** Child JVM entry point used by [SessionLockTest] to exercise real cross-process fcntl locking. */
internal object SessionLockHolder {
    @JvmStatic
    fun main(args: Array<String>) {
        val lock = SessionLock(File(args[0]))
        lock.hold()
        assert(lock.isHeld)
        println("LOCKED")
        System.out.flush()
        Thread.sleep(60_000)
    }
}
