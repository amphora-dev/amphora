package app.amphora.library

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.amphora.LocalAppGraph
import app.amphora.Message
import app.amphora.R
import app.amphora.sdk.container.PrefixInfo
import app.amphora.sdk.engine.Component
import app.amphora.sdk.engine.RuntimeState
import app.amphora.sdk.engine.Support
import app.amphora.sdk.library.BuiltinTool
import app.amphora.sdk.library.Game
import app.amphora.sdk.session.LaunchTarget
import app.amphora.sdk.session.SessionState
import app.amphora.sdk.settings.ResolvedSettings
import app.amphora.sdk.settings.SettingsCatalog
import app.amphora.shell.LaunchGate
import app.amphora.shell.Screen
import app.amphora.shell.gridItems
import app.amphora.shell.launchAnchor
import app.amphora.shell.rememberLaunchGate
import app.amphora.shell.rememberNow
import app.amphora.system.StorageAccess
import app.amphora.ui.components.AmphoraButton
import app.amphora.ui.components.ButtonKind
import app.amphora.ui.components.ButtonSize
import app.amphora.ui.components.CoverPalette
import app.amphora.ui.components.EmptyState
import app.amphora.ui.components.GameCover
import app.amphora.ui.components.GameCoverBackdrop
import app.amphora.ui.components.Hairline
import app.amphora.ui.components.IconTile
import app.amphora.ui.components.Panel
import app.amphora.ui.components.SectionHeader
import app.amphora.ui.components.Segmented
import app.amphora.ui.components.StatusDot
import app.amphora.ui.components.StatusPill
import app.amphora.ui.components.Tag
import app.amphora.ui.components.Tone
import app.amphora.ui.components.defaultCoverPalette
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

    // Downgrade normal (exit-0) session exits from a sticky banner to a dismissible toast with Log action.
    val normalEnded =
        (ui.session as? SessionState.Idle)?.let { ui.ended }
            ?.takeIf { it.reachedDesktop && it.problem == null }
    LaunchedEffect(normalEnded?.id) {
        val ended = normalEnded ?: return@LaunchedEffect
        model.dismissEnded(ended.id)
        graph.messages.show(
            text = graph.string(R.string.session_ended_ok_snackbar, ended.title, Formats.clock(ended.seconds)),
            tone = Message.Tone.Ok,
            actionLabel = graph.string(R.string.session_btn_log),
            onAction = { onOpenLog(ended.id) },
        )
    }

    val hero = ui.hero
    val heroArtwork = hero?.let { rememberGameArtwork(it) }
    val ambientColor = remember(hero?.id, heroArtwork?.palette) {
        if (hero == null) {
            null
        } else {
            (heroArtwork?.palette ?: defaultCoverPalette(hero.id)).from
        }
    }

    Box(Modifier.fillMaxSize()) {
        // Static 6% top ambient light tinted from the Hero game's harmonized palette.
        if (ambientColor != null) {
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
        }
        Screen(
            title = stringResource(R.string.library_title),
            overline = "Library",
            subtitle =
            when {
                games == null -> " "
                games.isEmpty() -> stringResource(R.string.library_subtitle_empty)
                games.sumOf { it.playSeconds } < 60L ->
                    pluralStringResource(R.plurals.library_subtitle_games_only, games.size, games.size)
                else ->
                    pluralStringResource(R.plurals.library_subtitle_count, games.size, games.size, playTotal(games))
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
            ui.unsupported?.let { support ->
                item(key = "unsupported", contentType = "unsupported") {
                    UnsupportedDeviceBanner(support, Modifier.animateItem())
                }
            }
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
            if (!hasStorageAccess) {
                item(key = "readiness", contentType = "readiness") {
                    ReadinessStrip(
                        needsStorage = true,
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
                    if (session.step.slow) {
                        item(key = "session", contentType = "session") {
                            LaunchingBanner(session.title, session.step, Modifier.animateItem())
                        }
                    }
                is SessionState.Idle ->
                    ui.ended?.takeIf { !it.reachedDesktop || it.problem != null }?.let { ended ->
                        item(key = "ended:${ended.id}", contentType = "ended") {
                            EndedSessionBanner(ended, {
                                onOpenLog(ended.id)
                            }, { model.dismissEnded(ended.id) }, Modifier.animateItem())
                        }
                    }
            }

            when {
                games == null -> Unit
                games.isEmpty() -> {
                    item(key = "games-header", contentType = "section") {
                        SectionHeader(
                            stringResource(R.string.library_section_games),
                            tag = "Games",
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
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
                }
                else -> {
                    val spotlight = hero!!
                    val rest = ui.rest
                    item(key = "hero:${spotlight.id}", contentType = "hero") {
                        HeroGameCard(
                            game = spotlight,
                            artwork = heroArtwork ?: GameArtwork(),
                            resolved = ui.heroSettings,
                            prefix = ui.heroPrefix,
                            running = ui.liveGameId == spotlight.id,
                            canLaunch = ui.canLaunch,
                            wide = layout.wide,
                            onOpen = { onOpenGame(spotlight.id) },
                            onPlay = { origin -> gate.request(LaunchTarget.Play(spotlight), origin) },
                            onResume = model::resume,
                        )
                    }
                    if (rest.isNotEmpty()) {
                        item(key = "more-games-header", contentType = "section") {
                            val sortLabels = mapOf(
                                LibrarySort.Recent to stringResource(R.string.library_sort_recent),
                                LibrarySort.Name to stringResource(R.string.library_sort_name),
                                LibrarySort.Playtime to stringResource(R.string.library_sort_playtime),
                            )
                            SectionHeader(
                                stringResource(R.string.library_section_more_games),
                                modifier = Modifier.padding(top = 8.dp),
                            ) {
                                if (games.size >= 4) {
                                    Segmented(
                                        options = LibrarySort.entries,
                                        selected = ui.sort,
                                        onSelect = model::setSort,
                                        label = { sortLabels.getValue(it) },
                                    )
                                } else {
                                    Text(
                                        "${rest.size}",
                                        style = Amphora.type.mono,
                                        color = Amphora.colors.textFaint,
                                    )
                                }
                            }
                        }
                        gridItems(rest, layout.columns(if (layout.wide) 208.dp else 144.dp, 16.dp), key = {
                            it.id
                        }, contentType = "games", spacing = 16.dp) { game ->
                            GameCard(
                                game = game,
                                running = ui.liveGameId == game.id,
                                onOpen = { onOpenGame(game.id) },
                            )
                        }
                    }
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
                gridItems(
                    BuiltinTool.entries,
                    layout.columns(232.dp),
                    key = { it.name },
                    contentType = "tools",
                ) { tool ->
                    ToolTile(tool, enabled = ui.canLaunch, gate = gate)
                }
            }
            if (hasStorageAccess && showNotifPrompt) {
                item(key = "notif-strip", contentType = "readiness") {
                    OptionalNotificationBar(
                        onAllow = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onDismiss = { notifDismissed = true },
                    )
                }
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
    val compact = Amphora.compact
    Panel(
        modifier = modifier.fillMaxWidth(),
        border = if (needsStorage) colors.warn.copy(alpha = 0.28f) else colors.hairline,
        contentPadding = if (compact) PaddingValues(horizontal = 12.dp, vertical = 10.dp) else PaddingValues(16.dp),
    ) {
        if (!compact) {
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
        }
        if (needsStorage) {
            if (!compact) Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                IconTile(Icons.Outlined.Key, tint = colors.warn)
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.library_readiness_storage_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stringResource(R.string.library_readiness_storage_detail),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        maxLines = if (compact) 1 else 3,
                        overflow = TextOverflow.Ellipsis,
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
private fun HeroGameCard(
    game: Game,
    artwork: GameArtwork,
    resolved: ResolvedSettings?,
    prefix: PrefixInfo?,
    running: Boolean,
    canLaunch: Boolean,
    wide: Boolean,
    onOpen: () -> Unit,
    onPlay: (Rect?) -> Unit,
    onResume: () -> Unit,
) {
    val colors = Amphora.colors
    val now by rememberNow(periodMillis = 60_000)
    val shape = MaterialTheme.shapes.large
    var playBounds by remember { mutableStateOf<Rect?>(null) }
    val openLabel = stringResource(R.string.library_open_game, game.title)
    val meta = buildList {
        game.lastPlayedAt?.let { add(formatAgo(it, now)) }
        if (game.playSeconds > 0L) add(formatHeroPlaytime(game.playSeconds))
    }.joinToString(" · ")

    Box(
        Modifier
            .fillMaxWidth()
            .then(if (wide) Modifier.height(296.dp) else Modifier)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.hairlineStrong, shape)
            .clickable(onClickLabel = openLabel, onClick = onOpen),
    ) {
        GameCoverBackdrop(seed = game.id, palette = artwork.palette, modifier = Modifier.matchParentSize())
        Row(
            Modifier
                .fillMaxWidth()
                .then(if (wide) Modifier.fillMaxHeight() else Modifier)
                .padding(if (wide) 22.dp else 12.dp),
            horizontalArrangement = Arrangement.spacedBy(if (wide) 26.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GameCover(
                seed = game.id,
                title = game.title,
                icon = artwork.icon,
                cover = artwork.cover,
                palette = artwork.palette,
                modifier = if (wide) Modifier.fillMaxHeight() else Modifier.width(88.dp),
            )
            Column(Modifier.weight(1f).then(if (wide) Modifier.fillMaxHeight() else Modifier)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (running) {
                        StatusDot(Tone.Ok, pulse = true, size = 6.dp)
                    }
                    Text(
                        stringResource(
                            when {
                                running -> R.string.pill_running
                                game.lastPlayedAt != null -> R.string.library_hero_recent
                                else -> R.string.library_hero_ready
                            },
                        ).uppercase(),
                        style = Amphora.type.overline,
                        color = if (running) colors.ok else colors.textMuted,
                    )
                }
                Spacer(Modifier.height(if (wide) 10.dp else 6.dp))
                Text(
                    game.title,
                    style =
                    if (wide) {
                        MaterialTheme.typography.headlineLarge.copy(fontSize = 30.sp, lineHeight = 36.sp)
                    } else {
                        MaterialTheme.typography.titleLarge
                    },
                    color = colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    meta.ifEmpty { game.arch.label },
                    style = Amphora.type.mono,
                    color = colors.textMuted,
                    maxLines = 1,
                )
                if (wide) {
                    Spacer(Modifier.weight(1f))
                } else {
                    Spacer(Modifier.height(10.dp))
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(if (wide) 12.dp else 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (running) {
                        AmphoraButton(
                            stringResource(R.string.game_btn_resume),
                            onClick = onResume,
                            kind = ButtonKind.Primary,
                            size = if (wide) ButtonSize.Large else ButtonSize.Compact,
                            icon = Icons.Outlined.PlayArrow,
                        )
                    } else {
                        AmphoraButton(
                            stringResource(R.string.game_btn_play),
                            onClick = { onPlay(playBounds) },
                            modifier =
                            Modifier.launchAnchor(LocalAppGraph.current.launcher.anchors, LaunchTarget.Play(game)) {
                                playBounds = it
                            },
                            kind = ButtonKind.Primary,
                            size = if (wide) ButtonSize.Large else ButtonSize.Compact,
                            icon = Icons.Outlined.PlayArrow,
                            enabled = canLaunch,
                        )
                    }
                    AmphoraButton(
                        stringResource(R.string.library_hero_details),
                        onClick = onOpen,
                        kind = ButtonKind.Secondary,
                        size = if (wide) ButtonSize.Large else ButtonSize.Compact,
                        icon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    )
                }
            }
            if (wide) {
                HeroSpecColumn(
                    game = game,
                    resolved = resolved,
                    prefix = prefix,
                    modifier = Modifier.width(256.dp).fillMaxHeight(),
                )
            }
        }
    }
}

/** Analogue-OS style archival spec readout filling the right column of the wide Hero. */
@Composable
internal fun HeroSpecColumn(
    game: Game,
    resolved: ResolvedSettings?,
    prefix: PrefixInfo?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colors = Amphora.colors
    val graph = LocalAppGraph.current
    val canTranslate = remember(graph) { Component.Fex in graph.sdk.recipe.components }

    val displayValue =
        if (resolved == null) {
            "—"
        } else {
            val resRaw = resolved.value(SettingsCatalog.RESOLUTION)
            val res = when (resRaw) {
                "screen" -> stringResource(R.string.game_profile_res_screen)
                "custom" -> resolved.value(SettingsCatalog.RESOLUTION_CUSTOM).ifEmpty { "1280x720" }.replace('x', '×')
                else -> resRaw.replace('x', '×')
            }
            val scale = when (resolved.value(SettingsCatalog.SCALE)) {
                "stretch" -> stringResource(R.string.game_profile_scale_stretch)
                "integer" -> stringResource(R.string.game_profile_scale_integer)
                else -> stringResource(R.string.game_profile_scale_fit)
            }
            "$res · $scale"
        }
    val graphicsValue =
        when {
            resolved == null -> "—"
            resolved.value("d3d.d3d11") == "wined3d" -> "WineD3D"
            else -> "DXVK · Turnip"
        }
    val syncValue =
        when {
            resolved == null -> "—"
            resolved.value("wine.sync") == "wineserver" -> "wineserver"
            else -> "fsync"
        }
    val prefixValue =
        when {
            prefix == null ->
                when {
                    game.arch.native -> game.arch.label
                    canTranslate -> "${game.arch.label} · FEX"
                    else -> game.arch.label
                }
            prefix.stale -> stringResource(R.string.pill_rebuild)
            prefix.initialized -> Formats.bytes(prefix.bytes)
            else -> stringResource(R.string.pill_not_created)
        }

    Row(
        modifier =
        modifier.then(
            if (onClick != null) {
                Modifier.clip(MaterialTheme.shapes.small).clickable(onClick = onClick)
            } else {
                Modifier
            },
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .padding(vertical = 4.dp)
                .width(1.dp)
                .background(colors.hairline),
        )
        Spacer(Modifier.width(22.dp))
        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
            Text(
                stringResource(R.string.library_hero_spec_title).uppercase(),
                style = Amphora.type.overline,
                color = colors.textMuted,
            )
            Spacer(Modifier.height(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HeroSpecRow(stringResource(R.string.library_spec_display), displayValue)
                HeroSpecRow(stringResource(R.string.library_spec_graphics), graphicsValue)
                HeroSpecRow(stringResource(R.string.library_spec_sync), syncValue)
                HeroSpecRow(stringResource(R.string.library_spec_prefix), prefixValue)
            }
            Spacer(Modifier.weight(1f))
            Text(
                when {
                    game.arch.native -> stringResource(R.string.game_arch_native, game.arch.label)
                    canTranslate -> stringResource(R.string.game_arch_fex, game.arch.label)
                    else -> stringResource(R.string.game_arch_no_fex, game.arch.label)
                },
                style = Amphora.type.monoSmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HeroSpecRow(label: String, value: String) {
    val colors = Amphora.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            label,
            style = Amphora.type.monoSmall,
            color = colors.textMuted,
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        Text(
            value,
            style = Amphora.type.monoSmall,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun UnsupportedDeviceBanner(support: Support.Unsupported, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val context = LocalContext.current
    Panel(
        modifier = modifier.fillMaxWidth(),
        border = colors.danger.copy(alpha = 0.3f),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 6.dp)) {
                StatusDot(Tone.Danger)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.library_unsupported_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.text,
                    )
                    StatusPill(stringResource(R.string.pill_unsupported), Tone.Danger)
                }
                Text(
                    support.reason(context),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.danger,
                )
                Text(
                    stringResource(R.string.library_unsupported_detail),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
            }
        }
    }
}

@Composable
private fun OptionalNotificationBar(onAllow: () -> Unit, onDismiss: () -> Unit) {
    val colors = Amphora.colors
    Panel(
        modifier = Modifier.fillMaxWidth(),
        color = colors.surface,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                Icons.Outlined.NotificationsNone,
                contentDescription = null,
                tint = colors.textFaint,
                modifier = Modifier.size(18.dp),
            )
            Text(
                stringResource(R.string.library_readiness_notif_detail),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            AmphoraButton(
                stringResource(R.string.library_readiness_allow),
                onAllow,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
            )
            AmphoraButton(
                stringResource(R.string.library_readiness_dismiss),
                onDismiss,
                kind = ButtonKind.Ghost,
                size = ButtonSize.Compact,
            )
        }
    }
}

@Composable
private fun formatHeroPlaytime(seconds: Long): String {
    val mins = seconds / 60L
    return when {
        mins < 1L -> stringResource(R.string.playtime_less_than_min)
        mins < 60L -> stringResource(R.string.playtime_minutes, mins)
        else -> stringResource(R.string.playtime_hours_minutes, mins / 60L, mins % 60L)
    }
}

@Composable
private fun GameCard(game: Game, running: Boolean, onOpen: () -> Unit) {
    val colors = Amphora.colors
    val now by rememberNow(periodMillis = 60_000)
    val openLabel = stringResource(R.string.library_open_game, game.title)
    val artwork = rememberGameArtwork(game)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.98f else 1f,
        animationSpec = tween(90),
        label = "cardPress",
    )
    val cardShape = MaterialTheme.shapes.large
    val metaText =
        if (game.lastPlayedAt != null) {
            buildList {
                add(formatAgo(game.lastPlayedAt!!, now))
                if (game.playSeconds > 0L) add(formatHeroPlaytime(game.playSeconds))
            }.joinToString(" · ")
        } else {
            stringResource(R.string.library_never_played)
        }

    Column(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(cardShape)
            .background(colors.surface)
            .border(1.dp, if (running) colors.ok.copy(alpha = 0.45f) else colors.hairline, cardShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClickLabel = openLabel,
                onClick = onOpen,
            ),
    ) {
        Box {
            GameCover(
                seed = game.id,
                title = game.title,
                icon = artwork.icon,
                cover = artwork.cover,
                palette = artwork.palette,
                shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp),
                bordered = false,
                modifier = Modifier.fillMaxWidth(),
            )
            if (running) {
                StatusPill(
                    stringResource(R.string.pill_running),
                    Tone.Ok,
                    pulse = true,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .background(colors.canvas.copy(alpha = 0.65f), CircleShape),
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                game.title,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    metaText,
                    style = Amphora.type.monoSmall.copy(fontSize = 11.sp),
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    game.arch.label,
                    style = Amphora.type.monoSmall.copy(fontSize = 11.sp),
                    color = colors.textFaint,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ToolTile(tool: BuiltinTool, enabled: Boolean, gate: LaunchGate) {
    val colors = Amphora.colors
    var tileBounds by remember { mutableStateOf<Rect?>(null) }
    Panel(
        modifier =
        Modifier
            .fillMaxWidth()
            .launchAnchor(LocalAppGraph.current.launcher.anchors, LaunchTarget.Tool(tool)) { tileBounds = it }
            .alpha(if (enabled) 1f else 0.5f),
        contentPadding = PaddingValues(14.dp),
        onClick = if (enabled) ({ gate.request(LaunchTarget.Tool(tool), tileBounds, accentMorph = false) }) else null,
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
