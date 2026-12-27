// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.miru.player

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Rect
import android.media.AudioManager
import android.provider.Settings
import android.util.TypedValue
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import app.miru.design.MiruValueSlider
import app.miru.design.MiruMotion
import app.miru.design.animationsReduced
import app.miru.superres.SuperResFit
import app.miru.superres.SuperResPolicy
import app.miru.superres.SuperResViewState
import app.miru.superres.VideoZoom
import kotlinx.coroutines.delay

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PlayerScreen(
    controller: PlayerController,
    pip: Boolean,
    onBack: () -> Unit,
    onReturnToWeb: () -> Unit,
    onPip: () -> Unit,
    onOrientation: () -> Unit,
    onImportSubtitle: () -> Unit = {},
    onVideoBounds: (Rect) -> Unit = {},
    onEmbeddedModeChanged: (Boolean) -> Unit = {},
    onLockChanged: (Boolean) -> Unit = {},
    switchingVideo: Boolean = false,
    onSelectPageVideo: (String) -> Unit = {},
) {
    val state by controller.state.collectAsState()
    val diskRanges by controller.diskRanges.collectAsState()
    val seekPreview by controller.seekPreview.state.collectAsState()
    val cues by controller.subtitleCues.collectAsState()
    val preferences by controller.preferences.collectAsState()
    val activity = checkNotNull(LocalActivity.current)
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reducedMotion = animationsReduced()
    val portraitVideo = state.width > 0 && state.height > state.width
    val embedded = !pip && configuration.orientation != Configuration.ORIENTATION_LANDSCAPE && !portraitVideo
    var visible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<PlayerFeedback?>(null) }
    var holdSpeed by remember { mutableStateOf<Float?>(null) }
    var toastMessage by remember { mutableStateOf<String?>(null) }
    var speedPanel by remember { mutableStateOf(false) }
    var decoderPanel by remember { mutableStateOf(false) }
    var skipPanel by remember { mutableStateOf(false) }
    var tracksPanel by remember { mutableStateOf(false) }
    var qualityPanel by remember { mutableStateOf(false) }
    var compare by remember { mutableStateOf(false) }
    var split by remember { mutableFloatStateOf(.5f) }
    var output by remember { mutableStateOf(SuperResViewState()) }
    var fit by remember(controller) { mutableStateOf(preferences.defaultVideoFit) }
    var fitOverridden by remember(controller) { mutableStateOf(false) }
    LaunchedEffect(controller, preferences.defaultVideoFit) {
        if (!fitOverridden) fit = preferences.defaultVideoFit
    }
    var zoom by remember(controller) { mutableStateOf<VideoZoom?>(null) }
    val fitLabel = when (fit) {
        SuperResFit.CONTAIN -> R.string.player_fit
        SuperResFit.COVER -> R.string.player_crop
        SuperResFit.FILL -> R.string.player_stretch
        SuperResFit.RATIO_16_9 -> R.string.player_ratio_16_9
        SuperResFit.RATIO_4_3 -> R.string.player_ratio_4_3
    }
    val cycleFit = {
        zoom = null
        fitOverridden = true
        fit = SuperResFit.entries[(fit.ordinal + 1) % SuperResFit.entries.size]
    }
    var drag by remember(controller) { mutableStateOf<Float?>(null) }
    var dragSourceRevision by remember(controller) { mutableStateOf<Long?>(null) }
    var dragOwner by remember(controller) { mutableStateOf<Any?>(null) }
    var lifecycleActive by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val currentPip by rememberUpdatedState(pip)
    val cancelSeek = {
        drag = null
        dragSourceRevision = null
        dragOwner = null
        controller.seekPreview.hide()
    }
    val canSeekNow = {
        val current = controller.state.value
        visible && !locked && !currentPip && lifecycleActive && !current.live &&
            !current.error && !current.timedOut && current.duration > 0
    }
    val seekEnabled = canSeekNow()
    val seekOwner = remember(controller, state.sourceRevision, embedded, configuration.orientation) { Any() }
    val seekInteractions = remember(seekOwner) {
        SeekSliderInteractionSource(onCancel = { if (dragOwner === seekOwner) cancelSeek() })
    }
    var buffering by remember { mutableStateOf(false) }
    val touch = remember(controller) {
        fun zoomFor(width: Int, height: Int): PlayerZoom? {
            val size = controller.videoLayoutSize
            if (size.width <= 0 || size.height <= 0) return null
            val baseFit = if (fit == SuperResFit.COVER) SuperResFit.CONTAIN else fit
            return PlayerZoom(
                SuperResPolicy.imageRect(size.width, size.height, width, height, baseFit, size.pixelWidthHeightRatio),
                width,
                height,
            )
        }
        PlayerTouch(
            activity,
            controller,
            controls = { visible = !visible },
            feedback = { feedback = it },
            holdFeedback = { holdSpeed = it },
            transform = { previous, next, width, height ->
                zoomFor(width, height)?.let { geometry ->
                    val initialScale = if (fit == SuperResFit.COVER) geometry.coverScale.coerceIn(1f, 3f) else 1f
                    zoom = geometry.next(
                        zoom ?: VideoZoom(initialScale),
                        next.distance / previous.distance,
                        previous.x,
                        previous.y,
                        next.x,
                        next.y,
                    )
                }
            },
            finishZoom = { width, height ->
                zoom?.let { current ->
                    zoomFor(width, height)?.snap(current.scale)?.let { snapped ->
                        if (fit == SuperResFit.CONTAIN || fit == SuperResFit.COVER) fit = snapped
                        zoom = null
                        view.performConfirmHaptic(controller.preferences.value.haptics)
                    }
                }
            },
        )
    }
    SideEffect { touch.locked = locked }
    SideEffect {
        if ((!seekEnabled || dragSourceRevision?.let { it != state.sourceRevision } == true) &&
            (drag != null || controller.seekPreview.state.value.targetMs != null)
        ) {
            cancelSeek()
        }
    }
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> lifecycleActive = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> {
                    lifecycleActive = false
                    cancelSeek()
                    touch.cancel()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); cancelSeek() }
    }
    DisposableEffect(controller, state.sourceRevision, embedded, configuration.orientation) {
        onDispose { cancelSeek() }
    }
    LaunchedEffect(embedded) { onEmbeddedModeChanged(embedded) }
    LaunchedEffect(locked) { onLockChanged(locked) }
    DisposableEffect(touch) { onDispose { touch.cancel() } }
    LaunchedEffect(controller) {
        controller.notices.collect { notice ->
            toastMessage = activity.getString(notice.messageRes)
        }
    }
    LaunchedEffect(toastMessage) {
        if (toastMessage != null) {
            delay(2_200)
            toastMessage = null
        }
    }
    LaunchedEffect(state.buffering) { buffering = false; if (state.buffering) { delay(300); buffering = true } }
    val isNetworkStream = remember(controller.request.url, controller.request.offlineId) {
        PlayerBufferingSpeed.isNetworkPlaybackUrl(controller.request.url, controller.request.offlineId)
    }
    val bufferingVisible = buffering && !pip && !state.error && !state.timedOut
    val bufferingSpeed = rememberBufferingSpeedLabel(bufferingVisible, isNetworkStream)
    LaunchedEffect(visible, state.playing, locked, speedPanel, decoderPanel, skipPanel, tracksPanel, qualityPanel, drag != null) {
        if (visible && (state.playing || locked) && drag == null &&
            !speedPanel && !decoderPanel && !skipPanel && !tracksPanel && !qualityPanel
        ) {
            delay(if (locked) 2_000 else 4_000)
            if (drag == null) visible = false
        }
    }
    val entryProgress = remember(controller) { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(controller, reducedMotion) {
        if (reducedMotion) {
            entryProgress.snapTo(1f)
        } else if (entryProgress.value < 1f) {
            entryProgress.animateTo(1f, tween(MiruMotion.medium1, easing = MiruMotion.standardDecelerate))
        }
    }
    BackHandler { if (locked) { locked = false; visible = true } else onBack() }
    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFFFB4AB), background = Color.Black, surface = Color(0xFF1C1B1F))) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().background(Color.Black).then(if (embedded) Modifier.safeDrawingPadding() else Modifier)) {
                val videoModifier = if (embedded) Modifier.fillMaxWidth().aspectRatio(16f / 9f) else Modifier.weight(1f).fillMaxWidth()
                val entryModifier = Modifier.graphicsLayer {
                    val p = entryProgress.value
                    val s = if (p < 0.999f) 0.92f + 0.08f * p else 1f
                    scaleX = s
                    scaleY = s
                    alpha = if (p < 0.999f) p else 1f
                }
                Box(
                    videoModifier.then(entryModifier).onGloballyPositioned { coordinates ->
                        val bounds = coordinates.boundsInWindow()
                        onVideoBounds(Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt()))
                    },
                ) {
                    val shownFit = if (!pip && zoom != null && fit == SuperResFit.COVER) SuperResFit.CONTAIN else fit
                    PlayerVideoOutput(
                        controller,
                        state,
                        preferences,
                        pip,
                        shownFit,
                        (if (pip) null else zoom) ?: VideoZoom(),
                        if (compare) split else 0f,
                        { output = it },
                        Modifier.fillMaxSize(),
                    )
                    if (cues.isNotEmpty()) {
                        AndroidView(
                            factory = { SubtitleView(it) },
                            modifier = Modifier.fillMaxSize().testTag("player_subtitle_text"),
                            update = {
                                applySubtitleStyle(it, preferences)
                                it.setCues(cues)
                            },
                        )
                    }
                    if (!pip) {
                        Box(Modifier.fillMaxSize().onSizeChanged { touch.resize(it.width, it.height) }.pointerInteropFilter(onTouchEvent = touch::event))
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = bufferingVisible,
                        enter = fadeIn(tween(MiruMotion.short3)),
                        exit = fadeOut(tween(MiruMotion.short2)),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(40.dp), color = Color.White, strokeWidth = 2.5.dp)
                            bufferingSpeed?.let { speed ->
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = Color(0xA614141B),
                                ) {
                                    Text(
                                        text = speed,
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                        modifier = Modifier
                                            .padding(horizontal = 10.dp, vertical = 3.dp)
                                            .testTag("player_buffering_speed"),
                                    )
                                }
                            }
                        }
                    }
                    if (!pip) {
                        PlayerFeedbackLayer(
                            feedback = feedback,
                            holdSpeed = holdSpeed,
                            seekPreview = seekPreview,
                            reducedMotion = reducedMotion,
                        )
                        PlayerControlsOverlay(
                            visible = visible,
                            locked = locked,
                            embedded = embedded,
                            portraitVideo = portraitVideo,
                            orientationKey = configuration.orientation,
                            title = controller.request.title,
                            state = state,
                            diskRanges = diskRanges,
                            seekPreview = seekPreview,
                            superResActive = output.rendering.active,
                            feedbackActive = feedback != null || holdSpeed != null,
                            fitLabel = fitLabel,
                            drag = drag,
                            dragSourceRevision = dragSourceRevision,
                            seekEnabled = seekEnabled,
                            seekInteractions = seekInteractions,
                            reducedMotion = reducedMotion,
                            onBack = onBack,
                            onQuality = { qualityPanel = true },
                            onTracks = { tracksPanel = true },
                            onOptions = { decoderPanel = true },
                            onSeekBy = controller::seekBy,
                            onToggle = controller::toggle,
                            onLive = controller::live,
                            onSpeed = { speedPanel = true },
                            onCycleFit = cycleFit,
                            onPip = onPip,
                            onOrientation = onOrientation,
                            onToggleLock = {
                                locked = !locked
                                view.performConfirmHaptic(preferences.haptics)
                            },
                            onSeekValueChange = { sliderRevision, pos ->
                                val current = controller.state.value
                                if (canSeekNow() && current.sourceRevision == sliderRevision) {
                                    dragSourceRevision = sliderRevision
                                    dragOwner = seekOwner
                                    val target = pos.coerceIn(0f, current.duration.toFloat())
                                    drag = target
                                    controller.seekPreview.request(target.toLong())
                                }
                            },
                            onSeekValueChangeFinished = { sliderRevision ->
                                if (dragOwner === seekOwner) {
                                    val target = drag?.toLong()
                                    val commit = target != null && canSeekNow() &&
                                        dragSourceRevision == controller.state.value.sourceRevision &&
                                        sliderRevision == controller.state.value.sourceRevision
                                    // Clear first: Material3 can finish both Stop and Cancel and
                                    // repeated callbacks must never issue another seek.
                                    cancelSeek()
                                    if (commit) controller.seek(target)
                                }
                            },
                        )
                    }
                    if ((state.error || state.timedOut) && !pip) {
                        Surface(Modifier.align(Alignment.Center).padding(24.dp), shape = MaterialTheme.shapes.large) {
                            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(if (state.timedOut) R.string.player_timeout else R.string.player_error))
                                Row {
                                    TextButton(onClick = controller::retry) { Text(stringResource(R.string.player_retry)) }
                                    TextButton(onClick = if (controller.request.fromWeb) onReturnToWeb else onBack) {
                                        Text(stringResource(if (controller.request.fromWeb) R.string.player_return_web else R.string.player_back))
                                    }
                                }
                            }
                        }
                    }
                    if (state.resumed && visible && !pip && !state.error) {
                        val resumeText = if (state.resumedFromMs > 0L) {
                            stringResource(R.string.player_resumed_at, playerTime(state.resumedFromMs))
                        } else {
                            stringResource(R.string.player_resumed)
                        }
                        TextButton(
                            onClick = controller::restart,
                            modifier = Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 56.dp),
                        ) { Text(resumeText) }
                    }
                    if (compare && output.rendering.active && output.decision.enabled && !pip && !locked) {
                        // Split coordinates and the two sides of the shader are physical pixels.
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            SuperResComparison(output, split) { split = it }
                        }
                    }
                    PlayerGlassToast(
                        message = toastMessage.takeUnless { pip },
                        reducedMotion = reducedMotion,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .safeDrawingPadding()
                            .padding(
                                start = 16.dp,
                                end = 16.dp,
                                bottom = if (visible && !locked) 56.dp else 16.dp,
                            ),
                    )
                }
                if (embedded) {
                    PlayerPortraitDetails(
                        request = controller.request,
                        state = state,
                        fitLabel = fitLabel,
                        switchingVideo = switchingVideo,
                        onSpeed = { speedPanel = true },
                        onCycleFit = cycleFit,
                        onOptions = { decoderPanel = true },
                        onTracks = { tracksPanel = true },
                        onQuality = { qualityPanel = true },
                        onSelectPageVideo = onSelectPageVideo,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            SpeedSidePanel(
                visible = speedPanel,
                currentSpeed = state.speed,
                reducedMotion = reducedMotion,
                onSelect = { speed -> controller.speed(speed); speedPanel = false },
                onDismiss = { speedPanel = false },
            )
            PlaybackOptionsSidePanel(
                visible = decoderPanel,
                activity = activity,
                controller = controller,
                reducedMotion = reducedMotion,
                onNotice = { toastMessage = it },
                onDismiss = { decoderPanel = false },
                onEditSkips = { decoderPanel = false; skipPanel = true },
            )
            PlaybackSkipDialog(
                visible = skipPanel,
                controller = controller,
                reducedMotion = reducedMotion,
                onDismiss = { skipPanel = false },
            )
            TracksSidePanel(
                visible = tracksPanel,
                controller = controller,
                reducedMotion = reducedMotion,
                onImportSubtitle = onImportSubtitle,
                onDismiss = { tracksPanel = false },
            )
            SuperResQualityPanel(
                visible = qualityPanel,
                controller = controller,
                output = output,
                compare = compare,
                reducedMotion = reducedMotion,
                onCompare = {
                    compare = it
                    if (it) {
                        qualityPanel = false
                        visible = false
                    }
                },
                onDismiss = { qualityPanel = false },
            )
        }
    }
}

private fun applySubtitleStyle(view: SubtitleView, preferences: PlayerPreferences) {
    view.setApplyEmbeddedStyles(false)
    view.setApplyEmbeddedFontSizes(false)
    view.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, preferences.subtitleSizeSp)
    view.setBottomPaddingFraction(preferences.subtitleBottomMargin)
    view.setStyle(
        CaptionStyleCompat(
            android.graphics.Color.WHITE,
            (preferences.subtitleBackgroundOpacity * 255).toInt() shl 24,
            android.graphics.Color.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            android.graphics.Color.BLACK,
            null,
        ),
    )
}

@Composable
private fun SpeedSidePanel(
    visible: Boolean,
    currentSpeed: Float,
    reducedMotion: Boolean,
    onSelect: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerSidePanel(
        visible = visible,
        title = stringResource(R.string.player_speed),
        onDismiss = onDismiss,
        reducedMotion = reducedMotion,
        footer = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.player_options_done)) } },
    ) {
        Column(Modifier.selectableGroup()) {
            listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 2.5f, 3f).forEach { speed ->
                TextButton(
                    onClick = { onSelect(speed) },
                    modifier = Modifier.fillMaxWidth().semantics { selected = speed == currentSpeed },
                ) {
                    Text(playerSpeedLabel(speed), color = if (speed == currentSpeed) MaterialTheme.colorScheme.primary else Color.White)
                }
            }
        }
    }
}

@Composable
private fun TracksSidePanel(
    visible: Boolean,
    controller: PlayerController,
    reducedMotion: Boolean,
    onImportSubtitle: () -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerSidePanel(
        visible = visible,
        title = stringResource(R.string.player_tracks),
        onDismiss = onDismiss,
        reducedMotion = reducedMotion,
        footer = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.player_options_done)) } },
    ) {
        val tracks by controller.trackOptions.collectAsState()
        val preferences by controller.preferences.collectAsState()
        Text(
            stringResource(R.string.player_audio_tracks),
            style = MaterialTheme.typography.titleSmall,
            color = Color(0xCCFFFFFF),
            modifier = Modifier.semantics { heading() },
        )
        if (tracks.audio.isEmpty()) Text(stringResource(R.string.player_no_audio_tracks), style = MaterialTheme.typography.bodyMedium, color = Color(0x99FFFFFF))
        Column(Modifier.selectableGroup()) {
            tracks.audio.forEachIndexed { index, option ->
                TextButton(
                    onClick = { controller.selectAudio(option.id) },
                    modifier = Modifier.fillMaxWidth().testTag("player_audio_$index").semantics { selected = option.selected },
                ) {
                    Text(option.label, color = if (option.selected) MaterialTheme.colorScheme.primary else Color.White)
                }
            }
        }
        HorizontalDivider(color = Color(0x1FFFFFFF))
        Text(
            stringResource(R.string.player_subtitles),
            style = MaterialTheme.typography.titleSmall,
            color = Color(0xCCFFFFFF),
            modifier = Modifier.semantics { heading() },
        )
        Column(Modifier.selectableGroup()) {
            TextButton(
                onClick = { controller.selectSubtitle(null) },
                modifier = Modifier.fillMaxWidth().testTag("player_subtitle_off").semantics { selected = tracks.subtitlesOff },
            ) {
                Text(stringResource(R.string.player_subtitle_off), color = if (tracks.subtitlesOff) MaterialTheme.colorScheme.primary else Color.White)
            }
            tracks.subtitles.forEachIndexed { index, option ->
                TextButton(
                    onClick = { controller.selectSubtitle(option.id) },
                    modifier = Modifier.fillMaxWidth().testTag("player_subtitle_$index").semantics { selected = option.selected },
                ) {
                    Text(option.label, color = if (option.selected) MaterialTheme.colorScheme.primary else Color.White)
                }
            }
            tracks.localSubtitleName?.let { name ->
                TextButton(
                    onClick = controller::selectLocalSubtitle,
                    modifier = Modifier.fillMaxWidth().testTag("player_subtitle_local").semantics { selected = tracks.localSubtitleSelected },
                ) {
                    Text(stringResource(R.string.player_subtitle_loaded, name), color = if (tracks.localSubtitleSelected) MaterialTheme.colorScheme.primary else Color.White)
                }
            }
        }
        TextButton(onClick = onImportSubtitle, enabled = !tracks.importing, modifier = Modifier.fillMaxWidth().testTag("player_subtitle_import")) {
            Text(stringResource(if (tracks.importing) R.string.player_subtitle_loading else R.string.player_subtitle_import))
        }
        Text(stringResource(R.string.player_subtitle_formats), style = MaterialTheme.typography.bodySmall, color = Color(0x99FFFFFF))
        if (tracks.importError) Text(stringResource(R.string.player_subtitle_import_error), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        HorizontalDivider(color = Color(0x1FFFFFFF))
        val sizeLabel = stringResource(R.string.player_subtitle_size)
        Text(stringResource(R.string.player_subtitle_size_value, preferences.subtitleSizeSp.toInt()), color = Color.White)
        MiruValueSlider(preferences.subtitleSizeSp, onValueChange = { controller.subtitleStyle(sizeSp = it) }, valueRange = 12f..40f, steps = 27, modifier = Modifier.semantics { contentDescription = sizeLabel })
        val marginLabel = stringResource(R.string.player_subtitle_margin)
        Text(stringResource(R.string.player_level_value, marginLabel, (preferences.subtitleBottomMargin * 100).toInt()), color = Color.White)
        MiruValueSlider(preferences.subtitleBottomMargin, onValueChange = { controller.subtitleStyle(bottomMargin = it) }, valueRange = 0f..0.3f, modifier = Modifier.semantics { contentDescription = marginLabel })
        val backgroundLabel = stringResource(R.string.player_subtitle_background)
        Text(stringResource(R.string.player_level_value, backgroundLabel, (preferences.subtitleBackgroundOpacity * 100).toInt()), color = Color.White)
        MiruValueSlider(preferences.subtitleBackgroundOpacity, onValueChange = { controller.subtitleStyle(backgroundOpacity = it) }, modifier = Modifier.semantics { contentDescription = backgroundLabel })
    }
}

@Composable
private fun PlaybackOptionsSidePanel(
    visible: Boolean,
    activity: Activity,
    controller: PlayerController,
    reducedMotion: Boolean,
    onNotice: (String) -> Unit,
    onDismiss: () -> Unit,
    onEditSkips: () -> Unit,
) {
    PlayerSidePanel(
        visible = visible,
        title = stringResource(R.string.player_playback_options),
        onDismiss = onDismiss,
        reducedMotion = reducedMotion,
        footer = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.player_options_done)) } },
    ) {
        val state by controller.state.collectAsState()
        val audio = remember(activity) { activity.getSystemService(AudioManager::class.java) }
        fun readBrightness() = activity.window.attributes.screenBrightness.takeIf { it >= 0 }
            ?: runCatching { Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f }.getOrDefault(0.5f)
        fun readVolume(): Float = runCatching {
            (audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0).toFloat() / (audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 1).coerceAtLeast(1)
        }.getOrDefault(0.5f)
        var brightness by remember(activity) { mutableFloatStateOf(readBrightness().coerceIn(0f, 1f)) }
        var volume by remember(activity) { mutableFloatStateOf(readVolume().coerceIn(0f, 1f)) }
        var volumeFailureShown by remember { mutableStateOf(false) }
        val brightnessLabel = stringResource(R.string.player_brightness_control)
        val volumeLabel = stringResource(R.string.player_volume_control)
        val volumeUnavailable = stringResource(R.string.player_volume_unavailable)
        Text(
            stringResource(R.string.player_decoder),
            style = MaterialTheme.typography.titleSmall,
            color = Color(0xCCFFFFFF),
            modifier = Modifier.semantics { heading() },
        )
        Column(Modifier.selectableGroup()) {
            listOf("auto" to R.string.player_decoder_auto, "hardware" to R.string.player_decoder_hardware, "software" to R.string.player_decoder_software).forEach { (mode, label) ->
                TextButton(
                    onClick = { controller.decoder(mode); onDismiss() },
                    modifier = Modifier.fillMaxWidth().semantics { selected = mode == state.decoder },
                ) {
                    Text(stringResource(label), color = if (mode == state.decoder) MaterialTheme.colorScheme.primary else Color.White)
                }
            }
        }
        HorizontalDivider(color = Color(0x1FFFFFFF))
        Text(stringResource(R.string.player_level_value, brightnessLabel, (brightness * 100).toInt()), color = Color.White)
        MiruValueSlider(
            brightness,
            onValueChange = { value ->
                brightness = value
                activity.window.attributes = activity.window.attributes.apply { screenBrightness = value }
            },
            modifier = Modifier.semantics { contentDescription = brightnessLabel },
        )
        Text(stringResource(R.string.player_level_value, volumeLabel, (volume * 100).toInt()), color = Color.White)
        MiruValueSlider(
            volume,
            onValueChange = { value ->
                volume = value
                runCatching {
                    val manager = checkNotNull(audio)
                    val maximum = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    manager.setStreamVolume(AudioManager.STREAM_MUSIC, (value * maximum).toInt(), 0)
                }.onFailure {
                    volume = readVolume().coerceIn(0f, 1f)
                    if (!volumeFailureShown) {
                        volumeFailureShown = true
                        onNotice(volumeUnavailable)
                    }
                }
            },
            modifier = Modifier.semantics { contentDescription = volumeLabel },
        )
        if (controller.skipScopes.isNotEmpty()) {
            TextButton(onClick = onEditSkips, enabled = state.seekableVod) {
                Text(stringResource(R.string.player_skip_sections))
            }
        }
    }
}
