package com.spatialremoteassist.core.replay

import com.spatialremoteassist.core.model.StuckCause
import com.spatialremoteassist.core.model.StuckEvent
import kotlinx.serialization.Serializable
import kotlin.math.hypot

enum class SpotAdvice(val text: String) {
    TIDY_CABLE("Tidy the cable or add a no-go zone"),
    NO_GO_ZONE("Gap is too low: add a no-go zone"),
    RUG_MODE("Rug fringe: turn on rug mode"),
    THRESHOLD("Raised threshold: add a ramp or a no-go line"),
    CHECK("Check this spot for obstacles"),
}

@Serializable
data class StuckSpot(
    val x: Float,
    val y: Float,
    val count: Int,
    val cause: StuckCause,
    val advice: SpotAdvice,
    val lastSeenMs: Long,
) {
    val severe: Boolean get() = count >= 4
}

/** Groups stuck events that happened near each other into spots, most frequent first. */
object StuckSpotAnalyzer {
    fun analyze(events: List<StuckEvent>, radiusM: Float = 0.35f): List<StuckSpot> {
        val clusters = mutableListOf<MutableList<StuckEvent>>()
        for (e in events.sortedBy { it.timestampMs }) {
            val home = clusters.minByOrNull { c -> distance(centroid(c), e) }
                ?.takeIf { c -> distance(centroid(c), e) <= radiusM }
            if (home != null) home += e else clusters += mutableListOf(e)
        }
        return clusters.map { c ->
            val (cx, cy) = centroid(c)
            val cause = c.groupingBy { it.cause }.eachCount().maxByOrNull { it.value }!!.key
            StuckSpot(cx, cy, c.size, cause, adviceFor(cause), c.maxOf { it.timestampMs })
        }.sortedWith(compareByDescending<StuckSpot> { it.count }.thenByDescending { it.lastSeenMs })
    }

    fun adviceFor(cause: StuckCause) = when (cause) {
        StuckCause.CABLE -> SpotAdvice.TIDY_CABLE
        StuckCause.LOW_FURNITURE -> SpotAdvice.NO_GO_ZONE
        StuckCause.RUG_FRINGE -> SpotAdvice.RUG_MODE
        StuckCause.THRESHOLD -> SpotAdvice.THRESHOLD
        StuckCause.UNKNOWN -> SpotAdvice.CHECK
    }

    private fun centroid(c: List<StuckEvent>) = c.sumOf { it.x.toDouble() }.toFloat() / c.size to
        c.sumOf { it.y.toDouble() }.toFloat() / c.size

    private fun distance(p: Pair<Float, Float>, e: StuckEvent) = hypot(p.first - e.x, p.second - e.y)
}
