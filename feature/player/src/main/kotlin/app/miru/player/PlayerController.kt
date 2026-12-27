// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.miru.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.Surface
import android.view.SurfaceView
import java.lang.ref.WeakReference
import app.miru.offline.OfflineCoordinator
import androidx.media3.common.*
import androidx.media3.datasource.*
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.Locale
import java.io.ByteArrayOutputStream
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf

data class PlayerSnapshot(
    val ready: Boolean = false, val playing: Boolean = false, val buffering: Boolean = true,
    val position: Long = 0, val duration: Long = 0, val buffered: Long = 0,
    val speed: Float = 1f, val width: Int = 0, val height: Int = 0, val live: Boolean = false,
    val error: Boolean = false, val timedOut: Boolean = false, val resumed: Boolean = false,
    val resumedFromMs: Long = 0L,
    val decoder: String = "auto",
    val format: PlayerVideoInfo = PlayerVideoInfo(),
    val sourceRevision: Long = 0,
    val seekableVod: Boolean = false,
)

data class PlayerVideoInfo(val codec: String = "", val bitrate: Int = 0, val frameRate: Float = 0f,
    val pixelWidthHeightRatio: Float = 1f, val hdr: Boolean = false, val protectedContent: Boolean = false)

class PlayerController(
    private val context: Context,
    val request: PlaybackRequest,
    private val scope: CoroutineScope,
    private val returnToWeb: () -> Unit,
) {
    private val mutable = MutableStateFlow(PlayerSnapshot())
    val state = mutable.asStateFlow()
    private val mutableDiskRanges = MutableStateFlow<List<CachedTimeRange>>(emptyList())
    val diskRanges = mutableDiskRanges.asStateFlow()
    private var cachedTimeline: PlayerCachedTimeline? = null
    var player: ExoPlayer? by mutableStateOf(null); private set
    private var videoSurface: Surface? = null
    private var audioOnly = false
    private var pausedForStop = false

    internal fun setVideoSurface(surface: Surface?) {
        videoSurface = surface?.takeIf { it.isValid && !released }
        if (!released && !audioOnly) player?.setVideoSurface(videoSurface)
    }

    internal fun setAudioOnly(enabled: Boolean) {
        if (audioOnly == enabled) return
        audioOnly = enabled
        player?.let { target ->
            target.setVideoSurface(videoSurface?.takeIf { !enabled && it.isValid })
            applyTrackPreferences(target)
        }
    }

    internal fun setPausedForStop(paused: Boolean) {
        pausedForStop = paused
        if (paused) pause()
    }

    private var mediaSession: MediaSession? = null
    private var sessionService: PlayerService? = null

    internal fun setSessionService(service: PlayerService?) {
        if (sessionService === service) return
        mediaSession?.let { sessionService?.removePlaybackSession(it) }
        sessionService = service
        mediaSession?.let { service?.addSession(it) }
    }

    private fun releaseSession() {
        mediaSession?.let {
            sessionService?.removePlaybackSession(it)
            it.release()
        }
        mediaSession = null
    }
    private var ticker: Job? = null
    private var startup: Job? = null
    private var initialization: Job? = null
    private var authentication: Job? = null
    @Volatile private var sourceRevision = 0L
    private var mainSourceSession: PlaybackSourceSession? = null
    private var returnedToWeb = false
    @Volatile private var released = false
    private var authenticationRetried = false
    private var softwareRetried = false
    private var forceProgressive = false
    private var waitingForNetwork = false
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { scope.launch {
            if(waitingForNetwork && !released) { waitingForNetwork = false; open(player?.currentPosition ?: state.value.position, state.value.decoder) }
        } }
    }
    private var headers = request.headers
    private var previewRevision = 0L
    private var previewSource: PreviewSource? = null
    private var previewAuthentication: Job? = null
    private var previewAuthenticationRetried = false
    val seekPreview = SeekPreviewController<android.graphics.Bitmap>(scope, ::onPreviewFailure)
    private var speedRevision = 0
    private var previewCaptureView: WeakReference<SurfaceView>? = null
    private var lastThumbnailCaptureMs = -15_000L
    private var lastThumbnailPosition = -1L

    internal fun setPreviewCaptureView(view: SurfaceView?) {
        previewCaptureView = view?.let(::WeakReference)
    }
    private var currentSpeed = 1f
    private var speedOverridden = false
    private val mutableTracks = MutableStateFlow(PlayerTrackOptions())
    val trackOptions = mutableTracks.asStateFlow()
    private val mutableSubtitleText = MutableStateFlow("")
    val subtitleText = mutableSubtitleText.asStateFlow()
    private val mutableCues = MutableStateFlow<List<androidx.media3.common.text.Cue>>(emptyList())
    val subtitleCues = mutableCues.asStateFlow()
    private var embeddedCues: List<androidx.media3.common.text.Cue> = emptyList()
    private var localSubtitle: LocalSubtitleDocument? = null
    private var subtitleMode = "auto"
    private var renderedLocalText: String? = null
    private var selectedAudioId: String? = null
    private var selectedSubtitleId: String? = null
    private var embeddedSubtitleText = ""
    private var subtitleImport: Job? = null
    private var subtitleImportRevision = 0L
    private var lastVideoSize = VideoSize.UNKNOWN
    // Layout remains known for this request while a replacement decoder is still
    // reporting UNKNOWN. Current decoder metadata in PlayerSnapshot stays separate.
    internal val videoLayoutSize: VideoSize get() = lastVideoSize
    private var lastSave = -10_000L
    private var savedPosition = -1L
    private var savedDuration = -1L
    private val progressKey = PlaybackPolicy.progressKey(request.pageUrl, request.url)
    private val settingsRepository = PlayerPreferencesRepository(context)
    val preferences = settingsRepository.settings.stateIn(scope, SharingStarted.Eagerly, PlayerPreferences())
    internal val skipScopes = if (request.isPrivate) emptyList() else PlaybackSkipScope.forPage(request.pageUrl)
    internal val skipRules = settingsRepository.skipRules(skipScopes).stateIn(
        scope, SharingStarted.Eagerly, if (skipScopes.isEmpty()) emptyMap() else null,
    )
    private val skipTracker = PlaybackSkipTracker()
    private val noticeChannel = Channel<PlayerNotice>(Channel.BUFFERED)
    internal val notices = noticeChannel.receiveAsFlow()

    internal suspend fun saveSkipRule(scope: PlaybackSkipScope, rule: PlaybackSkipRule) {
        require(scope in skipScopes && state.value.seekableVod && rule.fits(state.value.duration))
        skipTracker.positionDiscontinuity(userSeek = false)
        settingsRepository.saveSkipRule(scope, rule)
    }

    init { connectivity.registerDefaultNetworkCallback(networkCallback); open(request.positionMs, "auto", restore = !request.fromWeb, useDefaults = true) }

    private fun open(position: Long, decoder: String, restore: Boolean = false, useDefaults: Boolean = false) {
        if(released) return
        val revision = ++sourceRevision
        skipTracker.positionDiscontinuity(userSeek = false)
        cachedTimeline?.close(); cachedTimeline = null; mutableDiskRanges.value = emptyList()
        mainSourceSession?.close(); mainSourceSession = null
        resetPreviewSource()
        authentication?.cancel(); authentication = null
        initialization?.cancel()
        startup?.cancel(); ticker?.cancel()
        releaseSession()
        player?.release(); player = null
        embeddedSubtitleText = ""
        embeddedCues = emptyList(); mutableCues.value = emptyList()
        renderedLocalText = null
        mutableSubtitleText.value = ""
        mutableTracks.value = mutableTracks.value.copy(audio = emptyList(), subtitles = emptyList())
        mutable.value = mutable.value.copy(ready = false, buffering = true, error = false, timedOut = false, seekableVod = false,
            decoder = decoder, sourceRevision = revision)
        initialization = scope.launch {
            try {
            val options = settingsRepository.settings.first()
            val effectiveDecoder = if (useDefaults && decoder == "auto") options.defaultDecoder else decoder
            if (effectiveDecoder != decoder) {
                mutable.value = mutable.value.copy(decoder = effectiveDecoder)
            }
            if (useDefaults && !speedOverridden) {
                currentSpeed = options.defaultSpeed
            }
            if (skipScopes.isNotEmpty()) skipRules.first { it != null }
            val offline = request.offlineId?.let { id -> OfflineCoordinator.get(context).playback(id)
                ?: throw java.io.IOException("Offline media is unavailable") }
            val disk = withContext(Dispatchers.IO) { if(request.isPrivate || offline != null) null else runCatching { PlaybackCache.get(context) }.getOrNull() }
            val saved = if(restore && options.rememberProgress && !request.isPrivate) withContext(Dispatchers.IO) {
                runCatching { PlaybackHistory.get(context).progress().get(progressKey)?.let { PlaybackPolicy.resume(it.position, it.duration) } ?: 0L }.getOrDefault(0L)
            } else 0L
            ensureActive()
            val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true).setMediaCodecSelector { mime, secure, tunneling ->
                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).filter { when(effectiveDecoder) { "software" -> it.softwareOnly; "hardware" -> it.hardwareAccelerated; else -> true } }
            }
            val dataSaver = PlayerPreferences.dataSaverActive(connectivity.isActiveNetworkMetered, connectivity.restrictBackgroundStatus)
            val (minimum, maximum) = options.bufferMillis(dataSaver)
            val load = DefaultLoadControl.Builder().setBufferDurationsMs(minimum, maximum, 1_000, 2_500).setBackBuffer(30_000, true).build()
            val created = ExoPlayer.Builder(context, renderers).setLoadControl(load).build()
            // Surface creation can precede the asynchronous preferences/cache reads.
            // Bind the current route before prepare, including after decoder replacement.
            videoSurface?.takeIf { !audioOnly && it.isValid }?.let(created::setVideoSurface)
            player = created
            created.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            created.setHandleAudioBecomingNoisy(true)
            val sessionBuilder = MediaSession.Builder(context, created).setId(java.util.UUID.randomUUID().toString())
            if (context is PlayerActivity && !request.isPrivate) {
                val showPlayer = Intent(context, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                sessionBuilder.setSessionActivity(PendingIntent.getActivity(
                    context, System.identityHashCode(context), showPlayer, PendingIntent.FLAG_IMMUTABLE,
                ))
            }
            mediaSession = sessionBuilder.build().also {
                sessionService?.addSession(it)
            }
            // A completed offline item has an upstream-free factory for both manifests and
            // segments. Missing cache bytes fail locally instead of silently using mobile data.
            val item = (offline?.mediaItem?.buildUpon() ?: MediaItem.Builder().setUri(request.url))
                .setMediaMetadata(MediaMetadata.Builder().setTitle(if(request.isPrivate) context.getString(R.string.player_title) else request.title).build())
                .apply { request.mimeType?.let(::setMimeType) }.build()
            val sourceSession = PlaybackSourceSession(context, revision, item, headers, disk,
                offline?.dataSourceFactory, forceProgressive)
            mainSourceSession = sourceSession
            val source = sourceSession.createMediaSource()
            val cachedKind = when(source) { is HlsMediaSource -> CachedSourceKind.HLS; is DashMediaSource -> CachedSourceKind.DASH; is ProgressiveMediaSource -> CachedSourceKind.MP4; else -> null }
            if(disk != null && cachedKind != null) {
                cachedTimeline = PlayerCachedTimeline(created, sourceSession, disk, scope, cachedKind) { ranges ->
                    if(!released && revision == sourceRevision) mutableDiskRanges.value = ranges
                }
            }
            val preview = PreviewSource(revision, item, disk, offline?.dataSourceFactory, forceProgressive)
            previewSource = preview
            bindPreview(preview)
            created.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) { update() }
                override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                    if (!released && player === created && skipScopes.isNotEmpty()) {
                        skipTracker.positionDiscontinuity(userSeek = reason == Player.DISCONTINUITY_REASON_SEEK)
                    }
                }
                override fun onTracksChanged(tracks: Tracks) {
                    if(released || revision != sourceRevision || player !== created) return
                    applyTrackPreferences(created, tracks)
                    updateTracks(created)
                }
                override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                    if(released || revision != sourceRevision || player !== created) return
                    embeddedSubtitleText = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n").take(8_192)
                    embeddedCues = cueGroup.cues.toList()
                    updateSubtitleText()
                }
                override fun onPlayerError(error: PlaybackException) {
                    if(released || returnedToWeb || revision != sourceRevision || player !== created) return
                    val status = httpResponseStatus(error)
                    if(error.errorCode in setOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) && connectivity.activeNetwork == null) {
                        waitingForNetwork = true
                        mutable.value = mutable.value.copy(error = false, buffering = true)
                    } else if(status in setOf(401, 403) && request.fromWeb) {
                        if(!authenticationRetried) {
                            authenticationRetried = true
                            val resumeAt = created.currentPosition
                            authentication = scope.launch {
                                val refreshed = try { withTimeoutOrNull(10_000) { request.refreshHeaders?.invoke() } }
                                    catch(cancelled: CancellationException) { throw cancelled }
                                    catch(_: Exception) { null }
                                if(released || revision != sourceRevision || player !== created) return@launch
                                if(refreshed == null) failBackToWeb() else { authentication = null; headers = refreshed; open(resumeAt, effectiveDecoder) }
                            }
                        } else failBackToWeb()
                    } else if(error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED && !softwareRetried && effectiveDecoder != "software") {
                        softwareRetried = true
                        noticeChannel.trySend(PlayerNotice.DECODER_FALLBACK_SOFTWARE)
                        open(created.currentPosition, "software")
                    } else if(error.errorCode in setOf(PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED, PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED)) {
                        if(!forceProgressive) { forceProgressive = true; open(created.currentPosition, effectiveDecoder) }
                        else if(request.fromWeb) failBackToWeb() else mutable.value = mutable.value.copy(error = true, buffering = false)
                    } else mutable.value = mutable.value.copy(error = true, buffering = false)
                }
            })
            applyTrackPreferences(created, Tracks.EMPTY)
            created.setMediaSource(source, maxOf(position, saved))
            if(saved > 0) mutable.value = mutable.value.copy(resumed = true, resumedFromMs = saved)
            created.prepare(); created.playWhenReady = !pausedForStop
            applySpeed(currentSpeed)
            watchStartup(created)
            ticker = scope.launch {
                while (isActive) {
                    update()
                    if (SystemClock.elapsedRealtime() - lastSave >= 10_000) save()
                    delay(250)
                }
            }
            } catch(cancelled: CancellationException) { throw cancelled }
            catch(_: Exception) { mutable.value = mutable.value.copy(error = true, buffering = false) }
        }
    }

    private fun resetPreviewSource() {
        previewAuthentication?.cancel(); previewAuthentication = null
        previewAuthenticationRetried = false
        previewSource = null
        seekPreview.bind(++previewRevision) { throw CancellationException("Preview source is not ready") }
    }

    private fun bindPreview(source: PreviewSource) {
        val binding = ++previewRevision
        val currentHeaders = headers.toMap()
        seekPreview.bind(binding) {
            if(released || returnedToWeb || previewSource !== source || sourceRevision != source.playerRevision ||
                previewRevision != binding) throw CancellationException("Preview source retired")
            SeekPreviewExtractor(context, PlaybackSourceSession(context, binding, source.item,
                currentHeaders, source.cache, source.offline, source.progressive))
        }
    }

    private fun onPreviewFailure(failure: Throwable) {
        val source = previewSource ?: return
        if(released || returnedToWeb || !request.fromWeb || previewAuthenticationRetried ||
            previewAuthentication?.isActive == true || source.playerRevision != sourceRevision) return
        var cause: Throwable? = failure
        var status = 0
        repeat(8) {
            if(cause is HttpDataSource.InvalidResponseCodeException)
                status = cause.responseCode
            cause = cause?.cause
        }
        if(status !in setOf(401, 403)) return
        previewAuthenticationRetried = true
        val binding = previewRevision
        val refresh = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val updated = try { withTimeoutOrNull(10_000) { request.refreshHeaders?.invoke() } }
                    catch(cancelled: CancellationException) { throw cancelled }
                    catch(_: Exception) { null }
                if(updated == null || released || returnedToWeb || previewSource !== source ||
                    sourceRevision != source.playerRevision || previewRevision != binding) return@launch
                val target = seekPreview.state.value.targetMs
                headers = updated.toMap()
                // Preview authentication changes its own generation and cache only. The
                // main player's position, tracks, output and source revision stay intact.
                bindPreview(source)
                target?.let(seekPreview::request)
            } finally {
                if(previewAuthentication === currentCoroutineContext()[Job]) previewAuthentication = null
            }
        }
        previewAuthentication = refresh
        refresh.start()
    }

    private data class PreviewSource(val playerRevision: Long, val item: MediaItem,
        val cache: androidx.media3.datasource.cache.Cache?, val offline: DataSource.Factory?,
        val progressive: Boolean)
    private fun failBackToWeb() {
        if(released || returnedToWeb) return
        returnedToWeb = true
        cachedTimeline?.close(); cachedTimeline = null; mutableDiskRanges.value = emptyList()
        mainSourceSession?.close(); mainSourceSession = null
        previewAuthentication?.cancel(); previewAuthentication = null
        seekPreview.hide()
        player?.pause()
        mutable.value = mutable.value.copy(error = true, buffering = false)
        returnToWeb()
    }

    private fun httpResponseStatus(error: Throwable): Int {
        var cause: Throwable? = error
        var status = 0
        repeat(8) {
            if(cause is HttpDataSource.InvalidResponseCodeException) status = cause.responseCode
            cause = cause?.cause
        }
        return status
    }

    private fun watchStartup(target: ExoPlayer) {
        startup?.cancel()
        val revision = sourceRevision
        startup = scope.launch {
            delay(20_000)
            if(!released && player === target && revision == sourceRevision && !mutable.value.ready && !mutable.value.error) {
                target.pause()
                mutable.value = mutable.value.copy(timedOut = true, buffering = false)
            }
        }
    }

    private fun update() {
        val target = player ?: return
        if(released) return
        cachedTimeline?.refresh()
        val size = target.videoSize
        val format = target.videoFormat
        val seekableVod = target.isCurrentMediaItemSeekable && !target.isCurrentMediaItemLive &&
            !target.isCurrentMediaItemDynamic && !target.isPlayingAd && target.duration > 0
        val transfer = format?.colorInfo?.colorTransfer
        val videoInfo = PlayerVideoInfo(format?.codecs ?: format?.sampleMimeType.orEmpty(),
            (format?.bitrate ?: 0).coerceAtLeast(0), (format?.frameRate ?: 0f).coerceAtLeast(0f),
            size.pixelWidthHeightRatio,
            transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG, format?.drmInitData != null)
        if(size.width > 0 && size.height > 0) {
            val changed = lastVideoSize.width != size.width || lastVideoSize.height != size.height
            lastVideoSize = size
            if(changed) runCatching { request.onVideoSize?.invoke(size.width, size.height) }
        }
        mutable.value = mutable.value.copy(ready = mutable.value.ready || target.playbackState == Player.STATE_READY || target.playbackState == Player.STATE_ENDED,
            playing = target.isPlaying, buffering = waitingForNetwork || target.playbackState == Player.STATE_BUFFERING,
            position = target.currentPosition.coerceAtLeast(0), duration = target.duration.coerceAtLeast(0), buffered = target.bufferedPosition.coerceAtLeast(0),
            speed = target.playbackParameters.speed, width = size.width, height = size.height, live = target.isCurrentMediaItemLive,
            format = videoInfo, seekableVod = seekableVod)
        // Media3 reports track changes and embedded cues to the listener. Only
        // side-loaded subtitles need position-based polling.
        if (subtitleMode == "local") updateSubtitleText()

        if (seekableVod && target.isPlaying && skipScopes.isNotEmpty()) {
            val rules = skipRules.value ?: return
            val rule = skipScopes.firstNotNullOfOrNull(rules::get) ?: PlaybackSkipRule()
            skipTracker.next(rule, target.currentPosition, target.duration)?.let { section ->
                target.seekTo(if (section == PlaybackSkipSection.INTRO) rule.introMs else target.duration)
                noticeChannel.trySend(
                    if (section == PlaybackSkipSection.INTRO) PlayerNotice.SKIPPED_INTRO else PlayerNotice.SKIPPED_OUTRO,
                )
            }
        }
    }

    // Format identity survives manifest group reordering when rebuilding for auth or decoder changes.
    private fun trackId(format: Format) = listOf(format.id.orEmpty(), format.language.orEmpty(), format.label.orEmpty(), format.sampleMimeType.orEmpty(), format.codecs.orEmpty(), format.channelCount, format.roleFlags).joinToString("|")

    private fun trackLabel(format: Format, index: Int): String {
        val language = format.language?.takeIf { it.isNotBlank() && it != "und" }?.let {
            Locale.forLanguageTag(it).getDisplayName(context.resources.configuration.locales[0])
        }
        return listOfNotNull(format.label?.takeIf { it.isNotBlank() }, language?.takeIf { it.isNotBlank() })
            .distinct().joinToString(" · ").ifBlank { context.getString(R.string.player_track_number, index + 1) }
    }

    private fun updateTracks(target: Player) {
        val audio = ArrayList<PlayerTrackOption>()
        val text = ArrayList<PlayerTrackOption>()
        target.currentTracks.groups.forEach { group ->
            if (group.type != C.TRACK_TYPE_AUDIO && group.type != C.TRACK_TYPE_TEXT) return@forEach
            for(index in 0 until group.length) {
                if(!group.isTrackSupported(index)) continue
                val format = group.getTrackFormat(index)
                val selected = group.isTrackSelected(index) && (group.type != C.TRACK_TYPE_TEXT || (subtitleMode != "off" && subtitleMode != "local"))
                val option = PlayerTrackOption(trackId(format), trackLabel(format, if(group.type == C.TRACK_TYPE_AUDIO) audio.size else text.size), format.language, selected)
                if(group.type == C.TRACK_TYPE_AUDIO) audio.add(option) else text.add(option)
            }
        }
        mutableTracks.value = mutableTracks.value.copy(audio = audio, subtitles = text,
            subtitlesOff = subtitleMode == "off" || (subtitleMode != "local" && text.none { it.selected }), localSubtitleName = localSubtitle?.name, localSubtitleSelected = subtitleMode == "local")
    }

    private fun applyTrackPreferences(target: Player, tracks: Tracks = target.currentTracks) {
        val builder = target.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subtitleMode == "off" || subtitleMode == "local")
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
        fun apply(type: Int, id: String?) {
            if(id == null) return
            tracks.groups.forEach { group ->
                if(group.type == type) for(index in 0 until group.length) if(trackId(group.getTrackFormat(index)) == id && group.isTrackSupported(index)) {
                    builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                }
            }
        }
        apply(C.TRACK_TYPE_AUDIO, selectedAudioId)
        if(subtitleMode == "embedded") apply(C.TRACK_TYPE_TEXT, selectedSubtitleId)
        val parameters = builder.build()
        if(parameters != target.trackSelectionParameters) target.trackSelectionParameters = parameters
    }

    fun selectAudio(id: String?) {
        if(released || (id != null && trackOptions.value.audio.none { it.id == id })) return
        selectedAudioId = id
        player?.let { target ->
            target.trackSelectionParameters = target.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO).build()
            applyTrackPreferences(target)
            updateTracks(target)
        }
    }

    /** null explicitly disables both embedded and local subtitles. */
    fun selectSubtitle(id: String?) {
        if(released || (id != null && trackOptions.value.subtitles.none { it.id == id })) return
        cancelSubtitleImport()
        selectedSubtitleId = id
        subtitleMode = if(id == null) "off" else "embedded"
        embeddedSubtitleText = ""
        embeddedCues = emptyList()
        player?.let { target ->
            target.trackSelectionParameters = target.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).build()
            applyTrackPreferences(target)
            updateTracks(target)
        }
        updateSubtitleText()
    }

    suspend fun loadSubtitle(bytes: ByteArray, name: String) {
        val document = withContext(Dispatchers.Default) { LocalSubtitles.parse(name, bytes) }
        withContext(Dispatchers.Main.immediate) {
            if(released) return@withContext
            localSubtitle = document
            subtitleMode = "local"
            selectedSubtitleId = null
            embeddedSubtitleText = ""
            embeddedCues = emptyList()
            player?.let { applyTrackPreferences(it); updateTracks(it) }
            mutableTracks.value = mutableTracks.value.copy(importError = false)
            updateSubtitleText()
        }
    }

    fun selectLocalSubtitle() {
        if(released || localSubtitle == null) return
        cancelSubtitleImport()
        subtitleMode = "local"
        embeddedSubtitleText = ""
        embeddedCues = emptyList()
        player?.let { applyTrackPreferences(it); updateTracks(it) }
        updateSubtitleText()
    }

    private fun cancelSubtitleImport() {
        subtitleImportRevision++
        subtitleImport?.cancel(); subtitleImport = null
        mutableTracks.value = mutableTracks.value.copy(importing = false, importError = false)
    }

    fun loadLocalSubtitle(uri: Uri) {
        if(released) return
        val revision = ++subtitleImportRevision
        subtitleImport?.cancel()
        mutableTracks.value = mutableTracks.value.copy(importing = true, importError = false)
        subtitleImport = scope.launch {
            try {
                val (name, bytes) = withContext(Dispatchers.IO) {
                    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if(cursor.moveToFirst()) cursor.getString(0) else null
                    }.orEmpty().ifBlank { context.getString(R.string.player_local_subtitle) }
                    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while(true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if(count < 0) break
                            require(output.size() + count <= LocalSubtitles.MAX_BYTES) { "Subtitle size is unsupported" }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    } ?: throw IllegalArgumentException("Subtitle is unavailable")
                    name to bytes
                }
                if(revision == subtitleImportRevision) loadSubtitle(bytes, name)
            } catch(cancelled: CancellationException) { throw cancelled }
            catch(_: Exception) { if(!released && revision == subtitleImportRevision) mutableTracks.value = mutableTracks.value.copy(importError = true) }
            finally { if(!released && revision == subtitleImportRevision) mutableTracks.value = mutableTracks.value.copy(importing = false) }
        }
    }

    private fun updateSubtitleText() {
        if (subtitleMode == "local") {
            val text = localSubtitle?.textAt(player?.currentPosition ?: state.value.position).orEmpty()
            if (renderedLocalText == text) return
            renderedLocalText = text
            mutableSubtitleText.value = text
            mutableCues.value = text.takeIf { it.isNotBlank() }?.let {
                listOf(androidx.media3.common.text.Cue.Builder().setText(it).build())
            } ?: emptyList()
        } else {
            renderedLocalText = null
            mutableSubtitleText.value = if (subtitleMode == "off") "" else embeddedSubtitleText
            mutableCues.value = if (subtitleMode == "off") emptyList() else embeddedCues
        }
    }

    fun subtitleStyle(sizeSp: Float? = null, bottomMargin: Float? = null, backgroundOpacity: Float? = null) {
        scope.launch { settingsRepository.update { it.copy(subtitleSizeSp = sizeSp ?: it.subtitleSizeSp,
            subtitleBottomMargin = bottomMargin ?: it.subtitleBottomMargin, subtitleBackgroundOpacity = backgroundOpacity ?: it.subtitleBackgroundOpacity) } }
    }

    fun superResMode(value: app.miru.superres.SuperResMode) { scope.launch { settingsRepository.update { it.copy(superResMode = value) } } }
    fun superResTier(value: app.miru.superres.SuperResTier) { scope.launch { settingsRepository.update { it.copy(superResTier = value) } } }
    fun recordSuperResCeiling(value: app.miru.superres.SuperResTier) { scope.launch { settingsRepository.update {
        it.copy(superResDeviceCeiling = value.limitedBy(it.superResDeviceCeiling))
    } } }

    fun toggle() { player?.let { if(it.isPlaying) it.pause() else { if(it.playbackState == Player.STATE_ENDED) it.seekTo(0); it.play() } } }
    fun resume() { if(!released) player?.play() }
    fun seek(position: Long) {
        if(released || returnedToWeb) return
        player?.let { target ->
            val failure = target.playerError
            val retrySource = failure?.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && httpResponseStatus(failure) in 500..599
            target.seekTo(if(target.duration > 0) position.coerceIn(0, target.duration) else position.coerceAtLeast(0))
            if(retrySource) {
                // seekTo changes an errored player's position but does not restart its
                // source. Keep this player/session and its paused/playing intention.
                // Authentication and decoder failures retain their dedicated paths.
                mutable.value = mutable.value.copy(ready = false, error = false, timedOut = false, buffering = true)
                target.prepare()
                watchStartup(target)
            }
        }
        update()
    }
    fun seekBy(delta: Long) { player?.let { seek(it.currentPosition + delta) } }
    fun live() { player?.seekToDefaultPosition() }
    fun restart() { seek(0); mutable.value = mutable.value.copy(resumed = false, resumedFromMs = 0L) }
    fun speed(requested: Float) {
        speedOverridden = true
        applySpeed(requested)
    }

    private fun applySpeed(requested: Float) {
        val revision = ++speedRevision
        scope.launch {
            if(revision != speedRevision || released) return@launch
            val target = player ?: return@launch
            val previous = target.playbackParameters.speed
            runCatching { target.playbackParameters = PlaybackParameters(requested.coerceIn(0.5f, 3f), 1f); currentSpeed = requested }
                .onFailure {
                    runCatching { target.playbackParameters = PlaybackParameters(previous, 1f) }
                    noticeChannel.trySend(PlayerNotice.SPEED_UNSUPPORTED)
                }
            update()
        }
    }
    fun decoder(value: String) {
        val position = player?.currentPosition ?: state.value.position
        save()
        noticeChannel.trySend(
            when (value) {
                "hardware" -> PlayerNotice.DECODER_SWITCHED_HARDWARE
                "software" -> PlayerNotice.DECODER_SWITCHED_SOFTWARE
                else -> PlayerNotice.DECODER_SWITCHED_AUTO
            },
        )
        open(position, value)
    }
    fun retry() { returnedToWeb = false; authenticationRetried = false; open(player?.currentPosition ?: 0, state.value.decoder) }
    fun pause() { player?.pause(); save(captureThumbnail = true) }
    fun save(captureThumbnail: Boolean = false) {
        if(request.isPrivate || !preferences.value.rememberProgress) return
        val snapshot = state.value
        if(snapshot.duration <= 0 || !snapshot.ready) return
        val elapsed = SystemClock.elapsedRealtime()
        lastSave = elapsed
        val changed = savedPosition != snapshot.position || savedDuration != snapshot.duration
        val wantFrame = !snapshot.format.protectedContent && lastThumbnailPosition != snapshot.position &&
            (captureThumbnail || elapsed - lastThumbnailCaptureMs >= 15_000L)
        if (!changed && !wantFrame) return
        val safePageUrl = PlaybackPolicy.sanitizedContinuePageUrl(request.pageUrl)
        val safeTitle = PlaybackPolicy.sanitizedContinueTitle(request.title)
        val safeOfflineId = request.offlineId.orEmpty().trim()
        val eligible = PlaybackPolicy.isContinueWatchingEligible(snapshot.position, snapshot.duration, safePageUrl, safeOfflineId)
        if (eligible && wantFrame && ContinueWatchingThumbnails.capture(context, progressKey, previewCaptureView?.get())) {
            lastThumbnailCaptureMs = elapsed
            lastThumbnailPosition = snapshot.position
        }
        if (!changed) return
        savedPosition = snapshot.position
        savedDuration = snapshot.duration
        PlaybackData.saveProgress(
            context,
            PlaybackProgress(progressKey, savedPosition, savedDuration, System.currentTimeMillis(), safeTitle, safePageUrl, safeOfflineId),
            eligible,
        )
    }
    fun release() {
        if(released) return
        save(captureThumbnail = true)
        released = true; sourceRevision++; previewRevision++; speedRevision++; subtitleImportRevision++
        videoSurface = null
        previewCaptureView = null
        cachedTimeline?.close(); cachedTimeline = null; mutableDiskRanges.value = emptyList()
        mainSourceSession?.close(); mainSourceSession = null
        previewSource = null
        previewAuthentication?.cancel(); previewAuthentication = null
        seekPreview.close()
        subtitleImport?.cancel(); localSubtitle = null; embeddedSubtitleText = ""; embeddedCues = emptyList()
        mutableCues.value = emptyList(); mutableSubtitleText.value = ""
        authentication?.cancel(); authentication = null
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        initialization?.cancel(); startup?.cancel(); ticker?.cancel()
        releaseSession(); sessionService = null; player?.release(); player = null
    }
}
