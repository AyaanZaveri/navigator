package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class SwipeVolumeTests {
  private val system = SwipeVolume()

  @Test
  fun `an output that follows the system never touches the player's volume`() {
    assertEquals(system, system.ask(0.3, system = 0.8))
    assertEquals(system, system.settle(wanted = 0.3, before = 0.8, system = 0.3))
    // a coarse output that stopped a step away still moved.
    assertEquals(system, system.settle(wanted = 0.1, before = 0.8, system = 0.25))
    assertEquals(0.3, system.heard(0.3))
  }

  @Test
  fun `an output that ignores the change hands the swipe to the player`() {
    val player = system.settle(wanted = 0.2, before = 0.8, system = 0.8)
    assertTrue(player.usesPlayer)
    assertEquals(0.2, player.heard(0.8), 1e-9)
    // from here only the player changes, and never above the output.
    assertEquals(0.5, player.ask(0.4, system = 0.8).gain, 1e-9)
    assertEquals(0.8, player.ask(1.0, system = 0.8).heard(0.8))
    assertEquals(0.0, player.ask(0.0, system = 0.8).gain)
  }

  @Test
  fun `a small change or a refused raise is no reason to switch`() {
    assertFalse(system.settle(wanted = 0.75, before = 0.8, system = 0.8).usesPlayer)
    assertFalse(system.settle(wanted = 1.0, before = 0.8, system = 0.8).usesPlayer)
  }

  @Test
  fun `a new output starts on the system volume at full gain`() {
    val player = system.useThePlayer(wanted = 0.1, system = 0.5)
    assertTrue(player.usesPlayer)
    assertEquals(system, player.outputChanged())
  }

  @Test
  fun `a muted output does not leave the player silent`() {
    val player = system.useThePlayer(wanted = 0.5, system = 0.0)
    assertEquals(1.0, player.gain)
    assertEquals(0.0, player.heard(0.0))
  }
}
