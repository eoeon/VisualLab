package com.example.visuallab.data.source

import com.example.visuallab.data.*
import com.google.gson.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.UUID

class SnapshotTest {
    private val now = Instant.parse("2026-12-16T00:00:00Z")
    private val account = UUID.randomUUID().toString()
    private val parent = UUID.randomUUID().toString()
    private val batch = UUID.randomUUID().toString()
    private fun id() = UUID.randomUUID().toString()

    private fun fixture(): JsonObject = JsonParser.parseString("""
        {"schemaVersion":1,"bundleKey":"${id()}","accountKey":"$account","transport":"SNAPSHOT",
        "source":"DEMO","apiVersion":null,"collectedAt":"$now","expiresAt":"${now.plusSeconds(60)}",
        "parents":[{"parentKey":"$parent","accountKey":"$account","mediaType":"CAROUSEL_ALBUM",
        "productType":"FEED","postedAt":"2026-12-15T00:00:00Z","seriesKey":null,"promoted":"UNKNOWN",
        "sponsored":"UNKNOWN","reposted":"UNKNOWN","imageMatch":"UNCONFIRMED",
        "children":[${(0..1).joinToString { row(it) }}]}],
        "observations":[${observation("profile_activity", "VALUE", "0", "null")},
        ${observation("saved", "MISSING", "null", "\"EMPTY\"")},
        ${observation("reposts", "UNSUPPORTED", "null", "\"MEDIA_UNSUPPORTED\"")}]}
    """.trimIndent()).asJsonObject

    private fun row(index: Int) = """
        {"childKey":"${id()}","parentKey":"$parent","mediaType":"IMAGE",
        "responsePosition":$index,"displayPosition":null,"localImageKey":null}
    """.trimIndent()

    private fun observation(metric: String, state: String, value: String, reason: String) = """
        {"observationKey":"${id()}","parentKey":"$parent","batchKey":"$batch","metric":"$metric",
        "unit":"COUNT","period":"LIFETIME","breakdown":"NONE","scope":"UNKNOWN","observedAt":"$now",
        "collectedAt":"$now","state":"$state","value":$value,"reason":$reason}
    """.trimIndent()

    private fun parse(o: JsonObject) = SnapshotReader.read(o.toString().byteInputStream())
    private fun validate(o: JsonObject, time: Instant = now, channel: Transport = Transport.SNAPSHOT) =
        BundleValidator.validate(parse(o), time, channel)
    private fun JsonObject.parent() = getAsJsonArray("parents")[0].asJsonObject
    private fun JsonObject.children() = parent().getAsJsonArray("children")
    private fun JsonObject.observations() = getAsJsonArray("observations")

    @Test fun allMetricsSurviveReimportAndAccountMixingDoesNotReplaceThem() {
        val data = fixture()
        val rows = data.observations()
        while (rows.size() > 0) rows.remove(0)
        Metric.entries.forEach { metric ->
            val value = when (metric) {
                Metric.profile_activity -> "0"
                Metric.profile_visits -> "4"
                Metric.follows -> "1"
                else -> "7"
            }
            val row = JsonParser.parseString(observation(metric.name, "VALUE", value, "null")).asJsonObject
            if (metric == Metric.reach) row.addProperty("unit", "ACCOUNTS")
            rows.add(row)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val repo = InsightRepository(scope) { now }
            val first = validate(data)
            assertEquals(ImportResult.LOADED, repo.apply(first, Transport.SNAPSHOT))
            assertEquals(ImportResult.ALREADY_LOADED, repo.apply(validate(data), Transport.SNAPSHOT))
            val active = repo.session.value!!
            assertEquals(1, active.parents.size)
            assertEquals(11, active.observations.size)
            val values = active.observations.associate { it.metric to it.value }
            assertEquals(listOf(0L, 4L, 1L), listOf(values[Metric.profile_activity],
                values[Metric.profile_visits], values[Metric.follows]))
            data.parent().addProperty("accountKey", id())
            fails(SnapshotIssue.RELATION) { repo.apply(parse(data), Transport.SNAPSHOT, replace = true) }
            assertSame(active, repo.session.value)
        } finally { scope.cancel() }
    }

    @Test fun distinguishesZeroMissingAndUnsupported() {
        val bundle = validate(fixture())
        assertEquals(11, Metric.entries.size)
        assertEquals(listOf(0L, null, null), bundle.observations.map { it.value })
        assertEquals(listOf(ObservationState.VALUE, ObservationState.MISSING, ObservationState.UNSUPPORTED),
            bundle.observations.map { it.state })
        assertEquals(now, bundle.observations.first().observedAt)
        assertNull(bundle.parents.single().cover)
    }

    @Test fun isolatesNonIntegerValue() {
        val o = fixture()
        o.observations()[0].asJsonObject.addProperty("value", "0")
        assertEquals(ObservationState.ERROR, validate(o).observations.first().state)
        assertEquals(Reason.INVALID_VALUE, validate(o).observations.first().reason)
    }

    @Test fun rejectsMixedAccount() {
        val o = fixture()
        o.parent().addProperty("accountKey", id())
        fails(SnapshotIssue.RELATION) { validate(o) }
    }

    @Test fun rejectsChildParentMismatchAndDuplicatePosition() {
        val o = fixture()
        o.children()[1].asJsonObject.addProperty("parentKey", id())
        fails(SnapshotIssue.RELATION) { validate(o) }
        o.children()[1].asJsonObject.addProperty("parentKey", parent)
        o.children()[1].asJsonObject.addProperty("responsePosition", 0)
        fails(SnapshotIssue.ORDER) { validate(o) }
    }

    @Test fun confirmedDisplayOrderIsSeparateFromResponseOrder() {
        val o = fixture()
        o.parent().addProperty("imageMatch", "CONFIRMED")
        o.children().forEachIndexed { i, child ->
            child.asJsonObject.addProperty("displayPosition", 1 - i)
            child.asJsonObject.addProperty("localImageKey", id())
        }
        assertEquals(1, validate(o).parents.single().cover!!.responsePosition)
        o.parent().addProperty("imageMatch", "UNCONFIRMED")
        fails(SnapshotIssue.ORDER) { validate(o) }
    }

    @Test fun expiryAndChannelAreEnforced() {
        val o = fixture()
        fails(SnapshotIssue.EXPIRED) { validate(o, now.plusSeconds(60)) }
        fails(SnapshotIssue.CHANNEL) { validate(o, channel = Transport.OAUTH) }
        o.addProperty("transport", "OAUTH")
        o.addProperty("source", "API")
        o.addProperty("apiVersion", "v27.0")
        assertEquals(Source.API, validate(o, channel = Transport.OAUTH).source)
    }

    @Test fun rejectsWrongFileDuplicateJsonAndUnknownFields() {
        fails(SnapshotIssue.FORMAT) { SnapshotReader.read("{}".byteInputStream()) }
        fails(SnapshotIssue.FORMAT) { SnapshotReader.read("{'data':[]} trailing".byteInputStream()) }
        fails(SnapshotIssue.DUPLICATE) {
            SnapshotReader.read("""{"schemaVersion":1,"schemaVersion":2}""".byteInputStream())
        }
        val o = fixture()
        o.addProperty("access_token", "synthetic-marker")
        fails(SnapshotIssue.FORMAT) { validate(o) }
        fails(SnapshotIssue.SIZE) { SnapshotReader.read(ByteArray(1_048_577).inputStream()) }
    }

    @Test fun permitsMeasuredClockSkewOnlyForOAuthCollectionTime() {
        val original = fixture()
        val oauth = original.deepCopy().apply {
            addProperty("transport", "OAUTH")
            addProperty("source", "API")
            addProperty("apiVersion", "v27.0")
        }
        val deviceTime = now.minusMillis(290)
        assertEquals(now, validate(oauth, deviceTime, Transport.OAUTH).collectedAt)
        fails(SnapshotIssue.TIME) { validate(original, deviceTime) }
        fails(SnapshotIssue.TIME) { validate(oauth, now.minusMillis(1001), Transport.OAUTH) }
        fails(SnapshotIssue.EXPIRED) { validate(oauth, now.plusSeconds(60), Transport.OAUTH) }
        oauth.observations()[0].asJsonObject.addProperty("observedAt", now.plusMillis(1).toString())
        fails(SnapshotIssue.TIME) { validate(oauth, deviceTime, Transport.OAUTH) }
    }

    @Test fun detectsDuplicateObservationAndRejectsChildMetric() {
        val o = fixture()
        val duplicate = o.observations()[0].deepCopy().asJsonObject
        duplicate.addProperty("observationKey", id())
        o.observations().add(duplicate)
        fails(SnapshotIssue.DUPLICATE) { validate(o) }
        o.observations().remove(3)
        o.observations()[0].asJsonObject.add("parentKey", o.children()[0].asJsonObject["childKey"])
        fails(SnapshotIssue.RELATION) { validate(o) }
    }

    @Test fun repositoryRequiresConfirmationAndPreservesPriorOnFailure() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val repo = InsightRepository(scope) { now }
            val first = validate(fixture())
            val second = validate(fixture())
            assertEquals(ImportResult.LOADED, repo.apply(first, Transport.SNAPSHOT))
            assertEquals(ImportResult.ALREADY_LOADED, repo.apply(first, Transport.SNAPSHOT))
            assertEquals(ImportResult.REPLACE_REQUIRED, repo.apply(second, Transport.SNAPSHOT))
            fails(SnapshotIssue.CHANNEL) { repo.apply(second, Transport.OAUTH, replace = true) }
            assertEquals(first, repo.session.value)
            repo.apply(second, Transport.SNAPSHOT, replace = true)
            assertEquals(second, repo.session.value)
            repo.discard()
            assertNull(repo.session.value)
        } finally { scope.cancel() }
    }

    @Test fun runningSessionExpiresWithoutUserInput() = runBlocking {
        val fixture = fixture().apply { addProperty("expiresAt", now.plusMillis(30).toString()) }
        val repo = InsightRepository(this) { now }
        repo.apply(validate(fixture), Transport.SNAPSHOT)
        withTimeout(2000) {
            while (repo.session.value != null) delay(5)
        }
    }

    private fun fails(issue: SnapshotIssue, block: () -> Any?) {
        assertEquals(issue, assertThrows(SnapshotException::class.java) { block() }.issue)
    }
}
