package com.dazix.caelis.data.map

import android.content.Context
import org.mapsforge.map.android.graphics.AndroidGraphicFactory

/**
 * mapsforge's one process-wide graphics factory, created the first time a mapsforge view is about to
 * be built and not at app start: it reads the display metrics and sets up a bitmap cache, which is
 * work every launch would pay for by users who never add a map file. Reading a `.map` file
 * (`UserMapStore`) does not need it.
 *
 * `createInstance` replaces the previous instance, so it must run once; the lock and the flag make
 * the call from any screen safe.
 */
object MapGraphics {
    private val lock = Any()

    @Volatile
    private var ready = false

    fun ensure(context: Context) {
        if (ready) return
        synchronized(lock) {
            if (ready) return
            AndroidGraphicFactory.createInstance(context.applicationContext)
            ready = true
        }
    }
}
