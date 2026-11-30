package app.amphora.sdk.internal.session

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

@Composable
private fun SessionMenu(ui: SessionUi, actions: OverlayActions) {
    val colors = Amphora.colors
    val context = LocalContext.current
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
                    .width(360.dp)
                    .fillMaxHeight()
                    .clickable(remember { MutableInteractionSource() }, indication = null) {},
                contentPadding = PaddingValues(20.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel(stringResource(R.string.amphora_session_label))
                    Spacer(Modifier.weight(1f))
                    StatusPill(stringResource(R.string.amphora_pill_running), Tone.Ok, pulse = true)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    ui.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${ui.desktop.width}×${ui.desktop.height} · ${ui.dpi} DPI",
                        style = Amphora.type.monoSmall,
                        color = colors.textMuted,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        Formats.clock(elapsedSeconds(ui.runningSince ?: ui.startedAt)),
                        style = Amphora.type.monoSmall,
                        color = colors.text,
                    )
                }
                Spacer(Modifier.height(14.dp))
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
                }
                Hairline()
                Spacer(Modifier.height(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AmphoraButton(
                        stringResource(R.string.amphora_btn_resume),
                        onClick = actions::resume,
                        kind = ButtonKind.Primary,
                        icon = Icons.Outlined.PlayArrow,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    AmphoraButton(
                        stringResource(R.string.amphora_btn_keyboard),
                        onClick = actions::keyboard,
                        icon = Icons.Outlined.Keyboard,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    AmphoraButton(
                        stringResource(R.string.amphora_btn_end_session),
                        onClick = actions::end,
                        kind = ButtonKind.Danger,
                        icon = Icons.Outlined.PowerSettingsNew,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.amphora_menu_back_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textFaint,
                )
            }
        }
    }
}

@Composable
private fun QuickControlBlock(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        SectionLabel(label)
        content()
    }
}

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
