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
    assertEquals(LiveQuery.Fit.exact, fit("espn", "ESPN"))
    assertEquals(LiveQuery.Fit.start, fit("ESPN", "ESPN2 HD"))
    assertEquals(LiveQuery.Fit.start, fit("espn", "ESPN+"))
    assertEquals(LiveQuery.Fit.word, fit("lakers", "NBA: Rockets at Lakers"))
    assertEquals(LiveQuery.Fit.scattered, fit("lakers rockets", "NBA: Rockets at Lakers"))
    assertNull(fit("lakers celtics", "NBA: Rockets at Lakers"))
    assertNull(fit("tsn", "Spectrum Sportsnet"))
    assertEquals(LiveQuery.Fit.inside, fit("sportsnet", "SkySportsnet", inside = true))
    assertNull(LiveQuery(" - "))
  }

  @Test
  fun `spaces and marks do not matter`() {
    assertEquals(LiveQuery.Fit.exact, fit("cp24", "CP 24"))
    assertEquals(LiveQuery.Fit.word, fit("cp 24", "CA | CP24"))
    assertEquals(LiveQuery.Fit.start, fit("skynews", "Sky News UK"))
    assertEquals(LiveQuery.Fit.exact, fit("greys anatomy", "Grey’s Anatomy"))
    assertEquals(LiveQuery.Fit.start, fit("pokemon", "POKÉMON Horizons"))
    assertEquals(LiveQuery.Fit.word, fit("Fútbol", "Noche de FUTBOL"))
    assertEquals(LiveQuery.Fit.start, fit("россия", "РОССИЯ 1"))
    // a short word does not run into the next one.
    assertNull(fit("one", "On Edge"))
  }

  @Test
  fun `short names are written out`() {
    assertEquals(LiveQuery.Fit.start, fit("f1", "Formula 1 Grand Prix"))
    assertEquals(LiveQuery.Fit.start, fit("f1", "F1 TV"))
    assertEquals(LiveQuery.Fit.word, fit("epl", "Live: Premier League"))
    assertEquals(LiveQuery.Fit.start, fit("man utd", "Manchester United v Arsenal"))
    assertEquals(LiveQuery.Fit.start, fit("man united", "Manchester United v Arsenal"))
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
        program("Friends", -1.0, 0.0, "a"), program("Friends", 0.0, 1.0, "a"), program("Friends", 1.0, 2.0, "a"), program("News", 2.0, 3.0, "a"),
        program("Friends", 30.0, 31.0, "a"),
      ),
      "a",
    )
    book.put(listOf(program("Seinfeld", 0.0, 1.0, "b", about = "Four friends in New York."), program("Friends", 5.0, 6.0, "b"), program("Friends", 6.0, 7.0, "b")), "b")
    val found = matches("friends", book)
    assertEquals(listOf("a", "b", "b"), found.map { it.key })
    assertEquals(listOf(0L, 0L, 5L), found.map { (it.program.start.epochSecond - now.epochSecond) / 3600 })
    assertEquals(listOf(LiveProgramBook.Match.Rank.title, LiveProgramBook.Match.Rank.overview, LiveProgramBook.Match.Rank.title), found.map { it.rank })
  }

  @Test
  fun `a match can be in any part`() {
    val book = LiveProgramBook()
    book.put(listOf(program("NBA Basketball", 0.0, 1.0, "a", episode = "Rockets\tat Lakers", about = "Live from\nLos Angeles.")), "a")
    assertEquals(listOf(LiveProgramBook.Match.Rank.episode), matches("lakers", book).map { it.rank })
    assertEquals(listOf(LiveProgramBook.Match.Rank.episode), matches("nba lakers", book).map { it.rank })
    assertEquals(listOf(LiveProgramBook.Match.Rank.titleWords), matches("basketball nba", book).map { it.rank })
    assertEquals(listOf(LiveProgramBook.Match.Rank.overview), matches("los angeles", book).map { it.rank })
    assertEquals("Rockets at Lakers", matches("lakers", book)[0].program.episodeTitle)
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
    assertEquals(0, names.days("US (ESPN+ 009) | Dayton vs. George Mason (2027-01-15 12:00:10)"))
    assertNull(names.days("US (ESPN+ 009) | Dayton vs. George Mason (2027-01-13 12:00:10)"))
    // it is still the evening of the 14th in the US.
    assertEquals(0, names.days("BIG10+ 07: Basketball Thu @ Jan 14 11:30PM ET"))
    assertNull(names.days("Next | Fulham vs. Arsenal | 30-12-2026 | 20:12 (GMT)"))
    assertNull(names.days("UEFA | 32 - ARSENAL - BILBAO | Sat 09 Aug 15:45"))
    assertEquals(10, names.days("FA Player 07 : Arsenal vs Bristol City // UK Sun 24 Jan 4:00pm"))
    assertNull(names.days("BigTen 69 | Oregon v Washington St. | Basketball (W) | Fri 6th Nov 10:00PM"))
    assertEquals(LiveEventName.someDay, names.days("SEC+ / ACC extra 34: NO EVENT"))
    assertEquals(0, names.days("NHL 05: 10pm Maple Leafs @ Kings"))
  }
}

class LiveSearchIndexTests {
  private val channels = listOf(
    LiveChannel(id = "1", name = "US: ESPN HD", group = "SPORTS"), LiveChannel(id = "2", name = "US: TNT"),
    LiveChannel(id = "3", name = "US| ESPN FHD", group = "SPORTS"), LiveChannel(id = "4", name = "US: ESPN2"), LiveChannel(id = "5", name = "US: TBS"),
    LiveChannel(id = "6", name = "US: Spectrum Sportsnet"), LiveChannel(id = "7", name = "US (ESPN+ 009) | Lakers vs. Suns (2027-01-10 12:00:10)"),
    LiveChannel(id = "8", name = "US (ESPN+ 010) | Lakers vs. Heat (2027-01-16 12:00:10)"), LiveChannel(id = "9", name = "ESPN+ 34: NO EVENT"),
  )
  private val programs = listOf(
    program("SportsCenter", 0.0, 1.0, "3"), program("NBA: Rockets at Lakers", 0.0, 2.0, "2"), program("Lakers Tonight", 3.0, 4.0, "3"),
    program("Friends", 0.0, 0.5, "5"), program("Movie", 0.5, 3.0, "5", about = "The Lakers of 1987."),
  )

  private fun index(server: Server, file: File? = null, pageSize: Int = 4) =
    LiveSearchIndex(server, file, { LiveSearchIndex.Network.free }, "1", LiveSearchIndex.Ages(), rests = listOf(1.milliseconds), pageSize = pageSize)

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
    val cartoons = (1..89).map { program("Thundercats $it", 1.0, 2.0, "$it") }
    val index = filled(index(Server(channels, (1..90).map { program("Movie", 0.0, 1.0, "$it") } + cartoons + program("NBA: Heat at Thunder", 20.0, 22.0, "90"))))
    val found = search(index, "thunder").later
    assertEquals(LiveSearchResults.limit + 1 to "NBA: Heat at Thunder", found.size to found.first().program?.name)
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
            program("Lakers Tonight", 0.0, 1.0, "1"), program("NBA: Rockets at Lakers", 0.0, 2.0, "2"),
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
    assertEquals(listOf<String?>("Rockets at Lakers", "Lakers Tonight"), rows.airing.map { it.title })
    assertEquals(listOf<String?>("Lakers at Suns"), rows.channels.map { it.title })
  }

  @Test
  fun `the rows lead with what the viewer looks for`() {
    fun hit(id: String, name: String, on: String? = null, isNamesake: Boolean = false) =
      LiveSearchHit(LiveChannel(id = id, name = name).copy(current = on?.let { program(it, 0.0, 1.0, on = id) }), isNamesake = isNamesake)
    fun show(id: String, name: String, isLater: Boolean = false, isMention: Boolean = false) =
      LiveSearchHit(LiveChannel(id = id, name = "TV $id"), program(name, if (isLater) 3.0 else 0.0, 4.0, on = id), isLater, isMention = isMention)
    fun ids(hits: List<LiveSearchHit>) = hits.map { it.channel.id }
    val idle = hit("1", "NBA: LOS ANGELES LAKERS", on = "No Game Today")
    val sports = hit("2", "Sportsnet - Lakers", on = "Business")
    val game = show("3", "Lakers v Rockets")
    val next = show("4", "Backstage: Lakers", isLater = true)
    assertTrue(idle.isIdle && !sports.isIdle && !game.isIdle)

    // a channel without a game leaves its row to the next program.
    val lakers = LiveSearchResults(channels = listOf(idle, sports), airing = listOf(game, show("5", "A Dog", isMention = true)), later = listOf(next))
    assertEquals(listOf("3", "4", "2"), ids(lakers.best(3)))
    assertEquals(listOf("3", "4", "2", "1"), ids(lakers.best(9)))
    assertTrue(lakers.isOnNow && lakers.startsWithPrograms)

    // no game is on: a channel, and then the next program.
    assertEquals(listOf("2", "4", "6"), ids(LiveSearchResults(channels = listOf(idle, sports, hit("6", "Lakers 2")), later = listOf(next)).best(3)))

    val espn = LiveSearchResults(channels = listOf(hit("7", "ESPN", isNamesake = true)), airing = listOf(game))
    assertEquals(listOf("7", "3"), ids(espn.best(3)))
    assertFalse(espn.startsWithPrograms)
    // a channel called what was typed has one row, and not one more for each of its shows with its name in them.
    fun dayside(channel: LiveChannel) = LiveSearchHit(channel, program("CP24 Dayside", 3.0, 4.0, on = channel.id), isLater = true)
    val cp24 = hit("8", "CP 24", isNamesake = true)
    val own = LiveSearchResults(channels = listOf(cp24))
      .adding(LiveSearchResults(later = listOf(dayside(cp24.channel), dayside(LiveChannel(id = "9", name = "CTV")))))
    assertEquals(listOf("8", "9"), ids(own.best(3)))
    assertEquals(2, own.count)

    // only later, or only a channel without a game: a film of that name leads.
    assertFalse(LiveSearchResults(channels = listOf(idle), later = listOf(next)).isOnNow)
    assertFalse(LiveSearchResults(airing = listOf(show("5", "A Dog", isMention = true))).isOnNow)
    // one show on many stations has one row before it has two.
    val news = LiveSearchResults(airing = listOf("1", "2", "3").map { show(it, "News") } + game)
    assertEquals(listOf("News", "Lakers v Rockets", "News"), news.best(3).map { it.program?.name })

    // a guide that calls every game the same name has the teams in the episode's title, so two games are two shows.
    fun basketball(id: String, episode: String, isEpisode: Boolean = true) =
      LiveSearchHit(LiveChannel(id = id, name = "TV $id"), program("NBA Basketball", 0.0, 4.0, on = id, episode = episode), isEpisode = isEpisode)
    val games = LiveSearchResults(airing = listOf(basketball("1", "Rockets at Lakers"), basketball("2", "Rockets at Lakers"), basketball("3", "Lakers at Suns")))
    assertEquals(
      listOf("NBA Basketball: Rockets at Lakers", "NBA Basketball: Lakers at Suns", "NBA Basketball: Rockets at Lakers"),
      games.best(3).map { it.title },
    )
    assertEquals("NBA Basketball", basketball("1", "Rockets at Lakers", isEpisode = false).title)
    assertNull(idle.title)
  }

  @Test
  fun `a search finds channels and programs`(): Unit = runBlocking {
    val index = filled(index(Server(channels, programs)))
    assertTrue(index.isComplete())

    val espn = search(index, "espn")
    // the copies are one, its program is under the name, and the slot without an event is last.
    assertEquals(listOf("1", "4", "8", "9"), espn.channels.map { it.channel.id })
    assertEquals(listOf("1", "3"), espn.channels[0].channel.versions.map { it.id })
    assertEquals("SportsCenter", espn.channels[0].channel.current?.name)

    val lakers = search(index, "lakers")
    assertEquals(listOf("8"), lakers.channels.map { it.channel.id })
    assertEquals(listOf("2"), lakers.airing.map { it.channel.id })
    assertEquals("NBA: Rockets at Lakers", lakers.airing[0].channel.current?.name)
    assertEquals(listOf("Lakers Tonight", "Movie"), lakers.later.map { it.program?.name })
    assertEquals(listOf("Lakers Tonight", "Movie"), lakers.timetable.map { it.program?.name })
    // a word in a description stays out of the row over the titles.
    // the next program comes before a channel that only has the word in its name.
    assertEquals(listOf("2", "1", "8"), lakers.best(3).map { it.channel.id })
    assertEquals(listOf("2"), lakers.best(1).map { it.channel.id })
    assertEquals(listOf("Movie"), search(index, "1987").best(3).map { it.program?.name })
    assertTrue(search(index, "nothing at all").isEmpty)
    index.close()
  }

  @Test
  fun `channels of one name say where they are from`(): Unit = runBlocking {
    val index = filled(
      index(
        Server(
          listOf(
            LiveChannel(id = "1", name = "US: ESPN"), LiveChannel(id = "2", name = "UK: ESPN HD"), LiveChannel(id = "3", name = "US: ESPN News"),
            LiveChannel(id = "4", name = "Carib-Hub | ESPN (Caribbean)"),
          ),
        ),
      ),
    )
    val found = search(index, "espn")
    val named = found.channels.map { it.channel }.groupBy { it.name }.filterValues { it.size > 1 }
    assertEquals(named.keys, found.sharedNames)
    val home = Locale.forLanguageTag("en-US")
    assertNull(LiveChannel(id = "1", name = "US: ESPN").country(home))
    assertEquals("United Kingdom", LiveChannel(id = "2", name = "UK: ESPN").country(home))
    assertNull(LiveChannel(id = "2", name = "UK: ESPN").country(Locale.forLanguageTag("en-GB")))
    assertEquals("Caribbean", LiveChannel(id = "4", name = "Carib-Hub | ESPN (Caribbean)").country(home))
  }

  @Test
  fun `a feed for one event has both names`() {
    val feed = assertNotNull(LiveChannel(id = "1", name = "NHL 05: 10pm Maple Leafs @ Kings").event)
    assertEquals(LiveChannel.Event("NHL 05", "10pm Maple Leafs @ Kings"), feed)
    assertEquals("NFL SD 04", LiveChannel(id = "3", name = "NFL SD 04: 1pm Saints at Falcons").event?.feed)
    assertEquals("US (ESPN+ 131)", LiveChannel(id = "4", name = "US (ESPN+ 131) | Packers vs. Bears (2026-12-30 20:00:30)").event?.feed)
    assertNull(LiveChannel(id = "2", name = "US: ESPN").event)
  }

  @Test
  fun `hidden groups stay out and favorites lead`(): Unit = runBlocking {
    val index = filled(index(Server(channels, programs)))
    assertEquals(listOf("4", "8", "9"), search(index, "espn", hidden = setOf("SPORTS")).channels.map { it.channel.id })
    assertTrue(search(index, "sportscenter", hidden = setOf("SPORTS")).isEmpty)
    val second = LiveChannel(id = "x", name = "US: ESPN2").identity
    // the exact name is still first.
    assertEquals("1", search(index, "espn", favorites = setOf(second)).channels.first().channel.id)
    assertEquals("4", search(index, "esp", favorites = setOf(second)).channels.first().channel.id)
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
    val found = search(next, "espn")
    assertEquals(listOf("1", "3"), found.channels[0].channel.versions.map { it.id })
    assertEquals("SportsCenter", found.channels[0].channel.current?.name)
    assertEquals("Lakers Tonight", search(next, "lakers").later.first().program?.name)

    next.close()
    assertEquals(emptyList(), folder.list()?.toList())
    assertTrue(search(next, "espn").isEmpty)
  }

  @Test
  fun `an old list answers until the new one is whole`(): Unit = runBlocking {
    val server = Server(channels, programs)
    val index = filled(index(server))
    server.channels = listOf(LiveChannel(id = "10", name = "US: CNN"))
    filled(index, at = Instant.now().plusSeconds(25 * 3600))
    assertTrue(search(index, "espn").isEmpty)
    assertEquals(listOf("10"), search(index, "cnn").channels.map { it.channel.id })
  }

  @Test
  fun `a name that starts with the search comes first`(): Unit = runBlocking {
    val names = listOf("SPORTSNET ONE", "CA | TSN 2", "TSN 1", "Spectrum Sportsnet", "TSN+", "CA: Tsn 4K")
    val found = index(Server(emptyList())).results("tsn ", names.map { LiveChannel(id = it, name = it) }, emptyList(), emptySet(), emptySet(), now)
    // the server finds letters in the middle of a word too. those go last.
    assertEquals(listOf("CA | TSN 2", "TSN 1", "TSN+", "CA: Tsn 4K", "SPORTSNET ONE", "Spectrum Sportsnet"), found.channels.map { it.channel.id })
  }

  @Test
  fun `a server that stops leaves what was read`(): Unit = runBlocking {
    val server = Server(channels, programs)
    val index = index(server)
    server.isDown = true
    filled(index)
    assertFalse(index.isComplete())
    assertTrue(search(index, "espn").isEmpty)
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
    val server = Server(listOf(LiveChannel(id = "1", name = "US: ESPN"), LiveChannel(id = "2", name = "US: TNT")))
    server.find(listOf(LiveChannel(id = "1", name = "US: ESPN"), LiveChannel(id = "3", name = "US: ESPN News")), listOf(program("ESPN Special", 0.0, 1.0, "2")))
    val store = store(server)
    filled(store)
    val task = searching(store, "espn")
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
    val server = Server(listOf(LiveChannel(id = "2", name = "US: TNT")))
    server.find(listOf(LiveChannel(id = "3", name = "US: ESPN News")))
    val store = store(server)
    filled(store)
    val task = searching(store, "espn")
    until { !store.results.value.isEmpty }
    assertTrue(store.isLate.value)
    task.cancelAndJoin()
  }

  @Test
  fun `typing on does not open and close the place`(): Unit = runBlocking {
    val store = store(Server(listOf(LiveChannel(id = "1", name = "US: TNT"))))
    filled(store)
    assertTrue(store.isWaiting("t"))
    val task = searching(store, "tnt")
    until { !store.results.value.isEmpty }
    // the last answer stays until the next one.
    assertTrue(!store.isWaiting("tnt") && !store.isWaiting("tn"))
    task.cancelAndJoin()
    val other = searching(store, "espn")
    until { store.results.value.term == "espn" }
    assertTrue(!store.isWaiting("espn") && !store.isWaiting("ESPN2") && store.isWaiting("tnt"))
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
      assertEquals(SearchFilter.all, titles.filter.value)
    }
  }

  @Test
  fun `a first search waits for the server`(): Unit = runBlocking {
    val server = Server(listOf(LiveChannel(id = "3", name = "US: ESPN News")), listOf(program("Tennis", -1.0, 1.0, "3")))
    server.find(listOf(LiveChannel(id = "3", name = "US: ESPN News")))
    // low data use: the index never fills.
    val store = store(server, LiveSearchIndex.Network.nothing)
    val task = searching(store, "espn")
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
    val channels = listOf("ESPN", "TNT", "TBS", "Bravo").mapIndexed { place, name ->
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
  fun `a search leaves what fits in the guide`() = withModel(
    Show("ESPN Special", -1.0, 1.0, "2"), Show("Movie", -1.0, 1.0, "3"), Show("ESPN Classics", 3.0, 4.0, "4"),
  ) { model ->
    assertNull(model.found.value)
    val task = launch { model.filterGuide("espn") }
    until { model.found.value != null }
    val found = assertNotNull(model.found.value)
    // the channel and what is on now. a program of tonight is not on the first screen.
    assertEquals(listOf("US: ESPN", "US: TNT"), names(found))
    assertTrue(found.hasLater.value)
    assertEquals(LiveGuideStore.Phase.loaded, found.phase.value)
    assertNull(found.opensAt)
    // what is on is there before any schedule.
    val special = assertNotNull(found.program(on = "2", at = Instant.now()))
    assertTrue(special.name == "ESPN Special" && found.isMatch(special))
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
  fun `a program that starts soon is in the guide`() = withModel(Show("News", -1.0, 1.0, "2"), Show("ESPN Classics", 0.1, 1.0, "3")) { model ->
    val task = launch { model.filterGuide("espn") }
    until { model.found.value != null }
    assertEquals(listOf("US: ESPN", "US: TBS"), names(model.found.value))
    assertEquals(false, model.found.value?.hasLater?.value)
    task.cancelAndJoin()
  }

  @Test
  fun `a guide with only later programs opens at the first`() = withModel(
    Show("News", -1.0, 1.0, "2"), Show("Jeopardy!", 5.5, 6.0, "3"), Show("Jeopardy!", 5.0, 5.5, "2"), Show("Jeopardy!", 9.0, 10.0, "4"),
  ) { model ->
    val task = launch { model.filterGuide("jeopardy") }
    until { model.found.value != null }
    val found = assertNotNull(model.found.value)
    assertEquals(listOf("US: TNT", "US: TBS"), names(found))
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
