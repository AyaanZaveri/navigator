package app.navigator.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jellyfin.sdk.api.client.util.ApiSerializer

/**
 * The swift fixtures leave out fields the swift sdk types as optional. the kotlin sdk
 * types many of them as required (a real server always sends them), so it refuses those
 * fixtures. [complete] adds each missing required field with the neutral value a server
 * sends when it has nothing to say: false, 0, an empty string or list, the zero uuid, the
 * first enum case. fields the fixture sets are never changed.
 */
object JellyfinSdkFixtures {
  private const val zeroID = "00000000000000000000000000000000"
  private const val zeroDate = "0001-01-01T00:00:00"

  /** [json] with every field the sdk requires for [serializer] filled in. */
  fun <T> complete(json: String, serializer: KSerializer<T>): String =
    Json.encodeToString(JsonElement.serializer(), complete(Json.parseToJsonElement(json), serializer.descriptor))

  /** Decodes [json] with the sdk's own settings after [complete]. */
  fun <T> decode(json: String, serializer: KSerializer<T>): T =
    ApiSerializer.json.decodeFromString(serializer, complete(json, serializer))

  private fun complete(element: JsonElement, descriptor: SerialDescriptor): JsonElement {
    if (element is JsonNull) return element
    return when (descriptor.kind) {
      StructureKind.CLASS, StructureKind.OBJECT -> {
        val values = (element as? JsonObject ?: return element).toMutableMap()
        for (index in 0 until descriptor.elementsCount) {
          val name = descriptor.getElementName(index)
          val child = descriptor.getElementDescriptor(index)
          val present = values[name]
          if (present != null) {
            values[name] = complete(present, child)
          } else if (!descriptor.isElementOptional(index) && !child.isNullable) {
            values[name] = neutral(child)
          }
        }
        JsonObject(values)
      }
      StructureKind.LIST -> {
        val items = element as? JsonArray ?: return element
        JsonArray(items.map { complete(it, descriptor.getElementDescriptor(0)) })
      }
      StructureKind.MAP -> {
        val values = element as? JsonObject ?: return element
        JsonObject(values.mapValues { (_, value) -> complete(value, descriptor.getElementDescriptor(1)) })
      }
      else -> element
    }
  }

  private fun neutral(descriptor: SerialDescriptor): JsonElement = when (val kind = descriptor.kind) {
    PrimitiveKind.BOOLEAN -> JsonPrimitive(false)
    PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT, PrimitiveKind.LONG,
    PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> JsonPrimitive(0)
    PrimitiveKind.STRING, PrimitiveKind.CHAR -> when {
      descriptor.serialName.contains("UUID", ignoreCase = true) -> JsonPrimitive(zeroID)
      descriptor.serialName.contains("Date", ignoreCase = true) -> JsonPrimitive(zeroDate)
      else -> JsonPrimitive("")
    }
    SerialKind.ENUM -> JsonPrimitive(descriptor.getElementName(0))
    StructureKind.LIST -> JsonArray(emptyList())
    StructureKind.MAP -> JsonObject(emptyMap())
    StructureKind.CLASS, StructureKind.OBJECT -> complete(JsonObject(emptyMap()), descriptor)
    else -> error("no neutral value for ${descriptor.serialName} ($kind)")
  }
}
