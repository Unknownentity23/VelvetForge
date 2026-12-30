package com.velvetforge.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

private val VelvetColors = darkColorScheme(
    primary = Color(0xFFD63864),
    onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFF9C4D6B),
    background = Color(0xFF0E0B11),
    surface = Color(0xFF18131E),
    surfaceVariant = Color(0xFF241C2D),
    onBackground = Color(0xFFF3EAF0),
    onSurface = Color(0xFFF3EAF0),
    onSurfaceVariant = Color(0xFFBBAAB7),
    error = Color(0xFFFF6B6B)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = VelvetColors) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    VelvetForgeApp()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VelvetForgeApp(vm: VelvetViewModel = viewModel()) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var showLibraryDialog by remember { mutableStateOf(false) }
    var showPinDialog by remember { mutableStateOf(false) }
    var mobileTab by remember { mutableIntStateOf(0) }

    val modelPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            vm.loadModel(uri)
        }
    }

    val exportPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) vm.exportStory(uri)
    }

    if (state.isLocked) {
        VaultLockScreen(onUnlock = { vm.unlockWithPin(it) })
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "VelvetForge",
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = state.statusMessage,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                },
                actions = {
                    TextButton(onClick = { modelPicker.launch(arrayOf("*/*")) }) {
                        Text(if (state.isModelLoaded) "Switch GGUF" else "Load GGUF")
                    }
                    TextButton(onClick = { showLibraryDialog = true }) {
                        Text("Vault (${state.savedStories.size})")
                    }
                    TextButton(onClick = { showPinDialog = true }) {
                        Text(if (state.pinEnabled) "PIN On" else "Set PIN")
                    }
                    if (state.pinEnabled) {
                        TextButton(onClick = { vm.lockNow() }) { Text("Lock") }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            val isTabletWide = maxWidth >= 700.dp

            if (isTabletWide) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SceneDirectorPane(
                        state = state,
                        vm = vm,
                        modifier = Modifier
                            .width(390.dp)
                            .fillMaxHeight()
                    )
                    StoryCanvasPane(
                        state = state,
                        vm = vm,
                        onExport = { exportPicker.launch("${state.storyTitle.ifBlank { "story" }}.txt") },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    TabRow(selectedTabIndex = mobileTab) {
                        Tab(selected = mobileTab == 0, onClick = { mobileTab = 0 }, text = { Text("Story Architect") })
                        Tab(selected = mobileTab == 1, onClick = { mobileTab = 1 }, text = { Text("Story Canvas") })
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(10.dp)
                    ) {
                        if (mobileTab == 0) {
                            SceneDirectorPane(state = state, vm = vm, modifier = Modifier.fillMaxSize())
                        } else {
                            StoryCanvasPane(
                                state = state,
                                vm = vm,
                                onExport = { exportPicker.launch("${state.storyTitle.ifBlank { "story" }}.txt") },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }

    if (showLibraryDialog) {
        VaultLibraryDialog(
            stories = state.savedStories,
            onOpen = {
                vm.openStory(it)
                showLibraryDialog = false
            },
            onDelete = { vm.deleteStory(it) },
            onDismiss = { showLibraryDialog = false }
        )
    }

    if (showPinDialog) {
        PinSetupDialog(
            pinEnabled = state.pinEnabled,
            onSavePin = {
                vm.setPin(it)
                showPinDialog = false
            },
            onDismiss = { showPinDialog = false }
        )
    }
}

@Composable
private fun SceneDirectorPane(
    state: VelvetUiState,
    vm: VelvetViewModel,
    modifier: Modifier = Modifier
) {
    var showAdvancedPrefill by remember { mutableStateOf(false) }

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            // Engine Status Banner
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = state.modelName,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 1
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Ctx:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(6.dp))
                        listOf(2048, 4096, 8192).forEach { ctx ->
                            FilterChip(
                                selected = state.contextLength == ctx,
                                onClick = { vm.updateContextLength(ctx) },
                                label = { Text("${ctx / 1024}k", fontSize = 11.sp) },
                                modifier = Modifier.padding(end = 4.dp)
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = state.useMmap,
                                onCheckedChange = { vm.toggleUseMmap(it) }
                            )
                            Text("Use mmap (fallback)", fontSize = 12.sp)
                        }
                        if (state.modelUri.isNotBlank()) {
                            TextButton(onClick = { vm.reloadCurrentModel() }) {
                                Text("Reload", fontSize = 12.sp)
                            }
                        }
                    }
                    if (state.isModelLoading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            if (state.errorMessage != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF3A161E),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = state.errorMessage,
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { vm.clearError() }) { Text("OK") }
                    }
                }
            }

            Text("Model Chat Format", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(PromptFormat.entries) { fmt ->
                    FilterChip(
                        selected = state.selectedFormat == fmt,
                        onClick = { vm.updateFormat(fmt) },
                        label = { Text(fmt.label, fontSize = 12.sp) }
                    )
                }
            }

            Text("Tone & Darkness", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(StoryTone.entries) { tone ->
                    FilterChip(
                        selected = state.selectedTone == tone,
                        onClick = { vm.updateTone(tone) },
                        label = { Text(tone.label, fontSize = 12.sp) }
                    )
                }
            }

            Text("Pacing (Controls Worldbuilding)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(StoryPacing.entries) { pace ->
                    FilterChip(
                        selected = state.selectedPacing == pace,
                        onClick = { vm.updatePacing(pace) },
                        label = { Text(pace.label, fontSize = 12.sp) }
                    )
                }
            }

            Text("Point of View", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StoryPov.entries.forEach { pov ->
                    FilterChip(
                        selected = state.selectedPov == pov,
                        onClick = { vm.updatePov(pov) },
                        label = { Text(pov.label, fontSize = 12.sp) }
                    )
                }
            }

            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Intensity Level", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text("${state.heatLevel} / 10", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = state.heatLevel.toFloat(),
                    onValueChange = { vm.updateHeat(it.toInt()) },
                    valueRange = 1f..10f,
                    steps = 8
                )
            }

            OutlinedTextField(
                value = state.storyTitle,
                onValueChange = { vm.updateTitle(it) },
                label = { Text("Story Title") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = state.premise,
                onValueChange = { vm.updatePremise(it) },
                label = { Text("1. Story Idea / Premise (Put your prompt here)") },
                placeholder = { Text("Give a 1-2 sentence idea or scenario—the AI will expand it into a full multi-chapter story.") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth()
            )

            // Auto-Build World / Cast / Chapter Plan button
            if (state.isBuildingBlueprint) {
                Button(
                    onClick = { vm.stopGeneration() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Stop Building Blueprint")
                }
                if (state.blueprintPreview.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = state.blueprintPreview,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(8.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                FilledTonalButton(
                    onClick = { vm.generateBlueprint() },
                    enabled = state.isModelLoaded && !state.isGenerating,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Auto-Build Cast, Backstory & Chapters")
                }
            }

            OutlinedTextField(
                value = state.worldBackground,
                onValueChange = { vm.updateWorldBackground(it) },
                label = { Text("Setting & Backstory (Auto-filled or editable)") },
                placeholder = { Text("Location, weather, history, why they are here...") },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = state.characters,
                onValueChange = { vm.updateCharacters(it) },
                label = { Text("Characters & Dynamics (Auto-filled or editable)") },
                placeholder = { Text("Names, ages, traits, tension between them...") },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = state.chapterPlan,
                onValueChange = { vm.updateChapterPlan(it) },
                label = { Text("Chapter Plan / Arc (Auto-filled or editable)") },
                placeholder = { Text("Chapter 1 setup → Chapter 2 buildup → Chapter 3 turning point...") },
                minLines = 2,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth()
            )

            // Hidden by default so users don't accidentally paste their prompt into Opening Prefill
            TextButton(onClick = { showAdvancedPrefill = !showAdvancedPrefill }) {
                Text(
                    if (showAdvancedPrefill) "Hide Custom First Sentence (Advanced)"
                    else "Advanced: Custom First Sentence (Optional)"
                )
            }
            if (showAdvancedPrefill) {
                OutlinedTextField(
                    value = state.prefill,
                    onValueChange = { vm.updatePrefill(it) },
                    label = { Text("Exact Opening Sentence of Story Prose") },
                    supportingText = {
                        Text("Leave blank so the AI writes the opening itself. Do NOT paste your plot prompt here.")
                    },
                    placeholder = { Text("e.g. Rain hammered the attic skylight as the lights cut out...") },
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Button(
                onClick = { vm.startFreshStory() },
                enabled = state.isModelLoaded && !state.isGenerating,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("2. Write Chapter 1")
            }
        }
    }
}

@Composable
private fun StoryCanvasPane(
    state: VelvetUiState,
    vm: VelvetViewModel,
    onExport: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = state.storyTitle.ifBlank { "Untitled Story" },
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                    Text(
                        text = "Chapter ${state.currentChapter} · ${state.selectedPacing.label} · ${state.selectedPov.label}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { vm.clearStoryCanvas() }, enabled = !state.isGenerating) {
                        Text("Clear", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = { vm.undoLastGeneration() }, enabled = !state.isGenerating) {
                        Text("Undo", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = { vm.saveCurrentStory() }) {
                        Text("Save", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = onExport, enabled = state.storyText.isNotBlank()) {
                        Text("Export", fontSize = 12.sp)
                    }
                }
            }

            if (state.isGenerating) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            OutlinedTextField(
                value = state.storyText,
                onValueChange = { vm.updateStoryText(it) },
                placeholder = {
                    Text(
                        "Put your story idea in the left pane -> tap 'Auto-Build Cast, Backstory & Chapters' (optional) -> tap 'Write Chapter 1'.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                textStyle = LocalTextStyle.current.copy(
                    fontFamily = FontFamily.Serif,
                    fontSize = 17.sp,
                    lineHeight = 27.sp
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )

            OutlinedTextField(
                value = state.steeringNote,
                onValueChange = { vm.updateSteeringNote(it) },
                label = { Text("Optional Steering Direction for Next Beat") },
                placeholder = { Text("e.g. Introduce a new visitor, reveal a secret from their past...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    if (state.isGenerating && !state.isBuildingBlueprint) {
                        Button(
                            onClick = { vm.stopGeneration() },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E))
                        ) {
                            Text("Stop")
                        }
                    } else {
                        Button(
                            onClick = { vm.continueStory(advanceChapter = false) },
                            enabled = state.isModelLoaded && !state.isGenerating
                        ) {
                            Text("Continue Scene")
                        }
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = { vm.continueStory(advanceChapter = true) },
                        enabled = state.isModelLoaded && !state.isGenerating && state.storyText.isNotBlank()
                    ) {
                        Text("Next Chapter (${state.currentChapter + 1})")
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = {
                            vm.continueStory(
                                overrideDirective = "Slow down and deepen the scene: flesh out the setting, add backstory details, introduce a subtle complication or side character reference, and linger on body language and tension.",
                                advanceChapter = false
                            )
                        },
                        enabled = state.isModelLoaded && !state.isGenerating && state.storyText.isNotBlank()
                    ) {
                        Text("Add Depth & Backstory")
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = {
                            vm.continueStory(
                                overrideDirective = "Introduce a dark psychological twist, secret reveal, or unexpected power shift that raises the stakes.",
                                advanceChapter = false
                            )
                        },
                        enabled = state.isModelLoaded && !state.isGenerating && state.storyText.isNotBlank()
                    ) {
                        Text("Dark Twist")
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = {
                            vm.continueStory(
                                overrideDirective = "Escalate the physical intensity and intimacy naturally from this exact moment.",
                                advanceChapter = false
                            )
                        },
                        enabled = state.isModelLoaded && !state.isGenerating && state.storyText.isNotBlank()
                    ) {
                        Text("Turn Up Heat")
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = {
                            vm.continueStory(
                                overrideDirective = "Focus on sharp, revealing dialogue and subtext between the characters.",
                                advanceChapter = false
                            )
                        },
                        enabled = state.isModelLoaded && !state.isGenerating && state.storyText.isNotBlank()
                    ) {
                        Text("More Dialogue")
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultLibraryDialog(
    stories: List<SavedStory>,
    onOpen: (SavedStory) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Private Story Vault") },
        text = {
            if (stories.isEmpty()) {
                Text("No saved stories yet.")
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(stories, key = { it.fileName }) { story ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(story.title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Text(
                                        story.preview,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2
                                    )
                                }
                                TextButton(onClick = { onOpen(story) }) { Text("Open") }
                                TextButton(onClick = { onDelete(story.fileName) }) {
                                    Text("Del", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun PinSetupDialog(
    pinEnabled: Boolean,
    onSavePin: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pinInput by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Vault Privacy PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Enter a 4-digit PIN to lock VelvetForge on launch, or leave blank to disable.")
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { pinInput = it.filter(Char::isDigit).take(4) },
                    label = { Text("4-Digit PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSavePin(pinInput) }) {
                Text(if (pinInput.isEmpty() && pinEnabled) "Disable PIN" else "Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun VaultLockScreen(onUnlock: (String) -> Boolean) {
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier.width(320.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("VelvetForge Locked", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        pin = it.filter(Char::isDigit).take(4)
                        wrong = false
                        if (pin.length == 4 && !onUnlock(pin)) {
                            wrong = true
                            pin = ""
                        }
                    },
                    label = { Text("Enter 4-Digit PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    isError = wrong
                )
                if (wrong) {
                    Text("Incorrect PIN", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
            }
        }
    }
}
