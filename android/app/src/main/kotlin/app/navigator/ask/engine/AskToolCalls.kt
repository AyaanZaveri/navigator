package app.navigator.ask.engine

import app.navigator.core.AskTool
import app.navigator.core.AskToolArgument
import app.navigator.core.argumentsSchema
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Tool plumbing both engines share: find the tool a model named, clean
 * its arguments, and turn every failure into a reply the model can read
 * and correct, so a bad call never ends the turn.
 */
internal object AskToolCalls {
  /**
   * Runs the tool [name] with the model's [arguments]. An unknown name
   * returns a reply that lists the real names (small models emit
   * near-miss names, since nothing constrains them).
   */
  suspend fun run(tools: List<AskTool>, name: String, arguments: JsonObject): String {
    val tool = find(tools, name) ?: return unknownToolReply(name, tools)
    return try {
      tool.call(normalizedArguments(tool, arguments))
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (_: SerializationException) {
      // a required argument was missing or had the wrong shape
      val required = tool.arguments.filter { it.required }.joinToString(", ") { it.name }
      "The arguments for ${tool.name} were not valid." + if (required.isEmpty()) "" else " It needs: $required."
    } catch (_: IllegalArgumentException) {
      "The arguments for ${tool.name} were not valid."
    }
  }

  /** The tool called [name], also when the model wrote it in another case or in snake_case. */
  fun find(tools: List<AskTool>, name: String): AskTool? =
    tools.firstOrNull { it.name == name } ?: key(name).let { wanted -> tools.firstOrNull { key(it.name) == wanted } }

  private fun key(name: String): String = name.filter { it.isLetterOrDigit() }.lowercase()

  /** The reply for a tool name that does not exist. */
  fun unknownToolReply(name: String, tools: List<AskTool>): String =
    "There is no tool named \"$name\". The tools are: ${tools.joinToString(", ") { it.name }}."

  /**
   * The model's arguments with the declared types: "2021" or 2021.0 for an
   * integer becomes 2021, a number for a string becomes its text, an
   * `anyOf` value matches without case, and nulls, unknown keys and values
   * that cannot convert are dropped (every optional argument is nullable).
   */
  fun normalizedArguments(tool: AskTool, arguments: JsonObject): JsonObject =
    buildJsonObject {
      for (argument in tool.arguments) {
        val value = arguments[argument.name] ?: continue
        normalized(argument, value)?.let { put(argument.name, it) }
      }
    }

  private fun normalized(argument: AskToolArgument, value: JsonElement): JsonElement? {
    val primitive = value as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    return when (argument.type) {
      AskToolArgument.Type.integer -> {
        val number =
          if (primitive.isString) {
            primitive.content.trim().let { it.toLongOrNull() ?: it.toDoubleOrNull()?.takeIf { d -> d % 1.0 == 0.0 }?.toLong() }
          } else {
            primitive.longOrNull ?: primitive.doubleOrNull?.takeIf { it % 1.0 == 0.0 }?.toLong()
          }
        number?.let { JsonPrimitive(it) }
      }
      AskToolArgument.Type.string -> {
        val text = if (primitive.isString) primitive.content else (primitive.booleanOrNull?.toString() ?: primitive.content)
        val allowed = argument.anyOf
        if (allowed == null) JsonPrimitive(text) else allowed.firstOrNull { it.equals(text.trim(), ignoreCase = true) }?.let { JsonPrimitive(it) }
      }
    }
  }

  /** A JSON value from a tool-call argument map, as LiteRT-LM returns it (gson numbers, lists, maps). */
  fun jsonValue(value: Any?): JsonElement =
    when (value) {
      null -> JsonNull
      is JsonElement -> value
      is String -> JsonPrimitive(value)
      is Boolean -> JsonPrimitive(value)
      // gson hands back LazilyParsedNumber: read its literal so 2021 stays an integer
      is Number -> value.toString().let { literal -> literal.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(value.toDouble()) }
      is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to jsonValue(v) })
      is List<*> -> JsonArray(value.map { jsonValue(it) })
      else -> JsonPrimitive(value.toString())
    }

  /** LiteRT-LM's tool-call arguments as a JSON object. */
  fun jsonArguments(arguments: Map<String, Any?>): JsonObject = JsonObject(arguments.mapValues { (_, v) -> jsonValue(v) })

  /**
   * Plain Kotlin values (String, Long, Double, Boolean, List, Map) for
   * JSON arguments, as LiteRT-LM's `ToolCall` serializes them when it
   * rebuilds a conversation's history.
   */
  fun plainArguments(arguments: JsonObject): Map<String, Any?> = arguments.mapValues { (_, v) -> plainValue(v) }

  private fun plainValue(value: JsonElement): Any? =
    when (value) {
      is JsonNull -> null
      is JsonPrimitive ->
        when {
          value.isString -> value.content
          else -> value.booleanOrNull ?: value.longOrNull ?: value.doubleOrNull ?: value.content
        }
      is JsonObject -> value.mapValues { (_, v) -> plainValue(v) }
      is JsonArray -> value.map { plainValue(it) }
    }

  /** The OpenAPI function description LiteRT-LM renders into the prompt. */
  fun openApiDescription(tool: AskTool): String =
    buildJsonObject {
      put("name", tool.name)
      put("description", tool.description)
      put("parameters", tool.argumentsSchema)
    }.toString()
}
