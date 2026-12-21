package com.github.andreyasadchy.xtra.util.chat

internal data class PredictionSample(val id: String, val total: Int, val openingBalance: Int?)
internal data class PredictionShortcut(val points: Int, val percent: Int? = null, val maximum: Boolean = false)

internal object PredictionShortcuts {
    const val MIN = 10
    const val MAX = 250_000
    private const val HISTORY_SIZE = 20

    // One sample per event, even when a viewer returns and adds points in several visits.
    fun record(history: List<PredictionSample>, sample: PredictionSample): List<PredictionSample> {
        val prior = history.firstOrNull { it.id == sample.id }
        if (sample.total !in MIN..MAX || sample.id.isBlank() || sample.total <= (prior?.total ?: 0)) return history
        val updated = sample.copy(openingBalance = prior?.openingBalance ?: sample.openingBalance)
        return (listOf(updated) + history.filterNot { it.id == sample.id }).take(HISTORY_SIZE)
    }

    fun suggest(
        balance: Int?,
        confirmed: Int,
        predictionId: String?,
        history: List<PredictionSample>,
    ): List<PredictionShortcut> {
        if (balance == null || confirmed !in 0..MAX) return emptyList()
        val limit = minOf(balance, MAX - confirmed)
        if (limit < MIN) return emptyList()
        val options = mutableListOf<PredictionShortcut>()
        fun add(option: PredictionShortcut) {
            if (option.points in MIN until limit && options.none { it.points == option.points }) options.add(option)
        }
        fun fraction(percent: Int) = PredictionShortcut((balance.toLong() * percent / 100).toInt(), percent)

        // Prefer a repeated total or share of the original wallet, with extra weight for recent events.
        val past = history.filterNot { it.id == predictionId }
        val candidates = mutableMapOf<PredictionShortcut, Int>()
        past.forEachIndexed { index, sample ->
            val weight = if (index < 5) 2 else 1
            fun score(option: PredictionShortcut) {
                if (option.points in MIN until limit) candidates[option] = (candidates[option] ?: 0) + weight
            }
            score(PredictionShortcut(sample.total - confirmed))
            val opening = sample.openingBalance ?: return@forEachIndexed
            if (opening > 0 && confirmed == 0) {
                val percent = ((sample.total * 100L + opening / 2) / opening).toInt()
                if (percent in 1..99) score(fraction(percent))
            }
        }
        candidates.maxByOrNull { it.value }?.takeIf { it.value >= 3 }?.let { add(it.key) }
        // A second tap can match the previous stake, without moving the default input to a larger amount.
        if (confirmed > 0) add(PredictionShortcut(confirmed))
        for (percent in listOf(50, 25, 10, 5, 1)) {
            if (options.size >= 3) break
            add(fraction(percent))
        }
        if (options.size < 2) add(PredictionShortcut(limit / 2))
        val ordered = options.sortedWith(compareBy<PredictionShortcut> { it.points != confirmed }.thenBy { it.points })
        return ordered + PredictionShortcut(limit, maximum = true)
    }
}
