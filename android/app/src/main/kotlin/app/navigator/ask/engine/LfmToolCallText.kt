package app.navigator.ask.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Reads tool calls that an LFM2 model wrote as text. LiteRT-LM parses the
 * calls it finds between `<|tool_call_start|>` and `<|tool_call_end|>`;
 * a small model sometimes writes the same Python-style list without the
 * markers, or a call LiteRT-LM fails to parse, and that text would
 * otherwise show as the reply:
 *
 *     [playTitle(title="Dune", year=2021), openTitlePage(title='Up')]
 *
 * Only names in the tool list count, so a reply that mentions brackets
 * stays text.
 */
internal object LfmToolCallText {
  const val START = "<|tool_call_start|>"
  const val END = "<|tool_call_end|>"

  /** One call the text holds. */
  data class Call(val name: String, val arguments: JsonObject)

  /** The calls in [text], and the text with them removed and trimmed. */
  data class Result(val calls: List<Call>, val text: String)

  fun extract(text: String, toolNames: Set<String>): Result {
    val calls = mutableListOf<Call>()
    val kept = StringBuilder()
    var index = 0
    while (index < text.length) {
      val span = nextCallSpan(text, index, toolNames)
      if (span == null) {
        kept.append(text, index, text.length)
        break
      }
      kept.append(text, index, span.start)
      calls += span.calls
      index = span.end
    }
    return Result(calls, kept.toString().replace(START, "").replace(END, "").trim())
  }

  /**
   * The part of a reply that is still streaming which is safe to show: it
   * stops before a call marker, a `[` that starts a known tool's name, or
   * a `[` or name at the end that could still become one.
   */
  fun visiblePrefix(text: String, toolNames: Set<String>): String {
    var cut = text.length
    text.indexOf(START).takeIf { it >= 0 }?.let { cut = minOf(cut, it) }
    // a partial marker at the end, such as "<|tool_c"
    for (length in minOf(START.length - 1, text.length) downTo 1) {
      if (START.startsWith(text.substring(text.length - length))) {
        cut = minOf(cut, text.length - length)
        break
      }
    }
    for (match in BRACKET.findAll(text)) {
      val name = match.groupValues[1]
      val atEnd = match.range.last == text.length - 1
      // "[play" at the end may still become "[playTitle("
      if (toolNames.any { it == name || (atEnd && it.startsWith(name)) }) {
        cut = minOf(cut, match.range.first)
        break
      }
    }
    // a reply that opens with a bare call: "playTitle(title=..."
    val trimmed = text.trimStart()
    val bareName = trimmed.takeWhile { it.isLetterOrDigit() || it == '_' }
    if (bareName.isNotEmpty() && toolNames.any { it == bareName || (bareName.length == trimmed.length && it.startsWith(bareName)) }) {
      val rest = trimmed.substring(bareName.length).trimStart()
      if (rest.isEmpty() || rest.startsWith("(")) cut = 0
    }
    return text.substring(0, cut).trim()
  }

  private class Span(val start: Int, val end: Int, val calls: List<Call>)

  private val BRACKET = Regex("""\[\s*([A-Za-z_][A-Za-z0-9_]*)""")

  private fun nextCallSpan(text: String, from: Int, toolNames: Set<String>): Span? {
    var search = from
    while (search < text.length) {
      val marker = text.indexOf(START, search)
      val bracket = BRACKET.findAll(text, search).firstOrNull { it.groupValues[1] in toolNames }?.range?.first ?: -1
      val bare = bareCallStart(text, search, toolNames)
      val start = listOf(marker, bracket, bare).filter { it >= 0 }.minOrNull() ?: return null
      if (start == marker) {
        val bodyStart = marker + START.length
        val endMarker = text.indexOf(END, bodyStart)
        val bodyEnd = if (endMarker >= 0) endMarker else text.length
        val calls = Parser(text.substring(bodyStart, bodyEnd), toolNames).callsOrNull()
        val end = if (endMarker >= 0) endMarker + END.length else text.length
        // a marker whose body does not parse is dropped with it; there is no text to show
        return Span(marker, end, calls.orEmpty())
      }
      val parser = Parser(text.substring(start), toolNames)
      val calls = parser.callsOrNull()
      if (calls != null && calls.isNotEmpty()) return Span(start, start + parser.position, calls)
      search = start + 1
    }
    return null
  }

  // a call with no list around it counts only at the start of a line, where a model writes it
  private fun bareCallStart(text: String, from: Int, toolNames: Set<String>): Int {
    for (name in toolNames) {
      var at = text.indexOf("$name(", from)
      while (at >= 0) {
        val lineStart = at == 0 || text[at - 1] == '\n'
        if (lineStart) return at
        at = text.indexOf("$name(", at + 1)
      }
    }
    return -1
  }

  /** A tiny recursive-descent parser for `[name(key=value, ...), ...]` or one bare call. */
  private class Parser(private val source: String, private val toolNames: Set<String>) {
    var position = 0
      private set

    fun callsOrNull(): List<Call>? =
      try {
        skipSpace()
        val calls = mutableListOf<Call>()
        if (peek() == '[') {
          position++
          skipSpace()
          while (peek() != ']') {
            calls += call()
            skipSpace()
            if (peek() == ',') {
              position++
              skipSpace()
            } else if (peek() != ']') {
              fail()
            }
          }
          position++
        } else {
          calls += call()
        }
        calls
      } catch (_: ParseFailure) {
        null
      }

    private fun call(): Call {
      val name = identifier()
      if (name !in toolNames) fail()
      skipSpace()
      expect('(')
      val arguments = linkedMapOf<String, JsonElement>()
      skipSpace()
      while (peek() != ')') {
        val key = identifier()
        skipSpace()
        expect('=')
        skipSpace()
        arguments[key] = value()
        skipSpace()
        if (peek() == ',') {
          position++
          skipSpace()
        } else if (peek() != ')') {
          fail()
        }
      }
      position++
      return Call(name, JsonObject(arguments.filterValues { it !is JsonNull }))
    }

    private fun value(): JsonElement {
      val c = peek() ?: fail()
      return when {
        c == '"' || c == '\'' -> JsonPrimitive(string(c))
        c == '-' || c.isDigit() -> number()
        c == '[' -> list()
        else ->
          when (identifier()) {
            "True", "true" -> JsonPrimitive(true)
            "False", "false" -> JsonPrimitive(false)
            "None", "null" -> JsonNull
            else -> fail()
          }
      }
    }

    private fun list(): JsonElement {
      expect('[')
      val values = mutableListOf<JsonElement>()
      skipSpace()
      while (peek() != ']') {
        values += value()
        skipSpace()
        if (peek() == ',') {
          position++
          skipSpace()
        } else if (peek() != ']') {
          fail()
        }
      }
      position++
      return JsonArray(values)
    }

    private fun string(quote: Char): String {
      expect(quote)
      val out = StringBuilder()
      while (true) {
        val c = peek() ?: fail()
        position++
        when (c) {
          quote -> return out.toString()
          '\\' -> {
            val escaped = peek() ?: fail()
            position++
            out.append(
              when (escaped) {
                'n' -> '\n'
                't' -> '\t'
                else -> escaped
              },
            )
          }
          else -> out.append(c)
        }
      }
    }

    private fun number(): JsonElement {
      val start = position
      if (peek() == '-') position++
      while (peek()?.let { it.isDigit() || it == '.' } == true) position++
      val literal = source.substring(start, position)
      return literal.toLongOrNull()?.let { JsonPrimitive(it) } ?: literal.toDoubleOrNull()?.let { JsonPrimitive(it) } ?: fail()
    }

    private fun identifier(): String {
      val start = position
      while (peek()?.let { it.isLetterOrDigit() || it == '_' } == true) position++
      if (position == start) fail()
      return source.substring(start, position)
    }

    private fun expect(c: Char) {
      if (peek() != c) fail()
      position++
    }

    private fun skipSpace() {
      while (peek()?.isWhitespace() == true) position++
    }

    private fun peek(): Char? = source.getOrNull(position)

    private fun fail(): Nothing = throw ParseFailure()
  }

  private class ParseFailure : Exception()
}
