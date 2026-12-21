package app.navigator.core.player

import app.navigator.core.player.AutoChapters.Mark
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class AutoChaptersTests {
  @Test fun `preserves fixed boundaries and labels`() {
    val plan = AutoChapters(
      listOf(Mark(0.0, "Intro"), Mark(15.25, "Chapter 02"), Mark(80.0, "A Visit"), Mark(100.0, ""), Mark(150.0, "03")),
      listOf(PlayerTextCue(30.0, 32.0, "We haven't. Build a bookcase"), PlayerTextCue(80.0, 85.0, "Private"),
        PlayerTextCue(130.0, 135.0, "The doctor's diagnosis")),
      listOf(PlayerTextCue(150.0, 180.0, "Credits")), 180.0, true,
    )
    assertEquals(listOf(15.25, 100.0), plan.openings.map { it.time })
    assertEquals("We haven't. Build a bookcase", plan.openings.first().dialogue)
    assertEquals(listOf(Mark(15.25, "The Bookcase"), Mark(150.0, "Credits")),
      plan.resolve(mapOf(15.25 to listOf("Shelves", "We Haven't", "1. \"The Bookcase\""), 100.0 to listOf("The Diagnosis"), 80.0 to listOf("Another Visit"))))
    // only the credits matched, so there is nothing worth caching yet.
    assertTrue(plan.resolve(mapOf(100.0 to listOf("The Diagnosis"))).isEmpty())
    assertFalse(AutoChapters.generic("Chapter 2: The Visit"))
    assertTrue(AutoChapters.english("en-US"))
    assertFalse(AutoChapters.english("fr"))
  }

  @Test fun `uses subtitle breaks and keeps skip edges`() {
    val cues = (0 until 240).map { PlayerTextCue(it * 5.0, it * 5.0 + 4, "Visit Room $it") }
    val plan = AutoChapters(emptyList(), cues, listOf(PlayerTextCue(45.5, 69.5, "Intro"),
      PlayerTextCue(1120.0, 1150.0, "Credits")), 1200.0, true)
    val menu = plan.resolve(mapOf(0.0 to listOf("Room Visit"), 69.5 to listOf("Invented Location")))
    assertEquals(listOf(0.0, 45.5, 69.5, 1120.0, 1150.0), menu.filterNot { it.title.startsWith("Scene ") }.map { it.time })
    assertTrue(plan.openings.size >= 5)
    assertTrue(plan.openings.all { it.time == 69.5 || it.time % 5 == 0.0 })
    assertTrue(plan.resolve(emptyMap()).isEmpty())
  }

  @Test fun `treats a lone credits mark as no chapters`() {
    assertEquals(emptyList(), AutoChapters.markers(emptyList(), 100.0))
    assertEquals(listOf(PlayerTextCue(90.0, 100.0, "Credits")), AutoChapters.markers(listOf(Mark(90.0, "Credits")), 100.0))
    assertEquals(listOf(PlayerTextCue(5.0, 20.0, "Recap")),
      AutoChapters.markers(listOf(Mark(5.0, "Recap"), Mark(20.0, "Intro")), 100.0))
    assertEquals(null, AutoChapters.markers(listOf(Mark(0.0, "Chapter 1"), Mark(90.0, "Credits")), 100.0))
  }

  @Test fun `repairs misread letters and keeps a jump in a long gap`() {
    val cues = (0 until 240).map { PlayerTextCue(it * 15.0, it * 15.0 + 4, "CaroI toId aII of Room $it") }
    val plan = AutoChapters(emptyList(), cues, listOf(PlayerTextCue(1.4, 30.0, "Intro")), 3600.0, true)
    assertTrue(plan.openings.all { it.dialogue.startsWith("Carol told all of Room") })
    val last = plan.openings.last()
    val menu = plan.resolve(mapOf(last.time to listOf("Carol told... all")))
    assertEquals(Mark(0.0, "Intro"), menu.first())
    assertEquals(Mark(last.time, "Carol Told All"), menu.last())
    assertTrue(menu.any { it.title.startsWith("Scene ") })
    assertTrue(menu.zipWithNext().all { (a, b) -> b.time - a.time <= 720 })
  }

  @Test fun `ranks whole and rare phrases above small talk`() {
    val lines = listOf("Sit down.", "The room is ready.", "Good evening, Mr. Smith.", "Bring my green umbrella tomorrow.", "Only human.", "Dodge this", "Did he leave?")
    val cues = lines.mapIndexed { i, text -> PlayerTextCue(i * 5.0, i * 5.0 + 4, text) } +
      (0 until 60).map { PlayerTextCue(100.0 + it * 5, 104.0 + it * 5, "Sit down in the room. Only human.") }
    val plan = AutoChapters(emptyList(), cues, emptyList(), 400.0, true)
    val scene = plan.openings.first()
    // "green umbrella" stops mid-sentence, and "umbrella human" was never said.
    assertEquals(listOf("Good Evening, Mr. Smith", "Dodge This"),
      plan.ranked(listOf("Sit down", "The room is", "Good evening, Mr. Smith", "Green umbrella", "Umbrella human", "Only human. Dodge this.", "dodge this"), scene).take(2))
    // a flawed phrase still beats no name.
    assertEquals(listOf("Green Umbrella"), plan.ranked(listOf("Green umbrella", "Umbrella human"), scene))
    assertTrue(plan.ranked(listOf("Bring my", "Kill Mr. Smith", "Invented place"), scene).isEmpty())
  }

  @Test fun `rejects half phrases and spoilers`() {
    val cues = (0 until 20).map { PlayerTextCue(it * 10.0, it * 10.0 + 4, "Gunpowder and gasoline for $it men who died") }
    val plan = AutoChapters(listOf(Mark(0.0, "1")), cues, emptyList(), 200.0, true)
    // the excerpt ends on a whole word.
    assertTrue(cues[0].text.split(' ').any { plan.openings[0].dialogue.endsWith(" $it") })
    assertEquals(listOf(Mark(0.0, "Gunpowder And Gasoline")),
      plan.resolve(mapOf(0.0 to listOf("Gunpowder and gasoline for", "Men Who Died", "Gunpowder \"And Gasoline", "Gunpowder And Gasoline"))))
  }
}
