package app.amphora.library

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.amphora.LocalAppGraph
import app.amphora.sdk.library.Game
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** In-memory cache of decoded game icons, keyed by game id + exe fingerprint. */
private object GameIconCache {
    private val bitmaps = LruCache<String, ImageBitmap>(64)

    fun key(game: Game): String = "${game.id}:${game.exeSha256}"

    fun get(game: Game): ImageBitmap? = bitmaps.get(key(game))

    fun put(game: Game, bitmap: ImageBitmap) {
        bitmaps.put(key(game), bitmap)
    }
}

/** Loads [game]'s cached or extracted PE icon off the main thread and remembers it in memory. */
@Composable
fun rememberGameIcon(game: Game): ImageBitmap? {
    val graph = LocalAppGraph.current
    val cacheKey = remember(game.id, game.exeSha256) { GameIconCache.key(game) }
    var icon by remember(cacheKey) { mutableStateOf(GameIconCache.get(game)) }

    LaunchedEffect(cacheKey) {
        if (icon != null) return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            val file = graph.sdk.library.ensureIcon(game) ?: return@withContext null
            BitmapFactory.decodeFile(file.path)?.asImageBitmap()
        }
        if (decoded != null) {
            GameIconCache.put(game, decoded)
            icon = decoded
        }
    }
    return icon
}
