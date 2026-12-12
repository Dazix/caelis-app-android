package com.dazix.caelis.data.map

import android.content.Context
import com.dazix.caelis.R
import com.dazix.caelis.domain.map.Basemap
import com.dazix.caelis.domain.map.BasemapCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The built-in world map, decoded once per process. The file is 4 MB of varints and decoding it
 * takes a moment, so it is read off the main thread and kept: leaving and re-entering the picker
 * (or the form and the map) must not pay for it again.
 *
 * A failed load is not remembered, so a retry on the next entry can succeed; the screen shows the
 * text-field path meanwhile. Reads the app's own resource and touches no network.
 */
object BasemapHolder {
    private val lock = Mutex()

    @Volatile
    private var cached: Basemap? = null

    /** The map already in memory, or null when it has not been loaded. */
    fun peek(): Basemap? = cached

    suspend fun get(context: Context): Basemap? {
        cached?.let { return it }
        val resources = context.applicationContext.resources
        return lock.withLock {
            cached ?: withContext(Dispatchers.Default) {
                val bytes = resources.openRawResource(R.raw.basemap).use { it.readBytes() }
                BasemapCodec.decode(bytes)
            }?.also { cached = it }
        }
    }
}
