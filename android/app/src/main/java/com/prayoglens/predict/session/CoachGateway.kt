package com.prayoglens.predict.session

import com.prayoglens.contracts.SocraticPromptPayload
import com.prayoglens.slm.CoachLanguage
import com.prayoglens.slm.CoachReply
import com.prayoglens.slm.GuardedCoach

/** What [SessionController] needs from the language coach during REASONING_SLM and COACHING. */
interface CoachGateway {
    /** Produces the verified coaching words; never returns unverified model output. */
    suspend fun coach(payload: SocraticPromptPayload, language: CoachLanguage): CoachReply

    /** Retest: drop the model's kv-cache. */
    fun onRetest()

    /** Session ended or aborted: unload everything. */
    fun onEnd()
}

/** Template-only coach (no model, no handoff bookkeeping). Used when nothing else is wired in. */
class TemplateCoachGateway(private val coach: GuardedCoach = GuardedCoach(model = null)) : CoachGateway {
    override suspend fun coach(payload: SocraticPromptPayload, language: CoachLanguage) = coach.coach(payload, language)
    override fun onRetest() = coach.releaseKvCache()
    override fun onEnd() = coach.close()
}
