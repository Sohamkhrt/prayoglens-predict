package com.prayoglens.predict

import com.prayoglens.predict.scan.ScanStage
import com.prayoglens.predict.scan.ScanUiState
import com.prayoglens.predict.ui.ScanActions
import com.prayoglens.slm.CoachLanguage
import com.prayoglens.slm.GroundedDeterministicCoach
import com.prayoglens.textbook.QuestionParser
import com.prayoglens.textbook.TextbookSolver

/** Real parser + solver + template coach output, as the scan screens show them. */
object ScanTestSupport {
    val noActions = ScanActions(
        onTakePhoto = {}, onPickPhoto = {}, onSubmitText = {}, onEditText = {}, onExperiment = {}, onGoal = {},
        onField = { _, _ -> }, onSolve = {}, onBack = {}, onClose = {}, onScanAnother = {}, onTryInLab = {}, onSpeak = {},
    )

    fun solved(text: String, fromPhoto: Boolean = true, ocrConfidence: Double = 0.94): ScanUiState {
        val parsed = QuestionParser.parse(text, ocrConfidence)
        val solution = TextbookSolver().solve(parsed)!!
        return ScanUiState(
            stage = ScanStage.SOLVED,
            text = parsed.text,
            fromPhoto = fromPhoto,
            parsed = parsed,
            experiment = parsed.experiment,
            goals = parsed.goals,
            fields = parsed.knowns.associate { it.quantity to com.prayoglens.predict.scan.ScanController.fieldText(it.value) },
            solution = solution,
            coach = GroundedDeterministicCoach { 0L }.coach(solution.payload, CoachLanguage.ENGLISH),
        )
    }

    fun review(text: String, ocrConfidence: Double = 0.94): ScanUiState {
        val parsed = QuestionParser.parse(text, ocrConfidence)
        val message = if (parsed.experiment == null) parsed.notes.firstOrNull() else null
        return ScanUiState(
            stage = ScanStage.REVIEW,
            text = parsed.text,
            fromPhoto = true,
            parsed = parsed,
            experiment = parsed.experiment,
            goals = parsed.goals,
            fields = parsed.knowns.associate { it.quantity to com.prayoglens.predict.scan.ScanController.fieldText(it.value) },
            message = message,
        )
    }

    const val BOUNCE = "A ball is dropped from a height of 2 m. If the coefficient of restitution is 0.8, find the height to which it rises after the third bounce."
    const val PENDULUM = "A pendulum bob of mass 200 g hangs from a string 50 cm long. It is pulled aside to 60° and released. Find the speed of the bob at the lowest point."
    const val PROJECTILE = "A projectile is thrown at an angle of 30° with a speed of 20 m/s. Find its horizontal range."
    const val MISSING_E = "A ball is dropped from a height of 4 m onto a hard floor. Find the height reached after the second bounce."
}
