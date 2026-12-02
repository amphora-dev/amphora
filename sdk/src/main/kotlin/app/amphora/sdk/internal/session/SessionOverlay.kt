package app.amphora.sdk.internal.session

import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PowerSettingsNew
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
import androidx.compose.ui.draw.clip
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
import app.amphora.ui.components.AmphoraSwitch
import app.amphora.ui.components.Backdrop
import app.amphora.ui.components.ButtonKind
import app.amphora.ui.components.CodeWell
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

    fun setTouchMode(mode: TouchMode)

    fun setVirtualGamepad(enabled: Boolean)

    fun setGamepadScale(scale: GamepadScale)

    fun setGamepadOpacity(opacity: GamepadOpacity)

    fun sendShortcutKey(keyCode: Int, metaState: Int = 0)
}

/** Everything the session shows on top of (or instead of) the Wine desktop. */
@Composable
internal fun SessionOverlay(ui: SessionUi, actions: OverlayActions) {
    when (ui.stage) {
        Stage.Driver, Stage.Launch, Stage.Desktop, Stage.Failed -> BootScreen(ui, actions)
        Stage.Ending -> EndingScreen(ui)
        Stage.Running -> SessionMenu(ui, actions)
    }
}

@Composable
private fun BootScreen(ui: SessionUi, actions: OverlayActions) {
    val colors = Amphora.colors
    val failed = ui.stage == Stage.Failed
    val log = rememberLogTail(ui.logFile, lines = 14)
    Backdrop(Modifier.fillMaxSize(), glow = if (failed) colors.danger else colors.accent) {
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
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val wide = maxWidth > 720.dp
                if (wide) {
                    Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                        BootStatus(ui, Modifier.weight(0.9f).fillMaxHeight(), actions)
                        LogPanel(log, Modifier.weight(1.1f).fillMaxHeight())
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        BootStatus(ui, Modifier.fillMaxWidth(), actions)
                        LogPanel(log, Modifier.fillMaxWidth().weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun BootStatus(ui: SessionUi, modifier: Modifier, actions: OverlayActions) {
    val colors = Amphora.colors
    val failed = ui.stage == Stage.Failed
    Column(modifier.verticalScroll(rememberScrollState())) {
        SectionLabel(
            stringResource(if (failed) R.string.amphora_session_failed else R.string.amphora_session_starting),
            color = if (failed) colors.danger else colors.textFaint,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            ui.title,
            style = MaterialTheme.typography.headlineMedium,
            color = colors.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "${ui.runtime} · ${ui.desktop.width}×${ui.desktop.height}",
            style = Amphora.type.monoSmall,
            color = colors.textFaint,
        )
        Spacer(Modifier.height(24.dp))
        val steps = listOf(Stage.Driver, Stage.Launch, Stage.Desktop)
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
            AmphoraButton(
                stringResource(R.string.amphora_btn_close),
                onClick = actions::close,
                kind = ButtonKind.Primary,
                icon = Icons.Outlined.Close,
            )
        } else {
            AmphoraButton(
                stringResource(R.string.amphora_btn_cancel),
                onClick = actions::end,
                kind = ButtonKind.Ghost,
                icon = Icons.Outlined.Close,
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
                StepState.Done -> Icon(Icons.Outlined.Check, null, tint = colors.ok, modifier = Modifier.size(16.dp))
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
private fun LogPanel(lines: List<String>, modifier: Modifier) {
    Column(modifier) {
        SectionLabel(stringResource(R.string.amphora_log_tail))
        Spacer(Modifier.height(8.dp))
        CodeWell(
            lines,
            Modifier.fillMaxWidth().weight(1f, fill = false),
            placeholder = stringResource(R.string.amphora_log_waiting),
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

private enum class SessionMenuTab { Controls, Display, Session }

private data class MenuTelemetry(val rssMiB: Long? = null, val batteryTempC: Float? = null)

@Composable
private fun SessionMenu(ui: SessionUi, actions: OverlayActions) {
    val colors = Amphora.colors
    val context = LocalContext.current
    var activeTab by remember { mutableStateOf(SessionMenuTab.Controls) }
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

    AnimatedVisibility(ui.menuOpen, enter = fadeIn(tween(160)), exit = fadeOut(tween(160))) {
        Box(
            Modifier
                .fillMaxSize()
                .background(colors.canvas.copy(alpha = 0.55f))
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = actions::resume),
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        AnimatedVisibility(
            ui.menuOpen,
            enter = slideInHorizontally(tween(220)) { it / 3 } + fadeIn(tween(220)),
            exit = slideOutHorizontally(tween(160)) { it / 3 } + fadeOut(tween(160)),
        ) {
            Panel(
                Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(16.dp)
                    .width(388.dp)
                    .fillMaxHeight()
                    .clickable(remember { MutableInteractionSource() }, indication = null) {},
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
                Column(
                    modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (activeTab) {
                        SessionMenuTab.Controls -> ControlsTab(ui = ui, actions = actions)
                        SessionMenuTab.Display -> DisplayTab(ui = ui, actions = actions)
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
                            icon = Icons.Outlined.Close,
                            modifier = Modifier.weight(1f),
                        )
                        AmphoraButton(
                            stringResource(R.string.amphora_btn_confirm_end),
                            onClick = actions::end,
                            kind = ButtonKind.Danger,
                            icon = Icons.Outlined.PowerSettingsNew,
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
                            icon = Icons.Outlined.PlayArrow,
                            modifier = Modifier.weight(1f),
                        )
                        AmphoraButton(
                            stringResource(R.string.amphora_btn_end_session),
                            onClick = { confirmEnd = true },
                            kind = ButtonKind.Danger,
                            icon = Icons.Outlined.PowerSettingsNew,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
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
private fun ControlsTab(ui: SessionUi, actions: OverlayActions) {
    val colors = Amphora.colors
    val context = LocalContext.current

    QuickControlBlock(stringResource(R.string.amphora_menu_touch)) {
        Segmented(
            options = TouchMode.entries,
            selected = ui.touchMode,
            onSelect = actions::setTouchMode,
            label = { touchLabel(context, it) },
        )
    }

    Hairline()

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

    AnimatedVisibility(
        visible = ui.virtualGamepad,
        enter = expandVertically(tween(180)) + fadeIn(tween(180)),
        exit = shrinkVertically(tween(150)) + fadeOut(tween(150)),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            QuickControlBlock(stringResource(R.string.amphora_menu_gamepad_size)) {
                Segmented(
                    options = GamepadScale.entries,
                    selected = ui.gamepadScale,
                    onSelect = actions::setGamepadScale,
                    label = { gamepadScaleLabel(context, it) },
                )
            }
            QuickControlBlock(stringResource(R.string.amphora_menu_gamepad_opacity)) {
                Segmented(
                    options = GamepadOpacity.entries,
                    selected = ui.gamepadOpacity,
                    onSelect = actions::setGamepadOpacity,
                    label = { it.label },
                )
            }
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
        icon = Icons.Outlined.Keyboard,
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
            .height(34.dp)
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
            style = Amphora.type.monoSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
            color = colors.text,
            maxLines = 1,
        )
    }
}

@Composable
private fun DisplayTab(ui: SessionUi, actions: OverlayActions) {
    val colors = Amphora.colors
    val context = LocalContext.current

    QuickControlBlock(stringResource(R.string.amphora_kv_scaling)) {
        Segmented(
            options = ScaleMode.entries,
            selected = ui.scale,
            onSelect = actions::setScale,
            label = { scaleLabel(context, it) },
        )
    }

    QuickControlBlock(stringResource(R.string.amphora_menu_hud)) {
        Segmented(
            options = HudMode.entries,
            selected = ui.hud,
            onSelect = actions::setHud,
            label = { hudLabel(context, it) },
        )
    }

    Hairline()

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
                value = "Turnip UBWC · SurfaceControl",
            )
            Hairline()
            StackRow(
                key = stringResource(R.string.amphora_kv_sync_audio),
                value = "Android fsync · AAudio",
            )
        }
    }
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
private fun SessionTab(ui: SessionUi) {
    val colors = Amphora.colors
    val logTail = rememberLogTail(ui.logFile, lines = 16)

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
private fun QuickControlBlock(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        SectionLabel(label)
        content()
    }
}

private fun tabLabel(context: Context, tab: SessionMenuTab): String = context.getString(
    when (tab) {
        SessionMenuTab.Controls -> R.string.amphora_menu_tab_controls
        SessionMenuTab.Display -> R.string.amphora_menu_tab_display
        SessionMenuTab.Session -> R.string.amphora_menu_tab_session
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
