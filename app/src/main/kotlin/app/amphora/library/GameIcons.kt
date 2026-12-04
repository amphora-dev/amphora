package app.amphora.library

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.amphora.LocalAppGraph
import app.amphora.sdk.library.Game
import app.amphora.ui.components.CoverPalette
import app.amphora.ui.components.extractCoverPalette
import app.amphora.ui.components.loadLocalCoverBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Decoded artwork & matte palette cached per game. */
@Immutable
data class GameArtwork(
    val icon: ImageBitmap? = null,
    val cover: ImageBitmap? = null,
    val palette: CoverPalette? = null,
)

/** In-memory cache of decoded game artwork + extracted palettes, keyed by game id + exe fingerprint. */
private object GameArtworkCache {
    private val entries = LruCache<String, GameArtwork>(64)

    fun key(game: Game): String = "${game.id}:${game.exeSha256}"

    fun get(game: Game): GameArtwork? = entries.get(key(game))

    fun put(game: Game, artwork: GameArtwork) {
        entries.put(key(game), artwork)
    }
}

/**
 * Loads [game]'s cached/extracted PE icon, optional local `cover`/`poster` image,
 * and icon-harmonized matte [CoverPalette] off the main thread.
 */
@Composable
fun rememberGameArtwork(game: Game): GameArtwork {
    val graph = LocalAppGraph.current
    val cacheKey = remember(game.id, game.exeSha256) { GameArtworkCache.key(game) }
    var artwork by remember(cacheKey) { mutableStateOf(GameArtworkCache.get(game)) }

    LaunchedEffect(cacheKey) {
        if (artwork != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            val iconBitmap = graph.sdk.library.ensureIcon(game)?.let { BitmapFactory.decodeFile(it.path) }
            val coverBitmap = loadLocalCoverBitmap(game.exePath)
            val palette = (coverBitmap ?: iconBitmap)?.let(::extractCoverPalette)
            GameArtwork(
                icon = iconBitmap?.asImageBitmap(),
                cover = coverBitmap?.asImageBitmap(),
                palette = palette,
            )
        }
        GameArtworkCache.put(game, loaded)
        artwork = loaded
    }
    return artwork ?: GameArtwork()
}

/** Convenience accessor when only the PE icon is needed. */
@Composable
fun rememberGameIcon(game: Game): ImageBitmap? = rememberGameArtwork(game).icon
