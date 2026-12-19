package com.prayoglens.predict.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prayoglens.predict.metrics.FramePacingMeter
import com.prayoglens.predict.scan.NcertScanResult
import com.prayoglens.predict.ui.anim.CaptionNarrator
import com.prayoglens.predict.ui.anim.QuestionAnimationPlayer
import com.prayoglens.slm.CoachMode

/** The animated, solver-verified explanation of a scanned NCERT question. */
@Composable
internal fun NcertSolvedContent(
    r: NcertScanResult.Solved,
    actions: ScanActions,
    narrator: CaptionNarrator?,
    animate: Boolean,
    onPacing: (FramePacingMeter) -> Unit,
) {
    val s = r.solution
    Text(
        "Solved: ${s.topic.title.lowercase()}.",
        style = MaterialTheme.typography.titleMedium,
        color = LabColors.Ink,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    Text(
        "Read by: ${r.reader.badge}. ${r.readerReason}.",
        style = MaterialTheme.typography.bodyMedium,
        color = LabColors.InkMuted,
    )
    Column(
        Modifier.fillMaxWidth().clipCard(highlight = true, fill = LabColors.Teal).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("ANSWER", style = MaterialTheme.typography.labelLarge, color = LabColors.Ink, modifier = Modifier.semantics { heading() })
        s.answers.forEach { a ->
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                Text(a.label, style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink, modifier = Modifier.weight(1f))
                Text(a.display, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Black), color = LabColors.Ink)
            }
        }
    }
    if (s.disagreements.isNotEmpty()) {
        Text(
            "The reader's first numbers for ${s.disagreements.joinToString(", ") { it.key }} differed from the solver's, so the solver's numbers are shown.",
            style = MaterialTheme.typography.bodyMedium, color = LabColors.Ink,
            modifier = Modifier.fillMaxWidth().clipCard(fill = LabColors.Yellow).padding(12.dp),
        )
    }

    NcertSectionTitle("What is physically happening")
    QuestionAnimationPlayer(r.scene, narrator = narrator, autoplay = animate, onPacing = onPacing)

    NcertSectionTitle("Worked solution")
    Column(Modifier.fillMaxWidth().clipCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        s.steps.forEachIndexed { i, step ->
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text("${i + 1}. ${step.title}", style = MaterialTheme.typography.titleSmall, color = LabColors.Ink)
                Text(step.formula, style = LabType.telemetry.copy(color = LabColors.Ink, fontSize = 14.sp))
                Text(step.working, style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink)
            }
        }
    }

    NcertSectionTitle("Your Intuition vs. Nature")
    Column(Modifier.fillMaxWidth().clipCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(r.explanation.text, style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink)
        Text(
            if (r.explanation.mode == CoachMode.ON_DEVICE_MODEL) r.explanation.badge else "Grounded template — every number comes from the solver",
            style = MaterialTheme.typography.bodySmall, color = LabColors.InkMuted,
        )
        OutlinedButton(
            onClick = { actions.onSpeak(r.explanation.text) },
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Read the explanation aloud" },
        ) { Text("Read aloud") }
    }

    NcertSectionTitle(if (s.solverCheckPassed) "Checked by an independent recomputation ✓" else "Independent check: could not confirm")
    if (s.assumptions.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().clipCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            s.assumptions.forEach { Text("• $it", style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = actions.onBack, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) { Text("Edit question") }
        OutlinedButton(onClick = actions.onScanAnother, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) { Text("New question") }
    }
}

@Composable
private fun NcertSectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = LabColors.Ink, modifier = Modifier.padding(top = 4.dp).semantics { heading() })
}
