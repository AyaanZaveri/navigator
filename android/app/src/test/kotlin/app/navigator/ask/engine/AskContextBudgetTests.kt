package app.navigator.ask.engine

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class AskContextBudgetTests {
  // each turn's size in tokens, oldest first
  private val turns = listOf(400, 300, 200, 100)

  private fun fitsIn(limit: Int, current: Int): suspend (List<Int>) -> Boolean = { kept -> kept.sum() + current <= limit }

  @Test
  fun `everything stays when it fits`() =
    runTest {
      assertEquals(turns, AskContextBudget.keepNewest(turns, fitsIn(limit = 2000, current = 100)))
    }

  @Test
  fun `the oldest whole turns go first`() =
    runTest {
      assertEquals(listOf(200, 100), AskContextBudget.keepNewest(turns, fitsIn(limit = 450, current = 100)))
      assertEquals(listOf(300, 200, 100), AskContextBudget.keepNewest(turns, fitsIn(limit = 700, current = 100)))
    }

  @Test
  fun `every turn goes when only the current one fits`() =
    runTest {
      assertEquals(emptyList(), AskContextBudget.keepNewest(turns, fitsIn(limit = 150, current = 100)))
    }

  @Test
  fun `null when even the current turn alone does not fit`() =
    runTest {
      assertNull(AskContextBudget.keepNewest(turns, fitsIn(limit = 50, current = 100)))
      assertNull(AskContextBudget.keepNewest(emptyList(), fitsIn(limit = 50, current = 100)))
    }

  @Test
  fun `the check sees the turns in order and stops at the first fit`() =
    runTest {
      val seen = mutableListOf<List<Int>>()
      AskContextBudget.keepNewest(turns) { kept ->
        seen += kept
        kept.size <= 2
      }
      assertEquals(listOf(turns, listOf(300, 200, 100), listOf(200, 100)), seen)
    }

  @Test
  fun `the token estimate leans high for english`() {
    // "Who directed Interstellar?" is about 6 tokens in these tokenizers
    val estimate = AskContextBudget.estimateTokens("Who directed Interstellar?")
    assertEquals(16, estimate)
  }
}
