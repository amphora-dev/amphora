package app.amphora.logs

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.amphora.AppGraph
import app.amphora.Message
import app.amphora.R
import app.amphora.sdk.library.Game
import app.amphora.sdk.logs.DiagnosticReport
import app.amphora.sdk.logs.LogFile
import app.amphora.sdk.session.SessionState
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LogsViewModel(private val graph: AppGraph) : ViewModel() {
    private val _logs = MutableStateFlow<List<LogFile>?>(null)
    val logs: StateFlow<List<LogFile>?> = _logs.asStateFlow()

    val games: StateFlow<List<Game>> =
        graph.sdk.library.games
            .map { it.orEmpty() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), graph.sdk.library.games.value.orEmpty())

    /** The live session's id: its log is still being written. */
    val liveId: StateFlow<String?> =
        graph.sdk.sessions.state
            .map { (it as? SessionState.Live)?.session?.id }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun refresh() {
        viewModelScope.launch { _logs.value = graph.sdk.logs.list() }
    }

    fun delete(id: String) {
        viewModelScope.launch {
            graph.sdk.logs.delete(id)
            _logs.value = graph.sdk.logs.list()
        }
    }

    fun clear() {
        viewModelScope.launch {
            graph.sdk.logs.clear()
            _logs.value = graph.sdk.logs.list()
            graph.messages.show(graph.string(R.string.msg_logs_cleared), Message.Tone.Ok)
        }
    }
}

data class LogText(
    val lines: List<String>,
    /** The file is longer than what was read. */
    val truncated: Boolean,
    val bytes: Long,
)

/**
 * One log. Read once; while its session is live and [follow] is on, re-read
 * every second (only when the file grew). Reading stops when nobody watches.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LogViewModel(private val graph: AppGraph, val id: String) : ViewModel() {
    val follow = MutableStateFlow(true)
    private val reloads = MutableStateFlow(0)

    val games: StateFlow<List<Game>> =
        graph.sdk.library.games
            .map { it.orEmpty() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), graph.sdk.library.games.value.orEmpty())

    val live: StateFlow<Boolean> =
        graph.sdk.sessions.state
            .map { (it as? SessionState.Live)?.session?.id == id }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val text: StateFlow<LogText?> =
        combine(live, follow, reloads) { live, follow, _ -> live && follow }
            .flatMapLatest { tail ->
                flow {
                    var last: LogText? = null
                    while (true) {
                        val next = read(last)
                        if (next != null) {
                            last = next
                            emit(next)
                        }
                        if (!tail) break
                        delay(1_000)
                    }
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun reload() {
        reloads.value++
    }

    fun buildDiagnosticReport(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val file = graph.sdk.logs.file(id)
            val logText =
                withContext(Dispatchers.IO) {
                    val tail = graph.sdk.logs.tail(id, MAX_LINES, MAX_BYTES).joinToString("\n")
                    if (file.length() > MAX_BYTES) {
                        val head = readHead(file, HEAD_BYTES)
                        if (head.isEmpty()) tail else "$head\n$tail"
                    } else {
                        tail
                    }
                }
            val device =
                runCatching { graph.sdk.device() }.getOrNull()?.let { info ->
                    val details = listOfNotNull(info.soc, info.gpu, "Android ${info.android}").joinToString(", ")
                    "${info.manufacturer} ${info.model} ($details)"
                } ?: "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"
            val report =
                withContext(Dispatchers.Default) {
                    DiagnosticReport.format(logText, recipeId = graph.sdk.recipe.id, deviceSummary = device)
                }
            onReady(report)
        }
    }

    /** Null when the file has not changed since [previous]. */
    private suspend fun read(previous: LogText?): LogText? {
        val file = graph.sdk.logs.file(id)
        val bytes = withContext(Dispatchers.IO) { file.length() }
        if (previous != null && bytes == previous.bytes) return null
        return try {
            val lines = graph.sdk.logs.tail(id, MAX_LINES, MAX_BYTES)
            LogText(lines, truncated = bytes > MAX_BYTES || lines.size >= MAX_LINES, bytes = bytes)
        } catch (e: IOException) {
            LogText(listOf(graph.string(R.string.log_read_error, e.message ?: "")), truncated = false, bytes = bytes)
        }
    }

    private companion object {
        const val MAX_LINES = 5_000
        const val MAX_BYTES = 1 shl 20
        const val HEAD_BYTES = 32 * 1024

        fun readHead(file: File, maxBytes: Int): String = try {
            RandomAccessFile(file, "r").use { raf ->
                val count = raf.length().coerceAtMost(maxBytes.toLong()).toInt()
                if (count <= 0) return ""
                val buf = ByteArray(count)
                raf.readFully(buf)
                val decoded = buf.decodeToString()
                val cut = decoded.lastIndexOf('\n')
                if (cut > 0 && raf.length() > count) decoded.substring(0, cut) else decoded
            }
        } catch (_: IOException) {
            ""
        }
    }
}
