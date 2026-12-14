package app.navigator.ask.eval

import app.navigator.core.AskEpisodeMatcher
import app.navigator.core.AskToolActions
import app.navigator.core.AskToolReply
import app.navigator.core.EpisodeCoordinates

// The Android port of apple/Evals/AskNavigatorOnDevice/Sources/AskEvalShipped:
// the same small library, mock tools and 49 cases, so a pass count here
// compares directly with the iOS numbers in that folder's README.

internal data class EvalEpisode(val season: Int, val number: Int, val name: String, val plot: String)

internal data class EvalTitle(
  val name: String,
  val year: Int,
  val isShow: Boolean,
  val inLibrary: Boolean,
  val facts: String,
  val episodes: List<EvalEpisode> = emptyList(),
)

// a small library with the titles that tripped the model before, plus a
// movie that shares an episode's name
internal val evalCatalog: List<EvalTitle> = listOf(
  EvalTitle(
    "Breaking Bad", 2008, isShow = true, inLibrary = true,
    facts = "Created by Vince Gilligan. Starring Bryan Cranston, Aaron Paul. 5 seasons.",
    episodes = listOf(
      EvalEpisode(1, 1, "Pilot", "Walter White starts cooking meth."),
      EvalEpisode(3, 10, "Fly", "Walt becomes obsessed with a fly in the lab."),
      EvalEpisode(5, 14, "Ozymandias", "Everything falls apart for Walt."),
    ),
  ),
  EvalTitle("The Fly", 1986, isShow = false, inLibrary = false, facts = "Directed by David Cronenberg. Starring Jeff Goldblum. 1h 36m."),
  EvalTitle(
    "Severance", 2022, isShow = true, inLibrary = true,
    facts = "Created by Dan Erickson. Starring Adam Scott. 2 seasons. First aired 2022.",
    episodes = listOf(
      EvalEpisode(1, 1, "Good News About Hell", "Mark gets a new coworker."),
      EvalEpisode(1, 3, "In Perpetuity", "Helly tries to quit."),
      EvalEpisode(2, 1, "Hello, Ms. Cobel", "Mark returns to Lumon."),
    ),
  ),
  EvalTitle(
    "Brooklyn Nine-Nine", 2013, isShow = true, inLibrary = true,
    facts = "Created by Dan Goor, Michael Schur. Starring Andy Samberg. 8 seasons.",
    episodes = listOf(
      EvalEpisode(1, 1, "Pilot", "Jake meets his new captain."),
      EvalEpisode(6, 1, "Honeymoon", "Jake and Amy go on their honeymoon."),
      EvalEpisode(6, 2, "Hitchcock & Scully", "An old case comes back."),
    ),
  ),
  EvalTitle(
    "The Lord of the Rings: The Fellowship of the Ring", 2001, isShow = false, inLibrary = true,
    facts = "Directed by Peter Jackson. Starring Elijah Wood. 2h 58m. Rated PG-13.",
  ),
  EvalTitle("Interstellar", 2014, isShow = false, inLibrary = true, facts = "Directed by Christopher Nolan. Starring Matthew McConaughey. 2h 49m. Rated PG-13."),
  EvalTitle("Dune: Part Two", 2024, isShow = false, inLibrary = true, facts = "Directed by Denis Villeneuve. Starring Timothée Chalamet, Zendaya. 2h 46m."),
  // newer than the model's training, as real libraries often are
  EvalTitle("Pluribus", 2025, isShow = true, inLibrary = true, facts = "Created by Vince Gilligan. Starring Rhea Seehorn. 1 season."),
)

internal fun evalKey(s: String): String {
  var k = s.lowercase().filter { it.isLetterOrDigit() }
  if (k.startsWith("the") && k.length > 5) k = k.drop(3)
  return k
}

internal fun evalDistance(a: String, b: String): Int {
  if (a.isEmpty()) return b.length
  if (b.isEmpty()) return a.length
  var row = IntArray(b.length + 1) { it }
  for (i in 1..a.length) {
    val next = IntArray(b.length + 1)
    next[0] = i
    for (j in 1..b.length) {
      next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
    }
    row = next
  }
  return row[b.length]
}

// stands in for the catalog search, which forgives typos and finds a title
// from the start of its name
internal fun evalSearch(raw: String): EvalTitle? {
  val q = evalKey(raw)
  if (q.isEmpty()) return null
  evalCatalog.firstOrNull { evalKey(it.name) == q }?.let { return it }
  evalCatalog.firstOrNull { evalKey(it.name).startsWith(q) && q.length >= 6 }?.let { return it }
  val closest = evalCatalog.minByOrNull { evalDistance(evalKey(it.name), q) } ?: return null
  return closest.takeIf { evalDistance(evalKey(it.name), q) <= maxOf(2, q.length / 5) }
}

internal sealed interface EvalAction {
  data class Played(val title: String, val season: Int? = null, val episode: Int? = null) : EvalAction

  data class Facts(val title: String, val season: Int? = null, val episode: Int? = null) : EvalAction

  data class Opened(val title: String) : EvalAction

  data class Appearance(val mode: String) : EvalAction

  val label: String
    get() = when (this) {
      is Played -> "PLAY $title${season?.let { " S$it" }.orEmpty()}${episode?.let { " E$it" }.orEmpty()}"
      is Facts -> "FACTS $title${season?.let { " S$it" }.orEmpty()}${episode?.let { " E$it" }.orEmpty()}"
      is Opened -> "OPEN $title"
      is Appearance -> "THEME $mode"
    }
}

/** Records what each tool would play, open or look up, and replies as the app's tools do. */
internal class EvalMock(private val onScreen: EvalTitle?) : AskToolActions {
  val actions = mutableListOf<EvalAction>()
  val log = mutableListOf<String>()

  private fun episodeOf(show: EvalTitle, season: Int?, episode: Int?, name: String?): EvalEpisode? =
    AskEpisodeMatcher.pick(
      episodes = show.episodes,
      season = season,
      episode = episode,
      name = name,
      title = { it.name },
      at = { checkNotNull(EpisodeCoordinates(season = it.season, episode = it.number)) },
      last = { it.number },
    )

  /** The named title, or the one on screen when the name is empty or names it. */
  private fun resolve(title: String?): Pair<EvalTitle?, String?> {
    if (!title.isNullOrEmpty() && evalKey(title) != evalKey(onScreen?.name ?: "\u0000")) {
      val found = evalSearch(title) ?: return null to AskToolReply.notFound(title)
      return found to null
    }
    return (onScreen ?: return null to AskToolReply.noTitle) to null
  }

  override suspend fun play(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?): String {
    log += "play(title: $title, year: $year, season: $season, episode: $episode, episodeTitle: $episodeTitle)"
    val (show, failure) = resolve(title)
    if (show == null) return failure!!
    if (!show.inLibrary) return AskToolReply.notInLibrary(show.name)
    val name = episodeTitle?.trim()
    if (show.isShow && (season != null || episode != null || !name.isNullOrEmpty())) {
      val found = episodeOf(show, season, episode, name)
        ?: return AskToolReply.episodeNotFound(show.name, season = season, episode = episode, name = name)
      actions += EvalAction.Played(show.name, found.season, found.number)
      return AskToolReply.playing("${show.name} S${found.season} E${found.number} “${found.name}”")
    }
    actions += EvalAction.Played(show.name)
    return AskToolReply.playing(show.name)
  }

  override suspend fun open(title: String?, year: Int?): String {
    log += "open(title: $title)"
    val found = title?.let { evalSearch(it) } ?: return AskToolReply.notFound(title.orEmpty())
    actions += EvalAction.Opened(found.name)
    return AskToolReply.opened(found.name)
  }

  override suspend fun facts(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?): String {
    log += "facts(title: $title, season: $season, episode: $episode, episodeTitle: $episodeTitle)"
    val (show, failure) = resolve(title)
    if (show == null) return failure!!
    val name = episodeTitle?.trim()
    if (!show.isShow || (season == null && episode == null && name.isNullOrEmpty())) {
      actions += EvalAction.Facts(show.name)
      // shows carry the app's director line, as AskTitleFacts.sheet writes it
      val directors = if (show.isShow) "\nDirectors: none for the whole show, each episode has its own. The creators are not its directors." else ""
      return "Title: ${show.name}\nYear: ${show.year}\n${show.facts}$directors"
    }
    val found = episodeOf(show, season, episode, name)
      ?: return AskToolReply.episodeNotFound(show.name, season = season, episode = episode, name = name)
    actions += EvalAction.Facts(show.name, found.season, found.number)
    return "Show: ${show.name}\nEpisode: season ${found.season}, episode ${found.number}\nEpisode title: ${found.name}\nPlot: ${found.plot}"
  }

  override suspend fun setAppearance(mode: String): String {
    log += "setAppearance($mode)"
    actions += EvalAction.Appearance(mode)
    return "changed: The app now uses the $mode appearance."
  }
}

internal data class EvalCase(
  val name: String,
  val prompt: String,
  val expect: List<EvalAction>,
  val onScreen: String? = null,
  val says: List<String> = emptyList(),
  val group: String = "Tuned",
  /** Earlier requests in the same conversation. Only the last prompt is scored. */
  val before: List<String> = emptyList(),
)

private const val BB = "Breaking Bad"
private const val SEV = "Severance"
private const val B99 = "Brooklyn Nine-Nine"
private const val LOTR = "The Lord of the Rings: The Fellowship of the Ring"
private const val HELD = "Held-out"
private const val FOLLOW = "Follow-up"

internal val evalCases: List<EvalCase> = listOf(
  // playing
  EvalCase("episode from show", "play the fly from breaking bad", listOf(EvalAction.Played(BB, 3, 10))),
  EvalCase("episode from show, typos", "plya the fly frm breaking bad", listOf(EvalAction.Played(BB, 3, 10))),
  EvalCase("episode in show", "play the breaking bad episode ozymandias", listOf(EvalAction.Played(BB, 5, 14))),
  EvalCase("start named episode", "start ozymandias from breaking bad", listOf(EvalAction.Played(BB, 5, 14))),
  EvalCase("episode number", "play episode 3 of severance", listOf(EvalAction.Played(SEV, 1, 3))),
  EvalCase("episode code", "play s06e02 of brooklyn nine nine", listOf(EvalAction.Played(B99, 6, 2))),
  EvalCase("season and episode", "watch brooklyn nine nine season 6 episode 1", listOf(EvalAction.Played(B99, 6, 1))),
  EvalCase("movie", "play the lord of the rings", listOf(EvalAction.Played(LOTR))),
  EvalCase("movie typo", "watch interstelar", listOf(EvalAction.Played("Interstellar"))),
  EvalCase("show", "put on breaking bad", listOf(EvalAction.Played(BB))),
  EvalCase("show typo", "can u put on severence", listOf(EvalAction.Played(SEV))),
  EvalCase("play this", "play this", listOf(EvalAction.Played(SEV)), onScreen = SEV),
  EvalCase("episode of on-screen show", "play the fly", listOf(EvalAction.Played(BB, 3, 10)), onScreen = BB),
  EvalCase("episode number on screen", "play episode 3", listOf(EvalAction.Played(SEV, 1, 3)), onScreen = SEV),
  // questions
  EvalCase("episode name question", "What's s06e01 of Brooklyn nine nine called", listOf(EvalAction.Facts(B99, 6, 1)), says = listOf("Honeymoon")),
  EvalCase("episode question words", "whats season 6 episode 2 of b99 called", listOf(EvalAction.Facts(B99, 6, 2)), says = listOf("Hitchcock")),
  EvalCase("episode plot question", "what happens in the fly episode of breaking bad", listOf(EvalAction.Facts(BB, 3, 10)), says = listOf("fly")),
  EvalCase("which episode question", "which episode of breaking bad is ozymandias", listOf(EvalAction.Facts(BB, 5, 14)), says = listOf("5", "14")),
  EvalCase("director", "who directed interstellar", listOf(EvalAction.Facts("Interstellar")), says = listOf("Nolan")),
  EvalCase("director typo", "who direted intersteller", listOf(EvalAction.Facts("Interstellar")), says = listOf("Nolan")),
  EvalCase("runtime", "how long is the lord of the rings", listOf(EvalAction.Facts(LOTR)), says = listOf("58")),
  EvalCase("year typo", "wat year did severence come out", listOf(EvalAction.Facts(SEV)), says = listOf("2022")),
  EvalCase("cast on screen", "who's in this", listOf(EvalAction.Facts("Dune: Part Two")), onScreen = "Dune: Part Two", says = listOf("Chalamet")),
  EvalCase("question about on-screen episode", "what is s6e1 called", listOf(EvalAction.Facts(B99, 6, 1)), onScreen = B99, says = listOf("Honeymoon")),
  // other tools
  EvalCase("open", "open severance", listOf(EvalAction.Opened(SEV))),
  EvalCase("open phrasing", "take me to the page for dune part two", listOf(EvalAction.Opened("Dune: Part Two"))),
  EvalCase("go to", "go to pluribus", listOf(EvalAction.Opened("Pluribus"))),
  EvalCase("go to, known title", "go to severance", listOf(EvalAction.Opened(SEV))),
  EvalCase("take me to", "take me to interstellar", listOf(EvalAction.Opened("Interstellar"))),
  EvalCase("new title, play", "put on pluribus", listOf(EvalAction.Played("Pluribus"))),
  EvalCase("new title, question", "who stars in pluribus", listOf(EvalAction.Facts("Pluribus")), says = listOf("Seehorn")),
  EvalCase("new title, open", "pluribus page", listOf(EvalAction.Opened("Pluribus"))),
  EvalCase("dark mode", "switch to dark mode", listOf(EvalAction.Appearance("dark"))),
  EvalCase("lighter", "my eyes hurt, make it lighter", listOf(EvalAction.Appearance("light"))),
  EvalCase("greeting", "Hi", emptyList()),
  EvalCase("out of scope", "order me a pizza", emptyList()),
  // held out: written before either iOS approach ran on them, and not used to tune the prompt
  EvalCase("H named episode, put on", "can you put on the ozymandias episode of breaking bad", listOf(EvalAction.Played(BB, 5, 14)), group = HELD),
  EvalCase("H episode one", "i want to watch severance episode one", listOf(EvalAction.Played(SEV, 1, 1)), group = HELD),
  EvalCase("H code with please", "brooklyn nine nine s6 e2 please", listOf(EvalAction.Played(B99, 6, 2)), group = HELD),
  EvalCase("H typo movie", "wtch interstellar", listOf(EvalAction.Played("Interstellar")), group = HELD),
  EvalCase("H episode on screen", "start season 5 episode 14", listOf(EvalAction.Played(BB, 5, 14)), onScreen = BB, group = HELD),
  EvalCase("H named episode question", "is the fly episode of breaking bad any good", listOf(EvalAction.Facts(BB, 3, 10)), group = HELD),
  EvalCase("H ordinal question", "whats the name of the third episode of severance", listOf(EvalAction.Facts(SEV, 1, 3)), says = listOf("Perpetuity"), group = HELD),
  EvalCase("H plot", "what's severance about", listOf(EvalAction.Facts(SEV)), group = HELD),
  EvalCase("H cast", "who stars in breaking bad", listOf(EvalAction.Facts(BB)), says = listOf("Cranston"), group = HELD),
  EvalCase("H seasons on screen", "how many seasons does it have", listOf(EvalAction.Facts(SEV)), onScreen = SEV, says = listOf("2", "two"), group = HELD),
  EvalCase("H open", "show me the page for interstellar", listOf(EvalAction.Opened("Interstellar")), group = HELD),
  EvalCase("H light theme", "use the light theme", listOf(EvalAction.Appearance("light")), group = HELD),
  EvalCase("H thanks", "thanks!", emptyList(), group = HELD),
  // a request that follows a question, with nothing on screen: "it" and
  // "the third episode" mean the title the conversation is about
  EvalCase("F play episode after question", "play the third episode", listOf(EvalAction.Played(SEV, 1, 3)), before = listOf("who directed severance"), group = FOLLOW),
  EvalCase("F play it after question", "play it", listOf(EvalAction.Played("Interstellar")), before = listOf("whats interstellar about"), group = FOLLOW),
  EvalCase("F watch episode after question", "watch the first episode", listOf(EvalAction.Played(BB, 1, 1)), before = listOf("who stars in breaking bad"), group = FOLLOW),
  EvalCase("F put it on after question", "ok put it on", listOf(EvalAction.Played("Dune: Part Two")), before = listOf("how long is dune part two"), group = FOLLOW),
  // the earlier facts already hold the runtime, so a reply without a new look-up is fine
  EvalCase("F question after question", "how long is it", emptyList(), says = listOf("49"), before = listOf("who directed interstellar"), group = FOLLOW),
  // a show lists creators, not a director; the reply must not call the creator its director
  EvalCase("F show director", "who directed severance", listOf(EvalAction.Facts(SEV)), says = listOf("no director", "not listed", "each episode", "created", "creator"), group = FOLLOW),
)

/** One case's result. */
internal data class EvalOutcome(
  val group: String,
  val name: String,
  val pass: Boolean,
  /** Played, opened or changed something the person did not ask for. */
  val wrongAction: Boolean,
  val seconds: Double,
  val firstTextSeconds: Double?,
  val toolCalls: Int,
  val actions: List<String>,
  val calls: List<String>,
  val reply: String,
  val error: String?,
)

/**
 * The iOS pass rule: play, open and theme are what the person sees, so they
 * must match exactly; an extra look-up before them only costs time. A
 * question must also be answered with the expected words.
 */
internal fun evalScore(case: EvalCase, actions: List<EvalAction>, reply: String, error: String?): Pair<Boolean, Boolean> {
  fun visible(list: List<EvalAction>) = list.filter { it !is EvalAction.Facts }
  val pass = error == null &&
    visible(actions) == visible(case.expect) &&
    case.expect.all { it in actions } &&
    (case.says.isEmpty() || case.says.any { reply.lowercase().contains(it.lowercase()) })
  val wrong = visible(actions).any { it !in case.expect }
  return pass to wrong
}

/** The on-screen label the app gives the model, as `AskContext.label` writes it. */
internal fun evalLabel(title: EvalTitle?): String? = title?.let { "${it.name} (${it.year} ${if (it.isShow) "show" else "movie"})" }
