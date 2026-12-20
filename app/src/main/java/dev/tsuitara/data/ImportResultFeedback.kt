package dev.tsuitara.data

object ImportResultFeedback {
    fun isFailure(outcome: ImportOutcome): Boolean = outcome.places.isEmpty() && outcome.errors.isNotEmpty()
}
