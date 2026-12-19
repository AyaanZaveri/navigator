package app.navigator.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jellyfin.sdk.model.api.MediaSourceInfo

/**
 * Decodes a Swift test's Jellyfin JSON fixture into a Kotlin SDK model.
 *
 * The Swift SDK makes every model field optional, so its fixtures leave out
 * keys such as `Protocol` or `IsRemote`. The Kotlin SDK requires them. This
 * fills each missing required key with the value a nil reads as in Swift
 * (false, zero, the first enum case), so the fixture JSON stays as written.
 */
internal fun <T> decodeJellyfinFixture(serializer: KSerializer<T>, json: String): T {
  val element = Json.parseToJsonElement(json)
  return jellyfinFixtureJson.decodeFromJsonElement(serializer, withRequiredDefaults(element, serializer.descriptor))
}

internal fun mediaSourceFixtures(json: String): List<MediaSourceInfo> =
  decodeJellyfinFixture(ListSerializer(MediaSourceInfo.serializer()), json)

internal fun mediaSourceFixture(json: String): MediaSourceInfo =
  decodeJellyfinFixture(MediaSourceInfo.serializer(), json)

private val jellyfinFixtureJson = Json { ignoreUnknownKeys = true }

@OptIn(ExperimentalSerializationApi::class)
private fun withRequiredDefaults(element: JsonElement, descriptor: SerialDescriptor): JsonElement =
  when {
    element is JsonArray && descriptor.kind == StructureKind.LIST ->
      JsonArray(element.map { withRequiredDefaults(it, descriptor.getElementDescriptor(0)) })
    element is JsonObject && descriptor.kind == StructureKind.CLASS -> {
      val filled = element.toMutableMap()
      for (index in 0 until descriptor.elementsCount) {
        val name = descriptor.getElementName(index)
        val child = descriptor.getElementDescriptor(index)
        val value = filled[name]
        if (value == null) {
          if (!descriptor.isElementOptional(index) && !child.isNullable) defaultValue(child)?.let { filled[name] = it }
        } else {
          filled[name] = withRequiredDefaults(value, child)
        }
      }
      JsonObject(filled)
    }
    else -> element
  }

@OptIn(ExperimentalSerializationApi::class)
private fun defaultValue(descriptor: SerialDescriptor): JsonElement? =
  when (val kind: SerialKind = descriptor.kind) {
    PrimitiveKind.BOOLEAN -> JsonPrimitive(false)
    PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT, PrimitiveKind.LONG -> JsonPrimitive(0)
    PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> JsonPrimitive(0.0)
    PrimitiveKind.STRING -> JsonPrimitive("")
    SerialKind.ENUM -> JsonPrimitive(descriptor.getElementName(0))
    StructureKind.LIST -> JsonArray(emptyList())
    StructureKind.MAP -> JsonObject(emptyMap())
    is PolymorphicKind -> null
    else -> null
  }
