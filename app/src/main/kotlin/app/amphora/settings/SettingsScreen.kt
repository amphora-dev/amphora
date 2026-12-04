package app.amphora.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.amphora.LocalAppGraph
import app.amphora.R
import app.amphora.sdk.settings.Availability
import app.amphora.sdk.settings.ResolvedSetting
import app.amphora.sdk.settings.SettingGroup
import app.amphora.sdk.settings.SettingLevel
import app.amphora.sdk.settings.SettingType
import app.amphora.sdk.settings.SettingsCatalog
import app.amphora.sdk.settings.ValueSource
import app.amphora.shell.ConfirmDialog
import app.amphora.shell.FixedScreen
import app.amphora.shell.Screen
import app.amphora.ui.components.AmphoraHaptics
import app.amphora.ui.components.AmphoraSwitch
import app.amphora.ui.components.EmptyState
import app.amphora.ui.components.Hairline
import app.amphora.ui.components.IconAction
import app.amphora.ui.components.Panel
import app.amphora.ui.components.SectionHeader
import app.amphora.ui.components.Segmented
import app.amphora.ui.components.StatusDot
import app.amphora.ui.components.Tag
import app.amphora.ui.components.Tone
import app.amphora.ui.components.verticalScrollEdgeFade
import app.amphora.ui.theme.Amphora

/** Global settings when [gameId] is null, otherwise one game's overrides. */
@Composable
fun SettingsScreen(gameId: String?, onBack: (() -> Unit)?) {
    val graph = LocalAppGraph.current
    val model = viewModel { SettingsViewModel(graph, gameId) }
    val ui by model.state.collectAsStateWithLifecycle()
    val liveSessionTitle by model.liveSessionTitle.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmReset by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedGroupName by rememberSaveable { mutableStateOf<String?>(null) }
    var modifiedOnly by rememberSaveable { mutableStateOf(false) }

    when (val state = ui) {
        SettingsUi.Loading -> Screen(
            title = if (gameId == null) stringResource(R.string.settings_title) else " ",
            onBack = onBack,
        ) {}
        SettingsUi.GameMissing ->
            Screen(
                title = stringResource(R.string.settings_game_title),
                overline = stringResource(R.string.settings_overline_game),
                onBack = onBack,
            ) {
                item {
                    Panel(Modifier.fillMaxWidth()) {
                        EmptyState(Icons.Outlined.ErrorOutline, stringResource(R.string.game_missing_title))
                    }
                }
            }
        is SettingsUi.Ready -> {
            val game = (state.context as? SettingsContext.ForGame)?.game
            val androidContext = LocalContext.current
            val title = game?.title ?: stringResource(R.string.settings_title)
            val overline = stringResource(
                if (game != null) R.string.settings_overline_game else R.string.settings_overline_global,
            )
            val subtitle = stringResource(
                if (game != null) R.string.settings_subtitle_game else R.string.settings_subtitle_global,
            )
            val trimmedQuery = query.trim()
            val visibleGroups = remember(state.groups, trimmedQuery, androidContext) {
                val nonEmpty = state.groups.filter { it.items.isNotEmpty() || it.hidden > 0 }
                if (trimmedQuery.isEmpty()) {
                    nonEmpty
                } else {
                    nonEmpty.mapNotNull { g ->
                        val matched = g.items.filter { item ->
                            item.spec.doc.title(androidContext).contains(trimmedQuery, ignoreCase = true) ||
                                item.spec.doc.summary(androidContext).contains(trimmedQuery, ignoreCase = true) ||
                                item.spec.id.contains(trimmedQuery, ignoreCase = true)
                        }
                        if (matched.isEmpty()) null else g.copy(items = matched, hidden = 0)
                    }
                }
            }
            val selectedGroup = selectedGroupName?.let { name ->
                visibleGroups.firstOrNull { it.group.name == name }?.group
            }
            LaunchedEffect(state.setHere) {
                if (state.setHere == 0 && modifiedOnly) modifiedOnly = false
            }
            val displayedGroups =
                when {
                    trimmedQuery.isNotEmpty() -> visibleGroups
                    modifiedOnly ->
                        visibleGroups.mapNotNull { g ->
                            val changed = g.items.filter { state.context.setHere(it) }
                            if (changed.isEmpty()) null else g.copy(items = changed, hidden = 0)
                        }
                    selectedGroup == null -> visibleGroups
                    else -> visibleGroups.filter { it.group == selectedGroup }
                }

            val onInlineSet: (String, String?) -> Unit = { id, value ->
                val opensCustomSheet = id == SettingsCatalog.RESOLUTION && value == "custom"
                model.set(id, value, showUndo = !opensCustomSheet)
                if (opensCustomSheet) {
                    editing = SettingsCatalog.RESOLUTION_CUSTOM
                }
            }

            val inspecting = editing?.let(state::item)
            LaunchedEffect(editing, inspecting) {
                if (editing != null && inspecting == null) editing = null
            }
            // Never let a bottom snackbar collide with an open Inspector side sheet.
            LaunchedEffect(inspecting != null) {
                if (inspecting != null) graph.messages.dismiss()
            }
            val displayedCount = displayedGroups.sumOf { it.items.size }

            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wide = maxWidth >= 780.dp
                if (wide) {
                    FixedScreen(
                        title = title,
                        overline = overline,
                        subtitle = subtitle,
                        edgeToEdgeBottom = true,
                        onBack = onBack,
                        actions = {
                            IconAction(
                                Icons.Outlined.RestartAlt,
                                stringResource(R.string.settings_reset_all_desc),
                                { confirmReset = ALL },
                                enabled = state.setHere > 0,
                            )
                        },
                    ) {
                        SettingsToolbar(
                            state = state,
                            shownCount = displayedCount,
                            query = query,
                            onQuery = { query = it },
                            onLevel = model::setLevel,
                            wide = true,
                        )
                        liveSessionTitle?.let { runningTitle ->
                            LiveSessionNotice(runningTitle)
                        }
                        Row(
                            Modifier.fillMaxWidth().weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            GroupSidebar(
                                groups = state.groups.filter { it.items.isNotEmpty() || it.hidden > 0 },
                                selected = if (trimmedQuery.isNotEmpty() || modifiedOnly) null else selectedGroup,
                                modifiedOnly = trimmedQuery.isEmpty() && modifiedOnly,
                                totalModified = state.setHere,
                                onSelect = {
                                    query = ""
                                    modifiedOnly = false
                                    selectedGroupName = it?.name
                                },
                                onSelectModified = {
                                    query = ""
                                    modifiedOnly = true
                                    selectedGroupName = null
                                },
                                modifier = Modifier.width(216.dp).fillMaxHeight(),
                            )
                            LazyColumn(
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                contentPadding = PaddingValues(bottom = 44.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                if (displayedGroups.isEmpty()) {
                                    item(key = "search-empty") {
                                        Panel(Modifier.fillMaxWidth()) {
                                            EmptyState(
                                                Icons.Outlined.Search,
                                                stringResource(R.string.settings_search_empty, trimmedQuery),
                                            )
                                        }
                                    }
                                } else {
                                    displayedGroups.forEach { group ->
                                        item(key = "group:${group.group.name}", contentType = "group") {
                                            GroupPanel(
                                                group = group,
                                                context = state.context,
                                                level = state.level,
                                                wide = true,
                                                onOpen = { editing = it },
                                                onSet = onInlineSet,
                                                onReset = { confirmReset = group.group.name },
                                                onShowMore = { model.setLevel(nextLevel(state.level)) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Screen(
                        title = title,
                        overline = overline,
                        subtitle = subtitle,
                        maxWidth = 820.dp,
                        onBack = onBack,
                        actions = {
                            IconAction(
                                Icons.Outlined.RestartAlt,
                                stringResource(R.string.settings_reset_all_desc),
                                { confirmReset = ALL },
                                enabled = state.setHere > 0,
                            )
                        },
                    ) {
                        item(key = "toolbar") {
                            SettingsToolbar(
                                state = state,
                                shownCount = visibleGroups.sumOf { it.items.size },
                                query = query,
                                onQuery = { query = it },
                                onLevel = model::setLevel,
                                wide = false,
                            )
                        }
                        liveSessionTitle?.let { runningTitle ->
                            item(key = "live-notice") {
                                LiveSessionNotice(runningTitle)
                            }
                        }
                        if (visibleGroups.isEmpty()) {
                            item(key = "search-empty") {
                                Panel(Modifier.fillMaxWidth()) {
                                    EmptyState(
                                        Icons.Outlined.Search,
                                        stringResource(R.string.settings_search_empty, trimmedQuery),
                                    )
                                }
                            }
                        } else {
                            visibleGroups.forEach { group ->
                                item(key = "group:${group.group.name}", contentType = "group") {
                                    GroupPanel(
                                        group = group,
                                        context = state.context,
                                        level = state.level,
                                        wide = false,
                                        onOpen = { editing = it },
                                        onSet = onInlineSet,
                                        onReset = { confirmReset = group.group.name },
                                        onShowMore = { model.setLevel(nextLevel(state.level)) },
                                    )
                                }
                            }
                        }
                    }
                }

                SettingInspectorOverlay(
                    item = inspecting,
                    context = state.context,
                    showId = state.level != SettingLevel.Basic,
                    wide = wide,
                    onSet = { value -> inspecting?.let { model.set(it.spec.id, value) } },
                    onDismiss = { editing = null },
                )
            }

            confirmReset?.let { which ->
                val group = SettingGroup.entries.firstOrNull { it.name == which }
                ConfirmDialog(
                    title =
                    if (group == null) {
                        stringResource(R.string.settings_reset_all_title)
                    } else {
                        stringResource(R.string.settings_reset_group_title, stringResource(group.titleRes))
                    },
                    message =
                    stringResource(
                        when {
                            game != null && group == null -> R.string.settings_reset_game_all
                            game != null -> R.string.settings_reset_game_group
                            group == null -> R.string.settings_reset_global_all
                            else -> R.string.settings_reset_global_group
                        },
                    ),
                    confirmLabel = stringResource(R.string.btn_reset),
                    onConfirm = { model.reset(group) },
                    onDismiss = { confirmReset = null },
                )
            }
        }
    }
}

private const val ALL = "*"

private fun nextLevel(level: SettingLevel): SettingLevel = SettingLevel.entries.getOrElse(level.ordinal + 1) { level }

@Composable
private fun SettingsToolbar(
    state: SettingsUi.Ready,
    shownCount: Int,
    query: String,
    onQuery: (String) -> Unit,
    onLevel: (SettingLevel) -> Unit,
    wide: Boolean,
) {
    val colors = Amphora.colors
    val levelLabels = SettingLevel.entries.associateWith { stringResource(it.labelRes) }
    if (wide) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Segmented(SettingLevel.entries, state.level, onLevel, label = { levelLabels.getValue(it) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.settings_showing, shownCount),
                    style = Amphora.type.monoSmall,
                    color = colors.textFaint,
                )
                if (state.setHere > 0) {
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.size(6.dp).clip(CircleShape).background(colors.accent))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.settings_modified, state.setHere),
                        style = Amphora.type.monoSmall,
                        color = colors.accent,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            SettingsSearchField(
                query = query,
                onQuery = onQuery,
                modifier = Modifier.width(248.dp),
            )
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Segmented(SettingLevel.entries, state.level, onLevel, label = { levelLabels.getValue(it) })
                Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.settings_showing, shownCount),
                        style = Amphora.type.monoSmall,
                        color = colors.textFaint,
                    )
                    if (state.setHere > 0) {
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.size(6.dp).clip(CircleShape).background(colors.accent))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.settings_modified, state.setHere),
                            style = Amphora.type.monoSmall,
                            color = colors.accent,
                        )
                    }
                }
            }
            SettingsSearchField(query = query, onQuery = onQuery, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun SettingsSearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.small
    Row(
        modifier = modifier
            .height(36.dp)
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, if (query.isNotEmpty()) colors.accent.copy(alpha = 0.45f) else colors.hairline, shape)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            Icons.Outlined.Search,
            contentDescription = null,
            tint = if (query.isNotEmpty()) colors.accent else colors.textFaint,
            modifier = Modifier.size(16.dp),
        )
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    stringResource(R.string.settings_search_placeholder),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(color = colors.text),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                Icons.Outlined.Close,
                contentDescription = stringResource(R.string.settings_inspector_close),
                tint = colors.textMuted,
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .clickable { onQuery("") },
            )
        }
    }
}

@Composable
private fun LiveSessionNotice(title: String) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.small
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, colors.ok.copy(alpha = 0.25f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusDot(Tone.Ok, pulse = true, size = 6.dp)
        Text(
            stringResource(R.string.settings_live_session_notice, title),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun GroupSidebar(
    groups: List<SettingsGroupUi>,
    selected: SettingGroup?,
    modifiedOnly: Boolean,
    totalModified: Int,
    onSelect: (SettingGroup?) -> Unit,
    onSelectModified: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    Column(
        modifier = modifier
            .verticalScrollEdgeFade(scroll)
            .verticalScroll(scroll)
            .padding(bottom = 44.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        SidebarRow(
            tag = null,
            title = stringResource(R.string.settings_group_all),
            modifiedCount = 0,
            selected = selected == null && !modifiedOnly,
            onClick = { onSelect(null) },
        )
        // Always mounted in a fixed slot so modifying the first setting never shifts categories below.
        SidebarRow(
            tag = null,
            title = stringResource(R.string.settings_group_modified),
            modifiedCount = totalModified,
            selected = modifiedOnly && totalModified > 0,
            enabled = totalModified > 0,
            onClick = onSelectModified,
        )
        Spacer(Modifier.height(4.dp))
        Hairline()
        Spacer(Modifier.height(4.dp))
        groups.forEach { g ->
            SidebarRow(
                tag = g.group.tag,
                title = stringResource(g.group.titleRes),
                modifiedCount = g.setHere,
                selected = !modifiedOnly && selected == g.group,
                onClick = { onSelect(g.group) },
            )
        }
    }
}

@Composable
private fun SidebarRow(
    tag: String?,
    title: String,
    modifiedCount: Int,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    val shape = MaterialTheme.shapes.small
    val bg by animateColorAsState(if (selected) colors.surfaceRaised else Color.Transparent, label = "sideBg")
    val border by animateColorAsState(if (selected) colors.hairlineStrong else Color.Transparent, label = "sideBorder")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(enabled = enabled, role = Role.Tab) {
                if (!selected) AmphoraHaptics.tick(view)
                onClick()
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(16.dp)
                .clip(CircleShape)
                .background(if (selected) colors.accent else Color.Transparent),
        )
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = if (selected) colors.text else colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (modifiedCount > 0) {
            Tag("$modifiedCount", tone = Tone.Accent)
        } else if (tag != null) {
            Text(
                tag,
                style = Amphora.type.overline,
                color = if (selected) colors.accent else colors.textFaint,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun GroupPanel(
    group: SettingsGroupUi,
    context: SettingsContext,
    level: SettingLevel,
    wide: Boolean,
    onOpen: (String) -> Unit,
    onSet: (String, String?) -> Unit,
    onReset: () -> Unit,
    onShowMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    Panel(
        modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = 16.dp, bottom = 6.dp),
    ) {
        Column(Modifier.padding(horizontal = 12.dp)) {
            SectionHeader(stringResource(group.group.titleRes), tag = group.group.tag) {
                if (group.setHere > 0) {
                    Tag(stringResource(R.string.settings_modified, group.setHere), tone = Tone.Accent)
                    IconAction(Icons.Outlined.RestartAlt, stringResource(R.string.settings_reset_group_desc), onReset)
                }
            }
            Text(
                stringResource(group.group.summaryRes),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
            )
        }
        Spacer(Modifier.height(8.dp))
        group.items.forEachIndexed { index, item ->
            if (index > 0) Hairline(Modifier.padding(horizontal = 12.dp))
            SettingRow(
                item = item,
                context = context,
                showId = level != SettingLevel.Basic,
                wide = wide,
                onOpen = { onOpen(item.spec.id) },
                onSet = { onSet(item.spec.id, it) },
            )
        }
        if (group.hidden > 0) {
            Hairline(Modifier.padding(horizontal = 12.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .clickable(onClick = onShowMore)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.UnfoldMore, null, tint = colors.textFaint, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    pluralStringResource(
                        R.plurals.settings_more_hidden,
                        group.hidden,
                        group.hidden,
                        stringResource(nextLevel(level).labelRes),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
            }
        }
    }
}

@Composable
private fun SettingRow(
    item: ResolvedSetting,
    context: SettingsContext,
    showId: Boolean,
    wide: Boolean,
    onOpen: () -> Unit,
    onSet: (String?) -> Unit,
) {
    val colors = Amphora.colors
    val androidContext = LocalContext.current
    val spec = item.spec
    val setHere = context.setHere(item)
    val available = item.availability == Availability.Available
    val title = spec.doc.title(androidContext)
    val editDesc = stringResource(R.string.settings_edit_desc, title)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClickLabel = editDesc, onClick = onOpen)
            .padding(start = 6.dp, end = 12.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Dedicated left margin indicator so modified rows never shift title alignment.
        Box(
            Modifier
                .width(3.dp)
                .height(22.dp)
                .clip(CircleShape)
                .background(if (setHere) colors.accent else Color.Transparent),
        )
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (available) colors.text else colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                SourceTag(item, context)
                if (spec.level == SettingLevel.Developer) {
                    Tag("dev", tone = Tone.Dev)
                }
            }
            Text(
                spec.doc.summary(androidContext),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = if (wide) 2 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
            val hasMetaTags = showId || item.availability != Availability.Available || item.invalid.isNotEmpty()
            if (hasMetaTags) {
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showId) {
                        Text(spec.id, style = Amphora.type.monoSmall, color = colors.textFaint)
                    }
                    when (val a = item.availability) {
                        is Availability.NeedsComponent -> Tag(
                            stringResource(
                                R.string.tag_needs_component,
                                stringResource(a.component.labelRes),
                                a.component.milestone,
                            ),
                            tone = Tone.Warn,
                        )
                        is Availability.Planned -> Tag(stringResource(R.string.tag_planned), tone = Tone.Info)
                        Availability.Available -> Unit
                    }
                    if (item.invalid.isNotEmpty()) {
                        Tag(stringResource(R.string.settings_tag_invalid), tone = Tone.Danger)
                    }
                }
            }
            if (item.fixOverridesGlobal) {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.settings_fix_overrides_global, item.fix?.reason.orEmpty()),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warn,
                )
            }
        }
        Spacer(Modifier.width(if (wide) 14.dp else 10.dp))
        Box(contentAlignment = Alignment.CenterEnd) {
            when (val type = spec.type) {
                SettingType.Toggle ->
                    AmphoraSwitch(
                        checked = item.value == SettingType.Toggle.ON,
                        onCheckedChange = { on -> onSet(if (on) SettingType.Toggle.ON else SettingType.Toggle.OFF) },
                    )
                is SettingType.Choice -> {
                    val inlineSegmented =
                        wide &&
                            type.options.size in 2..3 &&
                            type.options.all { it.available && it.label(androidContext).length <= 14 }
                    if (inlineSegmented) {
                        val labels = type.options.associate { it.key to it.label(androidContext) }
                        Segmented(
                            options = type.options.map { it.key },
                            selected = item.value,
                            onSelect = { onSet(it) },
                            label = { labels.getValue(it) },
                        )
                    } else {
                        InlineChoiceChip(
                            item = item,
                            type = type,
                            context = context,
                            setHere = setHere,
                            onPick = onSet,
                        )
                    }
                }
                is SettingType.Text ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            display(item, item.value),
                            style = Amphora.type.mono,
                            color = if (setHere) colors.accent else colors.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 168.dp),
                        )
                        Icon(
                            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = colors.textFaint,
                            modifier = Modifier.size(18.dp),
                        )
                    }
            }
        }
    }
}

/** 1-tap inline value chip with anchored dropdown menu — zero modal tax for multi-option enums. */
@Composable
private fun InlineChoiceChip(
    item: ResolvedSetting,
    type: SettingType.Choice,
    context: SettingsContext,
    setHere: Boolean,
    onPick: (String) -> Unit,
) {
    val colors = Amphora.colors
    val androidContext = LocalContext.current
    val view = LocalView.current
    var expanded by remember { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.small
    val inheritedKey = context.inherited(item)
    val valueText = display(item, item.value)
    Box {
        Row(
            modifier = Modifier
                .clip(shape)
                .background(if (expanded) colors.surfaceRaised else colors.surfaceSunken)
                .border(
                    1.dp,
                    if (expanded || setHere) colors.accent.copy(alpha = 0.45f) else colors.hairlineStrong,
                    shape,
                )
                .clickable(role = Role.DropdownList) {
                    AmphoraHaptics.tick(view)
                    expanded = true
                }
                .padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                valueText,
                style = MaterialTheme.typography.labelLarge,
                color = if (setHere) colors.accent else colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 160.dp),
            )
            Icon(
                Icons.Outlined.KeyboardArrowDown,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(16.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = colors.surfaceRaised,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .widthIn(min = 210.dp, max = 300.dp)
                .heightIn(max = 260.dp)
                .border(1.dp, colors.hairlineStrong, RoundedCornerShape(12.dp)),
        ) {
            type.options.forEach { option ->
                val isSelected = option.key == item.value
                val marker = when {
                    !option.available -> stringResource(R.string.editor_marker_unavailable)
                    option.key == inheritedKey ->
                        stringResource(
                            if (context is SettingsContext.ForGame) {
                                R.string.editor_marker_inherited
                            } else {
                                R.string.editor_marker_default
                            },
                        )
                    else -> null
                }
                val hasDetail = option.detail(androidContext) != null
                DropdownMenuItem(
                    enabled = option.available,
                    modifier = if (hasDetail) Modifier else Modifier.height(40.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = if (hasDetail) 6.dp else 0.dp),
                    onClick = {
                        expanded = false
                        if (!isSelected) {
                            AmphoraHaptics.tick(view)
                            onPick(option.key)
                        }
                    },
                    text = {
                        Row(
                            Modifier.fillMaxWidth().alpha(if (option.available) 1f else 0.45f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                                if (isSelected) {
                                    Icon(
                                        Icons.Outlined.Check,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    option.label(androidContext),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isSelected) colors.accent else colors.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                option.detail(androidContext)?.let { detail ->
                                    Text(
                                        detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textMuted,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (marker != null) Tag(marker)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun SourceTag(item: ResolvedSetting, context: SettingsContext) {
    when (item.source) {
        ValueSource.Default -> Unit
        ValueSource.Global ->
            if (context is SettingsContext.ForGame) {
                Tag(
                    stringResource(R.string.settings_source_global),
                    tone = Tone.Info,
                )
            }
        is ValueSource.Fix -> Tag(stringResource(R.string.settings_source_fix), tone = Tone.Warn)
        ValueSource.Game -> Tag(stringResource(R.string.settings_source_game), tone = Tone.Accent)
    }
}
