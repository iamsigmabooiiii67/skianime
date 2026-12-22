package com.skianime.app.data

internal object SourceLookupBudgets {
    const val NATIVE_ATTEMPT_MS = 12_000L
    const val TV_NATIVE_ATTEMPT_MS = 7_000L

    // The backend can spend 15 seconds resolving before response/transport overhead.
    const val SERVER_RESOLVE_MS = 15_000L
    const val SERVER_ATTEMPT_MS = 18_000L
    const val OVERALL_MS = 30_000L
    const val FALLBACK_STAGGER_MS = 1_200L
    const val DEFAULT_CONCURRENCY = 2

    fun nativeAttemptMs(isTv: Boolean): Long =
        if (isTv) TV_NATIVE_ATTEMPT_MS else NATIVE_ATTEMPT_MS

    fun concurrency(isTv: Boolean): Int = if (isTv) 1 else DEFAULT_CONCURRENCY
}

internal object EpisodeLookupBudgets {
    const val KNOWN_COUNT_MS = 750L
    const val UNKNOWN_COUNT_MS = 6_000L
    const val ATTEMPT_MS = 2_500L
    const val ENRICHMENT_MS = 250L
    const val CONCURRENCY = 2
}
