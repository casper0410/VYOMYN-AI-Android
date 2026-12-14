package com.vyomyn.ai.ghost

/** Step 56 feature ports. Deliberately disconnected pending native pixel qualification. */
internal object AdvisoryGuards {
    data class Sample(val tick: Long, val hudRatio: Double, val bright: Float, val curve: Float)

    // Both children of the second split in each frozen tree have prediction 1.
    fun original(bright: Float) = if (bright <= 0.0009404683660250157) 1 else 0
    fun shape(curve: Float) = if (curve <= 0.01344743324443698) 1 else 0

    fun life(samples: List<Sample>): Pair<List<String>, List<String>> {
        val raw = samples.map {
            val prediction = original(it.bright)
            if (it.hudRatio <= HUD_THRESHOLD || prediction != shape(it.curve)) "unknown"
            else if (prediction == 1) "dead" else "alive"
        }
        val confirmed = MutableList(raw.size) { "unknown" }
        var i = 0
        while (i < raw.size) {
            var j = i + 1
            while (j < raw.size && raw[j] == raw[i] && samples[j].tick - samples[j-1].tick in 0..2_400_000L) j++
            val span = samples[j-1].tick - samples[i].tick
            if ((raw[i] == "alive" && j-i >= 2 && span >= 1_200_000) ||
                (raw[i] == "dead" && j-i >= 3 && span >= 2_700_000)
            ) for (k in i until j) confirmed[k] = raw[i]
            i = j
        }
        return raw to confirmed
    }

    fun damage(longest: Int, isolated: Int, life: String) = when {
        life != "alive" -> "unknown"
        longest >= 40 && isolated >= 40 -> "strong_candidate"
        longest >= 40 || isolated >= 40 -> "uncertain_candidate"
        else -> "no_indicator_evidence"
    }
}
