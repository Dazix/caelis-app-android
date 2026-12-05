package com.dazix.caelis.data

import android.content.Context
import androidx.core.content.edit
import com.dazix.caelis.domain.studio.SessionHistory
import com.dazix.caelis.domain.studio.SessionHistoryCodec
import com.dazix.caelis.domain.studio.SessionRecord

/**
 * The last [SessionHistory.MAX] finished time-lapses, for Studio to find their frames by time.
 * Times and a package name only, no position, so it may go to the cloud backup like the settings.
 * `commit`, not `apply`: the engine writes it on stop, and the process may be reclaimed right after.
 */
class SessionHistoryStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("session_history", Context.MODE_PRIVATE)

    fun all(): List<SessionRecord> = SessionHistoryCodec.decode(prefs.getString(KEY, null))

    fun add(record: SessionRecord) = update { SessionHistory.add(it, record) }

    fun remove(startWallMs: Long) = update { SessionHistory.remove(it, startWallMs) }

    // Read, change and write under one lock: the engine adds on stop while Studio may be removing,
    // and two unguarded read-modify-writes would lose one of them (a new session gone, a removed one back).
    private fun update(change: (List<SessionRecord>) -> List<SessionRecord>) = synchronized(LOCK) {
        prefs.edit(commit = true) { putString(KEY, SessionHistoryCodec.encode(change(all()))) }
    }

    private companion object {
        const val KEY = "records"
        val LOCK = Any()
    }
}
