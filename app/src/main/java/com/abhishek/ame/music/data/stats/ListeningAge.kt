package com.abhishek.ame.music.data.stats

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Year
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** One concrete pattern/taste factor shown on the Listening Age card. */
@Serializable
data class AgeReason(
    val label: String,
    val value: String,
)

/** Listening-age profile revealed once enough dated listening history exists. */
@Serializable
data class ListeningAgeProfile(
    val age: Int,
    val archetype: String,
    val eraStartYear: Int,
    val eraEndYear: Int,
    val eraYear: Int,
    val topGenre: String?,
    val rhythmLabel: String,
    val summaryLine: String,
    val reasons: List<AgeReason>,
)

/** Progress toward unlocking the Listening Age card for a period. */
data class ListeningAgeProgress(
    val distinctSongs: Int,
    val minDistinctSongs: Int,
    val totalPlays: Int,
    val minTotalPlays: Int,
    val totalMinutes: Int,
    val minTotalMinutes: Int,
    val datedItems: Int,
    val minDatedItems: Int,
    val datedSharePct: Int,
    val minDatedSharePct: Int,
) {
    val coreThresholdsMet: Boolean
        get() = distinctSongs >= minDistinctSongs &&
            totalPlays >= minTotalPlays &&
            totalMinutes >= minTotalMinutes

    /** Concise single-line readout of what still needs to be met while locked. */
    val requirementSummary: String
        get() = if (!coreThresholdsMet) {
            buildList {
                if (distinctSongs < minDistinctSongs) add("$distinctSongs/$minDistinctSongs songs")
                if (totalPlays < minTotalPlays) add("$totalPlays/$minTotalPlays plays")
                if (totalMinutes < minTotalMinutes) add("${totalMinutes}/${minTotalMinutes} min")
            }.joinToString(" · ")
        } else {
            buildList {
                if (datedItems < minDatedItems) add("$datedItems/$minDatedItems dated releases")
                if (datedSharePct < minDatedSharePct) add("$datedSharePct%/$minDatedSharePct% dated time")
            }.joinToString(" · ")
                .ifEmpty { "Analyzing release years..." }
        }
}

/**
 * Persisted snapshot per period so the revealed Listening Age stays stable
 * across song-by-song playback and app restarts instead of jumping every track.
 */
@Serializable
internal data class ListeningAgeSnapshot(
    val periodKey: String,
    val profile: ListeningAgeProfile,
    val windowMs: Long,
    val datedItems: Int,
    val playsAtUpdate: Int,
    val updatedAtMs: Long,
)

@Serializable
internal data class ListeningAgeBackup(
    val scratched: Boolean = false,
    val snapshots: List<ListeningAgeSnapshot> = emptyList(),
)

internal object ListeningAgeStore {
    private const val PREFS = "ame_listening_age"
    private const val KEY_PREFIX = "snapshot_"
    private const val KEY_SCRATCHED = "age_card_scratched_global"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private lateinit var prefs: SharedPreferences
    private val _scratched = MutableStateFlow(false)
    val scratched: StateFlow<Boolean> = _scratched.asStateFlow()

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _scratched.value = prefs.getBoolean(KEY_SCRATCHED, false)
    }

    fun periodKey(summary: ReplaySummary): String = "${summary.period.name}:${summary.label}"

    fun get(periodKey: String): ListeningAgeSnapshot? {
        if (!this::prefs.isInitialized) return null
        val raw = prefs.getString(KEY_PREFIX + periodKey, null) ?: return null
        return runCatching { json.decodeFromString(ListeningAgeSnapshot.serializer(), raw) }.getOrNull()
    }

    fun put(snapshot: ListeningAgeSnapshot) {
        if (!this::prefs.isInitialized) return
        runCatching {
            prefs.edit()
                .putString(KEY_PREFIX + snapshot.periodKey, json.encodeToString(snapshot))
                .apply()
        }
    }

    fun isScratched(): Boolean {
        if (!this::prefs.isInitialized) return _scratched.value
        return prefs.getBoolean(KEY_SCRATCHED, false)
    }

    fun markScratched() {
        _scratched.value = true
        if (!this::prefs.isInitialized) return
        prefs.edit().putBoolean(KEY_SCRATCHED, true).apply()
    }

    fun clearAll() {
        _scratched.value = false
        if (!this::prefs.isInitialized) return
        prefs.edit().clear().apply()
    }

    fun exportAll(): ListeningAgeBackup {
        if (!this::prefs.isInitialized) return ListeningAgeBackup(scratched = _scratched.value)
        val snapshots = prefs.all.entries
            .filter { (key, _) -> key.startsWith(KEY_PREFIX) }
            .mapNotNull { (_, value) ->
                (value as? String)?.let { raw ->
                    runCatching { json.decodeFromString(ListeningAgeSnapshot.serializer(), raw) }.getOrNull()
                }
            }
        return ListeningAgeBackup(
            scratched = prefs.getBoolean(KEY_SCRATCHED, false),
            snapshots = snapshots,
        )
    }

    fun importAll(backup: ListeningAgeBackup) {
        _scratched.value = backup.scratched
        if (!this::prefs.isInitialized) return
        prefs.edit().apply {
            clear()
            putBoolean(KEY_SCRATCHED, backup.scratched)
            backup.snapshots.forEach { snapshot ->
                putString(KEY_PREFIX + snapshot.periodKey, json.encodeToString(snapshot))
            }
        }.apply()
    }
}

/**
 * Estimates a listener's "Listening Age" using Spotify Wrapped's reminiscence-bump model:
 *
 * 1. **Minimum sample gate**: stays hidden until at least [MIN_DISTINCT_SONGS] songs,
 *    [MIN_TOTAL_PLAYS] plays, [MIN_TOTAL_MS] listening time, and [MIN_DATED_ITEMS] dated
 *    releases covering >= 25% of listening time are available.
 * 2. **5-year peak release window**: slides a 5-year window over release years weighted by
 *    listening time, then maps its weighted midpoint using the ~16–21 formative peak
 *    ([FORMATIVE_AGE] = 18.5).
 * 3. **Hysteresis & persistence**: once revealed, +/-1 year jitter is suppressed and era
 *    transitions require a meaningful (>= 15%) lead after additional plays.
 */
object ListeningAge {

    const val MIN_DISTINCT_SONGS = 15
    const val MIN_TOTAL_PLAYS = 20
    const val MIN_TOTAL_MS = 30L * 60_000L
    const val MIN_DATED_ITEMS = 5
    const val MIN_DATED_MS_SHARE = 0.30

    private const val FORMATIVE_AGE = 18.5f
    private const val MIN_AGE = 15
    private const val MAX_AGE = 78
    private const val WINDOW_SPAN_YEARS = 5
    private const val HYSTERESIS_LEAD_RATIO = 1.15
    private const val HYSTERESIS_MIN_NEW_PLAYS = 10
    private const val HYSTERESIS_COOLDOWN_MS = 24L * 60 * 60 * 1000L

    /** Gentle genre tilt capped to ±2 years so release era always dominates. */
    private val GENRE_TILTS = mapOf(
        "Hyperpop" to -2f,
        "Phonk" to -2f,
        "Drill" to -2f,
        "Trap" to -1.5f,
        "Cloud Rap" to -1.5f,
        "K-Pop" to -1.5f,
        "EDM" to -1f,
        "Lo-Fi" to -1f,
        "Pop" to -0.5f,
        "Indie Pop" to -0.5f,
        "Grunge" to 1f,
        "New Wave" to 1.5f,
        "Post-Punk" to 1.5f,
        "Classic Rock" to 1.5f,
        "Rock" to 1f,
        "Disco" to 1.5f,
        "Soul" to 1.5f,
        "Funk" to 1.5f,
        "Motown" to 2f,
        "Jazz" to 2f,
        "Blues" to 2f,
        "Ghazal" to 2f,
        "Classical" to 2f,
        "Opera" to 2f,
    )

    internal data class Candidate(
        val profile: ListeningAgeProfile,
        val windowMs: Long,
        val datedItems: Int,
    )

    /**
     * Resolves the stabilized [ListeningAgeProfile] for [summary], persisting snapshots
     * in [ListeningAgeStore] when initialized, or returns null while below threshold.
     */
    fun resolve(
        summary: ReplaySummary,
        trackYearLookup: (albumId: String?, videoId: String?) -> Int?,
        currentYear: Int = Year.now().value,
        nowMs: Long = System.currentTimeMillis(),
    ): ListeningAgeProfile? {
        val periodKey = "${summary.period.name}:${summary.label}"
        val saved = ListeningAgeStore.get(periodKey)

        if (summary.isEmpty || summary.distinctSongs < MIN_DISTINCT_SONGS) {
            return null
        }

        val candidate = computeCandidate(summary, trackYearLookup, currentYear)
        if (candidate == null) {
            return saved?.takeIf { summary.totalPlays >= MIN_TOTAL_PLAYS }?.profile
        }

        val stabilized = stabilize(candidate, saved, summary.totalPlays, nowMs)
        ListeningAgeStore.put(
            ListeningAgeSnapshot(
                periodKey = periodKey,
                profile = stabilized.profile,
                windowMs = stabilized.windowMs,
                datedItems = stabilized.datedItems,
                playsAtUpdate = if (saved == null || stabilized.profile.age != saved.profile.age) {
                    summary.totalPlays
                } else {
                    saved.playsAtUpdate
                },
                updatedAtMs = if (saved == null || stabilized.profile.age != saved.profile.age) {
                    nowMs
                } else {
                    saved.updatedAtMs
                },
            ),
        )
        return stabilized.profile
    }

    /** Pure calculation helper (also used directly by unit tests). */
    fun analyze(
        summary: ReplaySummary,
        albumYears: Map<String, Int> = emptyMap(),
        currentYear: Int = Year.now().value,
    ): ListeningAgeProfile? =
        computeCandidate(
            summary = summary,
            trackYearLookup = { albumId, _ -> albumId?.let(albumYears::get) },
            currentYear = currentYear,
        )?.profile

    internal data class DatedListening(
        val yearMs: Map<Int, Long>,
        val datedItems: Int,
        val datedMs: Long,
    )

    internal fun progress(
        summary: ReplaySummary,
        trackYearLookup: (albumId: String?, videoId: String?) -> Int?,
        currentYear: Int = Year.now().value,
    ): ListeningAgeProgress {
        val dated = collectDatedListening(summary, trackYearLookup, currentYear)
        val sharePct = ((dated.datedMs.toDouble() / summary.totalMs.coerceAtLeast(1L).toDouble()) * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
        return ListeningAgeProgress(
            distinctSongs = summary.distinctSongs,
            minDistinctSongs = MIN_DISTINCT_SONGS,
            totalPlays = summary.totalPlays,
            minTotalPlays = MIN_TOTAL_PLAYS,
            totalMinutes = (summary.totalMs / 60_000L).toInt(),
            minTotalMinutes = (MIN_TOTAL_MS / 60_000L).toInt(),
            datedItems = dated.datedItems,
            minDatedItems = MIN_DATED_ITEMS,
            datedSharePct = sharePct,
            minDatedSharePct = (MIN_DATED_MS_SHARE * 100.0).roundToInt(),
        )
    }

    private fun collectDatedListening(
        summary: ReplaySummary,
        trackYearLookup: (albumId: String?, videoId: String?) -> Int?,
        currentYear: Int,
    ): DatedListening {
        val yearMs = LinkedHashMap<Int, Long>()
        val countedAlbums = HashSet<String>()
        var datedItems = 0
        var datedMs = 0L

        for (album in summary.albums) {
            val id = album.browseId ?: continue
            val year = trackYearLookup(id, null)?.takeIf { it in 1920..currentYear } ?: continue
            if (album.ms <= 0L) continue
            yearMs[year] = (yearMs[year] ?: 0L) + album.ms
            countedAlbums.add(id)
            datedItems++
            datedMs += album.ms
        }

        for (ranked in summary.songs) {
            val albumId = ranked.song.albumId
            if (albumId != null && albumId in countedAlbums) continue
            val year = trackYearLookup(albumId, ranked.song.videoId)
                ?.takeIf { it in 1920..currentYear } ?: continue
            if (ranked.ms <= 0L) continue
            yearMs[year] = (yearMs[year] ?: 0L) + ranked.ms
            datedItems++
            datedMs += ranked.ms
        }

        return DatedListening(yearMs = yearMs, datedItems = datedItems, datedMs = datedMs)
    }

    /**
     * Dev-only preview helper that bypasses minimum listening gates so the scratch-card
     * unlock & reveal UI can be tested immediately on dev builds.
     */
    fun devPreview(
        summary: ReplaySummary,
        trackYearLookup: (albumId: String?, videoId: String?) -> Int?,
        currentYear: Int = Year.now().value,
    ): ListeningAgeProfile {
        val dated = collectDatedListening(summary, trackYearLookup, currentYear)
        computeFromDated(summary, dated, currentYear)?.let { return it.profile }

        val genreTilt = computeGenreTilt(summary)
        val estEraYear = (currentYear - 4 + (-genreTilt * 2f).roundToInt())
            .coerceIn(1990, currentYear)
        val eraStart = (estEraYear - 2).coerceAtLeast(1920)
        val eraEnd = minOf(eraStart + WINDOW_SPAN_YEARS - 1, currentYear)
        val eraSpan = "$eraStart–$eraEnd"
        val rawAge = FORMATIVE_AGE + (currentYear - estEraYear).toFloat() + genreTilt
        val age = rawAge.roundToInt().coerceIn(MIN_AGE, MAX_AGE)
        val topGenre = summary.genres.firstOrNull()?.title
        val rhythmLabel = describeRhythm(summary)
        val archetype = chooseArchetype(estEraYear, currentYear, rhythmLabel)
        val reasons = buildList {
            add(AgeReason("Peak era", eraSpan))
            if (topGenre != null) {
                add(AgeReason("Core sound", summary.genres.take(2).joinToString(" · ") { it.title }))
            } else if (summary.artists.isNotEmpty()) {
                add(AgeReason("Anchor artist", summary.artists.first().title))
            }
            add(AgeReason("Listening rhythm", rhythmLabel))
        }
        return ListeningAgeProfile(
            age = age,
            archetype = archetype,
            eraStartYear = eraStart,
            eraEndYear = eraEnd,
            eraYear = estEraYear,
            topGenre = topGenre,
            rhythmLabel = rhythmLabel,
            summaryLine = listOfNotNull("$eraSpan era", topGenre, rhythmLabel).joinToString(" · "),
            reasons = reasons,
        )
    }

    internal fun computeCandidate(
        summary: ReplaySummary,
        trackYearLookup: (albumId: String?, videoId: String?) -> Int?,
        currentYear: Int,
    ): Candidate? {
        if (summary.distinctSongs < MIN_DISTINCT_SONGS ||
            summary.totalPlays < MIN_TOTAL_PLAYS ||
            summary.totalMs < MIN_TOTAL_MS
        ) {
            return null
        }

        val dated = collectDatedListening(summary, trackYearLookup, currentYear)
        if (dated.datedItems < MIN_DATED_ITEMS || dated.yearMs.isEmpty()) return null
        val share = dated.datedMs.toDouble() / summary.totalMs.coerceAtLeast(1L).toDouble()
        if (share < MIN_DATED_MS_SHARE) return null
        return computeFromDated(summary, dated, currentYear)
    }

    private fun computeFromDated(
        summary: ReplaySummary,
        dated: DatedListening,
        currentYear: Int,
    ): Candidate? {
        val yearMs = dated.yearMs
        if (yearMs.isEmpty()) return null

        val minYear = yearMs.keys.min()
        val maxYear = yearMs.keys.max()

        var bestStart = minYear
        var bestEnd = minOf(minYear + WINDOW_SPAN_YEARS - 1, currentYear)
        var bestWindowMs = -1L
        var bestMidYear = minYear.toDouble()

        for (start in minYear..maxYear) {
            val end = minOf(start + WINDOW_SPAN_YEARS - 1, currentYear)
            var sumMs = 0L
            var weightedSum = 0.0
            for ((y, ms) in yearMs) {
                if (y in start..end) {
                    sumMs += ms
                    weightedSum += y * ms.toDouble()
                }
            }
            if (sumMs <= 0L) continue
            val mid = weightedSum / sumMs.toDouble()
            if (sumMs > bestWindowMs || (sumMs == bestWindowMs && start > bestStart)) {
                bestWindowMs = sumMs
                bestStart = start
                bestEnd = end
                bestMidYear = mid
            }
        }

        if (bestWindowMs <= 0L) return null

        val eraYear = bestMidYear.roundToInt()
        val genreTilt = computeGenreTilt(summary)
        val rawAge = FORMATIVE_AGE + (currentYear - bestMidYear).toFloat().coerceAtLeast(0f) + genreTilt
        val age = rawAge.roundToInt().coerceIn(MIN_AGE, MAX_AGE)

        val topGenre = summary.genres.firstOrNull()?.title
        val rhythmLabel = describeRhythm(summary)
        val archetype = chooseArchetype(eraYear, currentYear, rhythmLabel)
        val eraSpan = if (bestStart == bestEnd) "$bestStart" else "$bestStart–$bestEnd"

        val reasons = buildList {
            add(AgeReason("Peak era", eraSpan))
            if (topGenre != null) {
                add(AgeReason("Core sound", summary.genres.take(2).joinToString(" · ") { it.title }))
            } else if (summary.artists.isNotEmpty()) {
                add(AgeReason("Anchor artist", summary.artists.first().title))
            }
            add(AgeReason("Listening rhythm", rhythmLabel))
        }
        val summaryLine = listOfNotNull("$eraSpan era", topGenre, rhythmLabel).joinToString(" · ")

        return Candidate(
            profile = ListeningAgeProfile(
                age = age,
                archetype = archetype,
                eraStartYear = bestStart,
                eraEndYear = bestEnd,
                eraYear = eraYear,
                topGenre = topGenre,
                rhythmLabel = rhythmLabel,
                summaryLine = summaryLine,
                reasons = reasons,
            ),
            windowMs = bestWindowMs,
            datedItems = dated.datedItems,
        )
    }

    internal fun stabilize(
        candidate: Candidate,
        saved: ListeningAgeSnapshot?,
        totalPlays: Int,
        nowMs: Long,
    ): Candidate {
        if (saved == null) return candidate
        val prev = saved.profile
        val next = candidate.profile

        // Suppress +/-1 jitter and preserve age while the same 5-year era leads.
        if (abs(next.age - prev.age) <= 1 || next.eraStartYear == prev.eraStartYear) {
            return candidate.copy(
                profile = next.copy(
                    age = prev.age,
                    archetype = prev.archetype,
                    eraStartYear = prev.eraStartYear,
                    eraEndYear = prev.eraEndYear,
                    eraYear = prev.eraYear,
                ),
            )
        }

        val enoughNewPlays = totalPlays >= saved.playsAtUpdate + HYSTERESIS_MIN_NEW_PLAYS
        val cooldownElapsed = nowMs - saved.updatedAtMs >= HYSTERESIS_COOLDOWN_MS
        val strongEraLead = candidate.windowMs >= (saved.windowMs * HYSTERESIS_LEAD_RATIO).toLong()

        if (strongEraLead && (enoughNewPlays || cooldownElapsed)) {
            return candidate
        }

        // Keep the previously locked era & age while refreshing descriptive metadata.
        return candidate.copy(
            profile = prev.copy(
                topGenre = next.topGenre ?: prev.topGenre,
                rhythmLabel = next.rhythmLabel,
            ),
            windowMs = maxOf(saved.windowMs, candidate.windowMs),
            datedItems = maxOf(saved.datedItems, candidate.datedItems),
        )
    }

    private fun computeGenreTilt(summary: ReplaySummary): Float {
        if (summary.genres.isEmpty()) return 0f
        var sum = 0.0
        var weight = 0L
        for (genre in summary.genres.take(4)) {
            if (genre.ms <= 0L) continue
            val tilt = GENRE_TILTS[genre.title] ?: 0f
            sum += tilt * genre.ms.toDouble()
            weight += genre.ms
        }
        if (weight <= 0L) return 0f
        return (sum / weight.toDouble()).toFloat().coerceIn(-2f, 2f)
    }

    private fun describeRhythm(summary: ReplaySummary): String {
        val plays = summary.totalPlays.coerceAtLeast(1)
        val varietyRatio = summary.distinctSongs.toFloat() / plays.toFloat()
        val songsPerAlbum = if (summary.distinctAlbums > 0) {
            summary.distinctSongs.toFloat() / summary.distinctAlbums.toFloat()
        } else {
            1f
        }
        val habit = when {
            summary.distinctAlbums >= 3 && songsPerAlbum >= 2.2f -> "Album purist"
            varietyRatio <= 0.35f -> "Repeat loyalist"
            varietyRatio >= 0.72f -> "Track explorer"
            else -> "Balanced listener"
        }
        val hour = summary.peakHour
        val timeLabel = when (hour) {
            null -> null
            in 23..23, in 0..4 -> "Night owl"
            in 5..10 -> "Early riser"
            in 11..16 -> "Daytime"
            else -> "Evening"
        }
        val formattedHour = hour?.let(::formatCompactHour)
        return listOfNotNull(timeLabel ?: habit, formattedHour).joinToString(" · ")
    }

    private fun chooseArchetype(eraYear: Int, currentYear: Int, rhythmLabel: String): String {
        val delta = currentYear - eraYear
        return when {
            delta >= 28 -> "Golden-Era Old Soul"
            delta >= 16 -> "${(eraYear / 10) * 10}s Nostalgist"
            delta >= 7 -> "${(eraYear / 10) * 10}s Throwback"
            rhythmLabel.startsWith("Night owl") -> "Midnight Current"
            else -> String.format(Locale.ROOT, "%ds Wave", (eraYear / 10) * 10)
        }
    }

    private fun formatCompactHour(hour: Int): String = when (hour) {
        0 -> "midnight"
        12 -> "noon"
        in 1..11 -> "$hour am"
        else -> "${hour - 12} pm"
    }
}
