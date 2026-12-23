package com.example.visuallab.data.source

import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID

/** Strict bounded UTF-8 JSON. Rejects duplicate properties before object construction. */
object SnapshotReader {
    fun read(input: InputStream): SnapshotV1 = try {
        val raw = boundedBytes(input)
        requireSnapshot(raw.size <= 1_048_576, SnapshotIssue.SIZE)
        val decoded = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString()
        JsonReader(StringReader(decoded)).use { reader ->
            reader.strictness = Strictness.STRICT
            val root = json(reader, 0)
            requireSnapshot(reader.peek() == JsonToken.END_DOCUMENT)
            snapshot(root.asJsonObject)
        }
    } catch (e: SnapshotException) {
        throw e
    } catch (_: Exception) {
        throw SnapshotException(SnapshotIssue.FORMAT)
    }

    private fun boundedBytes(input: InputStream): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return output.toByteArray()
            requireSnapshot(output.size() + count <= 1_048_576, SnapshotIssue.SIZE)
            output.write(buffer, 0, count)
        }
    }

    private fun json(reader: JsonReader, depth: Int): JsonElement {
        requireSnapshot(depth <= 12)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().also { obj ->
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    requireSnapshot(!obj.has(name), SnapshotIssue.DUPLICATE)
                    obj.add(name, json(reader, depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().also { array ->
                reader.beginArray()
                while (reader.hasNext()) array.add(json(reader, depth + 1))
                reader.endArray()
            }
            JsonToken.STRING -> JsonPrimitive(reader.nextString())
            JsonToken.NUMBER -> JsonPrimitive(reader.nextString().toBigDecimal())
            JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
            JsonToken.NULL -> { reader.nextNull(); JsonNull.INSTANCE }
            else -> throw SnapshotException(SnapshotIssue.FORMAT)
        }
    }

    private fun snapshot(o: JsonObject) = with(o) {
        requireSnapshot(int("schemaVersion") == 1, SnapshotIssue.VERSION)
        fields("schemaVersion bundleKey accountKey transport source apiVersion collectedAt expiresAt parents observations")
        SnapshotV1(1, id("bundleKey"), id("accountKey"), enum("transport"), enum("source"),
            field("apiVersion").optionalString(), instant("collectedAt"), instant("expiresAt"),
            array("parents").map { parent(it.asJsonObject) },
            array("observations").map { observation(it.asJsonObject) })
    }

    private fun parent(o: JsonObject) = with(o) {
        fields("parentKey accountKey mediaType productType postedAt seriesKey promoted sponsored reposted imageMatch children")
        Parent(id("parentKey"), id("accountKey"), enum("mediaType"), enum("productType"),
            instant("postedAt"), optionalId("seriesKey"), enum("promoted"), enum("sponsored"),
            enum("reposted"), enum("imageMatch"), array("children").map { child(it.asJsonObject) })
    }

    private fun child(o: JsonObject) = with(o) {
        fields("childKey parentKey mediaType responsePosition displayPosition localImageKey")
        Child(id("childKey"), id("parentKey"), enum("mediaType"), int("responsePosition"),
            field("displayPosition").takeUnless { it.isJsonNull }?.integer()?.toIntExact(),
            optionalId("localImageKey"))
    }

    private fun observation(o: JsonObject) = with(o) {
        fields("observationKey parentKey batchKey metric unit period breakdown scope observedAt collectedAt state value reason")
        val metric: Metric = enum("metric")
        val observedAt = instant("observedAt")
        val collectedAt = instant("collectedAt")
        val stateValue = runCatching { enum<ObservationState>("state") }.getOrNull()
        val raw = field("value")
        val value = runCatching { raw.takeUnless { it.isJsonNull }?.integer() }.getOrNull()
        val reasonValue = runCatching { field("reason").optionalString()?.let(Reason::valueOf) }
        val reason = reasonValue.getOrNull()
        val valid = stateValue != null && reasonValue.isSuccess && if (stateValue == ObservationState.VALUE)
            value != null && value >= 0 && reason == null else raw.isJsonNull && reason != null
        Observation(id("observationKey"), id("parentKey"), id("batchKey"), metric, string("unit"),
            string("period"), string("breakdown"), string("scope"), observedAt, collectedAt,
            if (valid) checkNotNull(stateValue) else ObservationState.ERROR,
            value.takeIf { valid }, if (valid) reason else Reason.INVALID_VALUE)
    }

    private fun JsonObject.fields(names: String) = requireSnapshot(keySet() == names.split(' ').toSet())
    private fun JsonObject.field(name: String): JsonElement = get(name) ?: throw SnapshotException(SnapshotIssue.FORMAT)
    private fun JsonObject.array(name: String) = field(name).asJsonArray
    private fun JsonElement.optionalString() = if (isJsonNull) null else text()
    private fun JsonElement.text(): String {
        requireSnapshot(isJsonPrimitive && asJsonPrimitive.isString)
        return asString
    }
    private fun JsonElement.integer(): Long {
        requireSnapshot(isJsonPrimitive && asJsonPrimitive.isNumber)
        return asString.toLong()
    }
    private fun Long.toIntExact() = Math.toIntExact(this)
    private fun JsonObject.string(name: String) = field(name).text()
    private fun JsonObject.int(name: String) = field(name).integer().toIntExact()
    private fun JsonObject.instant(name: String) = Instant.parse(string(name))
    private fun JsonObject.id(name: String) = parseId(string(name))
    private fun JsonObject.optionalId(name: String) = field(name).optionalString()?.let(::parseId)
    private fun parseId(raw: String): UUID = UUID.fromString(raw).also {
        requireSnapshot(it.toString() == raw && it.version() == 4 && it.variant() == 2)
    }
    private inline fun <reified T : Enum<T>> JsonObject.enum(name: String): T = enumValueOf(string(name))
}
