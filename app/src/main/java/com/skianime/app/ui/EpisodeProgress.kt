package com.skianime.app.ui

import com.skianime.app.data.Anime
import com.skianime.app.data.WatchStore

/** One instance per playing episode. Watch status and resume position have separate lifetimes. */
internal class EpisodeProgress(
    private val watch: WatchStore,
    private val sync: (Anime, Int) -> Unit
) {
    private var recorded = false

    fun save(anime: Anime, episode: Int, position: Long, duration: Long) {
        watch.saveProgress(anime, episode, position, duration)
        if (duration > 0 && position >= duration - duration / 10) markWatched(anime, episode)
    }

    fun finish(anime: Anime, episode: Int, nextEpisode: Int?) {
        markWatched(anime, episode)
        // Keep Home on the missing episode even if no local copy is available for autoplay.
        if (nextEpisode == episode + 1 || episode < (anime.episodes ?: 0)) {
            watch.saveProgress(anime, episode + 1, 0L)
        } else {
            watch.clearProgress(anime.id)
        }
    }

    private fun markWatched(anime: Anime, episode: Int) {
        if (recorded) return
        watch.setEpisodeWatched(anime.id, episode, true)
        sync(anime, episode)
        recorded = true
    }
}
