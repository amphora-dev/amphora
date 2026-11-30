package app.amphora.library

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.SettingsApplications
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.amphora.LocalAppGraph
import app.amphora.R
import app.amphora.sdk.engine.RuntimeState
import app.amphora.sdk.library.BuiltinTool
import app.amphora.sdk.library.Game
import app.amphora.sdk.session.LaunchTarget
import app.amphora.sdk.session.SessionState
import app.amphora.shell.LaunchGate
import app.amphora.shell.Screen
import app.amphora.shell.gridItems
import app.amphora.shell.rememberLaunchGate
import app.amphora.shell.rememberNow
import app.amphora.system.StorageAccess
import app.amphora.ui.components.AmphoraButton
import app.amphora.ui.components.ButtonKind
import app.amphora.ui.components.ButtonSize
import app.amphora.ui.components.EmptyState
import app.amphora.ui.components.GameCover
import app.amphora.ui.components.Hairline
import app.amphora.ui.components.IconTile
import app.amphora.ui.components.Panel
import app.amphora.ui.components.SectionHeader
import app.amphora.ui.components.StatusPill
import app.amphora.ui.components.Tag
import app.amphora.ui.components.Tone
import app.amphora.ui.format.Formats
import app.amphora.ui.format.formatAgo
import app.amphora.ui.theme.Amphora

private val QUICK_START_TOOLS = listOf(BuiltinTool.Minesweeper, BuiltinTool.Console)

@Composable
fun LibraryScreen(onOpenGame: (String) -> Unit, onAddGame: () -> Unit, onOpenLog: (String) -> Unit) {
    val graph = LocalAppGraph.current
    val model = viewModel { LibraryViewModel(graph) }
    val ui by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var hasStorageAccess by remember { mutableStateOf(StorageAccess.granted()) }
    var hasNotifications by remember { mutableStateOf(hasNotificationPermission(context)) }
    var notifDismissed by rememberSaveable { mutableStateOf(false) }
    var toolsExpanded by rememberSaveable { mutableStateOf(false) }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasNotifications = granted || hasNotificationPermission(context)
    }

    LifecycleResumeEffect(model, context) {
        model.refresh()
        hasStorageAccess = StorageAccess.granted()
        hasNotifications = hasNotificationPermission(context)
        onPauseOrDispose {}
    }
    val gate = rememberLaunchGate()
    val games = ui.games
    val showNotifPrompt = !hasNotifications && !notifDismissed

    Screen(
        title = stringResource(R.string.library_title),
        overline = "Library",
        subtitle =
        when {
            games == null -> " "
            games.isEmpty() -> stringResource(R.string.library_subtitle_empty)
            else -> pluralStringResource(R.plurals.library_subtitle_count, games.size, games.size, playTotal(games))
        },
        actions = {
            AmphoraButton(
                stringResource(R.string.btn_add),
                onAddGame,
                kind = ButtonKind.Secondary,
                icon = Icons.Outlined.Add,
            )
        },
    ) { layout ->
        if (ui.runtime !is RuntimeState.Ready) {
            item(key = "runtime", contentType = "runtime") {
                app.amphora.runtime.RuntimePanel(
                    ui.runtime,
                    model.sideloadDir,
                    model::install,
                    model::cancelInstall,
                    Modifier.animateItem(),
                )
            }
        }
        if (!hasStorageAccess || showNotifPrompt) {
            item(key = "readiness", contentType = "readiness") {
                ReadinessStrip(
                    needsStorage = !hasStorageAccess,
                    needsNotifications = showNotifPrompt,
                    onGrantStorage = { StorageAccess.request(context) },
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onDismissNotifications = { notifDismissed = true },
                    modifier = Modifier.animateItem(),
                )
            }
        }
        when (val session = ui.session) {
            is SessionState.Live ->
                item(key = "session", contentType = "session") {
                    LiveSessionBanner(session.session, model::resume, model::end, Modifier.animateItem())
                }
            is SessionState.Launching ->
                item(key = "session", contentType = "session") {
                    LaunchingBanner(session.title, session.step, Modifier.animateItem())
                }
            is SessionState.Idle ->
                ui.ended?.let { ended ->
                    item(key = "ended:${ended.id}", contentType = "ended") {
                        EndedSessionBanner(ended, {
                            onOpenLog(ended.id)
                        }, { model.dismissEnded(ended.id) }, Modifier.animateItem())
                    }
                }
        }

        item(key = "games-header", contentType = "section") {
            SectionHeader(
                stringResource(R.string.library_section_games),
                tag = "Games",
                modifier = Modifier.padding(top = 8.dp),
            ) {
                if (!games.isNullOrEmpty()) {
                    Text(
                        "${games.size}",
                        style = Amphora.type.mono,
                        color = Amphora.colors.textFaint,
                    )
                }
            }
        }
        when {
            games == null -> Unit
            games.isEmpty() ->
                item(key = "games-empty", contentType = "empty") {
                    Panel(Modifier.fillMaxWidth()) {
                        EmptyState(
                            icon = Icons.Outlined.SportsEsports,
                            title = stringResource(R.string.library_empty_title),
                            detail = stringResource(R.string.library_empty_detail),
                            action = {
                                AmphoraButton(
                                    stringResource(R.string.library_add_game),
                                    onAddGame,
                                    kind = ButtonKind.Primary,
                                    icon = Icons.Outlined.Add,
                                )
                            },
                        )
                    }
                }
            else ->
                gridItems(games, layout.columns(if (layout.wide) 168.dp else 140.dp, 14.dp), key = {
                    it.id
                }, contentType = "games", spacing = 14.dp) { game ->
                    GameCard(
                        game = game,
                        running = ui.liveGameId == game.id,
                        canLaunch = ui.canLaunch,
                        onOpen = { onOpenGame(game.id) },
                        onPlay = { gate.request(LaunchTarget.Play(game)) },
                    )
                }
        }

        if (games != null && games.isEmpty()) {
            item(key = "try-engine-header", contentType = "section") {
                SectionHeader(
                    stringResource(R.string.library_section_try_engine),
                    tag = "Wine",
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                    Text(
                        stringResource(
                            if (ui.ready) R.string.library_tools_ready else R.string.library_tools_need_runtime,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = Amphora.colors.textFaint,
                    )
                }
            }
            gridItems(
                QUICK_START_TOOLS,
                layout.columns(232.dp).coerceAtMost(2),
                key = { "quick:${it.name}" },
                contentType = "tools",
            ) { tool ->
                ToolTile(tool, enabled = ui.canLaunch, gate = gate)
            }
        }

        item(key = "tools-disclosure", contentType = "section") {
            UtilitiesDisclosure(
                expanded = toolsExpanded,
                count = BuiltinTool.entries.size,
                ready = ui.ready,
                emptyLibrary = games.isNullOrEmpty(),
                onToggle = { toolsExpanded = !toolsExpanded },
                modifier = Modifier.padding(top = if (games.isNullOrEmpty()) 4.dp else 12.dp),
            )
        }
        if (toolsExpanded) {
            gridItems(BuiltinTool.entries, layout.columns(232.dp), key = { it.name }, contentType = "tools") { tool ->
                ToolTile(tool, enabled = ui.canLaunch, gate = gate)
            }
        }
    }
}

private fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

@Composable
private fun ReadinessStrip(
    needsStorage: Boolean,
    needsNotifications: Boolean,
    onGrantStorage: () -> Unit,
    onRequestNotifications: () -> Unit,
    onDismissNotifications: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    Panel(
        modifier = modifier.fillMaxWidth(),
        border = if (needsStorage) colors.warn.copy(alpha = 0.28f) else colors.hairline,
        contentPadding = PaddingValues(16.dp),
    ) {
        Text(
            stringResource(R.string.library_readiness_overline).uppercase(),
            style = Amphora.type.overline,
            color = colors.textFaint,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(R.string.library_readiness_title),
            style = MaterialTheme.typography.titleMedium,
            color = colors.text,
        )
        if (needsStorage) {
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconTile(Icons.Outlined.Key, tint = colors.warn)
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.library_readiness_storage_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.text,
                    )
                    Text(
                        stringResource(R.string.library_readiness_storage_detail),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                }
                AmphoraButton(
                    stringResource(R.string.btn_grant_access),
                    onGrantStorage,
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Compact,
                )
            }
        }
        if (needsNotifications) {
            if (needsStorage) {
                Spacer(Modifier.height(12.dp))
                Hairline()
            }
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconTile(Icons.Outlined.NotificationsNone, tint = colors.info)
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            stringResource(R.string.library_readiness_notif_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.text,
                        )
                        Tag(stringResource(R.string.library_readiness_optional))
                    }
                    Text(
                        stringResource(R.string.library_readiness_notif_detail),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AmphoraButton(
                        stringResource(R.string.library_readiness_allow),
                        onRequestNotifications,
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                    )
                    AmphoraButton(
                        stringResource(R.string.library_readiness_dismiss),
                        onDismissNotifications,
                        kind = ButtonKind.Ghost,
                        size = ButtonSize.Compact,
                    )
                }
            }
        }
    }
}

@Composable
private fun UtilitiesDisclosure(
    expanded: Boolean,
    count: Int,
    ready: Boolean,
    emptyLibrary: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "utilitiesChevron")
    val toggleLabel = if (expanded) {
        stringResource(R.string.library_utilities_toggle_collapse)
    } else {
        pluralStringResource(R.plurals.library_utilities_toggle_expand, count, count)
    }
    Panel(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        onClick = onToggle,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconTile(Icons.Outlined.Terminal, tint = colors.textMuted)
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.library_section_tools),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.text,
                    )
                    Tag("$count")
                }
                Text(
                    if (emptyLibrary) {
                        toggleLabel
                    } else {
                        stringResource(
                            if (ready) R.string.library_tools_ready else R.string.library_tools_need_runtime,
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                Icons.Outlined.ExpandMore,
                contentDescription = toggleLabel,
                tint = colors.textMuted,
                modifier = Modifier.size(20.dp).rotate(rotation),
            )
        }
    }
}

@Composable
private fun playTotal(games: List<Game>): String {
    val seconds = games.sumOf { it.playSeconds }
    return when {
        seconds < 60 -> stringResource(R.string.play_total_minutes, 0)
        seconds < 3600 -> stringResource(R.string.play_total_minutes, seconds / 60)
        else -> stringResource(R.string.play_total_hours, "%.1f".format(java.util.Locale.ROOT, seconds / 3600.0))
    }
}

@Composable
private fun GameCard(game: Game, running: Boolean, canLaunch: Boolean, onOpen: () -> Unit, onPlay: () -> Unit) {
    val colors = Amphora.colors
    val now by rememberNow(periodMillis = 60_000)
    val openLabel = stringResource(R.string.library_open_game, game.title)
    val icon = rememberGameIcon(game)
    Column(
        Modifier
            .clip(MaterialTheme.shapes.large)
            .clickable(onClickLabel = openLabel, onClick = onOpen)
            .padding(4.dp),
    ) {
        Box {
            GameCover(
                seed = game.id,
                title = game.title,
                label = game.arch.label,
                icon = icon,
                modifier = Modifier.fillMaxWidth(),
            )
            if (running) {
                StatusPill(
                    stringResource(R.string.pill_running),
                    Tone.Ok,
                    pulse = true,
                    modifier = Modifier.align(
                        Alignment.TopStart,
                    ).padding(8.dp).background(colors.canvas.copy(alpha = 0.6f), CircleShape),
                )
            }
            PlayButton(
                visible = canLaunch,
                title = game.title,
                onPlay = onPlay,
                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            game.title,
            style = MaterialTheme.typography.titleSmall,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Text(
            game.lastPlayedAt?.let { "${formatAgo(it, now)} · ${Formats.clock(game.playSeconds)}" }
                ?: stringResource(R.string.library_never_played),
            style = Amphora.type.monoSmall,
            color = colors.textFaint,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

/** The play button on a cover; 44dp visual circle inside a 48dp accessible hit target. */
@Composable
private fun PlayButton(visible: Boolean, title: String, onPlay: () -> Unit, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val launchLabel = stringResource(R.string.library_launch_game, title)
    val interaction = remember { MutableInteractionSource() }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + scaleIn(initialScale = 0.8f),
        exit = fadeOut() + scaleOut(targetScale = 0.8f),
        modifier = modifier,
    ) {
        Box(
            Modifier
                .size(48.dp)
                .clickable(
                    interactionSource = interaction,
                    indication = ripple(bounded = false, radius = 24.dp),
                    role = Role.Button,
                    onClickLabel = launchLabel,
                    onClick = onPlay,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(colors.accent)
                    .border(1.dp, colors.onAccent.copy(alpha = 0.15f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.PlayArrow,
                    contentDescription = stringResource(R.string.library_launch_desc),
                    tint = colors.onAccent,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

@Composable
private fun ToolTile(tool: BuiltinTool, enabled: Boolean, gate: LaunchGate) {
    val colors = Amphora.colors
    Panel(
        modifier = Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f),
        contentPadding = PaddingValues(14.dp),
        onClick = if (enabled) ({ gate.request(LaunchTarget.Tool(tool)) }) else null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(tool.icon, tint = colors.accent)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(tool.titleRes),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.text,
                        maxLines = 1,
                    )
                    Text(tool.command.first(), style = Amphora.type.monoSmall, color = colors.textFaint, maxLines = 1)
                }
                Text(
                    stringResource(tool.detailRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val BuiltinTool.icon: ImageVector
    get() =
        when (this) {
            BuiltinTool.Console -> Icons.Outlined.Terminal
            BuiltinTool.Notepad -> Icons.Outlined.EditNote
            BuiltinTool.Explorer -> Icons.Outlined.FolderOpen
            BuiltinTool.Regedit -> Icons.Outlined.AccountTree
            BuiltinTool.Winecfg -> Icons.Outlined.Tune
            BuiltinTool.TaskManager -> Icons.Outlined.QueryStats
            BuiltinTool.Control -> Icons.Outlined.SettingsApplications
            BuiltinTool.Minesweeper -> Icons.Outlined.GridOn
        }
