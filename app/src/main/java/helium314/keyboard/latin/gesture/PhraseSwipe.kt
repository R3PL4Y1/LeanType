// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.gesture

import java.text.Normalizer
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * One continuous swipe over several words: every visit to the space bar ends a word. The plugin engine decodes one
 * word at a time, so the swipe is split here. The finger also travels from the last letter down to the space bar and
 * from there up to the next word; that travel is not part of a word and is cut off where it fits best.
 */
object PhraseSwipe {
    /** [start] and [end] are indices into the swipe, both inclusive. */
    class Run(val start: Int, val end: Int, val afterSpace: Boolean, val beforeSpace: Boolean)

    class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun contains(x: Float, y: Float) = x >= left && x <= right && y >= top && y <= bottom
    }

    private const val SAMPLES = 32
    private const val CORNERS = 3

    /** The parts of the swipe outside of the space bar. Null if the swipe never touched it. */
    fun split(x: IntArray, y: IntArray, size: Int, space: Area): List<Run>? {
        val runs = mutableListOf<Run>()
        var start = -1
        var touched = false
        var afterSpace = false
        for (i in 0 until size) {
            if (space.contains(x[i].toFloat(), y[i].toFloat())) {
                if (start >= 0) runs.add(Run(start, i - 1, afterSpace, true))
                start = -1
                touched = true
                afterSpace = true
            } else if (start < 0) {
                start = i
            }
        }
        if (start >= 0) runs.add(Run(start, size - 1, afterSpace, false))
        return if (touched) runs else null
    }

    /**
     * The words of one run, best first, as (word, score) like the engine gives them. [decode] is asked for the swipe
     * between two indices. [center] is the middle of the key of a letter, or null if there is no key for it.
     */
    fun decodeRun(
        x: IntArray, y: IntArray, run: Run, keyWidth: Float,
        center: (Char) -> Pair<Float, Float>?,
        decode: (Int, Int) -> List<Pair<String, Float>>
    ): List<Pair<String, Float>> {
        val corners = corners(x, y, run.start, run.end, keyWidth)
        val starts = if (run.afterSpace) listOf(run.start) + corners.take(CORNERS) else listOf(run.start)
        val ends = if (run.beforeSpace) listOf(run.end) + corners.takeLast(CORNERS).reversed() else listOf(run.end)
        var best: List<Pair<String, Float>> = emptyList()
        var bestCost = Float.MAX_VALUE
        for (from in starts) for (to in ends) {
            if (to - from < 1) continue
            val words = decode(from, to)
            val first = words.firstOrNull() ?: continue
            val ideal = idealPath(first.first, center) ?: continue
            val path = (from..to).map { x[it].toFloat() to y[it].toFloat() }
            // what is cut off should look like plain travel to or from the space bar, which is a straight line
            val cost = distance(path, ideal, keyWidth) +
                bend(x, y, run.start, from, keyWidth) + bend(x, y, to, run.end, keyWidth)
            if (cost < bestCost) {
                bestCost = cost
                best = words
            }
        }
        return best
    }

    /** Puts the best word of every run together, the alternatives are those of the last word. */
    fun join(words: List<List<Pair<String, Float>>>): List<Pair<String, Float>> {
        val found = words.filter { it.isNotEmpty() }
        if (found.isEmpty()) return emptyList()
        val prefix = found.dropLast(1).joinToString("") { it.first().first + " " }
        return found.last().map { prefix + it.first to it.second }
    }

    /** Where the finger changed its direction by more than 40 degrees, in order. */
    private fun corners(x: IntArray, y: IntArray, start: Int, end: Int, keyWidth: Float): List<Int> {
        val step = keyWidth * 0.4f
        val result = mutableListOf<Int>()
        var bestIndex = -1
        var bestAngle = 0f
        for (i in start + 1 until end) {
            var a = i
            while (a > start && hypot((x[i] - x[a]).toFloat(), (y[i] - y[a]).toFloat()) < step) a--
            var b = i
            while (b < end && hypot((x[b] - x[i]).toFloat(), (y[b] - y[i]).toFloat()) < step) b++
            val ux = (x[i] - x[a]).toFloat()
            val uy = (y[i] - y[a]).toFloat()
            val vx = (x[b] - x[i]).toFloat()
            val vy = (y[b] - y[i]).toFloat()
            val length = hypot(ux, uy) * hypot(vx, vy)
            val angle = if (length == 0f) 0f
                else Math.toDegrees(acos(((ux * vx + uy * vy) / length).coerceIn(-1f, 1f).toDouble())).toFloat()
            if (angle > 40f) {
                if (angle > bestAngle) {
                    bestAngle = angle
                    bestIndex = i
                }
            } else if (bestIndex >= 0) {
                result.add(bestIndex)
                bestIndex = -1
                bestAngle = 0f
            }
        }
        if (bestIndex >= 0) result.add(bestIndex)
        return result
    }

    /** The line through the keys of [word], null if none of its letters has a key. */
    private fun idealPath(word: String, center: (Char) -> Pair<Float, Float>?): List<Pair<Float, Float>>? {
        val points = mutableListOf<Pair<Float, Float>>()
        for (char in word.lowercase()) {
            // letters without a key of their own are swiped on their base letter
            val point = center(char) ?: center(Normalizer.normalize(char.toString(), Normalizer.Form.NFD)[0]) ?: continue
            if (points.lastOrNull() != point) points.add(point)
        }
        return points.ifEmpty { null }
    }

    /** Mean distance between two lines walked at the same pace, in key widths. */
    private fun distance(a: List<Pair<Float, Float>>, b: List<Pair<Float, Float>>, keyWidth: Float): Float {
        val first = resample(a)
        val second = resample(b)
        var sum = 0f
        for (i in 0 until SAMPLES) sum += hypot(first[i].first - second[i].first, first[i].second - second[i].second)
        return sum / SAMPLES / keyWidth
    }

    private fun resample(line: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
        val lengths = FloatArray(line.size)
        for (i in 1 until line.size)
            lengths[i] = lengths[i - 1] + hypot(line[i].first - line[i - 1].first, line[i].second - line[i - 1].second)
        var segment = 1
        return List(SAMPLES) { n ->
            val target = lengths.last() * n / (SAMPLES - 1)
            while (segment < line.size - 1 && lengths[segment] < target) segment++
            if (line.size == 1) line[0] else {
                val length = lengths[segment] - lengths[segment - 1]
                val t = if (length == 0f) 0f else min(1f, max(0f, (target - lengths[segment - 1]) / length))
                val p = line[segment - 1]
                val q = line[segment]
                p.first + (q.first - p.first) * t to p.second + (q.second - p.second) * t
            }
        }
    }

    /** How far the swipe between two indices gets away from the straight line between them, in key widths. */
    private fun bend(x: IntArray, y: IntArray, from: Int, to: Int, keyWidth: Float): Float {
        if (to - from < 2) return 0f
        val dx = (x[to] - x[from]).toFloat()
        val dy = (y[to] - y[from]).toFloat()
        val length = hypot(dx, dy)
        var worst = 0f
        for (i in from + 1 until to) {
            val px = (x[i] - x[from]).toFloat()
            val py = (y[i] - y[from]).toFloat()
            worst = max(worst, if (length == 0f) hypot(px, py) else kotlin.math.abs(px * dy - py * dx) / length)
        }
        return worst / keyWidth
    }
}
