package app.navigator.ask.engine

/**
 * Keeps a conversation inside a small context window by dropping its
 * oldest whole turns. A turn is a person's request with every tool call,
 * tool reply and answer that followed it, so the model never sees half of
 * an exchange.
 */
internal object AskContextBudget {
  /**
   * The newest [turns] (oldest first) for which [fits] is true, dropping
   * from the front. Returns an empty list when only dropping every turn
   * fits, and null when even that does not fit.
   */
  suspend fun <T> keepNewest(turns: List<T>, fits: suspend (kept: List<T>) -> Boolean): List<T>? {
    for (dropped in 0..turns.size) {
      val kept = turns.subList(dropped, turns.size).toList()
      if (fits(kept)) return kept
    }
    return null
  }

  /**
   * A rough token count for text the model has not tokenized yet. English
   * runs about 4 characters a token in these tokenizers; 3 leaves room.
   */
  fun estimateTokens(text: String): Int = text.length / 3 + 8
}
