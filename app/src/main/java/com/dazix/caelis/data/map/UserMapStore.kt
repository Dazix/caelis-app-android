package com.dazix.caelis.data.map

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.Os
import android.util.Log
import com.dazix.caelis.R
import com.dazix.caelis.data.SettingsStore
import com.dazix.caelis.data.horizon.inDebug
import com.dazix.caelis.data.horizon.logClass
import com.dazix.caelis.domain.map.MapCoverage
import com.dazix.caelis.domain.map.OpenFailure
import com.dazix.caelis.domain.map.UserMapAvailability
import com.dazix.caelis.domain.map.UserMapAvailabilityPolicy
import com.dazix.caelis.domain.map.UserMapFile
import com.dazix.caelis.domain.map.UserMapPolicy
import java.io.Closeable
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.mapsforge.map.datastore.MultiMapDataStore
import org.mapsforge.map.reader.MapFile

/** What the picker shows for one listed file. [coverage] is known only for an [UserMapAvailability.Available] file. */
data class UserMapStatus(
    val file: UserMapFile,
    val availability: UserMapAvailability,
    val coverage: MapCoverage?,
)

/** Why a file could not be added. */
enum class AddMapFailure {
    /** The system refused to keep the grant (the app already holds the most it may). */
    GrantRefused,

    /** Not a mapsforge map file this library reads. */
    NotAMapFile,

    /** The provider would not open it. */
    Unreadable,
}

sealed interface AddMapResult {
    data class Added(val status: UserMapStatus) : AddMapResult
    data class Failed(val reason: AddMapFailure) : AddMapResult
}

/**
 * The mapsforge files the user picked with the system file picker (Storage Access Framework).
 *
 * The list (URIs and names, no position) is in the settings DataStore; the files themselves are
 * the user's and stay where they are, read through a persisted read grant. A file whose grant is
 * gone, which was deleted, or that is no longer a map is reported as unavailable, never an
 * exception: c:geo moves its maps, and a restored backup brings the list without any grant.
 *
 * Reads only. This class touches no network, and no mapsforge tile download class is referenced.
 */
class UserMapStore(context: Context, private val settings: SettingsStore) {

    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    val files: Flow<List<UserMapFile>> = settings.userMapFiles

    /**
     * Keeps the read grant, checks that the document really is a map and lists it. Nothing is
     * listed or kept when it is not: a grant left behind for a file the list does not show could
     * never be released from the screen.
     */
    suspend fun add(uri: Uri): AddMapResult = withContext(Dispatchers.IO) {
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            Log.w(TAG, "map grant refused: ${e.logClass}", e.inDebug())
            return@withContext AddMapResult.Failed(AddMapFailure.GrantRefused)
        }
        val name = UserMapPolicy.displayName(queryDisplayName(uri), appContext.getString(R.string.map_file_default_name))
        val file = UserMapFile(uri.toString(), name)
        val probe = openOne(uri, language())
        if (probe.map == null) {
            // Only drop a grant this add created; one that was already listed stays with its entry.
            if (settings.userMapFiles.first().none { it.uri == file.uri }) release(uri)
            return@withContext AddMapResult.Failed(
                if (probe.failure == OpenFailure.NotAMapFile) AddMapFailure.NotAMapFile else AddMapFailure.Unreadable,
            )
        }
        val coverage = coverageOf(probe.map)
        probe.close()
        settings.updateUserMapFiles { UserMapPolicy.add(it, file) }
        AddMapResult.Added(UserMapStatus(file, UserMapAvailability.Available, coverage))
    }

    /** Takes the file off the list and gives the grant back, also for a file that is unavailable. */
    suspend fun remove(uri: String) {
        settings.updateUserMapFiles { UserMapPolicy.remove(it, uri) }
        withContext(Dispatchers.IO) { release(Uri.parse(uri)) }
    }

    /** Every listed file with what can be said about it now. Opens and closes each one for its header. */
    suspend fun inspect(): List<UserMapStatus> = withContext(Dispatchers.IO) {
        val listed = settings.userMapFiles.first()
        val grants = persistedReadGrants()
        val language = language()
        listed.map { file ->
            if (file.uri !in grants) {
                return@map UserMapStatus(file, UserMapAvailabilityPolicy.decide(false, null), null)
            }
            val opened = openOne(Uri.parse(file.uri), language)
            val availability = UserMapAvailabilityPolicy.decide(true, opened.failure)
            val coverage = opened.map?.let(::coverageOf)
            opened.close()
            UserMapStatus(file, availability, coverage)
        }
    }

    /**
     * All files that open, combined into one data store for a map view. Close it when the view
     * goes: the descriptors stay open as long as the maps are read. The result has no maps when
     * nothing could be opened.
     */
    suspend fun open(): OpenedUserMaps = withContext(Dispatchers.IO) {
        val listed = settings.userMapFiles.first()
        val grants = persistedReadGrants()
        val language = language()
        val combined = MultiMapDataStore(MultiMapDataStore.DataPolicy.RETURN_ALL)
        val held = ArrayList<OneMap>()
        for (file in listed) {
            if (file.uri !in grants) continue
            val opened = openOne(Uri.parse(file.uri), language)
            val map = opened.map
            if (map == null) {
                opened.close()
                continue
            }
            combined.addMapDataStore(map, false, false)
            held += opened
        }
        OpenedUserMaps(combined, held)
    }

    private fun persistedReadGrants(): Set<String> =
        resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(HashSet()) { it.uri.toString() }

    private fun release(uri: Uri) {
        try {
            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            // Already gone (the very case that is being cleaned up).
            Log.d(TAG, "map grant already released: ${e.logClass}")
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        null
    }

    private fun language(): String = Locale.getDefault().language

    private fun coverageOf(map: MapFile): MapCoverage? = try {
        val b = map.boundingBox()
        MapCoverage(b.minLatitude, b.minLongitude, b.maxLatitude, b.maxLongitude).takeIf { it.isValid }
    } catch (e: RuntimeException) {
        null
    }

    private fun openOne(uri: Uri, language: String): OneMap {
        var pfd: ParcelFileDescriptor? = null
        return try {
            pfd = resolver.openFileDescriptor(uri, "r") ?: return OneMap(null, null, OpenFailure.Missing)
            val modified = runCatching { Os.fstat(pfd.fileDescriptor).st_mtime * 1000L }.getOrDefault(0L)
            // The MapFile reads through this stream's channel for as long as it lives, so the
            // descriptor is closed with the map and not here.
            val map = MapFile(FileInputStream(pfd.fileDescriptor), modified, language)
            OneMap(map, pfd, null)
        } catch (e: CancellationException) {
            pfd?.close()
            throw e
        } catch (e: SecurityException) {
            pfd?.close()
            OneMap(null, null, OpenFailure.PermissionDenied)
        } catch (e: FileNotFoundException) {
            pfd?.close()
            OneMap(null, null, OpenFailure.Missing)
        } catch (e: Exception) {
            // MapFile throws MapFileException (a RuntimeException) for a bad header, and an
            // IOException or a plain runtime error for a truncated or foreign file.
            pfd?.close()
            Log.w(TAG, "map file did not open: ${e.logClass}", e.inDebug())
            OneMap(null, null, OpenFailure.NotAMapFile)
        }
    }

    private companion object {
        const val TAG = "UserMapStore"
    }
}

/** One opened map with the descriptor that has to outlive it. */
internal class OneMap(val map: MapFile?, private val descriptor: ParcelFileDescriptor?, val failure: OpenFailure?) : Closeable {
    override fun close() {
        // MapFile.close closes its channel, which closes the shared descriptor; the extra close is harmless.
        try {
            map?.close()
        } catch (_: RuntimeException) {
        }
        try {
            descriptor?.close()
        } catch (_: java.io.IOException) {
        }
    }
}

/** The combined data store of every readable user map. Close it when the map view is gone. */
class OpenedUserMaps internal constructor(
    val dataStore: MultiMapDataStore,
    private val maps: List<OneMap>,
) : Closeable {
    val isEmpty: Boolean get() = maps.isEmpty()

    override fun close() {
        // MultiMapDataStore.close closes every member; the descriptors go after.
        try {
            dataStore.close()
        } catch (_: RuntimeException) {
        }
        maps.forEach { it.close() }
    }
}
