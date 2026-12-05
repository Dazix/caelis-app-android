package com.dazix.caelis.ui.studio

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dazix.caelis.data.SessionHistoryStore
import com.dazix.caelis.data.studio.FrameSource
import com.dazix.caelis.data.studio.MediaStoreFrames
import com.dazix.caelis.data.studio.StudioSettingsStore
import com.dazix.caelis.domain.studio.FrameFile
import com.dazix.caelis.domain.studio.FrameOrigin
import com.dazix.caelis.domain.studio.MediaKind
import com.dazix.caelis.domain.studio.StudioOptions
import com.dazix.caelis.domain.studio.SessionFrameWindow
import com.dazix.caelis.domain.studio.SessionPick
import com.dazix.caelis.domain.studio.SessionRecord
import com.dazix.caelis.domain.studio.OutputName
import com.dazix.caelis.media.OutputWriter
import com.dazix.caelis.media.StackKind
import com.dazix.caelis.media.StackResult
import com.dazix.caelis.media.StackRunner
import com.dazix.caelis.media.TimelapseOptions
import com.dazix.caelis.media.VideoEncoder
import com.dazix.caelis.ui.Permissions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A finished session and how many of its photos and videos were found (null: nowhere to look, no
 * photo access and no folder), with the photos' URIs in shot order for the previews.
 */
data class StudioSession(
    val record: SessionRecord,
    val photos: Int?,
    val videos: Int?,
    val photoUris: List<Uri> = emptyList(),
)

enum class StudioAction(val outputMime: String) {
    VIDEO("video/mp4"),
    TRAILS("image/jpeg"),
    GROWING_TRAILS("video/mp4"),
    AVERAGE("image/jpeg"),
    JOIN("video/mp4"),
}

/** What Studio is building, or built last, for one session (keyed by its start). */
sealed interface StudioJob {
    val sessionStart: Long
    val action: StudioAction

    /** [percent] null: not measurable yet (reading the frames before the export starts). */
    data class Running(override val sessionStart: Long, override val action: StudioAction, val percent: Int?) : StudioJob
    /** [name] null: the gallery no longer knows the file; [renameFailed]: the last rename was refused. */
    data class Done(
        override val sessionStart: Long,
        override val action: StudioAction,
        val uri: Uri,
        val skipped: Int,
        val name: String? = null,
        val renameFailed: Boolean = false,
    ) : StudioJob
    data class Failed(override val sessionStart: Long, override val action: StudioAction) : StudioJob
}

data class StudioUiState(
    val loading: Boolean = true,
    /** Full photo access: Studio finds each session's photos itself (MediaStore). */
    val photoAccess: Boolean = false,
    /** Only selected photos are shared: none of a later session's photos are visible. */
    val partialPhotoAccess: Boolean = false,
    /** Null when no folder is granted, or the grant was revoked in the system settings. */
    val folderName: String? = null,
    val folderGranted: Boolean = false,
    val sessions: List<StudioSession> = emptyList(),
    /** Listing the folder failed (provider gone, folder deleted): shown, never thrown. */
    val folderError: Boolean = false,
    val job: StudioJob? = null,
)

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val frames = FrameSource(application)
    private val media = MediaStoreFrames(application)
    private val history = SessionHistoryStore(application)
    private val stacker = StackRunner(application)
    private val encoder = VideoEncoder(application)

    private val settings = StudioSettingsStore(application)

    private val state = MutableStateFlow(StudioUiState())
    val uiState: StateFlow<StudioUiState> = state.asStateFlow()

    private val optionsState = MutableStateFlow(settings.load())
    val options: StateFlow<StudioOptions> = optionsState.asStateFlow()

    fun updateOptions(transform: (StudioOptions) -> StudioOptions) {
        val updated = transform(optionsState.value).sanitized()
        optionsState.value = updated
        settings.save(updated)
    }

    private var running: Job? = null

    /**
     * Sessions removed in this view model's life, by start (main thread only). A load that read the
     * history before the removal was written would otherwise put the session back on screen.
     */
    private val removed = mutableSetOf<Long>()

    /** A finished [load], minus the removed sessions, keeping the job in view. */
    private fun show(loaded: StudioUiState) = state.update {
        loaded.copy(job = it.job, sessions = loaded.sessions.filterNot { s -> s.record.startWallMs in removed })
    }

    /** Called on every entry (the view model outlives the screen): a session may have finished, the grant may have been revoked. */
    fun refresh() {
        viewModelScope.launch {
            show(withContext(Dispatchers.IO) { load() })
        }
    }

    fun onFolderPicked(tree: Uri?) {
        if (tree == null) return
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val granted = runCatching { frames.grant(tree) }
                // The class only: the message carries the folder's URI, which can name where the user was.
                granted.exceptionOrNull()?.let { Log.w(TAG, "folder grant refused: ${it.javaClass.simpleName}") }
                load()
            }
            show(loaded)
        }
    }

    /** One job at a time: two encodes at once would only halve the speed of each and double the memory. */
    fun start(session: SessionRecord, action: StudioAction) {
        if (running?.isActive == true) return
        val key = session.startWallMs
        fun progress(percent: Int?) = state.update { it.copy(job = StudioJob.Running(key, action, percent)) }
        running = viewModelScope.launch {
            progress(null)
            val outcome = runCatching { withContext(Dispatchers.Default) { perform(session, action, ::progress) } }
            val error = outcome.exceptionOrNull()
            if (error is CancellationException) {
                state.update { it.copy(job = null) }
                throw error
            }
            // The class only: an export exception's message can carry the file's URI.
            if (error != null) Log.w(TAG, "$action failed: ${error.javaClass.simpleName}")
            val job = outcome.getOrNull()?.let { (uri, skipped) ->
                val name = withContext(Dispatchers.IO) { OutputWriter.displayName(getApplication(), uri) }
                StudioJob.Done(key, action, uri, skipped, name)
            } ?: StudioJob.Failed(key, action)
            state.update { it.copy(job = job) }
        }
    }

    /** The output and how many inputs were left out, or null when there was nothing to build from. */
    private suspend fun perform(session: SessionRecord, action: StudioAction, progress: (Int?) -> Unit): Pair<Uri, Int>? {
        val kind = if (action == StudioAction.JOIN) MediaKind.VIDEOS else MediaKind.IMAGES
        val picked = sessionUris(session, kind)
        if (picked.isEmpty()) return null
        val name = outputName(session, action)
        // Read once at the start: changing an option during a run applies to the next one.
        val chosen = optionsState.value
        val video = TimelapseOptions(
            chosen.fps, chosen.resolution, chosen.aspect, chosen.deflicker, chosen.framing,
            chosen.zoom, chosen.cropX, chosen.cropY,
        )
        val percent = { done: Int, total: Int -> progress(if (total > 0) done * 100 / total else null) }
        return when (action) {
            StudioAction.TRAILS, StudioAction.AVERAGE -> {
                val kindOf = if (action == StudioAction.TRAILS) StackKind.LIGHTEN else StackKind.MEAN
                when (val r = stacker.run(picked, kindOf, name, percent)) {
                    is StackResult.Done -> r.uri to r.rejected
                    StackResult.NoFrames -> null
                }
            }
            StudioAction.VIDEO -> encoder.timelapse(picked, video, name) { progress(it) } to 0
            StudioAction.JOIN -> encoder.join(picked, removeAudio = chosen.joinWithoutAudio, name) { progress(it) } to 0
            StudioAction.GROWING_TRAILS -> {
                val dir = File(getApplication<Application>().cacheDir, "studio_snapshots").apply {
                    deleteRecursively()
                    mkdirs()
                }
                try {
                    // Half of the work is the stack, half the encode.
                    val snaps = stacker.growingSnapshots(
                        picked, GROWING_EVERY, chosen.resolution.longEdge, chosen.resolution.shortEdge, dir,
                    ) { done, total -> progress(done * 50 / total) } ?: return null
                    if (snaps.isEmpty()) return null
                    encoder.timelapse(
                        snaps.map(Uri::fromFile),
                        // A growing trail only ever brightens; deflicker would fight exactly that.
                        video.copy(deflicker = false),
                        name,
                    ) { progress(50 + it / 2) } to 0
                } finally {
                    dir.deleteRecursively()
                }
            }
        }
    }

    /** Leaving the screen stops the job: the plan is to process only while the user is looking. */
    fun cancel() {
        running?.cancel()
        running = null
        state.update { s -> if (s.job is StudioJob.Running) s.copy(job = null) else s }
    }

    /** Removes a session from Studio's history; photos and videos on disk are left untouched. */
    fun removeSession(startWallMs: Long) {
        if (running?.isActive == true && state.value.job?.sessionStart == startWallMs) return
        removed += startWallMs
        state.update { s ->
            s.copy(
                sessions = s.sessions.filterNot { it.record.startWallMs == startWallMs },
                job = s.job?.takeUnless { it.sessionStart == startWallMs },
            )
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { history.remove(startWallMs) }
        }
    }

    /** Renames the finished output; [typed] is cleaned and keeps the file's extension (OutputName). */
    fun rename(typed: String) {
        val done = state.value.job as? StudioJob.Done ?: return
        val current = done.name ?: return
        val wanted = OutputName.renamed(current, typed)
        if (wanted == null) {
            state.update { it.copy(job = done.copy(renameFailed = true)) }
            return
        }
        if (wanted == current) return
        viewModelScope.launch {
            val kept = withContext(Dispatchers.IO) { OutputWriter.rename(getApplication(), done.uri, wanted) }
            state.update { s ->
                val job = s.job as? StudioJob.Done
                if (job?.uri != done.uri) return@update s
                s.copy(job = job.copy(name = kept ?: job.name, renameFailed = kept == null))
            }
        }
    }

    private fun outputName(session: SessionRecord, action: StudioAction): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(session.startWallMs))
        return "CAELIS_${action.name}_$stamp"
    }

    private fun photoAccess(): Boolean = Permissions.granted(getApplication(), Permissions.photos())

    /** A session's photos or videos, from wherever [FrameOrigin.of] says to look. */
    private fun sessionUris(session: SessionRecord, kind: MediaKind): List<Uri> {
        val tree = frames.treeUri()
        return when (FrameOrigin.of(kind, photoAccess(), tree != null)) {
            FrameOrigin.MEDIA_STORE -> {
                val span = SessionFrameWindow.span(listOf(session)) ?: return emptyList()
                select(media.list(span), session, kind).map(media::uri)
            }
            FrameOrigin.FOLDER -> select(frames.list(tree!!), session, kind).map { frames.documentUri(tree, it) }
            FrameOrigin.NONE -> emptyList()
        }
    }

    private fun select(files: List<FrameFile>, r: SessionRecord, kind: MediaKind) =
        SessionFrameWindow.select(files, r.startWallMs, r.endWallMs, kind, cameraPackage = r.targetPackage)

    private fun load(): StudioUiState {
        val records = history.all()
        val photoAccess = photoAccess()
        val tree = frames.treeUri()
        val folder = tree?.let { runCatching { frames.list(it) }.getOrNull() }
        // One query for every session; a failure leaves the counts unknown rather than zero.
        val rows = if (photoAccess) {
            SessionFrameWindow.span(records)?.let { span -> runCatching { media.list(span) }.getOrNull() } ?: emptyList()
        } else {
            null
        }
        fun found(kind: MediaKind): List<FrameFile>? = when (FrameOrigin.of(kind, photoAccess, tree != null)) {
            FrameOrigin.MEDIA_STORE -> rows
            FrameOrigin.FOLDER -> folder
            FrameOrigin.NONE -> null
        }
        val images = found(MediaKind.IMAGES)
        val videos = found(MediaKind.VIDEOS)
        return StudioUiState(
            loading = false,
            photoAccess = photoAccess,
            partialPhotoAccess = !photoAccess && Permissions.partialPhotoAccess(getApplication()),
            folderName = tree?.let { frames.folderName(it) },
            folderGranted = tree != null,
            folderError = tree != null && folder == null,
            sessions = SessionPick.ordered(
                items = records.map { r ->
                    val picked = images?.let { select(it, r, MediaKind.IMAGES) }
                    // The same source the counts came from, so a preview never shows a photo a job would skip.
                    val uriOf: (FrameFile) -> Uri = when (FrameOrigin.of(MediaKind.IMAGES, photoAccess, tree != null)) {
                        FrameOrigin.FOLDER -> { file -> frames.documentUri(tree!!, file) }
                        else -> media::uri
                    }
                    StudioSession(
                        record = r,
                        photos = picked?.size,
                        videos = videos?.let { select(it, r, MediaKind.VIDEOS).size },
                        photoUris = picked?.map(uriOf).orEmpty(),
                    )
                },
                startWallMs = { it.record.startWallMs },
                photos = { it.photos },
                videos = { it.videos },
            ),
        )
    }

    private companion object {
        const val TAG = "CaelisStudio"

        /** A growing star trail adds one video frame per this many photos. */
        const val GROWING_EVERY = 1
    }
}
