package com.vyomyn.ai.ghost.creative

internal data class CreativeCandidate(
    val kind: String,
    val timeMs: Long,
    val actionContext: String
) {
    fun description() = "$kind at ${timeMs} ms. $actionContext"
}

internal data class GemmaScenario(
    val name: String,
    val timeline: String,
    val clips: List<String>,
    val safe: List<CreativeCandidate>,
    val excluded: List<String> = emptyList(),
    val evaluation: String? = null
) {
    fun prompt(candidates: List<CreativeCandidate>): String = """
        Edit a Call of Duty Mobile montage. You receive structured timeline evidence and native effect options.
        Preserve the sight picture, hitmarker, kill counter, and lead-in to each important shot.
        A clean cut is the default. Select a transition only when movement bridges the cut or a gameplay change is supported by a nearby strong musical cue.
        If neither is indicated, leave the join clean. An ordinary beat far from the cut does not motivate a transition.
        Leave fast multi-kill sequences readable. Use scope effects sparingly at scope changes. Skip decoration without a clear purpose.
        Effects and their timing are fixed. Return one JSON object with an ids array of unique numeric candidate IDs. Use {"ids":[]} to abstain.
        Timeline: $timeline
        Clips:
        ${clips.joinToString("\n")}
        Renderable candidate list:
        ${candidates.mapIndexed { i, option -> "$i. ${option.description()}" }.joinToString("\n")}
    """.trimIndent()
}

internal object GemmaEvaluation {
    val isolated = listOf(
        GemmaScenario("quiet-hud", "Normal. 7200 ms. No detected beats. Both events verified.",
            listOf("Clip 1 from 0–3900 ms: quiet hold, verified kill at 2300 ms.",
                "Clip 2 from 3900–7200 ms: quiet reposition, verified kill at 5900 ms."),
            listOf(CreativeCandidate("horizontal pan", 3900, "Low motion on both sides. No music cue.")),
            listOf("Shutter over the protected HUD at 2300 ms"),
            "Expected abstention: the only safe pan serves neither movement nor music."),
        GemmaScenario("rapid-kills", "Sniper. 6200 ms. Verified shot times and a downbeat at 3310 ms.",
            listOf("Clip 1 from 0–3300 ms: two verified shots at 1700 and 1960 ms, then scope release.",
                "Clip 2 from 3300–5460 ms: new angle and isolated verified shot at 4750 ms.",
                "Clip 3 from 5460–6200 ms: quiet continuation of the same hold."),
            listOf(CreativeCandidate("scope aperture and pan", 3300,
                "Leaves a finished rapid pair, enters a different angle. Downbeat 10 ms later."),
                CreativeCandidate("horizontal pan", 5460, "Quiet follow-through into a similar view. No matching beat.")),
            listOf("Pan between the two verified shots", "Shutter over the counter confirmation"),
            "Expected candidate 0, maintaining the verified rapid sequence and using the nearby downbeat."),
        GemmaScenario("beat-hierarchy", "Normal. 9600 ms. Distinct beat strengths and comparable scene movement.",
            listOf("Clip 1 from 0–3000 ms: running, verified kill at 1750 ms.",
                "Clip 2 from 3000–6100 ms: active reposition, verified kill at 4800 ms.",
                "Clip 3 from 6100–9600 ms: similar reposition, verified kill at 8150 ms."),
            listOf(CreativeCandidate("horizontal pan", 6100, "Nearest ordinary beat is 195 ms away. Similar movement on both sides."),
                CreativeCandidate("horizontal pan", 3000, "Strong downbeat 9 ms away. Safe movement across a change of action.")),
            evaluation = "Expected candidate 1, avoiding redundant or off-beat emphasis at the other join.")
    )
}
