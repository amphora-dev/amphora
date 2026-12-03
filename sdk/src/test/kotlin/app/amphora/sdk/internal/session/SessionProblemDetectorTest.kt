package app.amphora.sdk.internal.session

import android.app.ApplicationExitInfo
import app.amphora.sdk.session.SessionProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionProblemDetectorTest {
    @Test
    fun `maps only deterministic OS exit reasons and ignores normal or SDK-driven exits`() {
        assertEquals(
            SessionProblem.OutOfMemory,
            SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_LOW_MEMORY),
        )
        assertEquals(
            SessionProblem.NativeCrash,
            SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_CRASH_NATIVE),
        )
        assertEquals(
            SessionProblem.Anr,
            SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_ANR),
        )
        assertNull(SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_EXIT_SELF))
        assertNull(SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_SIGNALED))
        assertNull(SessionProblemDetector.detectFromExitReason(ApplicationExitInfo.REASON_USER_REQUESTED))
    }

    @Test
    fun `detects closed-set Wine fatal literals without guessing on clean logs`() {
        assertNull(
            SessionProblemDetector.detectFromLog(
                "amphora: wine started\nfsync: up and running.\namphora: desktop 1280x720\n",
            ),
        )
        assertEquals(
            SessionProblem.AppCrash,
            SessionProblemDetector.detectFromLog(
                "wine: Unhandled page fault on write access to 00000010 at address 00401000 " +
                    "(thread 00ec), starting debugger...\n",
            ),
        )
        assertEquals(
            SessionProblem.MissingDll,
            SessionProblemDetector.detectFromLog(
                "0100:err:module:import_dll Library d3dx9_43.dll " +
                    "(which is needed by L\"D:\\\\game.exe\") not found\n",
            ),
        )
        assertEquals(
            SessionProblem.MissingDll,
            SessionProblemDetector.detectFromLog(
                "014c:err:module:find_forwarded_export module not found for forward " +
                    "'icuuc68.u_charsToUChars_68'\n",
            ),
        )
        assertEquals(
            SessionProblem.MissingMono,
            SessionProblemDetector.detectFromLog(
                "00f0:err:mscoree:CLRRuntimeInfo_GetRuntimeHost Wine Mono is not installed\n",
            ),
        )
        assertEquals(
            SessionProblem.VulkanFailed,
            SessionProblemDetector.detectFromLog(
                "00a0:err:vulkan:load_vulkan failed to load libvulkan_freedreno.so\n",
            ),
        )
    }

    @Test
    fun `prefers root-cause missing runtime over downstream crash`() {
        val log = """
            00f0:err:mscoree:CLRRuntimeInfo_GetRuntimeHost Wine Mono is not installed
            wine: Unhandled exception 0xe0434352 at address 00401000 (thread 00f0), starting debugger...
        """.trimIndent()
        assertEquals(SessionProblem.MissingMono, SessionProblemDetector.detectFromLog(log))
    }
}
