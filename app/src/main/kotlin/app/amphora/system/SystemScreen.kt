package app.amphora.system

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.amphora.BuildConfig
import app.amphora.LocalAppGraph
import app.amphora.R
import app.amphora.runtime.RuntimePanel
import app.amphora.sdk.AmphoraLocale
import app.amphora.sdk.AppLanguage
import app.amphora.sdk.container.PrefixInfo
import app.amphora.sdk.container.TemplateInfo
import app.amphora.sdk.engine.Component
import app.amphora.sdk.engine.DeviceInfo
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.RuntimeState
import app.amphora.sdk.engine.Support
import app.amphora.sdk.engine.VerifyResult
import app.amphora.sdk.library.Game
import app.amphora.sdk.logs.LogFile
import app.amphora.sdk.session.SessionState
import app.amphora.shell.ConfirmDialog
import app.amphora.shell.Screen
import app.amphora.ui.components.AmphoraButton
import app.amphora.ui.components.ButtonKind
import app.amphora.ui.components.ButtonSize
import app.amphora.ui.components.Hairline
import app.amphora.ui.components.KeyValueRow
import app.amphora.ui.components.ListRow
import app.amphora.ui.components.Panel
import app.amphora.ui.components.ProgressTrack
import app.amphora.ui.components.Readout
import app.amphora.ui.components.SectionHeader
import app.amphora.ui.components.SectionLabel
import app.amphora.ui.components.Segmented
import app.amphora.ui.components.StatusPill
import app.amphora.ui.components.Tag
import app.amphora.ui.components.Tone
import app.amphora.ui.format.Formats
import app.amphora.ui.theme.Amphora
import java.text.DateFormat
import java.util.Date

@Composable
fun SystemScreen(onOpenLogs: () -> Unit) {
    val graph = LocalAppGraph.current
    val model = viewModel { SystemViewModel(graph) }
    val ui by model.ui.collectAsStateWithLifecycle()
    val runtime by model.runtime.collectAsStateWithLifecycle()
    val session by model.session.collectAsStateWithLifecycle()
    val games by model.games.collectAsStateWithLifecycle()
    var confirm by rememberSaveable { mutableStateOf<Danger?>(null) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    val idle = session is SessionState.Idle && !ui.busy

    Screen(
        title = stringResource(R.string.system_title),
        overline = "System",
        subtitle = stringResource(R.string.system_subtitle),
    ) { layout ->
        val runtimePanel: @Composable () -> Unit = {
            when (val state = runtime) {
                is RuntimeState.Ready ->
                    RuntimeReady(
                        state.runtime,
                        model.recipe.id,
                        model.recipe.components,
                        ui.verify,
                        idle,
                        model::verify,
                    ) {
                        confirm = Danger.Uninstall
                    }
                else -> RuntimePanel(state, model.sideloadDir, model::install, model::cancelInstall)
            }
        }
        val prefixPanel: @Composable () -> Unit = {
            PrefixPanel(ui.prefixes, games.orEmpty(), idle) { confirm = Danger.ResetPrefix }
        }
        val logsPanel: @Composable () -> Unit = { LogsPanel(ui.logs, onOpenLogs) { confirm = Danger.ClearLogs } }
        val devicePanel: @Composable () -> Unit = { DevicePanel(ui.device) }
        val storagePanel: @Composable () -> Unit = { StoragePanel(ui.storageAccess) }
        val languagePanel: @Composable () -> Unit = { LanguagePanel() }
        val aboutPanel: @Composable () -> Unit = { AboutPanel(model.recipe.id, model.dataDir.path) }

        if (layout.wide) {
            item(key = "columns") {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        runtimePanel()
                        logsPanel()
                        languagePanel()
                        aboutPanel()
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        devicePanel()
                        storagePanel()
                        prefixPanel()
                    }
                }
            }
        } else {
            item(key = "runtime") { runtimePanel() }
            item(key = "device") { devicePanel() }
            item(key = "prefix") { prefixPanel() }
            item(key = "storage") { storagePanel() }
            item(key = "logs") { logsPanel() }
            item(key = "language") { languagePanel() }
            item(key = "about") { aboutPanel() }
        }
    }

    when (confirm) {
        Danger.Uninstall ->
            ConfirmDialog(
                title = stringResource(R.string.system_uninstall_title),
                message = stringResource(R.string.system_uninstall_body, Formats.bytes(model.recipe.runtime.bytes)),
                confirmLabel = stringResource(R.string.btn_uninstall),
                danger = true,
                onConfirm = model::uninstall,
                onDismiss = { confirm = null },
            )
        Danger.ResetPrefix ->
            ConfirmDialog(
                title = stringResource(R.string.system_reset_default_prefix_title),
                message = stringResource(R.string.system_reset_default_prefix_body),
                confirmLabel = stringResource(R.string.btn_rebuild),
                danger = true,
                onConfirm = model::resetPrefix,
                onDismiss = { confirm = null },
            )
        Danger.ClearLogs ->
            ConfirmDialog(
                title = stringResource(R.string.logs_clear_dialog_title),
                message = stringResource(R.string.logs_clear_dialog_body),
                confirmLabel = stringResource(R.string.btn_clear),
                danger = true,
                onConfirm = model::clearLogs,
                onDismiss = { confirm = null },
            )
        null -> Unit
    }
}

private fun formatComponentVersion(version: String, commit: String): String {
    val short = Formats.shortHash(commit)
    val prefix = short.take(7)
    return if (prefix.isNotEmpty() && version.contains(prefix, ignoreCase = true)) {
        version
    } else {
        "$version · $short"
    }
}

private fun formatDeviceTitle(manufacturer: String, model: String): String {
    val cleanMaker = manufacturer.trim()
    val cleanModel = model.trim()
    if (cleanMaker.isEmpty() || cleanModel.startsWith(cleanMaker, ignoreCase = true)) {
        return cleanModel
    }
    val displayMaker =
        if (cleanMaker.all { it.isLowerCase() || !it.isLetter() }) {
            cleanMaker.replaceFirstChar { it.uppercaseChar() }
        } else {
            cleanMaker
        }
    return "$displayMaker $cleanModel"
}

private enum class Danger { Uninstall, ResetPrefix, ClearLogs }

@Composable
private fun RuntimeReady(
    runtime: InstalledRuntime,
    recipeId: String,
    components: Set<Component>,
    verify: app.amphora.system.Load<VerifyResult>?,
    idle: Boolean,
    onVerify: () -> Unit,
    onUninstall: () -> Unit,
) {
    val colors = Amphora.colors
    val manifest = runtime.manifest
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_runtime), tag = "Runtime") {
            StatusPill(stringResource(R.string.pill_ready), Tone.Ok)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Readout("Wine", manifest.wine.version)
            Readout(stringResource(R.string.readout_files), manifest.files.toString())
            Readout(stringResource(R.string.game_readout_size), Formats.bytes(manifest.bytes))
        }
        Spacer(Modifier.height(12.dp))
        KeyValueRow(stringResource(R.string.kv_commit), Formats.shortHash(manifest.wine.commit))
        KeyValueRow(stringResource(R.string.kv_upstream), manifest.wine.upstreamTag)
        KeyValueRow(stringResource(R.string.game_kv_arch), manifest.wine.archs.joinToString(" · "))
        manifest.fex?.let { KeyValueRow("FEX", formatComponentVersion(it.version, it.commit)) }
        manifest.dxvk?.let { KeyValueRow("DXVK", formatComponentVersion(it.version, it.commit)) }
        manifest.vkd3d?.let { KeyValueRow("vkd3d-proton", formatComponentVersion(it.version, it.commit)) }
        manifest.mesa?.let { KeyValueRow(stringResource(R.string.kv_gpu_driver), "Turnip · Mesa ${it.version}") }
        manifest.media?.let {
            KeyValueRow(
                stringResource(Component.Media.labelRes),
                "GStreamer ${it.gstreamerVersion} · FFmpeg ${it.ffmpegVersion}",
            )
        }
        KeyValueRow(stringResource(R.string.kv_abi), "${manifest.abi} · API ${manifest.minSdk}+")
        KeyValueRow(stringResource(R.string.kv_recipe), recipeId)
        Spacer(Modifier.height(10.dp))
        SectionLabel(stringResource(R.string.system_recipe_components))
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Component.entries.forEach { component ->
                val label = stringResource(component.labelRes)
                if (component in components) {
                    Tag(label, tone = Tone.Ok)
                } else {
                    Tag("$label · ${component.milestone}")
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        when (verify) {
            null -> Unit
            Load.Loading -> {
                ProgressTrack(null, ticks = false, height = 4.dp)
                Spacer(Modifier.height(12.dp))
            }
            is Load.Done -> {
                Text(
                    (if (verify.value.ok) "✓ " else "✗ ") + verify.value.detail,
                    style = Amphora.type.mono,
                    color = if (verify.value.ok) colors.ok else colors.danger,
                )
                Spacer(Modifier.height(12.dp))
            }
            is Load.Failed -> {
                Text("✗ ${verify.message}", style = Amphora.type.mono, color = colors.danger)
                Spacer(Modifier.height(12.dp))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AmphoraButton(
                stringResource(R.string.btn_verify_files),
                onVerify,
                kind = ButtonKind.Secondary,
                icon = Icons.AutoMirrored.Outlined.FactCheck,
                enabled = verify != Load.Loading,
            )
            AmphoraButton(
                stringResource(R.string.btn_uninstall),
                onUninstall,
                kind = ButtonKind.Danger,
                icon = Icons.Outlined.DeleteOutline,
                enabled = idle,
            )
        }
    }
}

@Composable
private fun DevicePanel(device: Load<DeviceInfo>) {
    val colors = Amphora.colors
    val context = LocalContext.current
    Panel(Modifier.fillMaxWidth()) {
        when (device) {
            Load.Loading -> {
                SectionHeader(stringResource(R.string.system_section_device), tag = "Device")
                ProgressTrack(null, ticks = false, height = 4.dp)
            }
            is Load.Failed -> {
                SectionHeader(stringResource(R.string.system_section_device), tag = "Device")
                Text(device.message, style = MaterialTheme.typography.bodyMedium, color = colors.danger)
            }
            is Load.Done -> {
                val info = device.value
                val support = info.support
                SectionHeader(formatDeviceTitle(info.manufacturer, info.model), tag = "Device") {
                    when (support) {
                        Support.Supported -> StatusPill(stringResource(R.string.pill_supported), Tone.Ok)
                        is Support.Untested -> StatusPill(stringResource(R.string.pill_untested), Tone.Warn)
                        is Support.Unsupported -> StatusPill(stringResource(R.string.pill_unsupported), Tone.Danger)
                    }
                }
                val reason =
                    when (support) {
                        Support.Supported -> null
                        is Support.Untested -> support.reason(context)
                        is Support.Unsupported -> support.reason(context)
                    }
                if (reason != null) {
                    Text(
                        reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (support is Support.Unsupported) colors.danger else colors.warn,
                    )
                    Spacer(Modifier.height(10.dp))
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Readout(
                        "GPU",
                        info.adreno?.let { "Adreno $it" } ?: info.gpu?.takeIf { it.isNotBlank() } ?: "?",
                        Modifier.weight(1.3f),
                    )
                    Readout(stringResource(R.string.readout_ram), Formats.bytes(info.totalRam), Modifier.weight(1f))
                    Readout(
                        stringResource(R.string.readout_free_storage),
                        Formats.bytes(info.storageFree),
                        Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(12.dp))
                info.soc?.let { KeyValueRow("SoC", it) }
                KeyValueRow(stringResource(R.string.kv_renderer), info.gpu ?: stringResource(R.string.value_unknown))
                KeyValueRow("Android", "${info.android} · API ${info.sdk}")
                KeyValueRow(stringResource(R.string.kv_kernel), info.kernel.substringBefore('-').substringBefore(' '))
                KeyValueRow(stringResource(R.string.kv_page_size), Formats.bytes(info.pageSize))
                KeyValueRow(
                    stringResource(R.string.kv_storage),
                    "${Formats.bytes(info.storageFree)} / ${Formats.bytes(info.storageTotal)}",
                )
                KeyValueRow(stringResource(R.string.kv_abi), info.abis.joinToString(" "))
            }
        }
    }
}

@Composable
private fun PrefixPanel(prefixes: Load<PrefixOverview>, games: List<Game>, idle: Boolean, onReset: () -> Unit) {
    val colors = Amphora.colors
    Panel(Modifier.fillMaxWidth()) {
        when (prefixes) {
            Load.Loading -> {
                SectionHeader(stringResource(R.string.system_section_prefixes), tag = "Prefixes")
                ProgressTrack(null, ticks = false, height = 4.dp)
            }
            is Load.Failed -> {
                SectionHeader(stringResource(R.string.system_section_prefixes), tag = "Prefixes")
                Text(prefixes.message, style = MaterialTheme.typography.bodyMedium, color = colors.danger)
            }
            is Load.Done -> {
                val overview = prefixes.value
                val template = overview.template
                SectionHeader(stringResource(R.string.system_section_prefixes), tag = "Prefixes") {
                    if (template != null) {
                        StatusPill(stringResource(R.string.pill_template_ready), Tone.Ok)
                    } else {
                        StatusPill(stringResource(R.string.pill_no_template), Tone.Neutral)
                    }
                }
                Text(
                    stringResource(R.string.system_prefixes_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Readout(
                        stringResource(R.string.readout_prefixes),
                        overview.prefixes.count {
                            it.initialized
                        }.toString(),
                    )
                    Readout(stringResource(R.string.readout_disk_used), Formats.bytes(overview.bytes))
                    Readout("C:\\users", Formats.bytes(overview.userdataBytes))
                }
                Spacer(Modifier.height(12.dp))
                TemplateRows(template)
                if (overview.prefixes.isNotEmpty()) {
                    var showAllPrefixes by rememberSaveable { mutableStateOf(false) }
                    val maxPreview = 5
                    val shownPrefixes =
                        if (showAllPrefixes || overview.prefixes.size <= maxPreview) {
                            overview.prefixes
                        } else {
                            overview.prefixes.take(maxPreview)
                        }
                    Spacer(Modifier.height(6.dp))
                    Hairline()
                    shownPrefixes.forEach { info -> PrefixRow(info, games) }
                    if (overview.prefixes.size > maxPreview) {
                        Spacer(Modifier.height(6.dp))
                        AmphoraButton(
                            text =
                            if (showAllPrefixes) {
                                stringResource(R.string.system_prefixes_collapse)
                            } else {
                                pluralStringResource(
                                    R.plurals.system_prefixes_show_all,
                                    overview.prefixes.size,
                                    overview.prefixes.size,
                                )
                            },
                            onClick = { showAllPrefixes = !showAllPrefixes },
                            kind = ButtonKind.Ghost,
                            size = ButtonSize.Compact,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                AmphoraButton(
                    stringResource(R.string.btn_rebuild_default_prefix),
                    onReset,
                    kind = ButtonKind.Secondary,
                    icon = Icons.Outlined.RestartAlt,
                    enabled = idle && overview.default?.record != null,
                )
            }
        }
    }
}

@Composable
private fun TemplateRows(template: TemplateInfo?) {
    if (template == null) {
        KeyValueRow(
            stringResource(R.string.kv_template),
            stringResource(R.string.system_template_pending),
            mono = false,
        )
        return
    }
    val linksText = pluralStringResource(R.plurals.count_links, template.links, template.links)
    val filesText = pluralStringResource(R.plurals.count_files, template.files, template.files)
    KeyValueRow(
        stringResource(R.string.kv_template),
        "$linksText · $filesText · ${Formats.bytes(template.bytes)}",
    )
    KeyValueRow(
        stringResource(R.string.kv_built_at),
        stringResource(
            R.string.system_template_built_detail,
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(template.builtAt)),
            template.buildMillis / 1000,
        ),
        mono = false,
    )
}

/** One prefix: whose it is, what it takes, and whether the next launch rebuilds it. */
@Composable
private fun PrefixRow(info: PrefixInfo, games: List<Game>) {
    val owners = games.filter { it.prefixId == info.id }.map { it.title }
    val sep = stringResource(R.string.prefix_owner_sep)
    val toolsLabel = stringResource(R.string.prefix_owner_tools)
    val title =
        when {
            info.id == Game.DEFAULT_PREFIX && owners.isEmpty() -> toolsLabel
            info.id == Game.DEFAULT_PREFIX -> (listOf(toolsLabel) + owners).joinToString(sep)
            owners.isEmpty() -> stringResource(R.string.prefix_owner_unlisted)
            else -> owners.joinToString(sep)
        }
    val stats =
        if (info.initialized) {
            val filesText = pluralStringResource(R.plurals.count_files, info.files, info.files)
            val bytesText = Formats.bytes(info.bytes).replace(' ', '\u00A0')
            " · $bytesText · $filesText"
        } else {
            ""
        }
    val detail =
        buildString {
            append(info.id)
            append(stats)
            if (info.userdataFiles > 0) {
                val usersText = Formats.bytes(info.userdataBytes).replace(' ', '\u00A0')
                append(" · users\u00A0$usersText")
            }
        }
    ListRow(
        title,
        detail = detail,
        detailMono = true,
        trailing = {
            when {
                info.stale -> StatusPill(stringResource(R.string.pill_rebuild), Tone.Warn)
                !info.initialized -> StatusPill(stringResource(R.string.pill_not_built), Tone.Neutral)
            }
        },
    )
}

@Composable
private fun StoragePanel(granted: Boolean) {
    val colors = Amphora.colors
    val context = LocalContext.current
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_storage), tag = "Storage") {
            StatusPill(
                stringResource(if (granted) R.string.pill_granted else R.string.pill_denied),
                if (granted) Tone.Ok else Tone.Warn,
            )
        }
        Text(
            stringResource(if (granted) R.string.system_storage_granted else R.string.system_storage_denied),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )
        if (!granted) {
            Spacer(Modifier.height(14.dp))
            AmphoraButton(
                stringResource(R.string.btn_grant_access),
                { StorageAccess.request(context) },
                kind = ButtonKind.Primary,
                icon = Icons.Outlined.FolderOpen,
            )
        }
    }
}

@Composable
private fun LogsPanel(logs: Load<List<LogFile>>, onOpen: () -> Unit, onClear: () -> Unit) {
    val colors = Amphora.colors
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_logs), tag = "Logs")
        val list = (logs as? Load.Done)?.value.orEmpty()
        Text(
            if (list.isEmpty()) {
                stringResource(R.string.system_logs_empty)
            } else {
                pluralStringResource(
                    R.plurals.system_logs_summary,
                    list.size,
                    list.size,
                    Formats.bytes(list.sumOf { it.bytes }),
                )
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AmphoraButton(
                stringResource(R.string.btn_view_logs),
                onOpen,
                kind = ButtonKind.Secondary,
                icon = Icons.AutoMirrored.Outlined.Article,
                enabled = list.isNotEmpty(),
            )
            AmphoraButton(
                stringResource(R.string.btn_clear),
                onClear,
                kind = ButtonKind.Danger,
                size = ButtonSize.Regular,
                enabled = list.isNotEmpty(),
            )
        }
    }
}

@Composable
private fun LanguagePanel() {
    val colors = Amphora.colors
    val context = LocalContext.current
    val activity = context.findActivity()
    val current = AmphoraLocale.current(context)
    val systemLabel = stringResource(R.string.lang_follow_system)
    val enLabel = stringResource(R.string.lang_english)
    val zhLabel = stringResource(R.string.lang_zh_cn)
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_language), tag = "Language")
        Text(
            stringResource(R.string.system_language_desc),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(14.dp))
        Segmented(
            options = AppLanguage.entries,
            selected = current,
            onSelect = { selected -> activity?.let { AmphoraLocale.set(it, selected) } },
            label = { option ->
                when (option) {
                    AppLanguage.System -> systemLabel
                    AppLanguage.English -> enLabel
                    AppLanguage.SimplifiedChinese -> zhLabel
                }
            },
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun AboutPanel(recipeId: String, dataDir: String) {
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_about), tag = "About")
        KeyValueRow(
            stringResource(R.string.kv_version),
            "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})" + if (BuildConfig.DEBUG) " · debug" else "",
        )
        KeyValueRow(stringResource(R.string.kv_package), BuildConfig.APPLICATION_ID)
        KeyValueRow(stringResource(R.string.kv_recipe), recipeId)
        KeyValueRow(stringResource(R.string.kv_data), dataDir)
        KeyValueRow(stringResource(R.string.kv_engine), "github.com/amphora-dev/amphora-engine")
    }
}
