package app.amphora.sdk.engine

import kotlinx.serialization.Serializable

/**
 * `amphora-runtime.json` at the root of a runtime archive, written by
 * amphora-engine. The installer checks it against the [RuntimeArtifact] that
 * was asked for before the runtime is made visible.
 */
@Serializable
public data class RuntimeManifest(
    val format: Int,
    val name: String,
    val abi: String,
    val minSdk: Int,
    val wine: WineInfo,
    /** The x86 translator next to Wine's modules; null in runtimes without one. */
    val fex: FexInfo? = null,
    /** Direct3D 8 to 11 on Vulkan; null in runtimes without it. */
    val dxvk: D3dInfo? = null,
    /** Direct3D 12 on Vulkan (vkd3d-proton); null in runtimes without it. */
    val vkd3d: D3dInfo? = null,
    /** The GPU driver; null in runtimes that use the system's. */
    val mesa: MesaInfo? = null,
    /** Media decoding (GStreamer + FFmpeg); null in runtimes without it. */
    val media: MediaInfo? = null,
    /** Valve Fossilize Vulkan pipeline recorder and offline replayer; null when absent. */
    val fossilize: FossilizeInfo? = null,
    /** Paths relative to the runtime root. */
    val loader: String,
    val server: String,
    val libraryPath: List<String>,
    /** Files and bytes in the archive, excluding this manifest. */
    val files: Int,
    val bytes: Long,
) {
    public companion object {
        public const val FILE_NAME: String = "amphora-runtime.json"
        public const val FORMAT: Int = 1
    }
}

@Serializable
public data class WineInfo(val version: String, val commit: String, val upstreamTag: String, val archs: List<String>)

/**
 * A Direct3D implementation as amphora-engine built it, laid out as in
 * Proton: [dir]`/aarch64-windows` holds the DLLs x86_64 programs load
 * (ARM64EC), [dir]`/i386-windows` the 32-bit ones.
 */
@Serializable
public data class D3dInfo(
    val version: String,
    val commit: String,
    /** Relative to the runtime root. */
    val dir: String,
    /** Names without `.dll`. */
    val dlls: List<String>,
)

/**
 * Mesa's graphics components in the runtime: Turnip ([vulkanDriver], an Android
 * Vulkan HAL module opened directly by Wine's display driver) and optional
 * Mesa WGL ([wgl], PE `opengl32.dll` + `libgallium_wgl.dll` running Zink over
 * Vulkan).
 */
@Serializable
public data class MesaInfo(
    val version: String,
    /** Relative to the runtime root. */
    val vulkanDriver: String,
    /** Desktop OpenGL over Vulkan (Zink) PE DLLs; null in runtimes without OpenGL. */
    val wgl: WglInfo? = null,
)

/**
 * Mesa WGL PE DLLs laid out under [dir]`/aarch64-windows` (ARM64EC) and
 * [dir]`/i386-windows` (32-bit x86).
 */
@Serializable
public data class WglInfo(
    /** Relative to the runtime root. */
    val dir: String,
    /** Names without `.dll`. */
    val dlls: List<String>,
)

/**
 * FEX as amphora-engine built it: `libarm64ecfex.dll` (x86_64) and
 * `libwow64fex.dll` (32-bit x86) in `lib/wine/aarch64-windows`, their unix
 * libraries, and FEX's defaults in [CONFIG_DIR].
 */
@Serializable
public data class FexInfo(val version: String, val commit: String) {
    public companion object {
        /** Holds `Config.json`, relative to the runtime root. */
        public const val CONFIG_DIR: String = "share/fex-emu"
    }
}

/**
 * Media decoding components shipped in the runtime: GStreamer plugins under
 * [pluginDir] (including `gst-libav`) and shared LGPL FFmpeg libraries.
 */
@Serializable
public data class MediaInfo(
    val gstreamerVersion: String,
    val ffmpegVersion: String,
    /** GStreamer 1.0 plugin directory, relative to the runtime root. */
    val pluginDir: String = "lib/gstreamer-1.0",
)

/**
 * Valve Fossilize pipeline recorder ([layer], chained inside `wineandroid.drv`)
 * and offline pre-warmer ([replayer], run via `/system/bin/linker64` against Turnip).
 */
@Serializable
public data class FossilizeInfo(
    val commit: String,
    /** Relative to the runtime root. */
    val layer: String = "lib/libVkLayer_fossilize.so",
    /** Relative to the runtime root. */
    val replayer: String = "bin/fossilize-replay",
)
