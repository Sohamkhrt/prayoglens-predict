package com.prayoglens.slm

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.SocraticPromptPayload

/**
 * The instant, always-available coach. Every sentence is a template filled only with the payload's
 * grounded facts, so it cannot hallucinate and needs no model file. It is also the fallback when
 * the model is missing, the phone is hot, or the guardrail rejects the model's words.
 */
class GroundedDeterministicCoach(private val clockMs: () -> Long = System::currentTimeMillis) : SlmEngine {
    override val kind = CoachMode.GROUNDED_TEMPLATE
    override val isLoaded = true
    override suspend fun load() = SlmLoadReport(0)
    override fun resetConversation() = Unit
    override fun close() = Unit

    /** Not used with raw prompts: the template coach reads the payload, see [coach]. */
    override suspend fun generate(prompt: SlmPrompt, onChunk: (String) -> Unit): SlmGeneration =
        throw UnsupportedOperationException("GroundedDeterministicCoach answers from a SocraticPromptPayload; call coach()")

    fun coach(payload: SocraticPromptPayload, language: CoachLanguage): CoachReply {
        val t0 = clockMs()
        val text = when (language) {
            CoachLanguage.ENGLISH -> english(payload)
            CoachLanguage.HINDI -> hindi(payload)
        }
        return CoachReply(
            text = text,
            mode = CoachMode.GROUNDED_TEMPLATE,
            reason = FallbackReason.NONE,
            language = language,
            generationMs = clockMs() - t0,
            loadTimeMs = 0,
            tokensPerSecond = null,
        )
    }

    private fun english(p: SocraticPromptPayload): String =
        (listOf(p.observation) + p.socraticQuestions + "Next step: ${p.nextStep}").joinToString(" ")

    private fun hindi(p: SocraticPromptPayload): String {
        val f = p.facts.associate { it.key to it.display }
        fun d(key: String) = f[key] ?: ""
        val abstained = p.facts.isEmpty() && p.misconceptionCode == MisconceptionCode.INSUFFICIENT_DATA &&
            p.confidenceScore < 0.5
        if (abstained) {
            return "इस बार प्रकृति साफ़ दिखाई नहीं दी, इसलिए हम संख्याओं का अंदाज़ा नहीं लगाएँगे। " +
                "अगली बार कैमरे और माइक्रोफ़ोन के लिए क्या आसान बना सकता है? " +
                "अगला कदम: स्थिर रोशनी, शांत कमरे और पूरी गति फ़्रेम के अंदर रखकर फिर कोशिश कीजिए।"
        }
        val (obs, qs, next) = when (p.misconceptionCode) {
            MisconceptionCode.LINEAR_BOUNCE_DECAY -> Triple(
                "आपने सोचा था कि हर उछाल में गेंद उतनी ही ऊँचाई खोएगी। प्रकृति ने हर बार ऊँचाई का एक ही अंश रखा: " +
                    "हर उछाल ने पिछली ऊँचाई का ${d("heightRetainedPct")} रखा, यानी हर टक्कर पर ${d("energyLossPct")} ऊर्जा निकल गई।",
                listOf(
                    "अगर हर उछाल पिछली ऊँचाई का ${d("heightRetainedPct")} रखता है, तो उछालों के बीच के अंतर का क्या होगा?",
                    "गेंद जब फ़र्श से दबती है तो खोई हुई ऊर्जा कहाँ जा सकती है?",
                ),
                "फिर से गिराइए और तीसरे उछाल का अनुमान दूसरे उछाल के एक अंश के रूप में लगाइए।",
            )
            MisconceptionCode.ENERGY_CONSERVATION_ASSUMED -> Triple(
                "आपने सोचा था कि गेंद लगभग अपनी शुरुआती ऊँचाई तक लौटेगी। प्रकृति ने प्रत्यानयन गुणांक ${d("restitutionE")} मापा, " +
                    "यानी हर टक्कर पर ${d("energyLossPct")} ऊर्जा निकल गई।",
                listOf(
                    "हर उछाल पर आपने क्या सुना, और वह आवाज़ बनने के लिए ऊर्जा कहाँ से आती है?",
                    "क्या नरम फ़र्श ज़्यादा ऊर्जा बचाएगा या कम?",
                ),
                "किसी दूसरी सतह पर वही गिराव आज़माइए और पहले अनुमान लगाइए कि कौन-सी ज़्यादा ऊँचाई रखेगी।",
            )
            MisconceptionCode.MASS_FALL_FALLACY -> Triple(
                "आपने सोचा था कि भारी वस्तु तेज़ चलेगी। " +
                    (if (d("gMeasured").isNotEmpty()) "इस प्रयोग में गुरुत्व ${d("gMeasured")} मापा गया, और " else "") +
                    "यह खिंचाव हल्की और भारी वस्तुओं की गति को एक ही दर से बढ़ाता है।",
                listOf(
                    "अगर दोगुनी भारी गेंद पर गुरुत्व दोगुना खींचता है, तो उसकी गति बढ़ने की दर का क्या होगा?",
                    "गिरने को तेज़ करने के लिए द्रव्यमान के अलावा आप क्या बदल सकते हैं?",
                ),
                "उसी आकार की भारी वस्तु से प्रयोग दोहराइए और समय की तुलना कीजिए।",
            )
            MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN -> Triple(
                "आपने पेंडुलम को ${d("releaseAngleDeg")} से छोड़ा। पाठ्यपुस्तक का सूत्र ${d("periodIdealSec")} का आवर्तकाल बताता है, " +
                    "पर प्रकृति में ${d("periodMeasuredSec")} लगा, यानी ${d("periodDeviationPct")} ज़्यादा। यह सूत्र छोटे कोणों के लिए है।",
                listOf(
                    "चौड़े झूले में सूत्र से थोड़ा ज़्यादा समय क्यों लग सकता है?",
                    "कौन-सा छोड़ने का कोण सूत्र और प्रकृति को ज़्यादा पास लाएगा?",
                ),
                "पंद्रह डिग्री से कम कोण से फिर छोड़िए और अनुमान लगाइए कि अंतर घटेगा या नहीं।",
            )
            MisconceptionCode.UNDAMPED_IDEAL_EXPECTATION -> Triple(
                "आपने सोचा था कि हर झूला एक ही आकार का रहेगा। प्रकृति में झूले लगातार छोटे होते गए: " +
                    "अवमंदन दर ${d("dampingGamma")} प्रति सेकंड थी।",
                listOf(
                    "हवा में चलते हुए बैज को कौन-सी चीज़ पीछे धकेलती है?",
                    "अगर डोरी भारी हो पर आकार वही रहे, तो झूले तेज़ी से छोटे होंगे या धीरे?",
                ),
                "छोड़ने से पहले अनुमान लगाइए कि दसवाँ झूला कितना बड़ा होगा, फिर दस झूले देखिए।",
            )
            MisconceptionCode.ACCURATE_INTUITION -> Triple(
                when (p.experimentType) {
                    ExperimentType.BALL_BOUNCE ->
                        "आपका अनुमान प्रकृति के बहुत पास रहा। गेंद का प्रत्यानयन गुणांक ${d("restitutionE")} रहा और हर उछाल पर ${d("energyLossPct")} ऊर्जा निकली।"
                    ExperimentType.DAMPED_PENDULUM ->
                        "आपका अनुमान प्रकृति के बहुत पास रहा। झूले में ${d("periodMeasuredSec")} लगा और वह ${d("dampingGamma")} प्रति सेकंड की दर से छोटा होता गया।"
                },
                listOf(
                    "सेटअप में कौन-सा एक बदलाव आपकी अंतर्दृष्टि को सबसे ज़्यादा चौंकाएगा?",
                    "क्या आप अपना वक्र एक वाक्य में किसी दोस्त को समझा सकते हैं?",
                ),
                "एक चीज़ बदलिए, जैसे सतह, ऊँचाई या कोण, और जाँचने से पहले अनुमान लगाइए।",
            )
            MisconceptionCode.INSUFFICIENT_DATA -> Triple(
                "प्रकृति ने इस प्रयोग में यह किया। अगली बार पहले अपना अनुमान बनाइए ताकि हम तुलना कर सकें।",
                listOf("आपको क्या लगता है, देखने से पहले वक्र का आकार कैसा होगा?"),
                "अपना अनुमान बनाइए, फिर प्रयोग दोबारा चलाइए।",
            )
        }
        return (listOf(obs) + qs + "अगला कदम: $next").joinToString(" ")
    }

    companion object {
        fun headline(language: CoachLanguage): String = when (language) {
            CoachLanguage.ENGLISH -> "Your Intuition vs. Nature"
            CoachLanguage.HINDI -> "आपकी अंतर्दृष्टि बनाम प्रकृति"
        }
    }
}
