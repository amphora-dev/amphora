package app.amphora.runtime

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.amphora.R
import app.amphora.sdk.engine.InstallPhase
import app.amphora.sdk.engine.RuntimeArtifact
import app.amphora.sdk.engine.RuntimeError
import app.amphora.sdk.engine.RuntimeState
import app.amphora.shell.adbPath
import app.amphora.shell.rememberCopier
import app.amphora.ui.components.AmphoraButton
import app.amphora.ui.components.ButtonKind
import app.amphora.ui.components.CodeWell
import app.amphora.ui.components.IconAction
import app.amphora.ui.components.Panel
import app.amphora.ui.components.ProgressTrack
import app.amphora.ui.components.Readout
import app.amphora.ui.components.StatusDot
import app.amphora.ui.components.StatusPill
import app.amphora.ui.components.Tone
import app.amphora.ui.format.Formats
import app.amphora.ui.format.formatEta
import app.amphora.ui.theme.Amphora
import java.io.File

/**
 * The runtime while it is not ready: what installing costs, the install as
 * it runs (phase by phase), and what went wrong. Ready is the system screen's
 * business; this panel is for getting there.
 */
@Composable
fun RuntimePanel(
    state: RuntimeState,
    sideloadDir: File?,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    Panel(
        modifier = modifier.fillMaxWidth(),
        border = if (state is RuntimeState.Failed) colors.danger.copy(alpha = 0.35f) else colors.hairline,
    ) {
        AnimatedContent(
            targetState = state,
            contentKey = { it.javaClass },
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "runtime",
        ) { current ->
            Column {
                when (current) {
                    RuntimeState.Checking -> Checking()
                    is RuntimeState.Missing -> Missing(current, sideloadDir, onInstall)
                    is RuntimeState.Working -> Working(current, onCancel)
                    is RuntimeState.Failed -> Failed(current, sideloadDir, onInstall)
                    is RuntimeState.Ready -> Unit
                }
            }
        }
    }
}

@Composable
private fun PanelTitle(overline: String, title: String, trailing: @Composable () -> Unit = {}) {
    val colors = Amphora.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(overline.uppercase(), style = Amphora.type.overline, color = colors.textFaint)
            Spacer(Modifier.height(2.dp))
            Text(title, style = MaterialTheme.typography.titleLarge, color = colors.text)
        }
        trailing()
    }
}

@Composable
private fun Checking() {
    PanelTitle(stringResource(R.string.runtime_overline), stringResource(R.string.runtime_checking))
    Spacer(Modifier.height(14.dp))
    ProgressTrack(null, ticks = false, height = 4.dp)
}

@Composable
private fun Missing(state: RuntimeState.Missing, sideloadDir: File?, onInstall: () -> Unit) {
    val colors = Amphora.colors
    val artifact = state.artifact
    PanelTitle(stringResource(R.string.runtime_overline_missing), stringResource(R.string.runtime_install_title)) {
        StatusPill(
            stringResource(if (state.sideloaded) R.string.pill_sideload else R.string.pill_missing),
            if (state.sideloaded) Tone.Ok else Tone.Warn,
        )
    }
    Spacer(Modifier.height(6.dp))
    Text(
        when {
            state.sideloaded -> stringResource(R.string.runtime_desc_sideload)
            state.downloaded > 0 -> stringResource(R.string.runtime_desc_resume, Formats.bytes(state.downloaded))
            else -> stringResource(R.string.runtime_desc_fresh)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = colors.textMuted,
    )
    Spacer(Modifier.height(16.dp))
    ArtifactFacts(artifact, downloaded = state.downloaded.takeIf { it > 0 && !state.sideloaded })
    Spacer(Modifier.height(18.dp))
    var showSideload by rememberSaveable { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        AmphoraButton(
            text =
            stringResource(
                when {
                    state.sideloaded -> R.string.runtime_btn_install_sideload
                    state.downloaded > 0 -> R.string.runtime_btn_resume_download
                    else -> R.string.runtime_btn_download_install
                },
            ),
            onClick = onInstall,
            kind = ButtonKind.Primary,
            icon = Icons.Outlined.Download,
        )
        if (!state.sideloaded && sideloadDir != null) {
            AmphoraButton(
                stringResource(if (showSideload) R.string.runtime_btn_hide else R.string.runtime_btn_adb_sideload),
                onClick = { showSideload = !showSideload },
                kind = ButtonKind.Ghost,
                icon = Icons.Outlined.Terminal,
            )
        }
    }
    if (showSideload && sideloadDir != null) {
        Spacer(Modifier.height(14.dp))
        SideloadHint(artifact, sideloadDir)
    }
}

@Composable
private fun ArtifactFacts(artifact: RuntimeArtifact, downloaded: Long?) {
    val colors = Amphora.colors
    FlowRow(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Readout(stringResource(R.string.runtime_readout_download), Formats.bytes(artifact.size))
        if (downloaded != null) {
            Readout(
                stringResource(R.string.runtime_readout_downloaded),
                Formats.percent(downloaded.toFloat() / artifact.size),
                tone = Tone.Accent,
            )
        }
        Readout(stringResource(R.string.runtime_readout_extracted), Formats.bytes(artifact.bytes))
        Readout(stringResource(R.string.readout_files), artifact.files.toString())
    }
    Spacer(Modifier.height(12.dp))
    Text(
        "${artifact.name}  ·  sha256 ${Formats.shortHash(artifact.sha256)}",
        style = Amphora.type.monoSmall,
        color = colors.textFaint,
    )
}

@Composable
private fun SideloadHint(artifact: RuntimeArtifact, dir: File) {
    val colors = Amphora.colors
    val copy = rememberCopier()
    val copyLabel = stringResource(R.string.adb_command_copy_label)
    val command = "adb push ${artifact.name}.tar.gz ${adbPath(dir)}"
    Text(
        stringResource(R.string.runtime_sideload_hint),
        style = MaterialTheme.typography.bodySmall,
        color = colors.textMuted,
    )
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CodeWell(
            listOf(
                "$ adb push \\",
                "    ${artifact.name}.tar.gz \\",
                "    ${adbPath(dir)}",
            ),
            modifier = Modifier.weight(1f),
        )
        IconAction(
            Icons.Outlined.ContentCopy,
            stringResource(R.string.btn_copy),
            { copy(copyLabel, command) },
        )
    }
}

@Composable
private fun Working(state: RuntimeState.Working, onCancel: () -> Unit) {
    val colors = Amphora.colors
    PanelTitle(
        stringResource(R.string.runtime_overline_working),
        stringResource(R.string.runtime_phase_progress, stringResource(state.phase.labelRes)),
    ) {
        Text(Formats.percent(state.fraction), style = Amphora.type.monoDisplay, color = colors.text)
    }
    Spacer(Modifier.height(14.dp))
    Pipeline(state.phase)
    Spacer(Modifier.height(14.dp))
    ProgressTrack(state.fraction.takeIf { state.total > 0 })
    Spacer(Modifier.height(14.dp))
    Row(verticalAlignment = Alignment.Bottom) {
        FlowRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Readout(
                stringResource(R.string.runtime_readout_progress),
                "${Formats.bytes(state.done)} / ${Formats.bytes(state.total)}",
            )
            if (state.bytesPerSecond > 0) {
                Readout(stringResource(R.string.runtime_readout_speed), Formats.rate(state.bytesPerSecond))
            }
            formatEta(state.total - state.done, state.bytesPerSecond)?.let {
                Readout(stringResource(R.string.runtime_readout_eta), it)
            }
        }
        if (state.phase == InstallPhase.Downloading) {
            AmphoraButton(
                stringResource(R.string.runtime_btn_pause),
                onCancel,
                kind = ButtonKind.Ghost,
                icon = Icons.Outlined.Pause,
            )
        }
    }
}

/** The four install phases as a pipeline, done ones checked, the current one lit. */
@Composable
private fun Pipeline(current: InstallPhase) {
    val colors = Amphora.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        InstallPhase.entries.forEachIndexed { index, phase ->
            val done = phase.ordinal < current.ordinal
            val active = phase == current
            if (index > 0) {
                Box(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                        .height(1.dp)
                        .background(if (done || active) colors.accent.copy(alpha = 0.5f) else colors.hairlineStrong),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    done ->
                        Box(
                            Modifier.size(16.dp).clip(CircleShape).background(colors.accentSoft),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Outlined.Check, null, tint = colors.accent, modifier = Modifier.size(11.dp)) }
                    active -> StatusDot(Tone.Accent, pulse = true, size = 7.dp)
                    else -> StatusDot(Tone.Neutral, size = 5.dp)
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(phase.labelRes),
                    style = MaterialTheme.typography.labelMedium,
                    color =
                    when {
                        active -> colors.text
                        done -> colors.textMuted
                        else -> colors.textFaint
                    },
                )
            }
        }
    }
}

@Composable
private fun Failed(state: RuntimeState.Failed, sideloadDir: File?, onRetry: () -> Unit) {
    val colors = Amphora.colors
    val error = state.error
    PanelTitle(
        stringResource(R.string.runtime_overline_failed),
        stringResource(
            when (error) {
                is RuntimeError.Network -> R.string.runtime_err_network_title
                is RuntimeError.Integrity -> R.string.runtime_err_integrity_title
                is RuntimeError.Storage -> R.string.runtime_err_storage_title
                is RuntimeError.Corrupt -> R.string.runtime_err_corrupt_title
                is RuntimeError.Io -> R.string.runtime_err_io_title
            },
        ),
    ) { StatusPill(stringResource(R.string.pill_failed), Tone.Danger) }
    Spacer(Modifier.height(6.dp))
    Text(
        when (error) {
            is RuntimeError.Network -> stringResource(R.string.runtime_err_network_body)
            is RuntimeError.Integrity -> stringResource(R.string.runtime_err_integrity_body)
            is RuntimeError.Storage ->
                stringResource(
                    R.string.runtime_err_storage_body,
                    Formats.bytes(error.needed),
                    Formats.bytes(error.available),
                )
            is RuntimeError.Corrupt -> stringResource(R.string.runtime_err_corrupt_body)
            is RuntimeError.Io -> stringResource(R.string.runtime_err_io_body)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = colors.textMuted,
    )
    Spacer(Modifier.height(12.dp))
    CodeWell(listOf("E " + error.message(LocalContext.current)))
    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AmphoraButton(
            stringResource(R.string.btn_retry),
            onRetry,
            kind = ButtonKind.Primary,
            icon = Icons.Outlined.Refresh,
        )
    }
    if (sideloadDir != null && error !is RuntimeError.Storage) {
        Spacer(Modifier.height(16.dp))
        SideloadHint(state.artifact, sideloadDir)
    }
}
