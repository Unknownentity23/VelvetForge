package com.velvetforge.app

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.nehuatl.llamacpp.LlamaHelper

data class VelvetUiState(
    val modelUri: String = "",
    val modelName: String = "No GGUF model loaded",
    val contextLength: Int = 4096,
    val useMmap: Boolean = false,
    val isModelLoading: Boolean = false,
    val isModelLoaded: Boolean = false,
    val isGenerating: Boolean = false,
    val statusMessage: String = "Pick a local .gguf model to begin.",
    val errorMessage: String? = null,
    val selectedFormat: PromptFormat = PromptFormat.CHATML,
    val selectedTone: StoryTone = StoryTone.DARK_OBSESSION,
    val selectedPov: StoryPov = StoryPov.FIRST,
    val heatLevel: Int = 9,
    val storyTitle: String = "Midnight Confession",
    val characters: String = "",
    val premise: String = "",
    val prefill: String = "",
    val steeringNote: String = "",
    val storyText: String = "",
    val savedStories: List<SavedStory> = emptyList(),
    val pinEnabled: Boolean = false,
    val isLocked: Boolean = false
)

class VelvetViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefs = appContext.getSharedPreferences("velvet_prefs", Context.MODE_PRIVATE)
    private val storage = StoryStorage(appContext)
    private val engineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _llmFlow = MutableSharedFlow<LlamaHelper.LLMEvent>(
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val llamaHelper by lazy {
        LlamaHelper(appContext.contentResolver, engineScope, _llmFlow)
    }

    private val _uiState = MutableStateFlow(
        VelvetUiState(
            savedStories = storage.listStories(),
            pinEnabled = !prefs.getString("pin_code", null).isNullOrEmpty(),
            isLocked = !prefs.getString("pin_code", null).isNullOrEmpty()
        )
    )
    val uiState: StateFlow<VelvetUiState> = _uiState.asStateFlow()

    // Track undo snapshot for "Undo Last Generation"
    private var previousStorySnapshot: String = ""

    init {
        viewModelScope.launch {
            _llmFlow.collect { event ->
                when (event) {
                    is LlamaHelper.LLMEvent.Ongoing -> {
                        if (_uiState.value.isGenerating) {
                            val clean = PromptTemplates.stripStopTokens(event.word)
                            if (clean.isNotEmpty()) {
                                _uiState.update { state ->
                                    state.copy(storyText = state.storyText + clean)
                                }
                            }
                        }
                    }

                    is LlamaHelper.LLMEvent.Done -> {
                        _uiState.update {
                            it.copy(
                                isGenerating = false,
                                statusMessage = "Scene ready. Edit text or hit Continue."
                            )
                        }
                        autoSaveCurrentStory()
                    }

                    is LlamaHelper.LLMEvent.Error -> {
                        _uiState.update {
                            it.copy(
                                isGenerating = false,
                                isModelLoading = false,
                                errorMessage = event.toString(),
                                statusMessage = "Engine error occurred."
                            )
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    fun loadModel(uri: Uri) {
        val displayName = resolveFileName(uri) ?: "Local Model.gguf"
        val uriString = uri.toString()
        val ctxLen = _uiState.value.contextLength
        val mmap = _uiState.value.useMmap

        _uiState.update {
            it.copy(
                modelUri = uriString,
                modelName = displayName,
                isModelLoading = true,
                isModelLoaded = false,
                errorMessage = null,
                statusMessage = "Loading $displayName (ctx=$ctxLen, mmap=$mmap)..."
            )
        }

        engineScope.launch {
            runCatching {
                llamaHelper.load(
                    path = uriString,
                    contextLength = ctxLen,
                    useMmap = mmap,
                    loaded = {
                        _uiState.update {
                            it.copy(
                                isModelLoading = false,
                                isModelLoaded = true,
                                errorMessage = null,
                                statusMessage = "Loaded $displayName — Ready offline."
                            )
                        }
                    },
                    failed = { reason ->
                        _uiState.update {
                            it.copy(
                                isModelLoading = false,
                                isModelLoaded = false,
                                errorMessage = "Load failed: $reason. Try toggling Use mmap or lowering Context.",
                                statusMessage = "Failed to load model."
                            )
                        }
                    }
                )
            }.onFailure { throwable ->
                _uiState.update {
                    it.copy(
                        isModelLoading = false,
                        isModelLoaded = false,
                        errorMessage = throwable.message ?: "Unknown load exception.",
                        statusMessage = "Failed to load model."
                    )
                }
            }
        }
    }

    fun reloadCurrentModel() {
        val uri = _uiState.value.modelUri
        if (uri.isNotBlank()) {
            loadModel(Uri.parse(uri))
        }
    }

    fun startFreshStory() {
        val state = _uiState.value
        if (!state.isModelLoaded || state.isGenerating) return

        previousStorySnapshot = state.storyText
        val seedText = state.prefill.trimStart()
        val prompt = PromptTemplates.buildStartPrompt(
            format = state.selectedFormat,
            tone = state.selectedTone,
            pov = state.selectedPov,
            heatLevel = state.heatLevel,
            premise = state.premise,
            characters = state.characters,
            prefill = seedText
        )

        _uiState.update {
            it.copy(
                storyText = seedText,
                isGenerating = true,
                errorMessage = null,
                statusMessage = "Generating opening scene..."
            )
        }

        engineScope.launch {
            runCatching { llamaHelper.predict(prompt) }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isGenerating = false,
                            errorMessage = err.message ?: "Inference failed."
                        )
                    }
                }
        }
    }

    fun continueStory(overrideDirective: String? = null) {
        val state = _uiState.value
        if (!state.isModelLoaded || state.isGenerating) return
        if (state.storyText.isBlank()) {
            startFreshStory()
            return
        }

        previousStorySnapshot = state.storyText
        val directive = overrideDirective ?: state.steeringNote
        val prompt = PromptTemplates.buildContinuePrompt(
            format = state.selectedFormat,
            tone = state.selectedTone,
            pov = state.selectedPov,
            heatLevel = state.heatLevel,
            premise = state.premise,
            characters = state.characters,
            existingStory = state.storyText,
            steeringNote = directive
        )

        _uiState.update {
            it.copy(
                isGenerating = true,
                errorMessage = null,
                statusMessage = if (overrideDirective != null) "Steering next beat..." else "Continuing scene..."
            )
        }

        engineScope.launch {
            runCatching { llamaHelper.predict(prompt) }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isGenerating = false,
                            errorMessage = err.message ?: "Continuation failed."
                        )
                    }
                }
        }
    }

    fun stopGeneration() {
        _uiState.update {
            it.copy(
                isGenerating = false,
                statusMessage = "Generation stopped."
            )
        }
        engineScope.launch {
            invokeNativeIfPresent("abort", "stopPrediction", "stop")
        }
    }

    fun undoLastGeneration() {
        if (previousStorySnapshot.isNotEmpty() && !_uiState.value.isGenerating) {
            _uiState.update {
                it.copy(
                    storyText = previousStorySnapshot,
                    statusMessage = "Reverted to previous snapshot."
                )
            }
        }
    }

    fun updateFormat(format: PromptFormat) = _uiState.update { it.copy(selectedFormat = format) }
    fun updateTone(tone: StoryTone) = _uiState.update { it.copy(selectedTone = tone) }
    fun updatePov(pov: StoryPov) = _uiState.update { it.copy(selectedPov = pov) }
    fun updateHeat(heat: Int) = _uiState.update { it.copy(heatLevel = heat.coerceIn(1, 10)) }
    fun updateContextLength(ctx: Int) = _uiState.update { it.copy(contextLength = ctx) }
    fun toggleUseMmap(enabled: Boolean) = _uiState.update { it.copy(useMmap = enabled) }
    fun updateTitle(v: String) = _uiState.update { it.copy(storyTitle = v) }
    fun updateCharacters(v: String) = _uiState.update { it.copy(characters = v) }
    fun updatePremise(v: String) = _uiState.update { it.copy(premise = v) }
    fun updatePrefill(v: String) = _uiState.update { it.copy(prefill = v) }
    fun updateSteeringNote(v: String) = _uiState.update { it.copy(steeringNote = v) }
    fun updateStoryText(v: String) = _uiState.update { it.copy(storyText = v) }
    fun clearError() = _uiState.update { it.copy(errorMessage = null) }

    fun saveCurrentStory() {
        val state = _uiState.value
        if (state.storyText.isBlank()) return
        storage.saveStory(state.storyTitle, state.storyText)
        _uiState.update {
            it.copy(
                savedStories = storage.listStories(),
                statusMessage = "Saved '${state.storyTitle}' to private vault."
            )
        }
    }

    private fun autoSaveCurrentStory() {
        val state = _uiState.value
        if (state.storyText.isNotBlank()) {
            storage.saveStory(state.storyTitle, state.storyText)
            _uiState.update { it.copy(savedStories = storage.listStories()) }
        }
    }

    fun openStory(story: SavedStory) {
        _uiState.update {
            it.copy(
                storyTitle = story.title,
                storyText = story.content,
                statusMessage = "Opened '${story.title}'."
            )
        }
    }

    fun deleteStory(fileName: String) {
        storage.deleteStory(fileName)
        _uiState.update {
            it.copy(
                savedStories = storage.listStories(),
                statusMessage = "Story deleted."
            )
        }
    }

    fun exportStory(uri: Uri) {
        val ok = storage.exportToUri(appContext.contentResolver, uri, _uiState.value.storyText)
        _uiState.update {
            it.copy(statusMessage = if (ok) "Exported .txt file." else "Export failed.")
        }
    }

    fun setPin(newPin: String) {
        val clean = newPin.filter { it.isDigit() }.take(4)
        if (clean.length == 4) {
            prefs.edit().putString("pin_code", clean).apply()
            _uiState.update { it.copy(pinEnabled = true, statusMessage = "Vault PIN enabled.") }
        } else if (clean.isEmpty()) {
            prefs.edit().remove("pin_code").apply()
            _uiState.update { it.copy(pinEnabled = false, isLocked = false, statusMessage = "Vault PIN disabled.") }
        }
    }

    fun unlockWithPin(attempt: String): Boolean {
        val saved = prefs.getString("pin_code", null)
        return if (saved == attempt) {
            _uiState.update { it.copy(isLocked = false) }
            true
        } else {
            false
        }
    }

    fun lockNow() {
        if (_uiState.value.pinEnabled) {
            _uiState.update { it.copy(isLocked = true) }
        }
    }

    private fun resolveFileName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        }.getOrNull()
    }

    private fun invokeNativeIfPresent(vararg names: String) {
        runCatching {
            val method = llamaHelper.javaClass.methods.firstOrNull {
                it.name in names && it.parameterCount == 0
            }
            method?.invoke(llamaHelper)
        }
    }

    override fun onCleared() {
        super.onCleared()
        invokeNativeIfPresent("abort", "stopPrediction", "stop")
        invokeNativeIfPresent("release", "unsetModel", "unload")
        engineScope.cancel()
    }
}
