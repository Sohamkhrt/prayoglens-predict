package com.prayoglens.predict.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.predict.scan.ScanStage
import com.prayoglens.predict.scan.ScanUiState
import com.prayoglens.slm.CoachReply
import com.prayoglens.textbook.Goal
import com.prayoglens.textbook.ParseStatus
import com.prayoglens.textbook.Quantity
import com.prayoglens.textbook.SolutionMode
import com.prayoglens.textbook.TextbookSolution
import com.prayoglens.predict.metrics.FramePacingMeter
import com.prayoglens.predict.ui.anim.CaptionNarrator
import java.util.Locale

/** Sample questions so the flow can be tried without a textbook (they are in the shared test corpus). */
internal val SAMPLE_QUESTIONS = listOf(
    "Bounce" to "A ball is dropped from a height of 2 m. If the coefficient of restitution is 0.8, find the height to which it rises after the third bounce.",
    "Pendulum" to "A pendulum bob of mass 200 g hangs from a string 50 cm long. It is pulled aside to 60° and released. Find the speed of the bob at the lowest point.",
    "Damping" to "The amplitude of a pendulum of length 1.2 m decreases from 10° to 5° in 20 s. Find the damping constant.",
)

/** What the host provides: photo capture is Android-only, everything else goes to the controller. */
data class ScanActions(
    val onTakePhoto: () -> Unit,
    val onPickPhoto: () -> Unit,
    val onSubmitText: (String) -> Unit,
    val onEditText: (String) -> Unit,
    val onExperiment: (ExperimentType) -> Unit,
    val onGoal: (Goal) -> Unit,
    val onField: (Quantity, String) -> Unit,
    val onSolve: () -> Unit,
    val onBack: () -> Unit,
    val onClose: () -> Unit,
    val onScanAnother: () -> Unit,
    val onTryInLab: (ExperimentType) -> Unit,
    val onSpeak: (String) -> Unit,
)

/** Hosts the scan flow inside the app: permission, system camera, photo picker, back handling. */
@Composable
fun ScanFlow(
    state: ScanUiState,
    newPhotoUri: () -> Uri,
    onPhoto: (Uri) -> Unit,
    actions: ScanActions,
    narrator: CaptionNarrator? = null,
    onPacing: (FramePacingMeter) -> Unit = {},
) {
    val context = LocalContext.current
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val uri = pendingUri
        if (saved && uri != null) onPhoto(uri) else note = "No photo was taken. You can try again or type the question."
    }
    fun launchCamera() {
        val uri = newPhotoUri()
        pendingUri = uri
        runCatching { takePicture.launch(uri) }.onFailure { note = "No camera app is available. Choose a photo or type the question instead." }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchCamera() else note = "The camera is off for this app. Choose a photo from the gallery or type the question instead."
    }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onPhoto(uri)
    }
    BackHandler(enabled = state.stage != ScanStage.CLOSED) { actions.onBack() }

    val hosted = actions.copy(
        onTakePhoto = {
            note = null
            // The app declares CAMERA, so Android requires it to be granted before the system camera opens.
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                launchCamera()
            } else {
                cameraPermission.launch(Manifest.permission.CAMERA)
            }
        },
        onPickPhoto = {
            note = null
            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
    )
    ScanScreen(state, hosted, note, narrator = narrator, onPacing = onPacing)
}

/** The scan screens themselves (no Android launchers), so they render in screenshot tests. */
@Composable
fun ScanScreen(
    state: ScanUiState,
    actions: ScanActions,
    note: String? = null,
    animate: Boolean = true,
    narrator: CaptionNarrator? = null,
    onPacing: (FramePacingMeter) -> Unit = {},
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "SCAN A QUESTION",
                style = LabType.poster.copy(fontSize = 34.sp, lineHeight = 36.sp),
                color = LabColors.Ink,
                modifier = Modifier.weight(1f).semantics { heading(); contentDescription = "Scan a question" },
            )
            TextButton(onClick = actions.onClose, modifier = Modifier.heightIn(min = 48.dp)) { Text("Close") }
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            note?.let { Notice(it) }
            when (state.stage) {
                ScanStage.CLOSED, ScanStage.START -> StartContent(actions)
                ScanStage.READING -> Busy("Reading the question on this phone. Nothing is uploaded.")
                ScanStage.UNDERSTANDING -> Busy("Understanding the question on this phone. Nothing is uploaded.")
                ScanStage.REVIEW -> ReviewContent(state, actions)
                ScanStage.SOLVING -> Busy("Solving with the lab's physics engine…")
                ScanStage.SOLVED -> state.ncert?.let { NcertSolvedContent(it, actions, narrator, animate, onPacing) }
                    ?: state.solution?.let { SolvedContent(state, it, actions, animate) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun Notice(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = LabColors.Ink,
        modifier = Modifier.fillMaxWidth().clipCard(highlight = true, fill = LabColors.Yellow).padding(14.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun Busy(text: String) {
    Column(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        CircularProgressIndicator(color = LabColors.Ink)
        Text(text, style = MaterialTheme.typography.titleMedium, color = LabColors.Ink, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

// ------------------------------------------------------------------ START

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun StartContent(actions: ScanActions) {
    var typed by rememberSaveable { mutableStateOf("") }
    Text(
        "Photograph a ball-bounce or pendulum problem from your book. It is read on this phone, offline, and solved by " +
            "the same physics engine as the lab: you get the answer, a moving diagram and what it means.",
        style = MaterialTheme.typography.bodyLarge,
        color = LabColors.InkMuted,
    )
    PrimaryButton("Take a photo of the question", onClick = actions.onTakePhoto)
    OutlinedButton(onClick = actions.onPickPhoto, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Choose a photo from the gallery") }
    Text("Or type it", style = MaterialTheme.typography.titleMedium, color = LabColors.Ink, modifier = Modifier.semantics { heading() })
    OutlinedTextField(
        value = typed,
        onValueChange = { typed = it },
        label = { Text("Type or paste the question") },
        minLines = 3,
        modifier = Modifier.fillMaxWidth(),
        colors = inkFieldColors(),
    )
    PrimaryButton("Solve this question", enabled = typed.isNotBlank()) { actions.onSubmitText(typed) }
    Text("Or try a sample", style = MaterialTheme.typography.titleMedium, color = LabColors.Ink)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SAMPLE_QUESTIONS.forEach { (name, q) ->
            OutlinedButton(
                onClick = { typed = q; actions.onSubmitText(q) },
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Sample $name question: $q" },
            ) { Text(name) }
        }
    }
    InfoCard(
        "What it can solve",
        "Ball bounce: rebound heights, restitution, energy lost, impact speed, total distance and time, bounces until a height. " +
            "Pendulum: period, frequency, length, g, speed and height of the swing, energy, damping. Other topics are named honestly and not guessed.",
    )
}

// ------------------------------------------------------------------ REVIEW

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ReviewContent(state: ScanUiState, actions: ScanActions) {
    val parsed = state.parsed
    state.message?.let { Notice(it) }
    if (state.fromPhoto && parsed != null) {
        val pct = (parsed.ocrConfidence * 100).toInt()
        Text(
            "Read on this phone · text confidence $pct%" + if (parsed.ocrConfidence < 0.6) ". Please check it carefully." else "",
            style = MaterialTheme.typography.bodyMedium,
            color = LabColors.Ink,
        )
    }
    parsed?.notes?.filter { it != state.message }?.forEach {
        Text("• $it", style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink)
    }
    OutlinedTextField(
        value = state.text,
        onValueChange = actions.onEditText,
        label = { Text(if (state.fromPhoto) "Text read from the photo (edit if needed)" else "Your question") },
        minLines = 3,
        modifier = Modifier.fillMaxWidth(),
        colors = inkFieldColors(),
    )
    OutlinedButton(onClick = { actions.onSubmitText(state.text) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Read this text again") }

    Text("Experiment", style = MaterialTheme.typography.titleMedium, color = LabColors.Ink, modifier = Modifier.semantics { heading() })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(ExperimentType.BALL_BOUNCE to "Ball bounce", ExperimentType.DAMPED_PENDULUM to "Pendulum").forEach { (type, name) ->
            FilterChip(
                selected = state.experiment == type,
                onClick = { actions.onExperiment(type) },
                label = { Text(name) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
    val type = state.experiment ?: return
    Text("What to find", style = MaterialTheme.typography.titleMedium, color = LabColors.Ink, modifier = Modifier.semantics { heading() })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Goal.entries.filter { it.experiment == type }.forEach { g ->
            FilterChip(selected = g in state.goals, onClick = { actions.onGoal(g) }, label = { Text(g.title) }, modifier = Modifier.heightIn(min = 48.dp))
        }
    }
    Text("Values", style = MaterialTheme.typography.titleMedium, color = LabColors.Ink, modifier = Modifier.semantics { heading() })
    var showAll by rememberSaveable { mutableStateOf(false) }
    val needed = state.goals.flatMap { it.requires }.toSet()
    val all = Quantity.entries.filter { it.experiment == null || it.experiment == type }
    val shown = if (showAll) all else all.filter { it in state.fields.keys || it in needed }
    shown.forEach { q -> ValueField(q, state, actions) }
    TextButton(onClick = { showAll = !showAll }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(if (showAll) "Show fewer values" else "Add another value")
    }
    val solveLabel = when {
        state.goals.isEmpty() -> "Explain these values"
        state.parsed?.status != ParseStatus.READY -> "Show what these values give so far"
        else -> "Solve"
    }
    PrimaryButton(solveLabel, enabled = state.canSolve, onClick = actions.onSolve)
    if (!state.canSolve) {
        val need = if (type == ExperimentType.BALL_BOUNCE) "the drop height" else "the string length (or the period)"
        Text("Add $need to solve.", style = MaterialTheme.typography.bodyMedium, color = LabColors.Ink)
    }
}

@Composable
private fun ValueField(q: Quantity, state: ScanUiState, actions: ScanActions) {
    val raw = state.fields[q] ?: ""
    val value = raw.trim().replace(',', '.').toDoubleOrNull()
    val invalid = raw.isNotBlank() && (value == null || !q.isValid(value))
    val source = state.parsed?.knowns?.firstOrNull { it.quantity == q }?.source
    val unit = if (q.unit.isEmpty()) "" else " (${q.unit})"
    OutlinedTextField(
        value = raw,
        onValueChange = { actions.onField(q, it) },
        label = { Text(q.label + unit) },
        singleLine = true,
        isError = invalid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        supportingText = {
            Text(
                when {
                    invalid -> "This doesn't look like a usable value."
                    source != null -> "From: $source"
                    raw.isBlank() && q == Quantity.GRAVITY -> "Leave empty to use 9.8 m/s²."
                    raw.isBlank() -> "Not in the question yet."
                    else -> ""
                },
            )
        },
        modifier = Modifier.fillMaxWidth(),
        colors = inkFieldColors(),
    )
}

@Composable
private fun inkFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = LabColors.Ink,
    unfocusedTextColor = LabColors.Ink,
    focusedBorderColor = LabColors.Ink,
    unfocusedBorderColor = LabColors.Ink,
    focusedLabelColor = LabColors.Ink,
    unfocusedLabelColor = LabColors.InkMuted,
    focusedSupportingTextColor = LabColors.InkMuted,
    unfocusedSupportingTextColor = LabColors.InkMuted,
    cursorColor = LabColors.Ink,
)

// ------------------------------------------------------------------ SOLVED

@Composable
private fun SolvedContent(state: ScanUiState, s: TextbookSolution, actions: ScanActions, animate: Boolean) {
    val matched = s.mode == SolutionMode.MATCHED
    Text(
        if (matched) "Matched a solved problem type: ${s.goals.joinToString(", ") { it.title.lowercase(Locale.ROOT) }}."
        else "This is not one of the solved problem types yet, so here is a tutor walkthrough of what these values mean.",
        style = MaterialTheme.typography.titleMedium,
        color = LabColors.Ink,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )

    val headline = s.answers.ifEmpty { s.extras.take(4) }
    Column(
        Modifier.fillMaxWidth().clipCard(highlight = true, fill = LabColors.experiment(s.experiment)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(if (s.answers.isEmpty()) "WHAT THESE VALUES GIVE" else "ANSWER", style = MaterialTheme.typography.labelLarge, color = LabColors.Ink, modifier = Modifier.semantics { heading() })
        headline.forEach { a ->
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                Text(a.label, style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink, modifier = Modifier.weight(1f))
                Text(a.display, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Black), color = LabColors.Ink)
            }
        }
    }

    SectionTitle("Simulation and diagram")
    ScanSimulation(s, autoplay = animate)
    SectionTitle("Graph over time")
    ScanGraph(s)

    if (s.steps.isNotEmpty()) {
        SectionTitle("Worked solution")
        Column(Modifier.fillMaxWidth().clipCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            s.steps.forEachIndexed { i, step ->
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Text("${i + 1}. ${step.title}", style = MaterialTheme.typography.titleSmall, color = LabColors.Ink)
                    Text(step.formula, style = LabType.telemetry.copy(color = LabColors.Ink, fontSize = 14.sp))
                    Text(step.working, style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink)
                }
            }
        }
    }

    SectionTitle("Your Intuition vs. Nature")
    IntuitionCard(state.coach, actions)

    SectionTitle(if (s.check.passed) "Checked by the lab's solvers ✓" else "Lab solver check: could not confirm")
    Column(Modifier.fillMaxWidth().clipCard(fill = if (s.check.passed) null else LabColors.Yellow).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "The same solvers that measure your real experiments were run on a simulated recording of this problem.",
            style = MaterialTheme.typography.bodyMedium, color = LabColors.InkMuted,
        )
        s.check.lines.forEach { Text("• $it", style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink) }
    }

    val others = if (s.answers.isEmpty()) s.extras.drop(4) else s.extras
    if (others.isNotEmpty()) {
        SectionTitle("Also worth knowing")
        Column(Modifier.fillMaxWidth().clipCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            others.forEach { Text("${it.label}: ${it.display}", style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink) }
        }
    }
    if (s.assumptions.isNotEmpty()) {
        SectionTitle("Assumptions")
        Column(Modifier.fillMaxWidth().clipCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            s.assumptions.forEach { Text("• $it", style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink) }
        }
    }

    PrimaryButton(if (s.experiment == ExperimentType.BALL_BOUNCE) "Try it in the Ball bounce lab" else "Try it in the Pendulum lab") { actions.onTryInLab(s.experiment) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = actions.onBack, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) { Text("Edit values") }
        OutlinedButton(onClick = actions.onScanAnother, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) { Text("New question") }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = LabColors.Ink, modifier = Modifier.padding(top = 4.dp).semantics { heading() })
}

@Composable
private fun IntuitionCard(reply: CoachReply?, actions: ScanActions) {
    Column(Modifier.fillMaxWidth().clipCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (reply == null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(color = LabColors.Ink, modifier = Modifier.heightIn(max = 24.dp))
                Text("The coach is writing…", style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink)
            }
            return
        }
        Text(reply.text, style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Text(reply.badge, style = MaterialTheme.typography.labelMedium, color = LabColors.InkMuted)
        OutlinedButton(onClick = { actions.onSpeak(reply.text) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Read aloud") }
    }
}
