package app.amphora.sdk.logs

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticReportTest {
    @Test
    fun `formats metadata, non-default settings, and deduplicated error lines`() {
        val log = """
            amphora: session 20261203-170131-redalert · RedAlert
            amphora: runtime amphora-wine-11.0-c4dbaf0e8bdf-fex-727948a-gfx-4ba60615
            amphora: desktop 1280x720 scale=fit dpi=96 frameRate=screen
            amphora: env WINEPREFIX=/data/user/0/app.amphora/files/amphora/prefixes/p1  [engine]
            amphora: env WINEDLLOVERRIDES=d3d11=n;dxgi=n;icu=  [WINEDLLOVERRIDES]
            amphora: env WINEFSYNC=1  [wine.sync]
            amphora: env FEX_TSOENABLED=0  [fex.tso]
            amphora: DXVK_CONFIG dxvk.numCompilerThreads = 4  [d3d.compilerThreads]
            amphora: DXVK_CONFIG d3d11.samplerAnisotropy = 16  [d3d.anisotropy]
            00e8:fixme:ntdll:NtQuerySystemInformation stub noise
            014c:err:module:find_forwarded_export module not found for forward 'icuuc68.u_charsToUChars_68'
            0150:err:module:find_forwarded_export module not found for forward 'icuuc68.u_charsToUChars_68'
            00e8:err:mscoree:CLRRuntimeInfo_GetRuntimeHost Wine Mono is not installed
            amphora: wine exited with code 1
        """.trimIndent()

        val report = DiagnosticReport.format(
            logText = log,
            recipeId = "2026.12-m3.18",
            deviceSummary = "Lenovo TB321FU (Adreno 830, Android 16)",
        )

        assertTrue(report.contains("- **Game:** RedAlert"))
        assertTrue(report.contains("- **Recipe:** `2026.12-m3.18`"))
        assertTrue(report.contains("- **Device:** Lenovo TB321FU (Adreno 830, Android 16)"))
        assertFalse("explorer exit code omitted", report.contains("Exit Code"))
        assertTrue(report.contains("`FEX_TSOENABLED=0` (`fex.tso`)"))
        assertTrue(report.contains("`DXVK_CONFIG: d3d11.samplerAnisotropy = 16` (`d3d.anisotropy`)"))
        assertFalse("engine env excluded", report.contains("WINEPREFIX"))
        assertFalse("engine-only WINEDLLOVERRIDES excluded", report.contains("WINEDLLOVERRIDES"))
        assertFalse("default env excluded", report.contains("WINEFSYNC=1"))
        assertFalse("default dxvk threads excluded", report.contains("numCompilerThreads"))
        assertFalse("fixme noise excluded", report.contains("NtQuerySystemInformation"))
        assertTrue("deduplicates across thread ids", report.contains("## Key Error Lines (2)"))
        assertTrue(report.contains("icuuc68.u_charsToUChars_68"))
        assertTrue(report.contains("Wine Mono is not installed"))
    }

    @Test
    fun `prioritizes fatal crash lines and keeps tail errors when capped`() {
        val noise = (1..40).joinToString("\n") { i -> "0100:err:ntoskrnl:noise_$i failed" }
        val crash =
            "wine: Unhandled page fault on write access to 00000010 at address 00401000 (thread 00ec), " +
                "starting debugger..."
        val log = "$noise\n$crash"
        val capped = DiagnosticReport.format(log, maxErrorLines = 10)
        assertTrue(capped.contains("## Key Error Lines (10)"))
        assertTrue(capped.contains("Showing 10 of 41 unique error lines."))
        assertTrue("fatal crash prioritized", capped.contains("starting debugger..."))
        assertTrue("tail error preserved", capped.contains("noise_40"))
        assertFalse("early noise dropped before tail", capped.contains("noise_1 "))

        val clean = DiagnosticReport.format(
            "amphora: session 20261203-170000-ok · Ok\namphora: wine exited with code 0",
        )
        assertTrue(clean.contains("- None (all defaults)"))
        assertTrue(clean.contains("## Key Error Lines (0)\nNone."))
    }
}
