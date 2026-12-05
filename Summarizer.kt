package org.nirobo.browser

/**
 * Picks the most important sentences of a page. It runs on the phone: nothing is sent anywhere.
 * It does not rewrite or "understand" the text. No Android classes here.
 */
internal object Summarizer {

    private val common = setOf(
        "the", "and", "for", "that", "this", "with", "was", "are", "has", "have", "had", "from", "they", "their",
        "its", "but", "not", "you", "your", "will", "would", "can", "could", "been", "were", "which", "who",
        "what", "when", "also", "said", "more", "than", "into", "about", "there", "his", "her", "she", "him",
        "our", "all", "one", "any", "may", "some", "such", "other",
        "এবং", "ও", "এই", "যে", "করে", "থেকে", "জন্য", "একটি", "তার", "হয়", "করা", "হবে", "বলেন", "সঙ্গে", "না", "আর"
    )

    private val splitter = Regex("(?<=[.!?।۔؟])[\"'”’)]*\\s+|\\n+")
    // letters, marks (needed for Bangla vowel signs) and digits
    private val wordPattern = Regex("[\\p{L}\\p{M}\\p{N}]+")

    private fun words(s: String) =
        wordPattern.findAll(s.lowercase()).map { it.value }.filter { it.length > 1 && it !in common }.toList()

    fun summarize(text: String, count: Int = 5): List<String> {
        val sentences = text.take(150_000).split(splitter).map { it.trim() }
            .filter { it.length in 30..400 }.distinct().take(600)
        if (sentences.size <= count) return sentences
        val each = sentences.map { words(it) }
        val often = HashMap<String, Int>()
        for (list in each) for (w in list.toSet()) often[w] = (often[w] ?: 0) + 1
        val scored = each.mapIndexed { n, list ->
            val unique = list.toSet()
            var score = if (unique.size < 4) 0.0
            else unique.sumOf { w -> (often[w] ?: 1) - 1 } / Math.sqrt(unique.size.toDouble())
            // news and articles usually say the main thing first
            if (n < 3) score *= 1.4
            n to score
        }
        // best first, then put back in the page's own order
        return scored.sortedByDescending { it.second }.take(count).map { it.first }.sorted().map { sentences[it] }
    }
}
