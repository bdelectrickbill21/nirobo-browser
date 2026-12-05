package org.nirobo.browser

import java.util.Random

/** Multiple-choice maths for the Nearby game. The same seed gives every phone the same questions. */
internal class QuizRound(seed: Long) {

    class Question(val text: String, val options: List<Int>, val right: Int)

    class Score(val name: String, val correct: Int, val answered: Int)

    private val random = Random(seed)

    private fun between(a: Int, b: Int) = a + random.nextInt(b - a + 1)

    fun next(): Question {
        val kind = random.nextInt(4)
        val text: String
        val value: Int
        when (kind) {
            0 -> { val a = between(12, 99); val b = between(12, 99); text = "$a + $b"; value = a + b }
            1 -> { val a = between(40, 99); val b = between(11, 39); text = "$a - $b"; value = a - b }
            2 -> { val a = between(3, 12); val b = between(3, 12); text = "$a × $b"; value = a * b }
            else -> { val b = between(3, 12); val q = between(3, 12); text = "${b * q} ÷ $b"; value = q }
        }
        val options = ArrayList<Int>()
        options.add(value)
        val near = intArrayOf(-10, -3, -2, -1, 1, 2, 3, 10)
        while (options.size < 4) {
            val wrong = value + near[random.nextInt(near.size)]
            if (wrong >= 0 && wrong !in options) options.add(wrong)
        }
        java.util.Collections.shuffle(options, random)
        return Question(text, options, options.indexOf(value))
    }

    companion object {
        /** Most correct first; with equal correct, fewer mistakes wins. Equal results share a place. */
        fun ranking(scores: Collection<Score>): String {
            val sorted = scores.sortedWith(
                compareByDescending<Score> { it.correct }.thenBy { it.answered - it.correct }
            )
            var place = 0
            var last: Pair<Int, Int>? = null
            return sorted.mapIndexed { n, s ->
                val mine = s.correct to s.answered
                if (mine != last) place = n + 1
                last = mine
                "$place. ${s.name}: ${s.correct} correct out of ${s.answered}"
            }.joinToString("\n")
        }
    }
}
