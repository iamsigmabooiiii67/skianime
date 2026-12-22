package com.skianime.app.data

import android.content.Context
import org.json.JSONObject

data class PlayerTitlePreferences(
    val resizeMode: Int = 0,
    val audioOffsetMs: Int = 0,
    val speed: Float = 1f,
    val qualityHeight: Int? = null
)

class PlayerTitlePreferencesStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("player_title_preferences", Context.MODE_PRIVATE)

    @Synchronized
    fun get(animeId: Int, fallbackSpeed: Float = 1f): PlayerTitlePreferences {
        if (animeId <= 0) return PlayerTitlePreferences(speed = safeSpeed(fallbackSpeed))
        return read(stored(animeId), fallbackSpeed)
    }

    @Synchronized
    fun set(animeId: Int, value: PlayerTitlePreferences) {
        if (animeId <= 0) return
        write(animeId, normalize(value), includeSpeed = true)
    }

    /** Applies a read-modify-write under the same lock as direct preference access. */
    @Synchronized
    fun update(
        animeId: Int,
        fallbackSpeed: Float = 1f,
        persistSpeed: Boolean = true,
        transform: (PlayerTitlePreferences) -> PlayerTitlePreferences
    ): PlayerTitlePreferences {
        if (animeId <= 0) return PlayerTitlePreferences(speed = safeSpeed(fallbackSpeed))
        val stored = stored(animeId)
        val current = read(stored, fallbackSpeed)
        val updated = normalize(transform(current))
        val hasStoredSpeed = stored?.optDouble("speed", Double.NaN)?.toFloat()?.isFinite() == true
        write(
            animeId,
            updated,
            includeSpeed = persistSpeed || hasStoredSpeed || updated.speed != current.speed
        )
        return updated
    }

    private fun stored(animeId: Int): JSONObject? = runCatching {
        prefs.getString(key(animeId), null)?.let(::JSONObject)
    }.getOrNull()

    private fun read(value: JSONObject?, fallbackSpeed: Float): PlayerTitlePreferences {
        val speed = safeSpeed(fallbackSpeed)
        if (value == null) return PlayerTitlePreferences(speed = speed)
        return normalize(
            PlayerTitlePreferences(
                resizeMode = value.optInt("resizeMode"),
                audioOffsetMs = value.optInt("audioOffsetMs"),
                speed = value.optDouble("speed", speed.toDouble()).toFloat()
                    .takeIf { it.isFinite() } ?: speed,
                qualityHeight = value.optInt("qualityHeight", 0).takeIf { it > 0 }
            )
        )
    }

    private fun key(animeId: Int): String = animeId.toString()

    private fun write(animeId: Int, value: PlayerTitlePreferences, includeSpeed: Boolean) {
        val safe = normalize(value)
        val json = JSONObject()
            .put("resizeMode", safe.resizeMode)
            .put("audioOffsetMs", safe.audioOffsetMs)
            .put("qualityHeight", safe.qualityHeight ?: 0)
        if (includeSpeed) json.put("speed", safe.speed)
        prefs.edit().putString(key(animeId), json.toString()).apply()
    }

    private fun normalize(value: PlayerTitlePreferences): PlayerTitlePreferences = value.copy(
        resizeMode = value.resizeMode.coerceIn(0, 3),
        audioOffsetMs = value.audioOffsetMs.coerceIn(-5_000, 5_000),
        speed = safeSpeed(value.speed),
        qualityHeight = value.qualityHeight?.takeIf { it in QUALITY_HEIGHTS }
    )

    private fun safeSpeed(value: Float): Float =
        value.takeIf { it.isFinite() }?.coerceIn(0.5f, 2f) ?: 1f

    private companion object {
        val QUALITY_HEIGHTS = setOf(360, 480, 720, 1_080, 1_440, 2_160)
    }
}
