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

private enum class GenerationMode {
    NONE,
    BLUEPRINT,
    STORY_START,
    STORY_CONTINUE
}

data class VelvetUiState(
    val modelUri: String = "",
    val modelName: String = "No GGUF model loaded",
    val contextLength: Int = 4096,
    val useMmap: Boolean = false,
    val isModelLoading: Boolean = false,
    val isModelLoaded: Boolean = false,
    val isGenerating: Boolean = false,
    val isBuildingBlueprint: Boolean = false,
    val statusMessage: String = "Pick a local .gguf model to begin.",
    val errorMessage: String? = null,
    val selectedFormat: PromptFormat = PromptFormat.CHATML,
    val selectedTone: StoryTone = StoryTone.DARK_OBSESSION,
    val selectedPov: StoryPov = StoryPov.FIRST,
    val selectedPacing: StoryPacing = StoryPacing.WORLD_BUILDER,
    val heatLevel: Int = 8,
    val currentChapter: Int = 1,
    val storyTitle: String = "Untitled Story",
    val premise: String = "",
    val worldBackground: String = "",
    val characters: String = "",
    val chapterPlan: String = "",
    val prefill: String = "",
    val steeringNote: String = "",
    val blueprintPreview: String = "",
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

    private var activeMode: GenerationMode = GenerationMode.NONE
    private val rawGenerationBuffer = StringBuilder()
    private var baseStoryText: String = ""
    private var previousStorySnapshot: String = ""

    init {
        viewModelScope.launch {
            _llmFlow.collect { event ->
                when (event) {
                    is LlamaHelper.LLMEvent.Ongoing -> {
                        if (activeMode == GenerationMode.NONE) return@collect

                        rawGenerationBuffer.append(event.word)
                        val minChars = if (activeMode == GenerationMode.BLUEPRINT) 40 else 80
                        val sanitized = PromptTemplates.sanitizeStreamedText(
                            rawAccumulated = rawGenerationBuffer.toString(),
                            minCharsBeforeStop = minChars
                        )

                        if (activeMode == GenerationMode.BLUEPRINT) {
                            _uiState.update { it.copy(blueprintPreview = sanitized.cleanText) }
                        } else {
                            _uiState.update { it.copy(storyText = baseStoryText + sanitized.cleanText) }
                        }

                        if (sanitized.hitEndStop) {
                            val finishedMode = activeMode
                            val finalRaw = rawGenerationBuffer.toString()
                            stopNativeOnly()
                            finishGeneration(finishedMode, finalRaw, autoStopped = true)
                        }
                    }

                    is LlamaHelper.LLMEvent.Done -> {
                        if (activeMode != GenerationMode.NONE) {
                            finishGeneration(activeMode, rawGenerationBuffer.toString(), autoStopped = false)
                        }
                    }

                    is LlamaHelper.LLMEvent.Error -> {
                        activeMode = GenerationMode.NONE
                        _uiState.update {
                            it.copy(
                                isGenerating = false,
                                isBuildingBlueprint = false,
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

    private fun finishGeneration(mode: GenerationMode, rawText: String, autoStopped: Boolean) {
        activeMode = GenerationMode.NONE

        if (mode == GenerationMode.BLUEPRINT) {
            val blueprint = PromptTemplates.parseBlueprint(rawText)
            _uiState.update { state ->
                state.copy(
                    isGenerating = false,
                    isBuildingBlueprint = false,
                    blueprintPreview = "",
                    worldBackground = blueprint.settingAndBackstory.ifBlank { state.worldBackground },
                    characters = blueprint.characters.ifBlank { state.characters },
                    chapterPlan = blueprint.chapterPlan.ifBlank { state.chapterPlan },
                    statusMessage = "Cast, backstory & 5-chapter plan ready. Review or tap Write Chapter 1."
                )
            }
            return
        }

        val finalClean = PromptTemplates.sanitizeStreamedText(rawText).cleanText.trimEnd()
        _uiState.update {
            it.copy(
                storyText = (baseStoryText + finalClean).trimEnd(),
                isGenerating = false,
                isBuildingBlueprint = false,
                statusMessage = if (autoStopped) {
                    "Chapter ${it.currentChapter} complete. Edit text or tap Next Chapter."
                } else {
                    "Scene ready. Edit text, Continue, or tap Next Chapter."
                }
            )
        }
        autoSaveCurrentStory()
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
        if (uri.isNotBlank()) loadModel(Uri.parse(uri))
    }

    fun generateBlueprint() {
        val state = _uiState.value
        if (!state.isModelLoaded || state.isGenerating) return

        val seedPremise = state.premise.trim()
        if (seedPremise.isEmpty()) {
            _uiState.update {
                it.copy(errorMessage = "Enter a short idea in 'Story Idea / Premise' first, then tap Build Cast & Background.")
            }
            return
        }

        rawGenerationBuffer.clear()
        rawGenerationBuffer.append("===SETTING===\n")
        activeMode = GenerationMode.BLUEPRINT

        val prompt = PromptTemplates.buildBlueprintPrompt(
            format = state.selectedFormat,
            tone = state.selectedTone,
            premise = seedPremise,
            existingCharacters = state.characters
        )

        _uiState.update {
            it.copy(
                isGenerating = true,
                isBuildingBlueprint = true,
                blueprintPreview = "Inventing setting, cast & chapter arc...",
                errorMessage = null,
                statusMessage = "Building world, characters & 5-chapter plan..."
            )
        }

        runPredict(prompt, "Blueprint generation failed.")
    }

    fun startFreshStory() {
        val state = _uiState.value
        if (!state.isModelLoaded || state.isGenerating) return

        if (state.premise.isBlank() && state.worldBackground.isBlank() && state.prefill.isBlank()) {
            _uiState.update {
                it.copy(errorMessage = "Enter a Story Idea / Premise before generating Chapter 1.")
            }
            return
        }

        previousStorySnapshot = state.storyText
        val seedText = state.prefill.trimStart()
        baseStoryText = seedText
        rawGenerationBuffer.clear()
        activeMode = GenerationMode.STORY_START

        val prompt = PromptTemplates.buildChapterStartPrompt(
            format = state.selectedFormat,
            tone = state.selectedTone,
            pov = state.selectedPov,
            pacing = state.selectedPacing,
            heatLevel = state.heatLevel,
            worldBackground = state.worldBackground,
            characters = state.characters,
            chapterPlan = state.chapterPlan,
            premise = state.premise,
            prefill = seedText
        )

        _uiState.update {
            it.copy(
                currentChapter = 1,
                storyText = seedText,
                isGenerating = true,
                isBuildingBlueprint = false,
                errorMessage = null,
                statusMessage = "Writing Chapter 1 (${state.selectedPacing.label})..."
            )
        }

        runPredict(prompt, "Inference failed.")
    }

    fun continueStory(
        overrideDirective: String? = null,
        advanceChapter: Boolean = false
    ) {
        val state = _uiState.value
        if (!state.isModelLoaded || state.isGenerating) return
        if (state.storyText.isBlank()) {
            startFreshStory()
            return
        }

        previousStorySnapshot = state.storyText
        val targetChapter = if (advanceChapter) state.currentChapter + 1 else state.currentChapter
        baseStoryText = if (advanceChapter) {
            state.storyText.trimEnd() + "\n\n"
        } else {
            state.storyText
        }

        rawGenerationBuffer.clear()
        activeMode = GenerationMode.STORY_CONTINUE

        val directive = overrideDirective ?: state.steeringNote
        val prompt = PromptTemplates.buildContinuePrompt(
            format = state.selectedFormat,
            tone = state.selectedTone,
            pov = state.selectedPov,
            pacing = state.selectedPacing,
            heatLevel = state.heatLevel,
            currentChapter = targetChapter,
            advanceChapter = advanceChapter,
            worldBackground = state.worldBackground,
            characters = state.characters,
            chapterPlan = state.chapterPlan,
            premise = state.premise,
            existingStory = state.storyText,
            steeringNote = directive
        )

        _uiState.update {
            it.copy(
                currentChapter = targetChapter,
                storyText = baseStoryText,
                isGenerating = true,
                isBuildingBlueprint = false,
                errorMessage = null,
                statusMessage = when {
                    advanceChapter -> "Writing Chapter $targetChapter..."
                    overrideDirective != null -> "Steering next beat..."
                    else -> "Continuing scene..."
                }
            )
        }

        runPredict(prompt, "Continuation failed.")
    }

    private fun runPredict(prompt: String, fallbackError: String) {
        engineScope.launch {
            runCatching { llamaHelper.predict(prompt) }
                .onFailure { err ->
                    activeMode = GenerationMode.NONE
                    _uiState.update {
                        it.copy(
                            isGenerating = false,
                            isBuildingBlueprint = false,
                            errorMessage = err.message ?: fallbackError,
                            statusMessage = "Engine error."
                        )
                    }
                }
        }
    }

    fun stopGeneration() {
        val prevMode = activeMode
        val snapshotRaw = rawGenerationBuffer.toString()
        stopNativeOnly()
        if (prevMode != GenerationMode.NONE) {
            finishGeneration(prevMode, snapshotRaw, autoStopped = false)
        } else {
            _uiState.update {
                it.copy(isGenerating = false, isBuildingBlueprint = false, statusMessage = "Generation stopped.")
            }
        }
    }

    private fun stopNativeOnly() {
        activeMode = GenerationMode.NONE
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

    fun clearStoryCanvas() {
        if (_uiState.value.isGenerating) return
        previousStorySnapshot = _uiState.value.storyText
        _uiState.update {
            it.copy(
                storyText = "",
                currentChapter = 1,
                statusMessage = "Canvas cleared. Ready for Chapter 1."
            )
        }
    }

    fun updateFormat(format: PromptFormat) = _uiState.update { it.copy(selectedFormat = format) }
    fun updateTone(tone: StoryTone) = _uiState.update { it.copy(selectedTone = tone) }
    fun updatePov(pov: StoryPov) = _uiState.update { it.copy(selectedPov = pov) }
    fun updatePacing(pacing: StoryPacing) = _uiState.update { it.copy(selectedPacing = pacing) }
    fun updateHeat(heat: Int) = _uiState.update { it.copy(heatLevel = heat.coerceIn(1, 10)) }
    fun updateContextLength(ctx: Int) = _uiState.update { it.copy(contextLength = ctx) }
    fun toggleUseMmap(enabled: Boolean) = _uiState.update { it.copy(useMmap = enabled) }
    fun updateTitle(v: String) = _uiState.update { it.copy(storyTitle = v) }
    fun updatePremise(v: String) = _uiState.update { it.copy(premise = v) }
    fun updateWorldBackground(v: String) = _uiState.update { it.copy(worldBackground = v) }
    fun updateCharacters(v: String) = _uiState.update { it.copy(characters = v) }
    fun updateChapterPlan(v: String) = _uiState.update { it.copy(chapterPlan = v) }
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
        if (_uiState.value.pinEnabled) _uiState.update { it.copy(isLocked = true) }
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
        stopNativeOnly()
        invokeNativeIfPresent("release", "unsetModel", "unload")
        engineScope.cancel()
    }
}
