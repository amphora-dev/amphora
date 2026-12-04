package app.amphora.game

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.amphora.LocalAppGraph
import app.amphora.R
import app.amphora.library.GameArtwork
import app.amphora.library.HeroSpecColumn
import app.amphora.library.rememberGameArtwork
import app.amphora.sdk.container.PrefixInfo
import app.amphora.sdk.engine.Component
import app.amphora.sdk.library.Game
import app.amphora.sdk.session.LaunchTarget
import app.amphora.sdk.session.SessionState
import app.amphora.sdk.settings.ResolvedSettings
import app.amphora.sdk.settings.SettingsCatalog
import app.amphora.shell.ConfirmDialog
import app.amphora.shell.Screen
import app.amphora.shell.ScreenLayout
import app.amphora.shell.TextPromptDialog
import app.amphora.shell.launchAnchor
import app.amphora.shell.rememberCopier
import app.amphora.shell.rememberLaunchGate
import app.amphora.shell.rememberNow
import app.amphora.ui.components.AmphoraButton
import app.amphora.ui.components.ButtonKind
import app.amphora.ui.components.ButtonSize
import app.amphora.ui.components.EmptyState
import app.amphora.ui.components.GameCover
import app.amphora.ui.components.GameCoverBackdrop
import app.amphora.ui.components.Hairline
import app.amphora.ui.components.KeyValueRow
import app.amphora.ui.components.Panel
import app.amphora.ui.components.ProgressTrack
import app.amphora.ui.components.Readout
import app.amphora.ui.components.SectionHeader
import app.amphora.ui.components.StatusDot
import app.amphora.ui.components.StatusPill
import app.amphora.ui.components.Tone
import app.amphora.ui.components.defaultCoverPalette
import app.amphora.ui.format.Formats
import app.amphora.ui.format.formatAgo
import app.amphora.ui.theme.Amphora
import java.text.DateFormat
import java.util.Date

@Composable
fun GameScreen(id: String, onBack: () -> Unit, onOpenSettings: () -> Unit, onOpenLog: (String) -> Unit) {
    val graph = LocalAppGraph.current
    val model = viewModel { GameViewModel(graph, id) }
    val lookup by model.game.collectAsStateWithLifecycle()
    var removing by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(lookup, removing) { if (removing && lookup is GameLookup.Missing) onBack() }
    LifecycleResumeEffect(model) {
        model.refreshPreview()
        onPauseOrDispose {}
    }

    when (val current = lookup) {
        GameLookup.Loading -> Screen(title = " ", onBack = onBack) {}
        GameLookup.Missing ->
            Screen(title = stringResource(R.string.game_title_fallback), overline = "Game", onBack = onBack) {
                item {
                    Panel(Modifier.fillMaxWidth()) {
                        EmptyState(
                            Icons.Outlined.ErrorOutline,
                            stringResource(R.string.game_missing_title),
                            detail = stringResource(R.string.game_missing_detail),
                        )
                    }
                }
            }
        is GameLookup.Found ->
            GameContent(
                game = current.game,
                model = model,
                onBack = onBack,
                onOpenSettings = onOpenSettings,
                onOpenLog = onOpenLog,
                onRemove = {
                    removing = true
                    model.remove()
                },
            )
    }
}

@Composable
private fun GameContent(
    game: Game,
    model: GameViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLog: (String) -> Unit,
    onRemove: () -> Unit,
) {
    val session by model.session.collectAsStateWithLifecycle()
    val ready by model.runtimeReady.collectAsStateWithLifecycle()
    val preview by model.preview.collectAsStateWithLifecycle()
    val prefix by model.prefix.collectAsStateWithLifecycle()
    val resolvedSettings by model.resolvedSettings.collectAsStateWithLifecycle()
    val overrideCount by model.overrideCount.collectAsStateWithLifecycle()
    val copy = rememberCopier()
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var prefixDanger by rememberSaveable { mutableStateOf<PrefixDanger?>(null) }

    val configLabel = stringResource(R.string.config_title)
    val artwork = rememberGameArtwork(game)
    val ambientColor = remember(game.id, artwork.palette) {
        (artwork.palette ?: defaultCoverPalette(game.id)).from
    }

    Box(Modifier.fillMaxSize()) {
        // Same static 6% top ambient wash as Library for visual continuity.
        Canvas(Modifier.fillMaxWidth().height(340.dp)) {
            drawRect(
                Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to ambientColor.copy(alpha = 0.07f),
                        0.55f to ambientColor.copy(alpha = 0.03f),
                        1.0f to Color.Transparent,
                    ),
                    center = Offset(size.width * 0.28f, 0f),
                    radius = size.maxDimension * 0.85f,
                ),
            )
        }
        Screen(
            title = game.title,
            overline = stringResource(R.string.game_overline),
            onBack = onBack,
            actions = {
                AmphoraButton(
                    stringResource(R.string.game_action_rename),
                    { renaming = true },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.DriveFileRenameOutline,
                )
            },
        ) { layout ->
            item(key = "hero") {
                Hero(
                    game = game,
                    artwork = artwork,
                    resolved = resolvedSettings,
                    prefix = prefix,
                    session = session,
                    ready = ready,
                    overrideCount = overrideCount,
                    layout = layout,
                    model = model,
                    onOpenSettings = onOpenSettings,
                    onOpenLog = onOpenLog,
                )
            }

            if (!layout.wide && resolvedSettings != null) {
                item(key = "profile") {
                    ActiveProfileStrip(
                        resolved = resolvedSettings!!,
                        onClick = onOpenSettings,
                    )
                }
            }

            val warnings = (preview as? PreviewState.Ready)?.preview?.warnings.orEmpty()
            if (warnings.isNotEmpty()) {
                item(key = "warnings") { Warnings(warnings) }
            }

            if (layout.wide) {
                item(key = "file-prefix-row") {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        FilePanel(game, onRefresh = model::refresh, modifier = Modifier.weight(1f))
                        PrefixPanel(
                            game = game,
                            info = prefix,
                            idle = session is SessionState.Idle,
                            onReset = { prefixDanger = PrefixDanger.Reset },
                            onDelete = { prefixDanger = PrefixDanger.Delete },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                item(key = "file") { FilePanel(game, onRefresh = model::refresh) }
                item(key = "prefix") {
                    PrefixPanel(
                        game = game,
                        info = prefix,
                        idle = session is SessionState.Idle,
                        onReset = { prefixDanger = PrefixDanger.Reset },
                        onDelete = { prefixDanger = PrefixDanger.Delete },
                    )
                }
            }

            item(key = "config") {
                when (val p = preview) {
                    is PreviewState.Ready ->
                        EffectiveConfigPanel(game.title, p.preview, onCopy = { copy(configLabel, it) })
                    PreviewState.Computing ->
                        Panel(Modifier.fillMaxWidth()) {
                            SectionHeader(configLabel, tag = "Effective config")
                            ProgressTrack(null, ticks = false, height = 4.dp)
                        }
                    PreviewState.NoRuntime ->
                        Panel(Modifier.fillMaxWidth()) {
                            SectionHeader(configLabel, tag = "Effective config")
                            Text(
                                stringResource(R.string.config_no_runtime),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Amphora.colors.textMuted,
                            )
                        }
                    is PreviewState.Failed ->
                        Panel(Modifier.fillMaxWidth(), border = Amphora.colors.danger.copy(alpha = 0.3f)) {
                            SectionHeader(configLabel, tag = "Effective config")
                            Text(
                                stringResource(R.string.config_failed, p.message),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Amphora.colors.danger,
                            )
                        }
                }
            }

            item(key = "danger") {
                Panel(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.game_remove_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = Amphora.colors.text,
                            )
                            Text(
                                stringResource(R.string.game_remove_detail),
                                style = MaterialTheme.typography.bodySmall,
                                color = Amphora.colors.textMuted,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        AmphoraButton(
                            stringResource(R.string.btn_remove),
                            { confirmRemove = true },
                            kind = ButtonKind.Danger,
                            icon = Icons.Outlined.DeleteOutline,
                            enabled = session is SessionState.Idle,
                        )
                    }
                }
            }
        }
    }

    if (renaming) {
        val blankError = stringResource(R.string.game_rename_blank)
        TextPromptDialog(
            title = stringResource(R.string.game_rename_title),
            initial = game.title,
            confirmLabel = stringResource(R.string.btn_save),
            placeholder = game.exeName,
            validate = { if (it.isBlank()) blankError else null },
            onConfirm = model::rename,
            onDismiss = { renaming = false },
        )
    }
    if (confirmRemove) {
        ConfirmDialog(
            title = stringResource(R.string.game_remove_dialog_title, game.title),
            message = stringResource(R.string.game_remove_dialog_body, game.directory.path),
            confirmLabel = stringResource(R.string.btn_remove),
            danger = true,
            onConfirm = onRemove,
            onDismiss = { confirmRemove = false },
        )
    }
    when (prefixDanger) {
        PrefixDanger.Reset ->
            ConfirmDialog(
                title = stringResource(R.string.prefix_reset_dialog_title),
                message = stringResource(R.string.prefix_reset_dialog_body),
                confirmLabel = stringResource(R.string.btn_rebuild),
                danger = true,
                onConfirm = model::resetPrefix,
                onDismiss = { prefixDanger = null },
            )
        PrefixDanger.Delete ->
            ConfirmDialog(
                title = stringResource(R.string.prefix_delete_dialog_title),
                message = stringResource(R.string.prefix_delete_dialog_body),
                confirmLabel = stringResource(R.string.btn_delete),
                danger = true,
                onConfirm = model::deletePrefixData,
                onDismiss = { prefixDanger = null },
            )
        null -> Unit
    }
}

private enum class PrefixDanger { Reset, Delete }

@Composable
private fun Hero(
    game: Game,
    artwork: GameArtwork,
    resolved: ResolvedSettings?,
    prefix: PrefixInfo?,
    session: SessionState,
    ready: Boolean,
    overrideCount: Int,
    layout: ScreenLayout,
    model: GameViewModel,
    onOpenSettings: () -> Unit,
    onOpenLog: (String) -> Unit,
) {
    val colors = Amphora.colors
    val gate = rememberLaunchGate()
    val now by rememberNow(periodMillis = 1_000)
    val live = (session as? SessionState.Live)?.session
    val mine = live?.takeIf { it.gameId == game.id }
    val shape = MaterialTheme.shapes.large

    Box(
        Modifier
            .fillMaxWidth()
            .then(if (layout.wide) Modifier.height(296.dp) else Modifier)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.hairlineStrong, shape),
    ) {
        GameCoverBackdrop(seed = game.id, palette = artwork.palette, modifier = Modifier.matchParentSize())
        Column(
            Modifier
                .fillMaxWidth()
                .then(if (layout.wide) Modifier.fillMaxHeight() else Modifier)
                .padding(if (layout.wide) 22.dp else 16.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(if (layout.wide) Modifier.fillMaxHeight() else Modifier),
                horizontalArrangement = Arrangement.spacedBy(if (layout.wide) 26.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GameCover(
                    seed = game.id,
                    title = game.title,
                    icon = artwork.icon,
                    cover = artwork.cover,
                    palette = artwork.palette,
                    modifier = if (layout.wide) Modifier.fillMaxHeight() else Modifier.width(104.dp),
                )
                Column(Modifier.weight(1f).then(if (layout.wide) Modifier.fillMaxHeight() else Modifier)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (mine != null) {
                            StatusDot(Tone.Ok, pulse = true, size = 6.dp)
                        }
                        Text(
                            stringResource(
                                when {
                                    mine != null -> R.string.pill_running
                                    game.lastPlayedAt != null -> R.string.library_hero_recent
                                    else -> R.string.library_hero_ready
                                },
                            ).uppercase(),
                            style = Amphora.type.overline,
                            color = if (mine != null) colors.ok else colors.textMuted,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Readout(stringResource(R.string.game_readout_playtime), formatPlaytime(game.playSeconds))
                        Readout(
                            stringResource(R.string.game_readout_last),
                            game.lastPlayedAt?.let { formatAgo(it, now) } ?: "—",
                        )
                        if (mine != null) {
                            Readout(
                                stringResource(R.string.game_readout_current),
                                Formats.clock((now - mine.startedAt) / 1000),
                                tone = Tone.Ok,
                            )
                        }
                    }
                    if (layout.wide) {
                        Spacer(Modifier.weight(1f))
                        Spacer(Modifier.height(16.dp))
                        Actions(
                            game,
                            session,
                            ready,
                            overrideCount,
                            wide = true,
                            { target, origin -> gate.request(target, origin) },
                            model,
                            onOpenSettings,
                            onOpenLog,
                        )
                    }
                }
                if (layout.wide) {
                    HeroSpecColumn(
                        game = game,
                        resolved = resolved,
                        prefix = prefix,
                        onClick = onOpenSettings,
                        modifier = Modifier.width(256.dp).fillMaxHeight(),
                    )
                }
            }
            if (!layout.wide) {
                Spacer(Modifier.height(16.dp))
                Actions(
                    game,
                    session,
                    ready,
                    overrideCount,
                    wide = false,
                    { target, origin -> gate.request(target, origin) },
                    model,
                    onOpenSettings,
                    onOpenLog,
                )
            }
        }
    }
}

@Composable
private fun formatPlaytime(seconds: Long): String {
    if (seconds <= 0L) return "—"
    val mins = seconds / 60L
    return when {
        mins < 1L -> stringResource(R.string.playtime_less_than_min)
        mins < 60L -> stringResource(R.string.playtime_minutes, mins)
        else -> stringResource(R.string.playtime_hours_minutes, mins / 60L, mins % 60L)
    }
}

/** Play + Settings right beside it; or — while this game runs — resume, settings, end, log. */
@Composable
private fun Actions(
    game: Game,
    session: SessionState,
    ready: Boolean,
    overrideCount: Int,
    wide: Boolean,
    launch: (LaunchTarget, Rect?) -> Unit,
    model: GameViewModel,
    onOpenSettings: () -> Unit,
    onOpenLog: (String) -> Unit,
) {
    val colors = Amphora.colors
    val live = (session as? SessionState.Live)?.session
    var playBounds by remember { mutableStateOf<Rect?>(null) }
    val anchors = LocalAppGraph.current.launcher.anchors
    val settingsLabel =
        if (overrideCount > 0) {
            pluralStringResource(R.plurals.game_btn_settings_count, overrideCount, overrideCount)
        } else {
            stringResource(R.string.game_btn_settings)
        }
    if (live != null && live.gameId == game.id) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            AmphoraButton(
                stringResource(R.string.game_btn_resume),
                model::resume,
                kind = ButtonKind.Primary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.PlayArrow,
            )
            AmphoraButton(
                settingsLabel,
                onOpenSettings,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.Tune,
            )
            AmphoraButton(
                stringResource(R.string.game_btn_end),
                model::end,
                kind = ButtonKind.Danger,
                icon = Icons.Outlined.PowerSettingsNew,
            )
            AmphoraButton(stringResource(R.string.session_btn_log), { onOpenLog(live.id) }, kind = ButtonKind.Ghost)
        }
        return
    }
    if (wide) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            AmphoraButton(
                stringResource(R.string.game_btn_play),
                { launch(LaunchTarget.Play(game), playBounds) },
                modifier = Modifier.launchAnchor(anchors, LaunchTarget.Play(game)) { playBounds = it },
                kind = ButtonKind.Primary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.PlayArrow,
                enabled = ready && session is SessionState.Idle,
            )
            AmphoraButton(
                settingsLabel,
                onOpenSettings,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.Tune,
            )
        }
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AmphoraButton(
                stringResource(R.string.game_btn_play),
                { launch(LaunchTarget.Play(game), playBounds) },
                modifier = Modifier.fillMaxWidth().launchAnchor(anchors, LaunchTarget.Play(game)) { playBounds = it },
                kind = ButtonKind.Primary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.PlayArrow,
                enabled = ready && session is SessionState.Idle,
            )
            AmphoraButton(
                settingsLabel,
                onOpenSettings,
                modifier = Modifier.fillMaxWidth(),
                kind = ButtonKind.Secondary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.Tune,
            )
        }
    }
    val reason =
        when {
            !ready -> stringResource(R.string.game_blocked_runtime)
            live != null -> stringResource(R.string.game_blocked_live, live.title)
            session is SessionState.Launching -> stringResource(R.string.game_blocked_launching, session.title)
            else -> null
        }
    if (reason != null) {
        Text(
            reason,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** Compact 1-row summary of the active runtime profile directly below the hero. */
@Composable
private fun ActiveProfileStrip(resolved: ResolvedSettings, onClick: () -> Unit) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    val resRaw = resolved.value(SettingsCatalog.RESOLUTION)
    val resLabel = when (resRaw) {
        "screen" -> stringResource(R.string.game_profile_res_screen)
        "custom" -> resolved.value(SettingsCatalog.RESOLUTION_CUSTOM).ifEmpty { "1280x720" }.replace('x', '×')
        else -> resRaw.replace('x', '×')
    }
    val scaleLabel = when (resolved.value(SettingsCatalog.SCALE)) {
        "stretch" -> stringResource(R.string.game_profile_scale_stretch)
        "integer" -> stringResource(R.string.game_profile_scale_integer)
        else -> stringResource(R.string.game_profile_scale_fit)
    }
    val fpsRaw = resolved.value("display.frameRate")
    val fpsLabel = when (fpsRaw) {
        "screen" -> stringResource(R.string.game_profile_fps_screen)
        "game" -> stringResource(R.string.game_profile_fps_game)
        "unlimited" -> stringResource(R.string.game_profile_fps_unlimited)
        else -> stringResource(R.string.game_profile_fps_cap, fpsRaw)
    }
    val d3dLabel = if (resolved.value("d3d.d3d11") == "wined3d") "WineD3D" else "DXVK"
    val syncLabel = if (resolved.value("wine.sync") == "wineserver") "wineserver" else "fsync"
    val summary = listOf(resLabel, scaleLabel, fpsLabel, d3dLabel, syncLabel).joinToString(" · ")

    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, colors.hairline, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            stringResource(R.string.game_profile_label).uppercase(),
            style = Amphora.type.overline,
            color = colors.textFaint,
            maxLines = 1,
        )
        Text(
            summary,
            style = Amphora.type.monoSmall,
            color = colors.text,
            maxLines = 1,
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
        )
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.textFaint,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun Warnings(warnings: List<String>) {
    val colors = Amphora.colors
    Panel(Modifier.fillMaxWidth(), color = colors.warn.copy(alpha = 0.06f), border = colors.warn.copy(alpha = 0.3f)) {
        warnings.forEach { warning ->
            Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.WarningAmber, null, tint = colors.warn, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(warning, style = MaterialTheme.typography.bodyMedium, color = colors.text)
            }
        }
    }
}

/** Collapsible disclosure panel used for technical details on GameScreen. */
@Composable
internal fun CollapsibleDetailPanel(
    title: String,
    tag: String,
    summary: String,
    modifier: Modifier = Modifier,
    headerTrailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = Amphora.colors
    var expanded by rememberSaveable(tag) { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "panelChevron")
    val toggleLabel = stringResource(if (expanded) R.string.game_panel_collapse else R.string.game_panel_expand, title)

    Panel(modifier = modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
        Row(
            modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClickLabel = toggleLabel) { expanded = !expanded }
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                if (!tag.equals(title, ignoreCase = true)) {
                    Text(tag.uppercase(), style = Amphora.type.overline, color = colors.textFaint)
                    Spacer(Modifier.height(2.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (summary.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        summary,
                        style = Amphora.type.monoSmall,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                headerTrailing()
                Icon(
                    Icons.Outlined.ExpandMore,
                    contentDescription = toggleLabel,
                    tint = colors.textMuted,
                    modifier = Modifier.size(20.dp).rotate(rotation),
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 18.dp)) {
                Hairline()
                Spacer(Modifier.height(14.dp))
                content()
            }
        }
    }
}

@Composable
private fun FilePanel(game: Game, onRefresh: () -> Unit, modifier: Modifier = Modifier) {
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    CollapsibleDetailPanel(
        title = stringResource(R.string.game_section_executable),
        tag = "Executable",
        summary = "${game.exeName} · ${Formats.bytes(game.exeSize)}",
        modifier = modifier,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            AmphoraButton(
                stringResource(R.string.btn_reload),
                onRefresh,
                kind = ButtonKind.Ghost,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Refresh,
            )
        }
        KeyValueRow(stringResource(R.string.game_kv_file), game.exeName)
        KeyValueRow(stringResource(R.string.game_kv_dir), game.directory.path)
        KeyValueRow(
            stringResource(R.string.game_kv_arch),
            stringResource(
                if (game.arch.native) R.string.game_arch_detail_native else R.string.game_arch_detail_x86,
                game.arch.label,
            ),
        )
        KeyValueRow(stringResource(R.string.game_kv_size), Formats.bytes(game.exeSize))
        KeyValueRow(stringResource(R.string.game_kv_sha256), game.exeSha256)
        KeyValueRow(
            stringResource(R.string.game_kv_appid),
            game.detectedAppId?.toString() ?: stringResource(R.string.game_appid_missing),
        )
        KeyValueRow(stringResource(R.string.game_kv_added), date.format(Date(game.addedAt)), mono = false)
    }
}

/**
 * The game's prefix (13 §3.7): what it takes on disk, and the two ways to
 * start over. Rebuilding keeps `C:\\users`; deleting takes it too.
 */
@Composable
private fun PrefixPanel(
    game: Game,
    info: PrefixInfo?,
    idle: Boolean,
    onReset: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    val shared = game.prefixId != game.id
    val summary = when {
        info == null -> stringResource(R.string.prefix_summary_measuring)
        info.stale || info.initialized -> Formats.bytes(info.bytes)
        else -> ""
    }
    CollapsibleDetailPanel(
        title = stringResource(R.string.game_section_prefix),
        tag = "Prefix",
        summary = summary,
        modifier = modifier,
        headerTrailing = {
            when {
                info == null -> Unit
                info.stale -> StatusPill(stringResource(R.string.pill_rebuild), Tone.Warn)
                info.initialized -> StatusPill(stringResource(R.string.pill_ready), Tone.Ok)
                else -> StatusPill(stringResource(R.string.pill_not_created), Tone.Neutral)
            }
        },
    ) {
        if (info == null) {
            ProgressTrack(null, ticks = false, height = 4.dp)
            return@CollapsibleDetailPanel
        }
        val baseDesc =
            stringResource(
                when {
                    info.stale -> R.string.prefix_desc_stale
                    info.initialized -> R.string.prefix_desc_ready
                    else -> R.string.prefix_desc_uninit
                },
            )
        Text(
            baseDesc + if (shared) stringResource(R.string.prefix_desc_shared, game.prefixId) else "",
            style = MaterialTheme.typography.bodySmall,
            color = if (info.stale) colors.warn else colors.textMuted,
        )
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Readout(stringResource(R.string.readout_disk_used), Formats.bytes(info.bytes))
            Readout(stringResource(R.string.readout_files), info.files.toString())
            Readout(stringResource(R.string.readout_links), info.links.toString())
            Readout("C:\\users", Formats.bytes(info.userdataBytes))
        }
        Spacer(Modifier.height(12.dp))
        KeyValueRow(stringResource(R.string.kv_prefix), info.id)
        KeyValueRow(stringResource(R.string.kv_directory), info.dir.path)
        KeyValueRow("C:\\users", info.userdata.path)
        info.record?.let { record ->
            KeyValueRow(stringResource(R.string.kv_recipe), record.recipe)
            KeyValueRow(stringResource(R.string.kv_created), date.format(Date(record.createdAt)), mono = false)
        }
        Spacer(Modifier.height(14.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AmphoraButton(
                stringResource(R.string.btn_rebuild_prefix),
                onReset,
                kind = ButtonKind.Secondary,
                icon = Icons.Outlined.RestartAlt,
                enabled = idle && info.record != null,
            )
            AmphoraButton(
                stringResource(R.string.btn_delete_prefix_saves),
                onDelete,
                kind = ButtonKind.Danger,
                icon = Icons.Outlined.DeleteOutline,
                enabled = idle && (info.record != null || info.userdataFiles > 0),
            )
        }
    }
}
