package com.dazix.caelis.domain.map

/**
 * One mapsforge `.map` file the user picked with the system file picker.
 *
 * [uri] is the persisted `content://` URI as text and [name] the display name the provider gave
 * when it was added. Nothing here is a position: the list is only "which files may I open", so it
 * can live in the settings DataStore (and its backup) without being location history.
 */
data class UserMapFile(val uri: String, val name: String)

/** The area a map file says it covers, in degrees. Never wraps: a file crossing 180 deg is not expected. */
data class MapCoverage(
    val minLat: Double,
    val minLon: Double,
    val maxLat: Double,
    val maxLon: Double,
) {
    /** False for a header that is nonsense (NaN, inverted, outside the world), which is shown as no coverage. */
    val isValid: Boolean
        get() = listOf(minLat, minLon, maxLat, maxLon).all { it.isFinite() } &&
            minLat <= maxLat && minLon <= maxLon &&
            minLat >= -90.0 && maxLat <= 90.0 && minLon >= -180.0 && maxLon <= 180.0

    fun contains(lat: Double, lon: Double): Boolean =
        lat in minLat..maxLat && lon in minLon..maxLon

    companion object {
        /**
         * The smallest box holding every valid one, or null when none is. Several files make one
         * map, and the picker wants a single "the files cover this" rectangle.
         */
        fun union(boxes: List<MapCoverage>): MapCoverage? {
            val valid = boxes.filter { it.isValid }
            if (valid.isEmpty()) return null
            return MapCoverage(
                minLat = valid.minOf { it.minLat },
                minLon = valid.minOf { it.minLon },
                maxLat = valid.maxOf { it.maxLat },
                maxLon = valid.maxOf { it.maxLon },
            )
        }
    }
}

/**
 * Why a listed file can or cannot be drawn right now. The list is a promise made once; the file
 * is moved, deleted or its grant revoked by the system afterwards (c:geo moves its maps, a restored
 * backup brings the list without any grant), so this is decided at every look, never stored.
 */
enum class UserMapAvailability {
    Available,

    /** The system no longer lets this app read the URI. The entry can only be removed or added again. */
    PermissionLost,

    /** The grant is there but the document is gone. */
    Missing,

    /** It opened, but is not a mapsforge map this library can read (truncated, other format). */
    Invalid,
}

/** What went wrong when a file was opened, as the data layer saw it. Null means it opened. */
enum class OpenFailure { PermissionDenied, Missing, NotAMapFile }

object UserMapAvailabilityPolicy {

    /**
     * [hasPersistedGrant]: the URI is in `contentResolver.persistedUriPermissions` with read access.
     * Without it the file is not even opened: a restored URI, or one whose provider kept an old
     * grant of another kind, must not be probed, and a probe that happens to succeed on a
     * temporary grant would not survive the next start.
     */
    fun decide(hasPersistedGrant: Boolean, failure: OpenFailure?): UserMapAvailability = when {
        !hasPersistedGrant -> UserMapAvailability.PermissionLost
        failure == null -> UserMapAvailability.Available
        failure == OpenFailure.PermissionDenied -> UserMapAvailability.PermissionLost
        failure == OpenFailure.Missing -> UserMapAvailability.Missing
        else -> UserMapAvailability.Invalid
    }
}

/**
 * The list as one string for DataStore: a version line, then one `uri<TAB>name` line per file.
 * A damaged line is dropped alone (a file missing from the list is re-added in one tap), and
 * nothing here throws.
 */
object UserMapListCodec {
    const val VERSION = "v1"

    fun encode(files: List<UserMapFile>): String =
        (listOf(VERSION) + files.map { "${escape(it.uri)}\t${escape(it.name)}" }).joinToString("\n")

    fun decode(raw: String?): List<UserMapFile> {
        if (raw.isNullOrBlank()) return emptyList()
        val lines = raw.split('\n')
        if (lines.first() != VERSION) return emptyList()
        val seen = HashSet<String>()
        return lines.drop(1).mapNotNull { line ->
            val fields = line.split('\t')
            if (fields.size != 2) return@mapNotNull null
            val uri = unescape(fields[0])
            if (!uri.startsWith("content://") || !seen.add(uri)) return@mapNotNull null
            UserMapFile(uri, unescape(fields[1]))
        }
    }

    // Names come from another app's provider and may hold any character; the two separators and the
    // escape itself are the only ones that would break the line format.
    private fun escape(s: String): String =
        s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

    private fun unescape(s: String): String {
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> out.append('\t')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    else -> out.append(s[i + 1])
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}

object UserMapPolicy {

    /** Picking the same file twice must not list it twice; the newer name replaces the older in place. */
    fun add(list: List<UserMapFile>, file: UserMapFile): List<UserMapFile> =
        if (list.any { it.uri == file.uri }) list.map { if (it.uri == file.uri) file else it } else list + file

    fun remove(list: List<UserMapFile>, uri: String): List<UserMapFile> = list.filterNot { it.uri == uri }

    /**
     * The list label of a file: the provider's name without the `.map` extension, or [fallback]
     * (the caller's localised "Map file") when the provider gave none. Keeps a name that is only
     * an extension intact rather than showing an empty row.
     */
    fun displayName(providerName: String?, fallback: String): String {
        val trimmed = providerName?.trim().orEmpty()
        if (trimmed.isEmpty()) return fallback
        val stem = if (trimmed.endsWith(".map", ignoreCase = true) && trimmed.length > 4) {
            trimmed.dropLast(4)
        } else {
            trimmed
        }
        return stem
    }
}
