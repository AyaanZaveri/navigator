package app.navigator.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

private val now = Instant.ofEpochSecond(1_800_000_000)

private fun hours(from: Instant, hours: Double): Instant = from.plusMillis((hours * 3_600_000).toLong())

private fun program(name: String, from: Double, to: Double, on: String, episode: String? = null, about: String? = null) =
  LiveProgram(id = "$on $name $from", channelID = on, name = name, episodeTitle = episode, overview = about, start = hours(now, from), end = hours(now, to))

private suspend fun until(condition: suspend () -> Boolean) {
  var tries = 0
  while (!condition() && tries < 400) {
    delay(5)
    tries += 1
  }
}

class LiveQueryTests {
  private fun fit(term: String, text: String, inside: Boolean = false): LiveQuery.Fit? = LiveQuery(term)?.fit(text, inside = inside)

  @Test
  fun `a word fits from its start`() {
    assertEquals(LiveQuery.Fit.exact, fit("vorn", "VORN"))
    assertEquals(LiveQuery.Fit.start, fit("VORN", "VORN2 HD"))
    assertEquals(LiveQuery.Fit.start, fit("vorn", "VORN+"))
    assertEquals(LiveQuery.Fit.word, fit("lakers", "NBA: Pistons at Lakers"))
    assertEquals(LiveQuery.Fit.scattered, fit("lakers pistons", "NBA: Pistons at Lakers"))
    assertNull(fit("lakers celtics", "NBA: Pistons at Lakers"))
    assertNull(fit("ksn", "Splendor Sparksnet"))
    assertEquals(LiveQuery.Fit.inside, fit("sparksnet", "SkySparksnet", inside = true))
    assertNull(LiveQuery(" - "))
  }

  @Test
  fun `spaces and marks do not matter`() {
    assertEquals(LiveQuery.Fit.exact, fit("mp31", "MP 31"))
    assertEquals(LiveQuery.Fit.word, fit("mp 31", "CA | MP31"))
    assertEquals(LiveQuery.Fit.start, fit("vornnews", "Vorn News UK"))
    assertEquals(LiveQuery.Fit.exact, fit("maras harbour", "Mara’s Harbour"))
    assertEquals(LiveQuery.Fit.start, fit("pomelon", "POMÉLON Horizons"))
    assertEquals(LiveQuery.Fit.word, fit("Fútbol", "Noche de FUTBOL"))
    assertEquals(LiveQuery.Fit.start, fit("радуга", "РАДУГА 1"))
    // a short word does not run into the next one.
    assertNull(fit("one", "On Edge"))
  }

  @Test
  fun `short names are written out`() {
    assertEquals(LiveQuery.Fit.start, fit("f1", "Formula 1 Grand Prix"))
    assertEquals(LiveQuery.Fit.start, fit("f1", "F1 Paddock"))
    assertEquals(LiveQuery.Fit.word, fit("epl", "Live: Premier League"))
    assertEquals(LiveQuery.Fit.start, fit("man utd", "Manchester United v Everton"))
    assertEquals(LiveQuery.Fit.start, fit("man united", "Manchester United v Everton"))
  }
}

class LiveProgramBookTests {
  private fun matches(term: String, book: LiveProgramBook): List<LiveProgramBook.Match> =
    book.matches(assertNotNull(LiveQuery(term)), book.places.keys.sorted(), now = now, until = now.plusSeconds(24 * 3600))

  @Test
  fun `a search finds what is on and the next time`() {
    val book = LiveProgramBook()
    book.put(
      listOf(
        program("Neighbors", -1.0, 0.0, "a"), program("Neighbors", 0.0, 1.0, "a"), program("Neighbors", 1.0, 2.0, "a"), program("News", 2.0, 3.0, "a"),
        program("Neighbors", 30.0, 31.0, "a"),
      ),
      "a",
    )
    book.put(listOf(program("Hillcrest", 0.0, 1.0, "b", about = "Four neighbors in New York."), program("Neighbors", 5.0, 6.0, "b"), program("Neighbors", 6.0, 7.0, "b")), "b")
    val found = matches("neighbors", book)
    assertEquals(listOf("a", "b", "b"), found.map { it.key })
    assertEquals(listOf(0L, 0L, 5L), found.map { (it.program.start.epochSecond - now.epochSecond) / 3600 })
    assertEquals(listOf(LiveProgramBook.Match.Rank.title, LiveProgramBook.Match.Rank.overview, LiveProgramBook.Match.Rank.title), found.map { it.rank })
  }

  @Test
  fun `a match can be in any part`() {
    val book = LiveProgramBook()
    book.put(listOf(program("NBA Basketball", 0.0, 1.0, "a", episode = "Pistons\tat Lakers", about = "Live from\nLos Angeles.")), "a")
    assertEquals(listOf(LiveProgramBook.Match.Rank.episode), matches("lakers", book).map { it.rank })
    assertEquals(listOf(LiveProgramBook.Match.Rank.episode), matches("nba lakers", book).map { it.rank })
    assertEquals(listOf(LiveProgramBook.Match.Rank.titleWords), matches("basketball nba", book).map { it.rank })
    assertEquals(listOf(LiveProgramBook.Match.Rank.overview), matches("los angeles", book).map { it.rank })
    assertEquals("Pistons at Lakers", matches("lakers", book)[0].program.episodeTitle)
  }

  @Test
  fun `a book on disk is the same`() {
    val base = File(Files.createTempDirectory("book").toFile(), "book")
    val book = LiveProgramBook()
    book.put(listOf(program("Old", 0.0, 1.0, "a")), "a")
    book.put(listOf(program("New", 0.0, 1.0, "a", about = "é")), "a")
    book.save(base)
    val saved = assertNotNull(LiveProgramBook.open(base))
    assertEquals(listOf("New"), saved.programs("a").map { it.name })
    assertEquals("é", saved.airing("a", now)?.overview)
    assertTrue(matches("old", saved).isEmpty())
    // new lines go after the ones on disk, and both are read.
    saved.put(listOf(program("Later", 0.0, 1.0, "b")), "b")
    assertEquals(listOf("New"), saved.programs("a").map { it.name })
    assertEquals(listOf("Later"), saved.programs("b").map { it.name })
    assertEquals(listOf("Later"), saved.save(base).programs("b").map { it.name })
  }
}

/** A server with a list of channels, their schedules, and a search that can be slow or silent. */
private class Server(@Volatile var channels: List<LiveChannel>, private val programs: List<LiveProgram> = emptyList()) : LiveTVSource {
  /** Channels in one answer, whatever the request asks for. */
  @Volatile var most = Int.MAX_VALUE

  @Volatile var isDown = false
  val channelRequests: MutableList<Int> = java.util.Collections.synchronizedList(mutableListOf())
  @Volatile private var extra: List<LiveChannel> = emptyList()
  @Volatile private var found: List<LiveProgram> = emptyList()

  fun find(extra: List<LiveChannel>, found: List<LiveProgram> = emptyList()) {
    this.extra = extra
    this.found = found
  }

  override suspend fun hasLiveTV() = true

  override suspend fun liveGroups(): List<LiveChannelGroup> = emptyList()

  override suspend fun liveChannels(group: LiveChannelGroup, startIndex: Int, limit: Int): LiveChannelPage {
    if (isDown) throw IOException("timed out")
    channelRequests.add(startIndex)
    val page = channels.drop(startIndex).take(minOf(limit, most)).map { channel ->
      val current = programs.firstOrNull { it.channelID == channel.id && it.isAiring(now) }
      if (current == null) channel else channel.copy(current = current)
    }
    // some servers count only a page ahead.
    return LiveChannelPage(page, total = minOf(channels.size, startIndex + page.size + 1))
  }

  override suspend fun livePrograms(channelIDs: List<String>, from: Instant, to: Instant): List<LiveProgram> {
    if (isDown) throw IOException("timed out")
    return programs.filter { it.channelID in channelIDs && it.end > from && it.start < to }
  }

  override suspend fun setLiveFavorite(favorite: Boolean, channelID: String) {}

  override suspend fun searchLiveChannels(term: String): List<LiveChannel> {
    if (isDown) throw IOException("timed out")
    return extra
  }

  override suspend fun searchLivePrograms(term: String): List<LiveProgram> = found
}

class LiveEventNameTests {
  @Test
  fun `an event that is over is left out`() {
    // friday 15 january 2027, 08:00 utc.
    val names = LiveEventName(now)
    assertEquals(0, names.days("US (VORN+ 017) | Akron vs. Drake (2027-01-15 12:00:25)"))
    assertNull(names.days("US (VORN+ 017) | Akron vs. Drake (2027-01-13 12:00:25)"))
    // it is still the evening of the 14th in the US.
    assertEquals(0, names.days("OVAL10+ 12: Basketball Thu @ Jan 14 11:15PM ET"))
    assertNull(names.days("Next | Brentford vs. Everton | 30-12-2026 | 20:14 (GMT)"))
    assertNull(names.days("UEFA | 41 - EVERTON - PORTO | Sun 10 Aug 16:30"))
    assertEquals(10, names.days("Club Player 12 : Everton vs Brentford // UK Sun 24 Jan 4:00pm"))
    assertNull(names.days("OvalTen 52 | Arizona v Portland St. | Basketball (W) | Fri 13th Nov 9:00PM"))
    assertEquals(LiveEventName.someDay, names.days("OVAL+ / QCN extra 27: NO EVENT"))
    assertEquals(0, names.days("NHL 11: 10pm Red Wings @ Kings"))
  }
}

class LiveSearchIndexTests {
  private val channels = listOf(
    LiveChannel(id = "1", name = "US: VORN HD", group = "SPORTS"), LiveChannel(id = "2", name = "US: ZUM"),
    LiveChannel(id = "3", name = "US| VORN FHD", group = "SPORTS"), LiveChannel(id = "4", name = "US: VORN2"), LiveChannel(id = "5", name = "US: OKO"),
    LiveChannel(id = "6", name = "US: Splendor Sparksnet"), LiveChannel(id = "7", name = "US (VORN+ 017) | Lakers vs. Suns (2027-01-10 12:00:25)"),
    LiveChannel(id = "8", name = "US (VORN+ 018) | Lakers vs. Heat (2027-01-16 12:00:25)"), LiveChannel(id = "9", name = "VORN+ 27: NO EVENT"),
  )
  private val programs = listOf(
    program("SportsBench", 0.0, 1.0, "3"), program("NBA: Pistons at Lakers", 0.0, 2.0, "2"), program("Lakers Tonight", 3.0, 4.0, "3"),
    program("Neighbors", 0.0, 0.5, "5"), program("Movie", 0.5, 3.0, "5", about = "The Lakers of 1987."),
  )

  private fun index(server: Server, file: File? = null, pageSize: Int = 4) =
    LiveSearchIndex(server, file, { LiveSearchIndex.Network.free }, "1", LiveSearchIndex.Ages(), rests = listOf(1.milliseconds), pageSize = pageSize, home = Locale.CANADA)

  private suspend fun filled(index: LiveSearchIndex, at: Instant = now): LiveSearchIndex {
    index.prepare(forSearch = true, now = at)
    index.waitForFill()
    return index
  }

  private suspend fun search(index: LiveSearchIndex, term: String, hidden: Set<String> = emptySet(), favorites: Set<String> = emptySet()) =
    index.search(term, hidden, favorites, now)

  // parity: search.live-games
  /** Every cartoon with "Thunder" in its name starts before the game, and one search has only sixty of them. */
  @Test
  fun `a team's game has room beside cartoons`() = runBlocking {
    val channels = (1..90).map { LiveChannel(id = "$it", name = "US: STATION $it") }
    val cartoons = (1..89).map { program("Thundercubs $it", 1.0, 2.0, "$it") }
    val index = filled(index(Server(channels, (1..90).map { program("Movie", 0.0, 1.0, "$it") } + cartoons + program("NBA: Nets at Thunder", 20.0, 22.0, "90"))))
    val found = search(index, "thunder").later
    assertEquals(LiveSearchResults.limit + 1 to "NBA: Nets at Thunder", found.size to found.first().program?.name)
    assertEquals(LiveSearchResults.limit, search(index, "thunderc").later.size)
  }

  // parity: search.live-games
  @Test
  fun `a team's game leads and a note is no program`() = runBlocking {
    val channels = "ABCDEFG".mapIndexed { index, letter -> LiveChannel(id = "${index + 1}", name = "US: STATION $letter") }
    val index = filled(
      index(
        Server(
          channels,
          listOf(
            program("Lakers Tonight", 0.0, 1.0, "1"), program("NBA: Pistons at Lakers", 0.0, 2.0, "2"),
            // a day without a game has the next one in its description.
            program("No Game Today", 0.0, 2.0, "3", about = "Next Game: Lakers @ Suns on 2027-01-18 at 08:30PM EST"),
            program("Next Game: Lakers @ Suns on 2027-01-18 at 08:30PM EST", 0.0, 5.0, "4"), program("News", 0.0, 1.0, "5"),
            program("Next Game: Lakers @ Suns on 2027-01-18 at 08:30PM EST", 5.0, 9.0, "5"),
            // and one about a game that is over.
            program("Next Game: Heat @ Lakers on 2027-01-12 at 08:30PM EST", 0.0, 5.0, "6"),
            program("News", 0.0, 1.0, "7"), program("Lakers Pregame", 3.0, 4.0, "7"), program("NBA: Heat at Lakers", 4.0, 6.0, "7"),
          ),
        ),
      ),
    )
    val found = search(index, "lakers")
    assertEquals(listOf("2", "1", "4"), found.airing.map { it.channel.id })
    assertEquals(listOf("NBA: Heat at Lakers", "Lakers Pregame"), found.later.map { it.program?.name })
    assertEquals(listOf("Lakers Pregame", "NBA: Heat at Lakers"), found.timetable.map { it.program?.name })
    val rows = found.grouped(now)
    assertEquals(listOf<String?>("Pistons at Lakers", "Lakers Tonight"), rows.airing.map { it.title })
    assertEquals(listOf<String?>("Lakers at Suns"), rows.channels.map { it.title })
  }

  @Test
  fun `the rows lead with what the viewer looks for`() {
    fun hit(id: String, name: String, on: String? = null, isNamesake: Boolean = false) =
      LiveSearchHit(LiveChannel(id = id, name = name).copy(current = on?.let { program(it, 0.0, 1.0, on = id) }), isNamesake = isNamesake)
    fun show(id: String, name: String, isLater: Boolean = false, isMention: Boolean = false) =
      LiveSearchHit(LiveChannel(id = id, name = "TV $id"), program(name, if (isLater) 3.0 else 0.0, 4.0, on = id), isLater, isMention = isMention)
    fun ids(hits: List<LiveSearchHit>) = hits.map { it.channel.id }
    val idle = hit("1", "NBA: LA LAKERS", on = "No Game Today")
    val sports = hit("2", "NordNet - Lakers", on = "Business")
    val game = show("3", "Lakers v Pistons")
    val next = show("4", "Sideline: Lakers", isLater = true)
    assertTrue(idle.isIdle && !sports.isIdle && !game.isIdle)

    // a channel without a game comes last.
    val lakers = LiveSearchResults("lakers", channels = listOf(idle, sports), airing = listOf(game, show("5", "A Dog", isMention = true)), later = listOf(next))
    assertEquals(listOf("3", "2", "4"), ids(lakers.best(3, now)))
    assertEquals(listOf("3", "2", "4", "1"), ids(lakers.best(9, now)))
    assertTrue(lakers.isOnNow && lakers.startsWithPrograms)

    // no game is on: the name that starts with the search, and then the next program.
    val quiet = LiveSearchResults("lakers", channels = listOf(idle, sports, hit("6", "Lakers 2", on = "Business")), later = listOf(next))
    assertEquals(listOf("6", "2", "4", "1"), ids(quiet.best(4, now)))

    val vorn = LiveSearchResults("vorn", channels = listOf(hit("7", "VORN", on = "SportsBench", isNamesake = true)), airing = listOf(game))
    assertEquals(listOf("7", "3"), ids(vorn.best(3, now)))
    assertFalse(vorn.startsWithPrograms)
    // a channel called what was typed has one row, and not one more for each of its shows with its name in them.
    fun dayside(channel: LiveChannel) = LiveSearchHit(channel, program("MP31 Midday", 3.0, 4.0, on = channel.id), isLater = true)
    val mp31 = hit("8", "MP 31", isNamesake = true)
    val own = LiveSearchResults(channels = listOf(mp31))
      .adding(LiveSearchResults(later = listOf(dayside(mp31.channel), dayside(LiveChannel(id = "9", name = "QUV")))))
    assertEquals(listOf("8", "9"), ids(own.best(3, now)))
    assertEquals(2, own.count)

    // only later, or only a channel without a game: a film of that name leads.
    assertFalse(LiveSearchResults(channels = listOf(idle), later = listOf(next)).isOnNow)
    assertFalse(LiveSearchResults(airing = listOf(show("5", "A Dog", isMention = true))).isOnNow)
    // one show on many stations has one row before it has two.
    val news = LiveSearchResults(airing = listOf("1", "2", "3").map { show(it, "News") } + game)
    assertEquals(listOf("News", "Lakers v Pistons", "News"), news.best(3, now).map { it.program?.name })

    // a guide that calls every game the same name has the teams in the episode's title, so two games are two shows.
    fun basketball(id: String, episode: String, isEpisode: Boolean = true) =
      LiveSearchHit(LiveChannel(id = id, name = "TV $id"), program("NBA Basketball", 0.0, 4.0, on = id, episode = episode), isEpisode = isEpisode)
    val games = LiveSearchResults(airing = listOf(basketball("1", "Pistons at Lakers"), basketball("2", "Pistons at Lakers"), basketball("3", "Lakers at Suns")))
    assertEquals(
      listOf("NBA Basketball: Pistons at Lakers", "NBA Basketball: Lakers at Suns", "NBA Basketball: Pistons at Lakers"),
      games.best(3, now).map { it.title },
    )
    assertEquals("NBA Basketball", basketball("1", "Pistons at Lakers", isEpisode = false).title)
    assertNull(idle.title)
  }

  @Test
  fun `a search finds channels and programs`(): Unit = runBlocking {
    val index = filled(index(Server(channels, programs)))
    assertTrue(index.isComplete())

    val vorn = search(index, "vorn")
    // the copies are one, its program is under the name, and the slot without an event is last.
    assertEquals(listOf("1", "4", "8", "9"), vorn.channels.map { it.channel.id })
    assertEquals(listOf("1", "3"), vorn.channels[0].channel.versions.map { it.id })
    assertEquals("SportsBench", vorn.channels[0].channel.current?.name)

    val lakers = search(index, "lakers")
    assertEquals(listOf("8"), lakers.channels.map { it.channel.id })
    assertEquals(listOf("2"), lakers.airing.map { it.channel.id })
    assertEquals("NBA: Pistons at Lakers", lakers.airing[0].channel.current?.name)
    assertEquals(listOf("Lakers Tonight", "Movie"), lakers.later.map { it.program?.name })
    assertEquals(listOf("Lakers Tonight", "Movie"), lakers.timetable.map { it.program?.name })
    // a word in a description stays out of the row over the titles.
    // the next program comes before a channel that only has the word in its name.
    assertEquals(listOf("2", "1", "8"), lakers.best(3, now).map { it.channel.id })
    assertEquals(listOf("2"), lakers.best(1, now).map { it.channel.id })
    assertEquals(listOf("Movie"), search(index, "1987").best(3, now).map { it.program?.name })
    assertTrue(search(index, "nothing at all").isEmpty)
    index.close()
  }

  @Test
  fun `channels of one name say where they are from`(): Unit = runBlocking {
    val index = filled(
      index(
        Server(
          listOf(
            LiveChannel(id = "1", name = "US: VORN"), LiveChannel(id = "2", name = "UK: VORN HD"), LiveChannel(id = "3", name = "US: VORN News"),
            LiveChannel(id = "4", name = "Carib-Hub | VORN (Caribbean)"),
          ),
        ),
      ),
    )
    val found = search(index, "vorn")
    val named = found.channels.map { it.channel }.groupBy { it.name }.filterValues { it.size > 1 }
    assertEquals(named.keys, found.sharedNames)
    val home = Locale.forLanguageTag("en-US")
    assertNull(LiveChannel(id = "1", name = "US: VORN").country(home))
    assertEquals("United Kingdom", LiveChannel(id = "2", name = "UK: VORN").country(home))
    assertNull(LiveChannel(id = "2", name = "UK: VORN").country(Locale.forLanguageTag("en-GB")))
    assertEquals("Caribbean", LiveChannel(id = "4", name = "Carib-Hub | VORN (Caribbean)").country(home))
  }

  @Test
  fun `a feed for one event has both names`() {
    val feed = assertNotNull(LiveChannel(id = "1", name = "NHL 11: 10pm Red Wings @ Kings").event)
    assertEquals(LiveChannel.Event("NHL 11", "10pm Red Wings @ Kings"), feed)
    assertEquals("NFL SD 09", LiveChannel(id = "3", name = "NFL SD 09: 1pm Texans at Colts").event?.feed)
    assertEquals("US (VORN+ 177)", LiveChannel(id = "4", name = "US (VORN+ 177) | Titans vs. Raiders (2026-12-30 20:00:30)").event?.feed)
    assertNull(LiveChannel(id = "2", name = "US: VORN").event)
  }

  @Test
  fun `hidden groups stay out and favorites lead`(): Unit = runBlocking {
    val index = filled(index(Server(channels, programs)))
    assertEquals(listOf("4", "8", "9"), search(index, "vorn", hidden = setOf("SPORTS")).channels.map { it.channel.id })
    assertTrue(search(index, "sportsbench", hidden = setOf("SPORTS")).isEmpty)
    val second = LiveChannel(id = "x", name = "US: VORN2").identity
    // the exact name is still first.
    assertEquals("1", search(index, "vorn", favorites = setOf(second)).channels.first().channel.id)
    assertEquals("4", search(index, "vor", favorites = setOf(second)).channels.first().channel.id)
  }

  @Test
  fun `a server with its own limit loses no channel`(): Unit = runBlocking {
    val server = Server((0 until 230).map { LiveChannel(id = "c$it", name = "Channel number${it}x") })
    server.most = 20
    val index = filled(index(server, pageSize = 50))
    assertEquals(listOf("c229"), search(index, "number229x").channels.map { it.channel.id })
    assertTrue(index.isComplete())
    val asked = server.channelRequests.toList()
    assertEquals(asked.size, asked.toSet().size)
  }

  @Test
  fun `the next launch has it at once`(): Unit = runBlocking {
    val folder = Files.createTempDirectory("search").toFile()
    val file = File(folder, "index")
    val server = Server(channels, programs)
    val first = index(server, file)
    first.prepare(forSearch = false, now = now)
    first.waitForFill()
    server.isDown = true
    val next = filled(index(server, file))
    assertTrue(next.isComplete())
    val found = search(next, "vorn")
    assertEquals(listOf("1", "3"), found.channels[0].channel.versions.map { it.id })
    assertEquals("SportsBench", found.channels[0].channel.current?.name)
    assertEquals("Lakers Tonight", search(next, "lakers").later.first().program?.name)

    next.close()
    assertEquals(emptyList(), folder.list()?.toList())
    assertTrue(search(next, "vorn").isEmpty)
  }

  @Test
  fun `an old list answers until the new one is whole`(): Unit = runBlocking {
    val server = Server(channels, programs)
    val index = filled(index(server))
    server.channels = listOf(LiveChannel(id = "10", name = "US: DNW"))
    filled(index, at = Instant.now().plusSeconds(25 * 3600))
    assertTrue(search(index, "vorn").isEmpty)
    assertEquals(listOf("10"), search(index, "dnw").channels.map { it.channel.id })
  }

  @Test
  fun `a name that starts with the search comes first`(): Unit = runBlocking {
    val names = listOf("SPARTSNET ONE", "UK: TSN 3", "CA | TSN 2 [FHD]", "TSN 1 HD", "Splendor Spartsnet", "TSN+", "CA: Tsn 4K")
    val found = index(Server(emptyList())).results("tsn ", names.map { LiveChannel(id = it, name = it) }, emptyList(), emptySet(), emptySet(), now)
    // another country's channel comes after those from home. the server finds letters in the middle of a word too, and those go last.
    assertEquals(listOf("CA | TSN 2 [FHD]", "TSN 1 HD", "CA: Tsn 4K", "UK: TSN 3", "TSN+", "SPARTSNET ONE", "Splendor Spartsnet"), found.channels.map { it.channel.id })
  }

  @Test
  fun `a server that stops leaves what was read`(): Unit = runBlocking {
    val server = Server(channels, programs)
    val index = index(server)
    server.isDown = true
    filled(index)
    assertFalse(index.isComplete())
    assertTrue(search(index, "vorn").isEmpty)
  }
}

/** What makes a search over a whole guide fast, and the games that guides write in a short way. */
class LiveSearchPartsTests {
  private suspend fun index(programs: List<LiveProgram>, channels: Int): LiveSearchIndex {
    // only a channel with something on has a guide to read.
    val list = (0 until channels).map { LiveChannel(id = "$it", name = "US: Channel $it", current = program("Weather", -1.0, 0.5, on = "$it")) }
    val server = Server(list, programs = programs)
    val index = LiveSearchIndex(server, null, { LiveSearchIndex.Network.free }, "1", LiveSearchIndex.Ages(), rests = emptyList())
    index.prepare(forSearch = true, now = now)
    index.waitForFill()
    return index
  }

  private suspend fun LiveSearchIndex.find(term: String) = search(term, emptySet(), emptySet(), now)

  @Test
  fun `the parts come back in order`(): Unit = runBlocking {
    for (count in listOf(0, 1, 999, 1000, 1001, 4321)) {
      val numbers = (0 until count).toList()
      assertEquals(numbers.map { it * 2 }, sideBySide(numbers) { part -> part.map { it * 2 } })
    }
  }

  @Test
  fun `a large guide finds the same on each core`(): Unit = runBlocking {
    val book = LiveProgramBook()
    for (at in 0 until 3000) book.put(listOf(program(if (at % 7 == 0) "Lakers Tonight" else "News", 0.0, 1.0, on = "$at")), "$at")
    val keys = (0 until 3000).map { "$it" }
    val query = LiveQuery("lakers")!!
    val end = now.plusSeconds(86400)
    val found = book.search(query, keys, now = now, until = end)
    assertEquals(429, found.size)
    assertEquals(book.matches(query, keys, now = now, until = end), found)
  }

  @Test
  fun `one or two letters look only in names`(): Unit = runBlocking {
    val index = index(
      listOf(
        program("Lakers Tonight", 0.0, 1.0, on = "1"), program("News", 0.0, 1.0, on = "2", about = "A look at Los Angeles."),
        program("Drama", 0.0, 1.0, on = "3", episode = "Lagoon"),
      ),
      channels = 4,
    )
    for (term in listOf("l", "la")) assertEquals(setOf("1", "3"), index.find(term).airing.map { it.channel.id }.toSet(), term)
    assertEquals(listOf("2"), index.find("los").airing.map { it.channel.id })
    // two signs can be a whole word.
    assertTrue(LiveQuery("f1")?.isShort == false && LiveQuery("相撲")?.isShort == false && LiveQuery("é")?.isShort == true)
  }

  @Test
  fun `a team's whole name finds its short one`(): Unit = runBlocking {
    val index = index(
      listOf(
        program("College Football: Arkansas vs. Florida", 3.0, 6.0, on = "1"), program("Florida Sunrise", 3.0, 6.0, on = "2"),
        program("College Football: Arkansas vs. Florida", 3.0, 6.0, on = "3", about = "The Florida Gators play the Razorbacks."),
        program("NBA Basketball: Lakers at Grizzlies", 4.0, 6.0, on = "1"), program("NBA Basketball: Kings at Sharks", 7.0, 9.0, on = "2"),
      ),
      channels = 4,
    )
    val gators = index.find("florida gators").grouped(now)
    assertEquals(1, gators.later.size)
    assertEquals(listOf("1", "3"), gators.later[0].channels.map { it.id }.sorted())
    assertTrue(!gators.later[0].isMention && gators.hasTeamGame)
    assertEquals(listOf("Lakers at Grizzlies"), index.find("los angeles lakers").grouped(now).later.map { it.title })
    // one word can be a film's name, so its later game waits for the titles.
    assertFalse(index.find("lakers").grouped(now).hasTeamGame)
    assertFalse(index.find("florida").grouped(now).hasTeamGame)
  }
}

class LiveSearchStoreTests {
  private fun store(server: Server, network: LiveSearchIndex.Network = LiveSearchIndex.Network.free) = LiveSearchStore(
    server,
    LiveSearchIndex(server, null, { network }, "1", LiveSearchIndex.Ages(), rests = emptyList()),
    settle = 20.milliseconds,
  )

  private suspend fun filled(store: LiveSearchStore) {
    store.index.prepare(forSearch = true, now = now)
    store.index.waitForFill()
  }

  private fun CoroutineScope.searching(store: LiveSearchStore, term: String): Job =
    launch { store.search(term, emptySet(), emptySet()) { now } }

  @Test
  fun `the server adds to the end`(): Unit = runBlocking {
    val server = Server(listOf(LiveChannel(id = "1", name = "US: VORN"), LiveChannel(id = "2", name = "US: ZUM")))
    server.find(listOf(LiveChannel(id = "1", name = "US: VORN"), LiveChannel(id = "3", name = "US: VORN News")), listOf(program("VORN Special", 0.0, 1.0, "2")))
    val store = store(server)
    filled(store)
    val task = searching(store, "vorn")
    until { store.results.value.channels.size == 1 }
    assertFalse(store.isWaiting.value)
    until { store.results.value.channels.size == 2 }
    assertEquals(listOf("1", "3"), store.results.value.channels.map { it.channel.id })
    assertEquals(listOf("2"), store.results.value.airing.map { it.channel.id })
    assertFalse(store.isLate.value)
    task.cancelAndJoin()
  }

  @Test
  fun `nothing opens over a settled page`(): Unit = runBlocking {
    val server = Server(listOf(LiveChannel(id = "2", name = "US: ZUM")))
    server.find(listOf(LiveChannel(id = "3", name = "US: VORN News")))
    val store = store(server)
    filled(store)
    val task = searching(store, "vorn")
    until { !store.results.value.isEmpty }
    assertTrue(store.isLate.value)
    task.cancelAndJoin()
  }

  @Test
  fun `typing on does not open and close the place`(): Unit = runBlocking {
    val store = store(Server(listOf(LiveChannel(id = "1", name = "US: ZUM"))))
    filled(store)
    assertTrue(store.isWaiting("z"))
    val task = searching(store, "zum")
    until { !store.results.value.isEmpty }
    // the last answer stays until the next one.
    assertTrue(!store.isWaiting("zum") && !store.isWaiting("zu"))
    task.cancelAndJoin()
    val other = searching(store, "vorn")
    until { store.results.value.term == "vorn" }
    assertTrue(!store.isWaiting("vorn") && !store.isWaiting("VORN2") && store.isWaiting("zum"))
    other.cancelAndJoin()
    // a search without a letter has an answer too.
    val last = searching(store, "!")
    until { store.results.value.term == "!" }
    assertFalse(store.isWaiting("!"))
    last.cancelAndJoin()
  }

  @Test
  fun `the filter stays while the viewer types`(): Unit = runBlocking {
    val titles = SearchStore()
    for (filter in listOf(SearchFilter.live, SearchFilter.movie)) {
      titles.selectFilter(filter)
      // ends before anything is asked.
      val task = launch { titles.search("lake") }
      until { titles.results.value.term == "lake" }
      assertEquals(filter, titles.filter.value)
      task.cancelAndJoin()
      titles.search("")
      assertEquals(if (filter == SearchFilter.live) SearchFilter.live else SearchFilter.all, titles.filter.value)
    }
  }

  @Test
  fun `a first search waits for the server`(): Unit = runBlocking {
    val server = Server(listOf(LiveChannel(id = "3", name = "US: VORN News")), listOf(program("Tennis", -1.0, 1.0, "3")))
    server.find(listOf(LiveChannel(id = "3", name = "US: VORN News")))
    // low data use: the index never fills.
    val store = store(server, LiveSearchIndex.Network.nothing)
    val task = searching(store, "vorn")
    until { store.isWaiting.value }
    assertTrue(store.isWaiting.value)
    until { !store.isWaiting.value }
    assertFalse(store.isLate.value)
    until { store.results.value.channels.firstOrNull()?.channel?.current != null }
    assertEquals("Tennis", store.results.value.channels.firstOrNull()?.channel?.current?.name)
    task.cancelAndJoin()
    store.search(" ", emptySet(), emptySet())
    assertTrue(store.results.value.isEmpty)
  }
}

class LiveGuideFilterTests {
  private data class Show(val name: String, val from: Double, val to: Double, val channel: String)

  /** A model whose index has every channel, with programs that start `from` hours from now. */
  private fun withModel(vararg shows: Show, test: suspend CoroutineScope.(LiveTVModel) -> Unit): Unit = runBlocking {
    val clock = Instant.now()
    val channels = listOf("VORN", "ZUM", "OKO", "Pavo").mapIndexed { place, name ->
      LiveChannel(id = "${place + 1}", name = "US: $name").copy(airs = true)
    }
    val server = Server(
      channels,
      shows.map { LiveProgram(id = "${it.channel}-${it.name}", channelID = it.channel, name = it.name, start = hours(clock, it.from), end = hours(clock, it.to)) },
    )
    // the model's loads run on this thread, apart from the test, which would wait for them.
    val scope = CoroutineScope(coroutineContext + Job())
    val model = LiveTVModel(server, "test", InMemorySettingsStore(), scope)
    model.start()
    model.prepareSearch(opened = true)
    model.finder.index.waitForFill()
    try {
      test(model)
    } finally {
      scope.cancel()
      model.close()
    }
  }

  private fun names(guide: LiveGuideStore?): List<String> = (0 until (guide?.total?.value ?: 0)).mapNotNull { guide?.channel(at = it)?.name }

  @Test
  fun `browsing all pages the index without changing the guide`(): Unit = runBlocking {
    val defaults = InMemorySettingsStore()
    defaults.setString("livetv.group.test", "favorites")
    val channels = listOf(
      LiveChannel(id = "1", name = "US: VORN", group = "SPORTS"), LiveChannel(id = "2", name = "US: ZUM").copy(airs = true),
      LiveChannel(id = "3", name = "US: OKO"), LiveChannel(id = "4", name = "US: ZUM HD"),
    )
    val clock = Instant.now()
    val server = Server(channels, listOf(LiveProgram(id = "game", channelID = "2", name = "Tennis", start = clock.minusSeconds(60), end = clock.plusSeconds(60))))
    val model = LiveTVModel(server, "test", defaults, this)
    try {
      model.setHidden(true, listOf(LiveChannelGroup.Named("SPORTS")))
      val selected = model.guide.value
      model.prepareSearch(opened = true)
      model.finder.index.waitForFill()
      server.isDown = true
      val pages = assertNotNull(model.finder.index.channelPages())
      assertEquals(listOf("3", "4"), pages(2, 2).channels.map { it.id })
      val browser = model.channelsForSearch()
      browser.start()
      assertEquals(listOf("US: ZUM", "US: OKO"), names(browser))
      val hit = assertNotNull(browser.searchHit(0))
      assertEquals(listOf("2", "4"), hit.channel.versions.map { it.id })
      assertTrue(hit.channel.current?.name == "Tennis" && !hit.isLater && hit.program == null)
      assertTrue(model.selected.value == LiveChannelGroup.Favorites && model.guide.value === selected && model.found.value == null)
      model.setHidden(false, listOf(LiveChannelGroup.Named("SPORTS")))
      val visible = model.channelsForSearch()
      visible.start()
      assertEquals("1", visible.searchHit(0)?.channel?.id)
    } finally {
      model.retire()
      model.close()
    }
  }

  @Test
  fun `browsing without an index can retry the all list`(): Unit = runBlocking {
    val server = Server(listOf(LiveChannel(id = "1", name = "US: VORN")))
    val model = LiveTVModel(server, "test", InMemorySettingsStore(), this, index = LiveSearchIndex(server, network = { LiveSearchIndex.Network.nothing }))
    try {
      model.prepareSearch(opened = true)
      val browser = model.channelsForSearch()
      server.isDown = true
      browser.start()
      assertEquals(LiveGuideStore.Phase.failed, browser.phase.value)
      server.isDown = false
      browser.start()
      assertTrue(browser.phase.value == LiveGuideStore.Phase.loaded && browser.searchHit(0)?.channel?.id == "1")
    } finally {
      model.retire()
      model.close()
    }
  }

  @Test
  fun `a search leaves what fits in the guide`() = withModel(
    Show("VORN Special", -1.0, 1.0, "2"), Show("Movie", -1.0, 1.0, "3"), Show("VORN Classics", 3.0, 4.0, "4"),
  ) { model ->
    assertNull(model.found.value)
    val task = launch { model.filterGuide("vorn") }
    until { model.found.value != null }
    val found = assertNotNull(model.found.value)
    // the channel and what is on now. a program of tonight is not on the first screen.
    assertEquals(listOf("US: VORN", "US: ZUM"), names(found))
    assertTrue(found.hasLater.value)
    assertEquals(LiveGuideStore.Phase.loaded, found.phase.value)
    assertNull(found.opensAt)
    // what is on is there before any schedule.
    val special = assertNotNull(found.program(on = "2", at = Instant.now()))
    assertTrue(special.name == "VORN Special" && found.isMatch(special))
    assertFalse(found.isMatch(LiveProgram(id = "x", channelID = "3", name = "Movie", start = Instant.now(), end = Instant.now())))
    // the search in the search tab has nothing to do with it.
    assertTrue(model.finder.results.value.isEmpty)
    // the server's answer has the same channels, so the guide on screen stays.
    delay(400)
    assertSame(found, model.found.value)
    task.cancelAndJoin()
    model.filterGuide("")
    assertNull(model.found.value)
    assertEquals(4, names(model.guide.value).size)
  }

  @Test
  fun `a program that starts soon is in the guide`() = withModel(Show("News", -1.0, 1.0, "2"), Show("VORN Classics", 0.1, 1.0, "3")) { model ->
    val task = launch { model.filterGuide("vorn") }
    until { model.found.value != null }
    assertEquals(listOf("US: VORN", "US: OKO"), names(model.found.value))
    assertEquals(false, model.found.value?.hasLater?.value)
    task.cancelAndJoin()
  }

  @Test
  fun `a guide with only later programs opens at the first`() = withModel(
    Show("News", -1.0, 1.0, "2"), Show("Quizzard!", 5.5, 6.0, "3"), Show("Quizzard!", 5.0, 5.5, "2"), Show("Quizzard!", 9.0, 10.0, "4"),
  ) { model ->
    val task = launch { model.filterGuide("quizzard") }
    until { model.found.value != null }
    val found = assertNotNull(model.found.value)
    assertEquals(listOf("US: ZUM", "US: OKO"), names(found))
    assertTrue(abs(assertNotNull(found.opensAt).epochSecond - Instant.now().epochSecond - 5 * 3600) < 60)
    assertTrue(found.hasLater.value)
    task.cancelAndJoin()
  }

  @Test
  fun `a search without an answer leaves an empty guide`() = withModel { model ->
    val task = launch { model.filterGuide("nothing") }
    until { model.found.value != null }
    assertEquals(0, model.found.value?.total?.value)
    assertEquals(LiveGuideStore.Phase.loaded, model.found.value?.phase?.value)
    task.cancelAndJoin()
  }
}
