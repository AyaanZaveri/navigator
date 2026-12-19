package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Test

class TitleCreditsTests {
  @Test
  fun `series credits its creators before the crew`() {
    val row = ProviderJSON.decode(
      """
      {"id":95396,"name":"Severance","created_by":[{"id":1,"name":"Dan Erickson","profile_path":"/dan.jpg"},{"id":1,"name":"Duplicate"}],
       "credits":{"cast":[],"crew":[{"id":2,"name":"Ben Stiller","job":"Director"}]}}
      """.trimIndent().toByteArray(Charsets.UTF_8),
    )
    val title = assertNotNull(TMDBClient.parseTitle(row, kind = CatalogKind.series, imdbID = "tt11280740"))
    assertEquals(listOf("Dan Erickson", "Ben Stiller"), title.people?.map { it.name })
    assertEquals(listOf<String?>("Creator", "Director"), title.people?.map { it.credit })
    assertEquals("dan.jpg", title.people?.firstOrNull()?.publicImage?.toHttpUrl()?.pathSegments?.last())
  }

  @Test
  fun `movie ignores creators`() {
    val row = ProviderJSON.decode(
      """
      {"id":7,"title":"Film","created_by":[{"id":1,"name":"Nobody"}],"credits":{"cast":[],"crew":[]}}
      """.trimIndent().toByteArray(Charsets.UTF_8),
    )
    val title = assertNotNull(TMDBClient.parseTitle(row, kind = CatalogKind.movie, imdbID = "tt7"))
    assertNull(title.people)
  }

  @Test
  fun `genres match their icon across provider spellings`() {
    assertEquals(Lucide.rocket, GenreIcon.icon("Science Fiction"))
    assertEquals(Lucide.rocket, GenreIcon.icon("Sci-Fi & Fantasy"))
    assertEquals(Lucide.rocket, GenreIcon.icon("sci-fi"))
    assertEquals(Lucide.cactus, GenreIcon.icon("Western"))
    assertEquals(Lucide.landmark, GenreIcon.icon("War & Politics"))
    assertEquals(Lucide.swords, GenreIcon.icon("War"))
    assertEquals(Lucide.clapperboard, GenreIcon.icon("Unheard Of"))
  }
}
