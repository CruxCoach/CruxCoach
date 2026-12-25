package com.cruxcoach.android.ui.spraywall

import android.os.Bundle
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.cruxcoach.android.R
import com.cruxcoach.android.spraywall.HoldModel
import com.cruxcoach.android.spraywall.HoldModelSession
import com.cruxcoach.android.spraywall.HoldModelStore
import com.cruxcoach.android.spraywall.OnnxHoldDetector
import com.cruxcoach.android.spraywall.SprayWallPhotoStore
import com.cruxcoach.android.spraywall.SprayWallRepository
import com.cruxcoach.android.ui.common.InfoButton
import com.cruxcoach.domain.spraywall.EditableHold
import com.cruxcoach.domain.spraywall.SprayHoldEditorState
import com.cruxcoach.domain.spraywall.SpraySuggestion
import com.cruxcoach.domain.spraywall.SprayVersionKind
import com.cruxcoach.domain.spraywall.SprayWall
import com.cruxcoach.domain.spraywall.detect.HoldCandidate
import com.cruxcoach.domain.spraywall.detect.RgbImage
import com.cruxcoach.domain.spraywall.detect.SegSettings
import com.cruxcoach.domain.spraywall.detect.SprayHoldDetector
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class SprayHoldEditorUiState(
    val loading: Boolean = true,
    /** Step 2 of adding a wall: saving goes on to the details. */
    val first: Boolean = false,
    val notFound: Boolean = false,
    val wall: SprayWall? = null,
    val photo: ImageBitmap? = null,
    val editor: SprayHoldEditorState = SprayHoldEditorState(holds = emptyList()),
    /** The holds as last saved, to tell whether there is anything to save. */
    val saved: List<EditableHold> = emptyList(),
    val addMode: Boolean = false,
    val saving: Boolean = false,
    val detecting: Boolean = false,
    /** The detector ran on this photo (so an empty result is a real result). */
    val detected: Boolean = false,
    /** Tiles done and in total while the hold model runs, for the scan overlay. */
    val detectProgress: Pair<Int, Int>? = null,
    /** The hold model: missing until the climber downloads it, then used instead of the classical detector. */
    val model: HoldModelStore.State = HoldModelStore.State.Missing,
) {
    val dirty: Boolean get() = editor.holds != saved
    /** A reset whose holds were never saved: leaving may drop it again. */
    val unfinishedReset: Boolean get() = wall?.current?.kind == SprayVersionKind.RESET && saved.isEmpty()
}

sealed interface SprayHoldEditorMessage {
    data class Saved(val newVersion: Boolean) : SprayHoldEditorMessage
    /** Adding a wall: the holds are stored, on to the details. */
    data object FirstDone : SprayHoldEditorMessage
    /** A reset has its holds: back to the wall. */
    data object ResetDone : SprayHoldEditorMessage
    data object Failed : SprayHoldEditorMessage
    data object Limit : SprayHoldEditorMessage
    data class Detected(val count: Int) : SprayHoldEditorMessage
    data object DetectFailed : SprayHoldEditorMessage
    /** The hold model could not run: the suggestions come from the classical detector. */
    data object ModelFailed : SprayHoldEditorMessage
}

/** Canvas ids for suggestions, far away from real (positive) and new (small negative) hold ids. */
private const val SUGGESTION_ID_BASE = -1_000_000_000L

@HiltViewModel
class SprayHoldEditorViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val repository: SprayWallRepository,
    private val photos: SprayWallPhotoStore,
    private val models: HoldModelStore,
) : ViewModel() {
    private val wallId: String = savedState[SprayWallRoutes.ARG_WALL] ?: ""
    private val _state = MutableStateFlow(SprayHoldEditorUiState(first = savedState.get<Boolean>(SprayWallRoutes.ARG_FIRST) == true))
    val state: StateFlow<SprayHoldEditorUiState> = _state.asStateFlow()
    private val _messages = MutableSharedFlow<SprayHoldEditorMessage>(extraBufferCapacity = 4)
    val messages: SharedFlow<SprayHoldEditorMessage> = _messages.asSharedFlow()

    /** Loaded on the first model run, freed when the screen is gone and no run is going. */
    private val segmentation = HoldModelSession { OnnxHoldDetector(models.file) }

    /** The edits from before Android ended the app in the background, until the wall is read. */
    private var unsaved: Bundle? = savedState.unsaved()

    init {
        savedState.keepUnsaved {
            val s = _state.value
            unsaved ?: if (!s.dirty) null else Bundle().apply {
                putInt(KEPT_BASE, s.saved.hashCode())
                putByteArray(KEPT_HOLDS, EditedHolds.encode(s.editor.holds))
                putFloat(KEPT_RADIUS, s.editor.lastRadius)
            }
        }
        viewModelScope.launch { models.state.collect { model -> _state.update { it.copy(model = model) } } }
        viewModelScope.launch {
            val wall = repository.wall(wallId)
            if (wall == null || !wall.isMine) {
                _state.update { it.copy(loading = false, notFound = true) }
                return@launch
            }
            val stored = SprayHoldEditorState.from(repository.holds(wallId, wall.current.number))
            // Edits come back only onto the holds they were made on; those saved since are in the wall already.
            val edits = unsaved?.takeIf { it.getInt(KEPT_BASE) == stored.holds.hashCode() }
            val editor = edits?.getByteArray(KEPT_HOLDS)?.let { stored.withEdits(EditedHolds.decode(it), edits.getFloat(KEPT_RADIUS)) } ?: stored
            // An empty wall starts in Add mode: there is nothing to pick yet.
            _state.update { it.copy(loading = false, wall = wall, editor = editor, saved = stored.holds, addMode = editor.holds.isEmpty()) }
            unsaved = null
            val bitmap = photos.load(wall.photoFile)?.asImageBitmap()
            _state.update { it.copy(photo = bitmap) }
            // A fresh photo: look for holds straight away.
            if (editor.holds.isEmpty() && stored.holds.isEmpty()) detect()
        }
    }

    private fun edit(block: (SprayHoldEditorState) -> SprayHoldEditorState) = _state.update { it.copy(editor = block(it.editor)) }

    fun detect() {
        val wall = _state.value.wall ?: return
        if (_state.value.detecting) return
        _state.update { it.copy(detecting = true) }
        // Leaving the screen cancels viewModelScope: a model run stops mid-tile, and its session is freed after.
        viewModelScope.launch {
            try {
                var byModel = models.isReady()
                val candidates = if (byModel) {
                    try {
                        modelCandidates(wall)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        modelFailed(e)
                    } catch (e: OutOfMemoryError) {
                        modelFailed(e)
                    }
                } else {
                    null
                }
                if (candidates == null) byModel = false
                val found = (candidates ?: classicCandidates(wall)).map { SpraySuggestion(it.x, it.y, it.radius, it.confidence, it.outline) }
                _state.update {
                    val editor = it.editor.withSuggestions(found, wall.aspectRatio)
                    // The model's scores mean something else than the classical detector's: start at its own threshold.
                    it.copy(
                        detecting = false,
                        detected = true,
                        detectProgress = null,
                        editor = if (byModel) editor.setThreshold(MODEL_SETTINGS.threshold) else editor,
                    )
                }
                _messages.emit(SprayHoldEditorMessage.Detected(_state.value.editor.visibleSuggestions.size))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(detecting = false, detectProgress = null) }
                _messages.emit(SprayHoldEditorMessage.DetectFailed)
            }
        }
    }

    /** The model's holds with their outlines; null when the model could not run on this phone or photo. */
    private suspend fun modelCandidates(wall: SprayWall): List<HoldCandidate> {
        val image = withContext(Dispatchers.Default) { photos.bitmap(wall.photoFile, MODEL_SETTINGS.longSide) } ?: return emptyList()
        try {
            return segmentation.run { detector, isCancelled ->
                detector.detect(image, MODEL_SETTINGS, isCancelled) { done, total ->
                    _state.update { it.copy(detectProgress = done to total) }
                }.candidates
            }
        } finally {
            image.recycle()
        }
    }

    private suspend fun classicCandidates(wall: SprayWall): List<HoldCandidate> = withContext(Dispatchers.Default) {
        val (w, h, pixels) = photos.pixels(wall.photoFile, DETECT_LONG_SIDE) ?: return@withContext emptyList()
        SprayHoldDetector.detect(RgbImage(w, h, pixels))
    }

    /** A broken download, a runtime error or too little memory: say so, and let the classical detector take over. */
    private suspend fun modelFailed(e: Throwable): List<HoldCandidate>? {
        Log.w(TAG, "hold model failed, using the classical detector", e)
        _state.update { it.copy(detectProgress = null) }
        _messages.emit(SprayHoldEditorMessage.ModelFailed)
        return null
    }

    private fun addAt(x: Float, y: Float) {
        if (!_state.value.editor.canAdd) {
            _messages.tryEmit(SprayHoldEditorMessage.Limit)
            return
        }
        edit { it.add(x, y) }
    }

    private fun suggestionFor(id: Long?): SpraySuggestion? {
        if (id == null || id > SUGGESTION_ID_BASE) return null
        val index = (SUGGESTION_ID_BASE - id).toInt()
        return _state.value.editor.visibleSuggestions.getOrNull(index)
    }

    fun onTap(x: Float, y: Float, holdId: Long?) {
        val editor = _state.value.editor
        val suggestion = suggestionFor(holdId)
        when {
            suggestion != null -> edit { it.accept(suggestion) }
            holdId != null -> edit { it.select(if (editor.selectedId == holdId) null else holdId) }
            _state.value.addMode -> addAt(x, y)
            else -> edit { it.select(null) }
        }
    }

    /** Press and hold: on a hold it picks it up for a move, on bare wall it places a new hold under the finger. */
    fun onLongPress(x: Float, y: Float, holdId: Long?) {
        val suggestion = suggestionFor(holdId)
        when {
            suggestion != null -> edit { it.accept(suggestion) }
            holdId != null -> edit { it.select(holdId).beginMove() }
            else -> addAt(x, y)
        }
    }

    fun onDragStart() = edit { it.beginMove() }
    fun onDrag(x: Float, y: Float) = edit { it.moveSelected(x, y) }
    fun onResizeStart() = edit { it.beginResize() }
    fun onResize(radius: Float) = edit { it.resizeSelected(radius) }
    fun deleteSelected() = edit { it.deleteSelected() }
    fun undo() = edit { it.undo() }
    fun redo() = edit { it.redo() }
    fun setAddMode(on: Boolean) = _state.update { it.copy(addMode = on) }
    fun setThreshold(value: Float) = edit { it.setThreshold(value) }
    fun acceptSuggestions() = edit { it.acceptVisible() }
    fun dismissSuggestions() = edit { it.dismissSuggestions() }

    fun save() {
        val s = _state.value
        if (s.saving) return
        if (!s.dirty) {
            if (s.first) _messages.tryEmit(SprayHoldEditorMessage.FirstDone)
            return
        }
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                val result = repository.saveHolds(wallId, s.editor.holds)
                // Reload so new holds carry their stored ids; undo starts afresh, open suggestions stay.
                val wall = repository.wall(wallId)
                val holds = repository.holds(wallId, result.version)
                val editor = SprayHoldEditorState.from(holds).copy(
                    lastRadius = s.editor.lastRadius,
                    threshold = s.editor.threshold,
                ).withSuggestions(s.editor.suggestions, s.wall?.aspectRatio ?: 1f)
                _state.update { it.copy(saving = false, wall = wall ?: it.wall, editor = editor, saved = editor.holds) }
                _messages.emit(
                    when {
                        s.first -> SprayHoldEditorMessage.FirstDone
                        // The first holds on a reset's photo finish the reset: back to the wall, like adding one goes on.
                        s.unfinishedReset -> SprayHoldEditorMessage.ResetDone
                        else -> SprayHoldEditorMessage.Saved(result.newVersion)
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(saving = false) }
                _messages.emit(SprayHoldEditorMessage.Failed)
            }
        }
    }

    /** Leaving a reset before its holds were saved: the previous version becomes current again. */
    fun discardUnfinishedReset(onDone: () -> Unit) {
        viewModelScope.launch {
            repository.discardCurrentVersion(wallId)
            onDone()
        }
    }

    /** Downloads the hold model once, then looks for holds again with it. */
    fun downloadModel() {
        viewModelScope.launch { if (models.download()) detect() }
    }

    override fun onCleared() {
        segmentation.close()
    }

    private companion object {
        /**
         * The published 2×2 tiling of a 1024 px working photo: about 11 s a
         * photo on the 8-core test phone, against 25 s for 3×3 at 1536 px.
         * Tuned on 28 labelled wall photos: a stricter overlap (0.3) drops
         * duplicates from neighbouring tiles, and 0.4 is the best default
         * threshold for it. Holds cut by a tile edge take the shape of their
         * uncut copy. The floor keeps unsure holds for the sensitivity slider.
         */
        val MODEL_SETTINGS = SegSettings(
            longSide = 1024,
            rows = 2,
            cols = 2,
            threshold = 0.4f,
            floor = 0.3f,
            nmsIou = 0.3f,
            resampler = SegSettings.Resampler.NATIVE,
            seamAware = true,
        )
        const val TAG = "SprayHoldEditor"
        const val KEPT_BASE = "base"
        const val KEPT_HOLDS = "holds"
        const val KEPT_RADIUS = "radius"
        const val DETECT_LONG_SIDE = 1024
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SprayHoldEditorScreen(
    onBack: () -> Unit,
    onFirstSaved: () -> Unit,
    viewModel: SprayHoldEditorViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var confirmLeave by remember { mutableStateOf(false) }
    val askBeforeLeaving = state.dirty || state.unfinishedReset
    val leave: () -> Unit = { if (askBeforeLeaving) { confirmLeave = true } else { onBack() } }
    BackHandler(enabled = askBeforeLeaving) { confirmLeave = true }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            if (message == SprayHoldEditorMessage.FirstDone) {
                onFirstSaved()
                return@collect
            }
            if (message == SprayHoldEditorMessage.ResetDone) {
                onBack()
                return@collect
            }
            val text = when (message) {
                SprayHoldEditorMessage.FirstDone, SprayHoldEditorMessage.ResetDone -> return@collect
                is SprayHoldEditorMessage.Saved ->
                    context.getString(if (message.newVersion) R.string.spray_holds_saved_version else R.string.spray_holds_saved)
                SprayHoldEditorMessage.Failed -> context.getString(R.string.spray_holds_save_failed)
                SprayHoldEditorMessage.Limit -> context.getString(R.string.spray_holds_limit, SprayHoldEditorState.MAX_HOLDS)
                // Found holds show up with their number in the suggestion card; only an empty result needs saying.
                is SprayHoldEditorMessage.Detected -> if (message.count > 0) return@collect else context.getString(R.string.spray_detect_none)
                SprayHoldEditorMessage.DetectFailed -> context.getString(R.string.spray_detect_failed)
                SprayHoldEditorMessage.ModelFailed -> context.getString(R.string.spray_model_run_failed)
            }
            snackbar.showSnackbar(text)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                // One word: beside "Find holds" and Save, more of it would be cut off on most phones.
                title = { SprayBarTitle(stringResource(R.string.spray_step_holds)) },
                navigationIcon = {
                    IconButton(onClick = leave) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::detect, enabled = !state.detecting && state.wall != null, modifier = Modifier.testTag("spray_detect")) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = stringResource(R.string.spray_detect))
                    }
                    TextButton(
                        onClick = viewModel::save,
                        enabled = (state.dirty || state.first) && !state.saving && state.wall != null,
                        modifier = Modifier.testTag("spray_holds_save"),
                    ) {
                        Text(stringResource(if (state.first) R.string.action_next else R.string.action_save))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val wall = state.wall
        if (state.notFound || wall == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                if (state.notFound) Text(stringResource(R.string.spray_not_found))
            }
            return@Scaffold
        }
        val editor = state.editor
        val visible = editor.visibleSuggestions
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (state.first) Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { SprayStepLabel(step = 2) }
            // On a first wall where nothing was found the help shows once in place; otherwise it is behind the info symbol.
            if (state.first && editor.holds.isEmpty() && editor.suggestions.isEmpty() && !state.detecting) {
                Text(
                    stringResource(R.string.spray_holds_help),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("spray_holds_help"),
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth().testTag("spray_holds_photo")) {
                SprayWallCanvas(
                    photo = state.photo,
                    photoWidth = wall.photoWidth,
                    photoHeight = wall.photoHeight,
                    holds = visible.mapIndexed { i, s -> SprayCanvasHold(SUGGESTION_ID_BASE - i, s.x, s.y, s.radius, SprayHoldLook.SUGGESTED, outline = s.outline) } +
                        editor.holds.map {
                            SprayCanvasHold(it.id, it.x, it.y, it.radius, if (it.id == editor.selectedId) SprayHoldLook.PICKED else SprayHoldLook.PLAIN, outline = it.outline)
                        },
                    gestures = SprayCanvasGestures(
                        onTap = viewModel::onTap,
                        onLongPress = viewModel::onLongPress,
                        draggableHoldId = editor.selectedId,
                        onDragStart = viewModel::onDragStart,
                        onDrag = viewModel::onDrag,
                        dragAfterLongPress = true,
                    ),
                    modifier = Modifier.fillMaxSize(),
                )
                if (state.detecting) ScanOverlay(state.detectProgress, Modifier.fillMaxSize())
            }
            // The app's plain surface under a divider: a tonal elevation would tint the panel orange.
            HorizontalDivider()
            Surface {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    // The cards scroll within at most 45 % of the screen, so at the largest font on a small phone the
                    // photo keeps its room; undo, redo and Add below stay in place.
                    Column(Modifier.heightIn(max = screenHeightShare(0.45f)).verticalScroll(rememberScrollState())) {
                        // The model is offered where it helps: with suggestions, on a wall without holds, and after
                        // "Find holds" (so it stays reachable on a wall whose holds are all marked), not while plain editing.
                        // Beside suggestions the offer is a symbol on their card; a download has its progress here.
                        val suggesting = editor.suggestions.isNotEmpty()
                        val showModel = if (suggesting) {
                            state.model is HoldModelStore.State.Downloading || state.model == HoldModelStore.State.Failed
                        } else {
                            state.model !is HoldModelStore.State.Ready && (editor.holds.isEmpty() || state.detected)
                        }
                        if (showModel) ModelCard(state.model, viewModel::downloadModel)
                        if (suggesting) {
                            // The size row is on the card, in the place of the sensitivity: two more rows took the photo's room.
                            SuggestionBar(editor, viewModel, offerModel = state.model == HoldModelStore.State.Missing)
                        } else {
                            val selected = editor.selected
                            // One box for the hint and the size row, as tall as the hint (which wraps at large fonts): picking
                            // a hold swaps what it shows, never its height, so the photo does not move under the finger.
                            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                                Text(
                                    stringResource(R.string.spray_holds_size_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = if (selected == null) {
                                        Modifier.testTag("spray_hold_size_hint")
                                    } else {
                                        Modifier.alpha(0f).clearAndSetSemantics { }
                                    },
                                )
                                if (selected != null) HoldSizeRow(selected, viewModel)
                            }
                        }
                    }
                    // Undo, redo, the count, the help and Add. Where a line would leave the count only a few letters
                    // (largest fonts on a narrow phone) the count and the help get their own line.
                    val config = LocalConfiguration.current
                    val fontScale = LocalDensity.current.fontScale
                    val twoLines = config.screenWidthDp / fontScale < 250
                    val count = @Composable { modifier: Modifier ->
                        Text(
                            pluralStringResource(R.plurals.spray_holds_n, editor.holds.size, editor.holds.size),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = modifier.testTag("spray_holds_count"),
                        )
                    }
                    // The full help sits in this always visible bar, so the app bar keeps room for its title.
                    val help = @Composable { InfoButton(stringResource(R.string.spray_holds_title), stringResource(R.string.spray_holds_help)) }
                    val undoRedo = @Composable {
                        IconButton(onClick = viewModel::undo, enabled = editor.canUndo, modifier = Modifier.testTag("spray_holds_undo")) {
                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.spray_holds_undo))
                        }
                        IconButton(onClick = viewModel::redo, enabled = editor.canRedo, modifier = Modifier.testTag("spray_holds_redo")) {
                            Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.spray_holds_redo))
                        }
                    }
                    // At the largest fonts or under 360 dp, Add is an icon toggle, so it is not cut off.
                    val add = @Composable {
                        val addLabel = stringResource(R.string.spray_holds_mode_add)
                        if (fontScale >= 1.5f || config.screenWidthDp < 360) {
                            FilledTonalIconToggleButton(
                                checked = state.addMode,
                                onCheckedChange = { viewModel.setAddMode(it) },
                                modifier = Modifier.testTag("spray_holds_add_mode"),
                            ) { Icon(Icons.Default.AddCircleOutline, contentDescription = addLabel) }
                        } else {
                            FilterChip(
                                selected = state.addMode,
                                onClick = { viewModel.setAddMode(!state.addMode) },
                                label = { Text(addLabel) },
                                leadingIcon = { Icon(Icons.Default.AddCircleOutline, contentDescription = null) },
                                modifier = Modifier.testTag("spray_holds_add_mode"),
                            )
                        }
                    }
                    if (twoLines) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            count(Modifier.weight(1f))
                            help()
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            undoRedo()
                            Spacer(Modifier.weight(1f))
                            add()
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            undoRedo()
                            count(Modifier.weight(1f).padding(start = 8.dp))
                            help()
                            add()
                        }
                    }
                }
            }
        }
    }
    if (confirmLeave) {
        if (state.unfinishedReset && !state.dirty) {
            SprayConfirmDialog(
                title = stringResource(R.string.spray_reset_unfinished_title),
                text = stringResource(R.string.spray_reset_unfinished_text),
                confirmLabel = stringResource(R.string.spray_reset_discard),
                dismissLabel = stringResource(R.string.spray_discard_keep),
                onConfirm = { confirmLeave = false; viewModel.discardUnfinishedReset(onBack) },
                onDismiss = { confirmLeave = false },
            )
        } else {
            SprayDiscardDialog(onDiscard = { confirmLeave = false; onBack() }, onKeep = { confirmLeave = false })
        }
    }
}

/** Size and removal of the picked hold. */
@Composable
private fun HoldSizeRow(selected: EditableHold, viewModel: SprayHoldEditorViewModel) {
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.spray_holds_size), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(12.dp))
        var resizing by remember(selected.id) { mutableStateOf(false) }
        Slider(
            value = selected.radius,
            onValueChange = {
                if (!resizing) { resizing = true; viewModel.onResizeStart() }
                viewModel.onResize(it)
            },
            onValueChangeFinished = { resizing = false },
            valueRange = SprayHoldEditorState.MIN_RADIUS..SprayHoldEditorState.MAX_RADIUS,
            modifier = Modifier.weight(1f).testTag("spray_hold_size"),
        )
        IconButton(onClick = viewModel::deleteSelected, modifier = Modifier.testTag("spray_hold_delete")) {
            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.spray_holds_delete))
        }
    }
}

@Composable
private fun ModelCard(model: HoldModelStore.State, onDownload: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("spray_model")) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp)) {
            // One line, so the photo above keeps its room: the offer, what it is and where it can be removed again (behind
            // the info symbol) and the download.
            val action = @Composable {
                if (model is HoldModelStore.State.Downloading) {
                    val percent = (model.doneBytes * 100 / HoldModel.BYTES).toInt()
                    Text(stringResource(R.string.spray_model_downloading, percent), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(end = 8.dp, bottom = 8.dp))
                } else {
                    TextButton(onClick = onDownload, modifier = Modifier.testTag("spray_model_download")) {
                        Text(stringResource(R.string.spray_model_download))
                    }
                }
            }
            // On a short line (narrow phone, large font) the download is its symbol, and its progress goes under the title.
            val oneLine = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale >= 400
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.spray_model_offer), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                InfoButton(stringResource(R.string.spray_model_title), stringResource(R.string.spray_model_text))
                if (oneLine) {
                    action()
                } else if (model !is HoldModelStore.State.Downloading) {
                    IconButton(onClick = onDownload, modifier = Modifier.testTag("spray_model_download")) {
                        Icon(Icons.Default.Download, contentDescription = stringResource(R.string.spray_model_download))
                    }
                }
            }
            if (!oneLine && model is HoldModelStore.State.Downloading) action()
            if (model == HoldModelStore.State.Failed) {
                Text(
                    stringResource(R.string.spray_model_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(end = 8.dp, bottom = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SuggestionBar(editor: SprayHoldEditorState, viewModel: SprayHoldEditorViewModel, offerModel: Boolean) {
    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("spray_suggestions")) {
        // The card's one button sits in its first line where that is wide enough, so the photo above keeps its room.
        val width = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale
        val acceptInLine = width >= 340
        val accept = @Composable {
            if (editor.visibleSuggestions.isNotEmpty()) {
                Button(
                    onClick = viewModel::acceptSuggestions,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.testTag("spray_suggestions_accept"),
                ) { Text(stringResource(R.string.spray_detect_accept_all)) }
            }
        }
        // The better hold model as one symbol; what it is and its size are read before the download starts.
        var askDownload by remember { mutableStateOf(false) }
        val offer = @Composable {
            if (offerModel) {
                IconButton(onClick = { askDownload = true }, modifier = Modifier.testTag("spray_model_download")) {
                    Icon(Icons.Default.Download, contentDescription = stringResource(R.string.spray_model_offer))
                }
            }
        }
        if (askDownload) {
            SprayConfirmDialog(
                title = stringResource(R.string.spray_model_title),
                text = stringResource(R.string.spray_model_text),
                confirmLabel = stringResource(R.string.spray_model_download),
                onConfirm = { askDownload = false; viewModel.downloadModel() },
                onDismiss = { askDownload = false },
            )
        }
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (width >= 400 || !acceptInLine) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color(0xFFFFB300), modifier = Modifier.padding(end = 8.dp))
                }
                val open = editor.visibleSuggestions.size
                // Everything shown was taken: say so, the slider can still show the less sure ones.
                // A live region: a screen reader hears how many holds the search found (no snackbar says it any more).
                Text(
                    if (open > 0) stringResource(R.string.spray_detect_suggestions, open) else stringResource(R.string.spray_detect_none_open),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (acceptInLine) accept()
                IconButton(onClick = viewModel::dismissSuggestions, modifier = Modifier.testTag("spray_suggestions_dismiss")) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.spray_detect_dismiss))
                }
            }
            // One row for the sensitivity and, while a hold is picked, its size: the same height, so the photo does not move
            // under the finger.
            val selected = editor.selected
            if (selected != null) {
                HoldSizeRow(selected, viewModel)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(48.dp).padding(end = if (offerModel && acceptInLine) 0.dp else 8.dp)) {
                    Text(stringResource(R.string.spray_detect_sensitivity), style = MaterialTheme.typography.labelMedium)
                    // More sensitive = a lower confidence threshold.
                    Slider(
                        value = 1f - editor.threshold,
                        onValueChange = { viewModel.setThreshold(1f - it) },
                        valueRange = 0.05f..0.95f,
                        modifier = Modifier.weight(1f).padding(start = 12.dp).testTag("spray_detect_sensitivity"),
                    )
                    if (acceptInLine) offer()
                }
            }
            // On a short line (narrow phone, large font) the slider keeps the width, and the offer sits beside the button.
            if (!acceptInLine) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { accept() }
                    offer()
                }
            }
        }
    }
}

/** A band sweeping down the photo while the detector looks for holds. */
@Composable
private fun ScanOverlay(tiles: Pair<Int, Int>?, modifier: Modifier) {
    val transition = rememberInfiniteTransition(label = "scan")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart),
        label = "band",
    )
    Box(modifier.testTag("spray_scanning"), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Color.Black.copy(alpha = 0.35f))
            val band = size.height * 0.18f
            val y = -band + (size.height + band) * progress
            drawRect(
                Brush.verticalGradient(listOf(Color.Transparent, Color(0x99FFB300), Color.Transparent), startY = y, endY = y + band),
                topLeft = Offset(0f, y),
                size = Size(size.width, band),
            )
        }
        Card {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.padding(end = 12.dp))
                Text(
                    if (tiles == null) stringResource(R.string.spray_detect_running)
                    else stringResource(R.string.spray_detect_running_progress, tiles.first * 100 / tiles.second),
                )
            }
        }
    }
}
