package dev.forgesworn.kithmoot.media

import java.util.concurrent.ConcurrentHashMap

/** One audio stats entry's level over the interval since its last read, from
 * the energy counters, or from the instantaneous `audioLevel` when the
 * counters give nothing to difference. */
internal class AudioLevels {
    /** Last `totalAudioEnergy` and `totalSamplesDuration` per stats id. */
    private val energies = ConcurrentHashMap<String, Pair<Double, Double>>()

    fun clear() = energies.clear()

    fun read(id: String, members: Map<String, Any?>): Double? {
        val energy = (members["totalAudioEnergy"] as? Number)?.toDouble()
        val duration = (members["totalSamplesDuration"] as? Number)?.toDouble()
        val previous = energies[id]
        if (energy != null && duration != null) energies[id] = energy to duration
        return (if (previous != null && energy != null && duration != null) {
            levelFromEnergy(previous.first, previous.second, energy, duration)
        } else null) ?: (members["audioLevel"] as? Number)?.toDouble()
    }
}
