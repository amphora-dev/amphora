package app.amphora.logs

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Assignment
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VerticalAlignBottom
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.amphora.LocalAppGraph
import app.amphora.Message
import app.amphora.R
import app.amphora.shell.FixedScreen
import app.amphora.shell.rememberCopier
import app.amphora.ui.components.AmphoraButton
import app.amphora.ui.components.ButtonKind
import app.amphora.ui.components.ButtonSize
import app.amphora.ui.components.Chip
import app.amphora.ui.components.IconAction
import app.amphora.ui.components.ProgressTrack
import app.amphora.ui.components.StatusPill
import app.amphora.ui.components.Tone
import app.amphora.ui.format.Formats
import app.amphora.ui.theme.Amphora
import java.time.format.DateTimeFormatter

/** Which lines the viewer shows. */
private enum class Filter(@get:StringRes val labelRes: Int, val accepts: (LineKind) -> Boolean) {
    All(R.string.log_filter_all, { true }),
    Errors(R.string.log_filter_errors, { it == LineKind.Error }),
    Warnings(R.string.log_filter_warnings, { it == LineKind.Error || it == LineKind.Warning }),
    Amphora(R.string.log_filter_amphora, { it == LineKind.Amphora }),
}

@Composable
fun LogScreen(id: String, onBack: () -> Unit) {
    val graph = LocalAppGraph.current
    val model = viewModel { LogViewModel(graph, id) }
    val text by model.text.collectAsStateWithLifecycle()
    val games by model.games.collectAsStateWithLifecycle()
    val live by model.live.collectAsStateWithLifecycle()
    val follow by model.follow.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(Filter.All) }
    val copy = rememberCopier()
    val context = LocalContext.current
    val name = remember(id) { SessionName.parse(id) }
    val displayTitle = remember(name, games) { name.displayTitle(games) }

    val lines = text?.lines.orEmpty()
    val counts = remember(lines) {
        Filter.entries.associateWith { f -> lines.count { f.accepts(LineKind.of(it)) } }
    }
    val shown = remember(lines, filter) { lines.withIndex().filter { filter.accepts(LineKind.of(it.value)) } }
    val list = rememberLazyListState()
    LaunchedEffect(shown.size, follow) {
        if (shown.isNotEmpty() && (follow || list.firstVisibleItemIndex == 0)) list.scrollToItem(shown.lastIndex)
    }

    val copyLabel = stringResource(R.string.log_copy_label)
    val reportLabel = stringResource(R.string.log_report_label)
    val linesCount =
        text?.let {
            val base = pluralStringResource(R.plurals.log_lines_count, it.lines.size, it.lines.size)
            if (it.truncated) stringResource(R.string.log_lines_tail, base) else base
        }

    FixedScreen(
        title = displayTitle,
        overline = stringResource(R.string.log_overline),
        subtitle =
        listOfNotNull(
            name.startedAt?.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
            text?.let { Formats.bytes(it.bytes.coerceAtLeast(0)) },
            linesCount,
        ).joinToString("  ·  "),
        onBack = onBack,
        actions = {
            if (live) {
                IconAction(
                    Icons.Outlined.VerticalAlignBottom,
                    stringResource(if (follow) R.string.log_follow_stop else R.string.log_follow_start),
                    { model.follow.value = !follow },
                    tint = if (follow) Amphora.colors.ok else Amphora.colors.textMuted,
                )
            }
            IconAction(Icons.Outlined.Refresh, stringResource(R.string.btn_reload), model::reload)
            AmphoraButton(
                stringResource(R.string.btn_copy),
                { copy(copyLabel, shown.joinToString("\n") { it.value }) },
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.ContentCopy,
            )
            AmphoraButton(
                stringResource(R.string.log_btn_report),
                { model.buildDiagnosticReport { copy(reportLabel, it) } },
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.AutoMirrored.Outlined.Assignment,
            )
            AmphoraButton(
                stringResource(R.string.btn_share),
                {
                    share(context, graph.sdk.logs.shareUri(id), displayTitle) {
                        graph.messages.show(it, Message.Tone.Error)
                    }
                },
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Share,
            )
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Filter.entries.forEach { option ->
                val count = counts[option] ?: 0
                val label =
                    if (text != null) {
                        "${stringResource(option.labelRes)} $count"
                    } else {
                        stringResource(option.labelRes)
                    }
                Chip(label, selected = option == filter, onClick = { filter = option })
            }
            Spacer(Modifier.weight(1f))
            if (live) {
                StatusPill(
                    stringResource(if (follow) R.string.pill_following else R.string.pill_live),
                    Tone.Ok,
                    pulse = follow,
                )
            }
        }
        Terminal(
            shown,
            loading = text == null,
            truncated = text?.truncated == true,
            list = list,
            modifier = Modifier.weight(1f),
        )
    }
}

/** The log as a terminal would show it: numbered, colored by kind, selectable. */
@Composable
private fun Terminal(
    lines: List<IndexedValue<String>>,
    loading: Boolean,
    truncated: Boolean,
    list: androidx.compose.foundation.lazy.LazyListState,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, colors.hairline, shape),
    ) {
        when {
            loading -> ProgressTrack(null, ticks = false, height = 3.dp, modifier = Modifier.align(Alignment.TopCenter))
            lines.isEmpty() ->
                Text(
                    stringResource(R.string.log_no_matching_lines),
                    style = Amphora.type.monoSmall,
                    color = colors.textFaint,
                    modifier = Modifier.padding(16.dp),
                )
            else ->
                SelectionContainer {
                    LazyColumn(
                        state = list,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 10.dp),
                    ) {
                        if (truncated) {
                            item(key = "truncated") {
                                Text(
                                    stringResource(R.string.log_truncated_banner),
                                    style = Amphora.type.monoSmall,
                                    color = colors.textFaint,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                )
                            }
                        }
                        items(lines, key = { it.index }) { (index, line) ->
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                                Text(
                                    (index + 1).toString().padStart(5),
                                    style = Amphora.type.monoSmall,
                                    color = colors.textFaint.copy(alpha = 0.6f),
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    line,
                                    style = Amphora.type.monoSmall,
                                    color = lineColor(LineKind.of(line)),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
        }
    }
}

@Composable
private fun lineColor(kind: LineKind): Color {
    val colors = Amphora.colors
    return when (kind) {
        LineKind.Error -> colors.danger
        LineKind.Warning -> colors.warn
        LineKind.Amphora -> colors.accent
        LineKind.Fixme -> colors.textFaint
        LineKind.Other -> colors.textMuted
    }
}

private fun share(context: Context, uri: android.net.Uri, title: String, onError: (String) -> Unit) {
    val send =
        Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "amphora log: $title")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(send, context.getString(R.string.log_share_chooser)))
    } catch (_: ActivityNotFoundException) {
        onError(context.getString(R.string.log_share_no_app))
    }
}
