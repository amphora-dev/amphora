package app.amphora.sdk.logs

/**
 * Formats a concise, copy-pasteable Markdown diagnostic summary from a session
 * log: session metadata, device/recipe info, non-default settings, and up to
 * [DEFAULT_MAX_ERRORS] deduplicated error lines (excluding `fixme:` noise).
 */
public object DiagnosticReport {
    public const val DEFAULT_MAX_ERRORS: Int = 25

    private const val MAX_LINE_CHARS = 240
    private val sessionRegex = Regex("""^amphora:\s+session\s+(\S+)\s+·\s+(.+)$""")
    private val runtimeRegex = Regex("""^amphora:\s+runtime\s+(.+)$""")
    private val desktopRegex = Regex("""^amphora:\s+desktop\s+(.+)$""")
    private val exitRegex = Regex("""^amphora:\s+wine exited with code (-?\d+)""")
    private val failedRegex = Regex("""^amphora:\s+failed:\s+(.+)$""")
    private val envRegex = Regex("""^amphora:\s+env\s+([A-Za-z_][A-Za-z0-9_]*)=(.*?)\s+\[([^\]]+)]\s*$""")
    private val dxvkRegex =
        Regex("""^amphora:\s+(?:DXVK_CONFIG|dxvk\.conf)\s+([^=]+?)\s*=\s*(.*?)\s+\[([^\]]+)]\s*$""")
    private val threadPrefixRegex = Regex("""^[0-9a-fA-F]{4,}:""")
    private val errorLineRegex =
        Regex(
            """(?::err:|^err:|^E\s|^E\d{3,}:|\bfatal\b|exception|Failed assertion|STATUS_ACCESS_VIOLATION""" +
                """|Unhandled page fault|VK_ERROR_|can't create[^\n]*adapter|Failed to create[^\n]*device""" +
                """|^amphora:\s+failed:)""",
            RegexOption.IGNORE_CASE,
        )

    private val defaultEnv: Set<Pair<String, String>> = setOf(
        "WINEFSYNC" to "1",
        "WINE_AAUDIO_BUFFER" to "auto",
        "MESA_SHADER_CACHE_MAX_SIZE" to "1024M",
        "FEX_DISKCACHE" to "1",
        "WINEDEBUG" to "-all",
        "WINEDEBUG" to "-all,err+module,err+mscoree,err+vulkan",
        "MESA_SHADER_CACHE_DISABLE" to "false",
        "DXVK_LOG_LEVEL" to "none",
        "VKD3D_DEBUG" to "none",
        "FEX_SILENTLOG" to "1",
    )

    public fun format(
        logText: String,
        recipeId: String? = null,
        deviceSummary: String? = null,
        maxErrorLines: Int = DEFAULT_MAX_ERRORS,
    ): String {
        var session: String? = null
        var game: String? = null
        var runtime: String? = null
        var desktop: String? = null
        var exitCode: String? = null
        var failed: String? = null
        val overrides = ArrayList<String>()
        val uniqueErrors = LinkedHashMap<String, String>()

        for (raw in logText.lineSequence()) {
            val line = raw.trimEnd('\r').trim()
            if (line.isEmpty()) continue
            if (line.startsWith("amphora: ")) {
                sessionRegex.matchEntire(line)?.let {
                    session = it.groupValues[1]
                    game = it.groupValues[2]
                }
                runtimeRegex.matchEntire(line)?.let { runtime = it.groupValues[1] }
                desktopRegex.matchEntire(line)?.let { desktop = it.groupValues[1] }
                exitRegex.find(line)?.let { exitCode = it.groupValues[1] }
                failedRegex.matchEntire(line)?.let { failed = it.groupValues[1] }
                envRegex.matchEntire(line)?.let { m ->
                    val name = m.groupValues[1]
                    val value = m.groupValues[2]
                    val origin = m.groupValues[3]
                    if (origin != "engine" && origin != "wine.locale" && origin != "DXVK_CONFIG" &&
                        (name to value) !in defaultEnv
                    ) {
                        overrides += "`$name=$value` (`$origin`)"
                    }
                }
                dxvkRegex.matchEntire(line)?.let { m ->
                    val key = m.groupValues[1].trim()
                    val value = m.groupValues[2].trim()
                    val origin = m.groupValues[3]
                    if (key != "dxvk.numCompilerThreads" || value != "4") {
                        overrides += "`DXVK_CONFIG: $key = $value` (`$origin`)"
                    }
                }
            }
            if (!line.contains(":fixme:", ignoreCase = true) && errorLineRegex.containsMatchIn(line)) {
                val clipped = if (line.length > MAX_LINE_CHARS) line.take(MAX_LINE_CHARS - 1) + "…" else line
                val key = threadPrefixRegex.replaceFirst(clipped, "")
                uniqueErrors.putIfAbsent(key, clipped)
            }
        }

        val shownErrors = uniqueErrors.values.take(maxErrorLines.coerceAtLeast(0))
        return buildString {
            appendLine("# Amphora Diagnostic Report")
            appendLine()
            game?.let { appendLine("- **Game:** $it") }
            session?.let { appendLine("- **Session:** `$it`") }
            recipeId?.takeIf { it.isNotBlank() }?.let { appendLine("- **Recipe:** `$it`") }
            runtime?.let { appendLine("- **Runtime:** `$it`") }
            desktop?.let { appendLine("- **Desktop:** `$it`") }
            deviceSummary?.takeIf { it.isNotBlank() }?.let { appendLine("- **Device:** $it") }
            exitCode?.let { appendLine("- **Exit Code:** `$it`") }
            failed?.let { appendLine("- **Failure:** $it") }

            appendLine()
            appendLine("## Non-default Settings")
            if (overrides.isEmpty()) {
                appendLine("- None (all defaults)")
            } else {
                overrides.forEach { appendLine("- $it") }
            }

            appendLine()
            appendLine("## Key Error Lines (${shownErrors.size})")
            if (shownErrors.isEmpty()) {
                appendLine("None.")
            } else {
                appendLine("```text")
                shownErrors.forEach { appendLine(it) }
                appendLine("```")
                if (uniqueErrors.size > shownErrors.size) {
                    appendLine("_Showing first ${shownErrors.size} of ${uniqueErrors.size} unique error lines._")
                }
            }
        }.trimEnd() + "\n"
    }
}
