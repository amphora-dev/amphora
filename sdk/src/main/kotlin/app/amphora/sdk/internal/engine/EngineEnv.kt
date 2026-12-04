package app.amphora.sdk.internal.engine

import app.amphora.sdk.engine.FexInfo
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.internal.session.FossilizeReplayer
import app.amphora.sdk.internal.session.SessionNetwork
import java.io.File

/**
 * Variables the engine owns for every Wine process of [prefixDir], whether a
 * session or the one-off prefix initialization; settings and user lines
 * cannot override them.
 */
internal fun engineEnv(
    paths: AmphoraPaths,
    runtime: InstalledRuntime,
    prefixDir: File,
    cacheDir: File? = null,
    recordShaders: Boolean = false,
): Map<String, String> = linkedMapOf<String, String>(
    "WINEPREFIX" to prefixDir.path,
    "LD_LIBRARY_PATH" to runtime.libraryPath.joinToString(":") { it.path },
    "HOME" to paths.home.path,
    // Proton's user name, so save paths under drive_c/users match Proton's.
    "USER" to "steamuser",
    "TMPDIR" to paths.tmp.path,
    // Prefix files are links into the runtime; the wineserver gives the prefix
    // its own copy before one is modified (12 §3.3).
    "WINE_COW_STORE" to runtime.dir.path,
    // Proton's fullscreen hack renders at the game's resolution and scales to the screen
    // inside the swapchain. Here the desktop has the game's size and the host scales the
    // layer (12 §3.1), so the swapchain must stay the one the driver made.
    "WINE_DISABLE_FULLSCREEN_HACK" to "1",
    // Host-maintained resolv.conf from Android LinkProperties so dnsapi.so works without libandroid.so.
    "WINE_ANDROID_RESOLV_CONF" to SessionNetwork.resolvFile(prefixDir).path,
).apply {
    runtime.manifest.mesa?.let {
        // Turnip, the one GPU driver (D4): Wine's display driver opens it instead of the
        // system's Vulkan driver.
        put("WINE_ANDROID_VULKAN_HAL", File(runtime.dir, it.vulkanDriver).path)
        if (it.wgl != null) {
            // Force Zink over Vulkan rather than allowing a silent fallback to softpipe.
            put("GALLIUM_DRIVER", "zink")
        }
        if (cacheDir != null) {
            put("MESA_SHADER_CACHE_DIR", cacheDir.path)
            // Mesa-DB packs compiled shaders into bounded DB parts while honoring
            // MESA_SHADER_CACHE_MAX_SIZE (unlike MESA_DISK_CACHE_SINGLE_FILE, which does not evict).
            put("MESA_DISK_CACHE_DATABASE", "1")
            runtime.manifest.fossilize?.takeIf { recordShaders }?.let { foz ->
                val layerFile = File(runtime.dir, foz.layer)
                if (layerFile.isFile) {
                    put("WINE_ANDROID_VULKAN_LAYER", layerFile.path)
                    put("FOSSILIZE_DUMP_PATH", FossilizeReplayer.recordPrefix(cacheDir).path)
                    val readOnly = FossilizeReplayer.readOnlyPoolPaths(cacheDir)
                    if (readOnly.isNotEmpty()) {
                        put("FOSSILIZE_DUMP_PATH_READ_ONLY", readOnly.joinToString(":"))
                    }
                }
            }
        }
    }
    if (cacheDir != null) {
        val dosCache = dosPath(cacheDir)
        if (runtime.manifest.vkd3d != null) put("VKD3D_SHADER_CACHE_PATH", dosCache)
        if (runtime.manifest.dxvk != null) put("DXVK_SHADER_CACHE_PATH", dosCache)
    }
    if (runtime.manifest.fex != null) {
        // FEX's defaults (Valve's, shipped in the runtime), as Proton sets it. FEX opens
        // the file from inside Windows, where a bare unix path would resolve against the
        // current drive (D: for a game), so it gets the Z: form.
        put("FEX_APP_CONFIG_LOCATION", dosPath(File(runtime.dir, FexInfo.CONFIG_DIR)) + "\\")
        if (cacheDir != null) {
            // Keep FEX's DiskCache in the per-game cache dir rather than userdata/AppData/Local
            // so clearing cache reclaims it cleanly; FEX requires a trailing backslash.
            put("FEX_DISKCACHEPATH", dosPath(File(cacheDir, "fex-emu")) + "\\")
        }
    }
    runtime.manifest.media?.let { media ->
        put("GST_PLUGIN_SYSTEM_PATH_1_0", File(runtime.dir, media.pluginDir).path)
        if (cacheDir != null) {
            put("WINE_GST_REGISTRY_DIR", cacheDir.path)
        }
    }
}

/**
 * DLL overrides the engine sets for every session, as Proton does for the
 * Direct3D implementations it puts into a prefix: native only, so a missing
 * file is an error instead of a silent fall back to Wine's own. Settings may
 * replace them (the WineD3D choices).
 */
internal fun engineDllOverrides(runtime: InstalledRuntime): Map<String, String> = linkedMapOf<String, String>().apply {
    for (info in listOfNotNull(runtime.manifest.dxvk, runtime.manifest.vkd3d)) {
        for (dll in info.dlls) put(dll, "n")
    }
    runtime.manifest.mesa?.wgl?.let { wgl ->
        if ("opengl32" in wgl.dlls) put("opengl32", "n")
    }
    // Wine builds `icu.dll` as a PE forwarder referencing `icuuc68.dll` / `icuin68.dll`.
    // Without those companion DLLs in the runtime, modern .NET 6+ apps load `icu.dll`
    // and abort on the missing forward target; disabling `icu` lets .NET fall back
    // cleanly to Win32 NLS until a runtime bundles ICU.
    val win64Dir = File(runtime.dir, "lib/wine/aarch64-windows")
    if (File(win64Dir, "icu.dll").isFile && !File(win64Dir, "icuuc68.dll").isFile) {
        put("icu", "")
    }
}

/** [file] as Windows sees it through the Z: drive every prefix maps to `/`. */
internal fun dosPath(file: File): String = "Z:" + file.absolutePath.replace('/', '\\')
