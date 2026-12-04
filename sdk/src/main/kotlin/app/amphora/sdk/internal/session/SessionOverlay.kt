package app.amphora.sdk.internal.session

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.amphora.sdk.R
import app.amphora.sdk.internal.window.ScaleMode
import app.amphora.sdk.internal.window.TouchMode
import app.amphora.sdk.logs.LogStore
import app.amphora.ui.components.AmphoraButton
import app.amphora.ui.components.AmphoraSideSheet
import app.amphora.ui.components.AmphoraSwitch
import app.amphora.ui.components.Backdrop
import app.amphora.ui.components.ButtonKind
import app.amphora.ui.components.CodeWell
import app.amphora.ui.components.CoverPalette
import app.amphora.ui.components.GameCover
import app.amphora.ui.components.Hairline
import app.amphora.ui.components.Panel
import app.amphora.ui.components.ProgressTrack
import app.amphora.ui.components.SectionLabel
import app.amphora.ui.components.Segmented
import app.amphora.ui.components.StatusDot
import app.amphora.ui.components.StatusPill
import app.amphora.ui.components.Tag
import app.amphora.ui.components.Tone
import app.amphora.ui.components.Wordmark
import app.amphora.ui.components.defaultCoverPalette
import app.amphora.ui.components.extractCoverPalette
import app.amphora.ui.components.loadLocalCoverBitmap
import app.amphora.ui.components.verticalScrollEdgeFade
import app.amphora.ui.format.Formats
import app.amphora.ui.theme.Amphora
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal interface OverlayActions {
    fun resume()

    fun keyboard()

    fun end()

    fun close()

    fun setScale(mode: ScaleMode)

    fun setHud(mode: HudMode)

    fun setHudCorner(corner: HudCorner)

    fun setTouchMode(mode: TouchMode)

    fun setVirtualGamepad(enabled: Boolean)

    fun setGamepadScale(scale: GamepadScale)

    fun setGamepadOpacity(opacity: GamepadOpacity)

    fun sendShortcutKey(keyCode: Int, metaState: Int = 0)

    fun dismissTrackpadGuide()
}

/** Everything the session shows on top of (or instead of) the Wine desktop. */
@Composable
internal fun SessionOverlay(ui: SessionUi, actions: OverlayActions) {
    when (ui.stage) {
        Stage.Driver, Stage.Launch, Stage.Desktop, Stage.GameWindow, Stage.Failed -> BootScreen(ui, actions)
        Stage.Ending -> EndingScreen(ui)
        Stage.Running -> {
            if (ui.trackpadGuideVisible && !ui.menuOpen) {
                TrackpadGuideOverlay(onDismiss = actions::dismissTrackpadGuide)
            }
            SessionMenu(ui, actions)
        }
    }
}

@Composable
private fun TrackpadGuideOverlay(onDismiss: () -> Unit) {
    val colors = Amphora.colors
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.canvas.copy(alpha = 0.50f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Panel(
            Modifier.widthIn(max = 360.dp).padding(24.dp),
            contentPadding = PaddingValues(20.dp),
        ) {
            SectionLabel(stringResource(R.string.amphora_menu_touch))
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.amphora_trackpad_guide_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.text,
            )
            Spacer(Modifier.height(12.dp))
            Hairline()
            Spacer(Modifier.height(10.dp))
            val tips = listOf(
                R.string.amphora_trackpad_guide_move,
                R.string.amphora_trackpad_guide_left,
                R.string.amphora_trackpad_guide_drag,
                R.string.amphora_trackpad_guide_right,
                R.string.amphora_trackpad_guide_scroll,
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                tips.forEach { res ->
                    Text(
                        stringResource(res),
                        style = Amphora.type.monoSmall,
                        color = colors.text,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                stringResource(R.string.amphora_trackpad_guide_dismiss),
                style = MaterialTheme.typography.bodySmall,
                color = colors.accent,
            )
        }
    }
}

private data class BootArtwork(
    val icon: ImageBitmap? = null,
    val cover: ImageBitmap? = null,
    val palette: CoverPalette? = null,
)

@Composable
private fun BootScreen(ui: SessionUi, actions: OverlayActions) {
    val colors = Amphora.colors
    val failed = ui.stage == Stage.Failed
    val seed = ui.gameId ?: ui.title
    val artwork by produceState(BootArtwork(), ui.iconPath, ui.exePath) {
        value =
            withContext(Dispatchers.IO) {
                val iconBitmap = ui.iconPath?.let { BitmapFactory.decodeFile(it) }
                val coverBitmap = ui.exePath?.let(::loadLocalCoverBitmap)
                val palette = (coverBitmap ?: iconBitmap)?.let(::extractCoverPalette)
                BootArtwork(
                    icon = iconBitmap?.asImageBitmap(),
                    cover = coverBitmap?.asImageBitmap(),
                    palette = palette,
                )
            }
    }
    val log = if (failed) rememberLogTail(ui.logFile, lines = 14) else emptyList()
    val ambientGlow =
        if (failed) {
            colors.danger
        } else {
            (artwork.palette ?: defaultCoverPalette(seed)).from
        }

    Backdrop(Modifier.fillMaxSize(), glow = ambientGlow) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 32.dp, vertical = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Wordmark()
                Spacer(Modifier.weight(1f))
                Elapsed(ui.startedAt, running = !failed)
            }
            Spacer(Modifier.height(24.dp))
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = if (failed) Alignment.TopStart else Alignment.Center,
            ) {
                val wide = maxWidth > 720.dp
                when {
                    failed && wide -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                            BootStatus(ui, log, Modifier.weight(0.9f).fillMaxHeight(), actions)
                            LogPanel(log, failed = true, Modifier.weight(1.1f).fillMaxHeight())
                        }
                    }
                    failed -> {
                        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                            BootStatus(ui, log, Modifier.fillMaxWidth(), actions)
                            LogPanel(log, failed = true, Modifier.fillMaxWidth().weight(1f))
                        }
                    }
                    wide -> {
                        // Game-first launch stage: compact cover + progress group dead-centered on screen.
                        Row(
                            modifier = Modifier.widthIn(max = 640.dp),
                            horizontalArrangement = Arrangement.spacedBy(36.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (ui.isGame) {
                                GameCover(
                                    seed = seed,
                                    title = ui.title,
                                    icon = artwork.icon,
                                    cover = artwork.cover,
                                    palette = artwork.palette,
                                    modifier = Modifier.width(196.dp),
                                )
                            }
                            BootStatus(ui, log, Modifier.widthIn(min = 280.dp, max = 380.dp), actions)
                        }
                    }
                    else -> {
                        Column(
                            modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            if (ui.isGame) {
                                GameCover(
                                    seed = seed,
                                    title = ui.title,
                                    icon = artwork.icon,
                                    cover = artwork.cover,
                                    palette = artwork.palette,
                                    modifier = Modifier.width(104.dp),
                                )
                            }
                            BootStatus(ui, log, Modifier.fillMaxWidth(), actions)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BootStatus(ui: SessionUi, logLines: List<String>, modifier: Modifier, actions: OverlayActions) {
    val colors = Amphora.colors
    val context = LocalContext.current
    val failed = ui.stage == Stage.Failed
    var copied by remember { mutableStateOf(false) }
    Column(modifier.verticalScroll(rememberScrollState())) {
        SectionLabel(
            stringResource(if (failed) R.string.amphora_session_failed else R.string.amphora_session_starting),
            color = if (failed) colors.danger else colors.textFaint,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            ui.title,
            style = MaterialTheme.typography.headlineLarge.copy(fontSize = 30.sp, lineHeight = 36.sp),
            color = colors.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "${ui.desktop.width}×${ui.desktop.height} · ${ui.graphicsStack}",
            style = Amphora.type.monoSmall,
            color = colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(24.dp))
        val steps =
            if (ui.isGame) {
                listOf(Stage.Driver, Stage.Launch, Stage.Desktop, Stage.GameWindow)
            } else {
                listOf(Stage.Driver, Stage.Launch, Stage.Desktop)
            }
        val reached = if (failed) -1 else steps.indexOf(ui.stage)
        steps.forEachIndexed { index, step ->
            StepRow(
                label = stringResource(step.labelRes),
                state =
                when {
                    failed -> if (index == steps.lastIndex) StepState.Failed else StepState.Unknown
                    index < reached -> StepState.Done
                    index == reached -> StepState.Active
                    else -> StepState.Pending
                },
            )
        }
        Spacer(Modifier.height(20.dp))
        if (failed) {
            Text(
                ui.failure ?: stringResource(R.string.amphora_stage_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.danger,
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AmphoraButton(
                    stringResource(R.string.amphora_btn_close),
                    onClick = actions::close,
                    kind = ButtonKind.Primary,
                    icon = OverlayIcons.Close,
                )
                if (logLines.isNotEmpty()) {
                    AmphoraButton(
                        stringResource(if (copied) R.string.amphora_log_copied else R.string.amphora_btn_copy_log),
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val payload = buildString {
                                appendLine("${ui.title} · ${ui.runtime}")
                                ui.failure?.let { appendLine(it) }
                                appendLine()
                                logLines.forEach { appendLine(it) }
                            }
                            cm?.setPrimaryClip(ClipData.newPlainText("Amphora log", payload))
                            copied = true
                        },
                        kind = ButtonKind.Secondary,
                    )
                }
            }
        } else {
            AmphoraButton(
                stringResource(R.string.amphora_btn_cancel),
                onClick = actions::end,
                kind = ButtonKind.Ghost,
                icon = OverlayIcons.Close,
            )
        }
    }
}

private enum class StepState { Pending, Active, Done, Failed, Unknown }

@Composable
private fun StepRow(label: String, state: StepState) {
    val colors = Amphora.colors
    Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            when (state) {
                StepState.Done -> Icon(OverlayIcons.Check, null, tint = colors.ok, modifier = Modifier.size(16.dp))
                StepState.Active -> StatusDot(Tone.Accent, pulse = true, size = 7.dp)
                StepState.Failed -> StatusDot(Tone.Danger, size = 7.dp)
                StepState.Pending, StepState.Unknown -> StatusDot(Tone.Neutral, size = 5.dp)
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color =
            when (state) {
                StepState.Active -> colors.text
                StepState.Done -> colors.textMuted
                StepState.Failed -> colors.danger
                StepState.Pending, StepState.Unknown -> colors.textFaint
            },
        )
    }
}

@Composable
private fun LogPanel(lines: List<String>, failed: Boolean, modifier: Modifier) {
    Column(modifier) {
        SectionLabel(stringResource(R.string.amphora_log_tail))
        Spacer(Modifier.height(8.dp))
        CodeWell(
            lines,
            Modifier.fillMaxWidth().weight(1f, fill = false),
            placeholder = stringResource(R.string.amphora_log_waiting),
            colorize = failed,
        )
    }
}

@Composable
private fun EndingScreen(ui: SessionUi) {
    val colors = Amphora.colors
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.canvas.copy(alpha = 0.86f))
            .clickable(remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center,
    ) {
        Panel(Modifier.widthIn(max = 380.dp).padding(24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(Tone.Warn, pulse = true)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.amphora_session_ending),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.text,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(ui.title, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
            Spacer(Modifier.height(16.dp))
            ProgressTrack(progress = null)
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.amphora_session_ending_detail),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
            )
        }
    }
}

private enum class SessionMenuTab { Quick, Session }

private data class MenuTelemetry(val rssMiB: Long? = null, val batteryTempC: Float? = null)

@Composable
private fun SessionMenu(ui: SessionUi, actions: OverlayActions) {
    val colors = Amphora.colors
    val context = LocalContext.current
    var activeTab by remember { mutableStateOf(SessionMenuTab.Quick) }
    var confirmEnd by remember { mutableStateOf(false) }

    LaunchedEffect(ui.menuOpen) {
        if (!ui.menuOpen) confirmEnd = false
    }

    val telemetry by produceState(MenuTelemetry(), ui.menuOpen) {
        if (!ui.menuOpen) return@produceState
        val pkg = context.packageName
        while (isActive) {
            val temp = readBatteryTempC(context)
            val rss = withContext(Dispatchers.IO) { readWineRssMiB(hostPackage = pkg) }
            value = MenuTelemetry(rssMiB = rss, batteryTempC = temp)
            delay(1000)
        }
    }

    AmphoraSideSheet(
        visible = ui.menuOpen,
        onDismiss = actions::resume,
        width = 388.dp,
        scrimAlpha = 0.30f,
        contentPadding = PaddingValues(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.amphora_session_label))
            Spacer(Modifier.weight(1f))
            StatusPill(stringResource(R.string.amphora_pill_running), Tone.Ok, pulse = true)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            ui.title,
            style = MaterialTheme.typography.titleLarge,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        TelemetryStrip(ui = ui, telemetry = telemetry)
        Spacer(Modifier.height(12.dp))
        Segmented(
            options = SessionMenuTab.entries,
            selected = activeTab,
            onSelect = {
                activeTab = it
                confirmEnd = false
            },
            label = { tabLabel(context, it) },
        )
        Spacer(Modifier.height(12.dp))
        Hairline()
        val bodyScroll = rememberScrollState()
        Column(
            modifier =
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScrollEdgeFade(bodyScroll)
                .verticalScroll(bodyScroll)
                .padding(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            when (activeTab) {
                SessionMenuTab.Quick -> QuickTab(ui = ui, actions = actions)
                SessionMenuTab.Session -> SessionTab(ui = ui)
            }
        }
        Hairline()
        Spacer(Modifier.height(12.dp))
        if (confirmEnd) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AmphoraButton(
                    stringResource(R.string.amphora_btn_cancel),
                    onClick = { confirmEnd = false },
                    kind = ButtonKind.Ghost,
                    icon = OverlayIcons.Close,
                    modifier = Modifier.weight(1f),
                )
                AmphoraButton(
                    stringResource(R.string.amphora_btn_confirm_end),
                    onClick = actions::end,
                    kind = ButtonKind.Danger,
                    icon = OverlayIcons.PowerSettingsNew,
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AmphoraButton(
                    stringResource(R.string.amphora_btn_resume),
                    onClick = actions::resume,
                    kind = ButtonKind.Primary,
                    icon = OverlayIcons.PlayArrow,
                    modifier = Modifier.weight(1f),
                )
                AmphoraButton(
                    stringResource(R.string.amphora_btn_end_session),
                    onClick = { confirmEnd = true },
                    kind = ButtonKind.Danger,
                    icon = OverlayIcons.PowerSettingsNew,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun TelemetryStrip(ui: SessionUi, telemetry: MenuTelemetry) {
    val colors = Amphora.colors
    val shape = RoundedCornerShape(8.dp)
    val metricsText =
        buildList {
            add("${ui.desktop.width}×${ui.desktop.height}")
            telemetry.rssMiB?.let { add("$it MiB") }
            telemetry.batteryTempC?.let { add(String.format(Locale.US, "%.1f°C", it)) }
        }.joinToString(" · ")
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, colors.hairline, shape)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = metricsText,
            style = Amphora.type.monoSmall,
            color = colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = Formats.clock(elapsedSeconds(ui.runningSince ?: ui.startedAt)),
            style = Amphora.type.monoSmall.copy(fontWeight = FontWeight.Medium),
            color = colors.text,
        )
    }
}

@Composable
private fun QuickTab(ui: SessionUi, actions: OverlayActions) {
    val colors = Amphora.colors
    val context = LocalContext.current

    InlineControlRow(stringResource(R.string.amphora_menu_hud)) {
        Segmented(
            options = HudMode.entries,
            selected = ui.hud,
            onSelect = actions::setHud,
            label = { hudLabel(context, it) },
        )
    }

    // Keep HUD Corner in a fixed slot (dimmed when HUD is off) so toggling HUD never shifts controls below.
    val hudActive = ui.hud != HudMode.Off
    Box(Modifier.alpha(if (hudActive) 1f else 0.38f)) {
        InlineControlRow(stringResource(R.string.amphora_menu_hud_position)) {
            Segmented(
                options = HudCorner.entries,
                selected = ui.hudCorner,
                onSelect = actions::setHudCorner,
                label = { hudCornerLabel(context, it) },
                enabled = hudActive,
            )
        }
    }

    InlineControlRow(stringResource(R.string.amphora_kv_scaling)) {
        Segmented(
            options = ScaleMode.entries,
            selected = ui.scale,
            onSelect = actions::setScale,
            label = { scaleLabel(context, it) },
        )
    }

    Hairline()

    InlineControlRow(stringResource(R.string.amphora_menu_touch)) {
        Segmented(
            options = TouchMode.entries,
            selected = ui.touchMode,
            onSelect = actions::setTouchMode,
            label = { touchLabel(context, it) },
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                stringResource(R.string.amphora_menu_virtual_gamepad),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.text,
            )
            val controllerBadge =
                if (ui.physicalGamepads > 0) {
                    pluralStringResource(
                        R.plurals.amphora_menu_controllers_connected,
                        ui.physicalGamepads,
                        ui.physicalGamepads,
                    )
                } else {
                    stringResource(R.string.amphora_menu_controllers_none)
                }
            Tag(
                text = controllerBadge,
                tone = if (ui.physicalGamepads > 0) Tone.Ok else Tone.Neutral,
            )
        }
        Spacer(Modifier.width(12.dp))
        AmphoraSwitch(
            checked = ui.virtualGamepad,
            onCheckedChange = actions::setVirtualGamepad,
        )
    }

    // Keep gamepad size & opacity in fixed inline slots (dimmed when off) so toggling never shifts quick keys below.
    Column(
        modifier = Modifier.alpha(if (ui.virtualGamepad) 1f else 0.38f),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        InlineControlRow(stringResource(R.string.amphora_menu_gamepad_size)) {
            Segmented(
                options = GamepadScale.entries,
                selected = ui.gamepadScale,
                onSelect = actions::setGamepadScale,
                label = { gamepadScaleLabel(context, it) },
                enabled = ui.virtualGamepad,
            )
        }
        InlineControlRow(stringResource(R.string.amphora_menu_gamepad_opacity)) {
            Segmented(
                options = GamepadOpacity.entries,
                selected = ui.gamepadOpacity,
                onSelect = actions::setGamepadOpacity,
                label = { it.label },
                enabled = ui.virtualGamepad,
            )
        }
    }

    Hairline()

    QuickControlBlock(stringResource(R.string.amphora_menu_quick_keys)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            QuickKeyCap("Esc", Modifier.weight(1f)) { actions.sendShortcutKey(KeyEvent.KEYCODE_ESCAPE) }
            QuickKeyCap("Tab", Modifier.weight(1f)) { actions.sendShortcutKey(KeyEvent.KEYCODE_TAB) }
            QuickKeyCap("Enter", Modifier.weight(1.15f)) { actions.sendShortcutKey(KeyEvent.KEYCODE_ENTER) }
            QuickKeyCap("F11", Modifier.weight(1f)) { actions.sendShortcutKey(KeyEvent.KEYCODE_F11) }
            QuickKeyCap("Alt+Tab", Modifier.weight(1.45f)) {
                actions.sendShortcutKey(KeyEvent.KEYCODE_TAB, KeyEvent.META_ALT_ON)
            }
        }
    }

    AmphoraButton(
        stringResource(R.string.amphora_btn_keyboard),
        onClick = actions::keyboard,
        icon = OverlayIcons.Keyboard,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun QuickKeyCap(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = Amphora.colors
    val view = LocalView.current
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier =
        modifier
            .height(40.dp)
            .clip(shape)
            .background(colors.surfaceRaised)
            .border(1.dp, colors.hairlineStrong, shape)
            .clickable {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = Amphora.type.monoSmall.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
            color = colors.text,
            maxLines = 1,
        )
    }
}

@Composable
private fun SessionTab(ui: SessionUi) {
    val colors = Amphora.colors
    val logTail = rememberLogTail(ui.logFile, lines = 16)

    QuickControlBlock(stringResource(R.string.amphora_menu_active_stack)) {
        val shape = RoundedCornerShape(10.dp)
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surfaceSunken)
                .border(1.dp, colors.hairline, shape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            StackRow(
                key = stringResource(R.string.amphora_kv_runtime),
                value = ui.runtime,
            )
            Hairline()
            StackRow(
                key = stringResource(R.string.amphora_kv_desktop),
                value = "${ui.desktop.width}×${ui.desktop.height} · ${ui.dpi} DPI",
            )
            Hairline()
            StackRow(
                key = stringResource(R.string.amphora_kv_graphics),
                value = ui.graphicsStack,
            )
            Hairline()
            StackRow(
                key = stringResource(R.string.amphora_kv_sync_audio),
                value = ui.syncAudioStack,
            )
        }
    }

    QuickControlBlock(stringResource(R.string.amphora_log_tail)) {
        CodeWell(
            lines = logTail,
            maxLines = 16,
            placeholder = stringResource(R.string.amphora_log_waiting),
        )
    }

    Text(
        stringResource(R.string.amphora_menu_back_hint),
        style = MaterialTheme.typography.bodySmall,
        color = colors.textFaint,
    )
}

@Composable
private fun StackRow(key: String, value: String) {
    val colors = Amphora.colors
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = key,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
            maxLines = 1,
        )
        SelectionContainer(Modifier.weight(1f)) {
            Text(
                text = value,
                style = Amphora.type.monoSmall,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun InlineControlRow(label: String, content: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = Amphora.colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        content()
    }
}

@Composable
private fun QuickControlBlock(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        SectionLabel(label)
        content()
    }
}

private fun tabLabel(context: Context, tab: SessionMenuTab): String = context.getString(
    when (tab) {
        SessionMenuTab.Quick -> R.string.amphora_menu_tab_quick
        SessionMenuTab.Session -> R.string.amphora_menu_tab_session
    },
)

private fun hudCornerLabel(context: Context, corner: HudCorner): String = context.getString(
    when (corner) {
        HudCorner.TopLeft -> R.string.amphora_hud_pos_tl
        HudCorner.TopRight -> R.string.amphora_hud_pos_tr
        HudCorner.BottomLeft -> R.string.amphora_hud_pos_bl
        HudCorner.BottomRight -> R.string.amphora_hud_pos_br
    },
)

private fun gamepadScaleLabel(context: Context, scale: GamepadScale): String = context.getString(
    when (scale) {
        GamepadScale.Compact -> R.string.amphora_menu_gamepad_size_compact
        GamepadScale.Standard -> R.string.amphora_menu_gamepad_size_standard
        GamepadScale.Large -> R.string.amphora_menu_gamepad_size_large
    },
)

private fun scaleLabel(context: Context, mode: ScaleMode): String = context.getString(
    when (mode) {
        ScaleMode.Fit -> R.string.amphora_scale_fit
        ScaleMode.Stretch -> R.string.amphora_scale_stretch
        ScaleMode.Integer -> R.string.amphora_scale_integer
    },
)

private fun hudLabel(context: Context, mode: HudMode): String = context.getString(
    when (mode) {
        HudMode.Off -> R.string.amphora_opt_off
        HudMode.Fps -> R.string.amphora_opt_hud_fps
        HudMode.Detail -> R.string.amphora_opt_hud_detail
    },
)

private fun touchLabel(context: Context, mode: TouchMode): String = context.getString(
    when (mode) {
        TouchMode.Direct -> R.string.amphora_touch_direct_short
        TouchMode.Trackpad -> R.string.amphora_opt_touch_pad
    },
)

@Composable
private fun Elapsed(since: Long, running: Boolean) {
    val seconds by produceState(elapsedNow(since), since, running) {
        while (running && isActive) {
            value = elapsedNow(since)
            delay(1000)
        }
    }
    Text(Formats.clock(seconds), style = Amphora.type.monoLarge, color = Amphora.colors.textMuted)
}

@Composable
private fun elapsedSeconds(since: Long): Long {
    val seconds by produceState(elapsedNow(since), since) {
        while (isActive) {
            value = elapsedNow(since)
            delay(1000)
        }
    }
    return seconds
}

private fun elapsedNow(since: Long): Long = ((System.currentTimeMillis() - since) / 1000).coerceAtLeast(0)

/** The end of a growing log, polled while shown. */
@Composable
private fun rememberLogTail(file: File, lines: Int): List<String> {
    val tail by produceState(emptyList<String>(), file) {
        while (isActive) {
            value = withContext(Dispatchers.IO) { LogStore.tailOf(file, lines, 32 * 1024) }
            delay(600)
        }
    }
    return tail
}
