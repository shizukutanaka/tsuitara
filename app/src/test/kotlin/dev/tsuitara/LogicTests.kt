package dev.tsuitara

import android.app.PendingIntent
import dev.tsuitara.data.AtomicFileWrite
import dev.tsuitara.data.DistanceMath
import dev.tsuitara.data.GeofencePlanner
import dev.tsuitara.data.ImportResultFeedback
import dev.tsuitara.data.LocationReference
import dev.tsuitara.data.MemoItem
import dev.tsuitara.data.MemoEdit
import dev.tsuitara.data.MiniJson
import dev.tsuitara.data.PlaceReminder
import dev.tsuitara.data.ReminderCodec
import dev.tsuitara.data.ReminderStore
import dev.tsuitara.data.RotationFence
import dev.tsuitara.data.TriggerKind
import dev.tsuitara.geo.ExitBeginResult
import dev.tsuitara.geo.ExitConfirmation
import dev.tsuitara.geo.ExitConfirmationTracker
import dev.tsuitara.geo.GeofenceRefreshController
import dev.tsuitara.geo.MonitoringRestore
import dev.tsuitara.geo.NotificationKeys
import dev.tsuitara.geo.ProximityPendingIntentFlags
import dev.tsuitara.geo.ProximityRegistrationPort
import dev.tsuitara.geo.RegisteredSignatureCodec
import dev.tsuitara.geo.RegisteredSignaturePort
import dev.tsuitara.geo.TransitionNotificationLimiter
import dev.tsuitara.geo.TransitionRearmCoordinator
import dev.tsuitara.geo.TransitionRearmMark
import dev.tsuitara.geo.TransitionRearmMarkCodec
import dev.tsuitara.geo.TransitionRearmMarkStore
import dev.tsuitara.geo.TransitionRearmPolicy
import dev.tsuitara.geo.TransitionNotificationMark
import dev.tsuitara.geo.TransitionNotificationMarkCodec
import dev.tsuitara.geo.TransitionNotificationMarkStore
import dev.tsuitara.geo.TransitionObservation
import dev.tsuitara.geo.TransitionThrottle
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.nio.file.Files
import kotlin.math.abs

private fun samplePlace(
    id: String = "place-1",
    updated: Long = 1000L,
    trigger: TriggerKind = TriggerKind.BOTH,
    paused: Boolean = false
) = PlaceReminder(
    id = id,
    name = "駅前",
    latitude = 35.681236,
    longitude = 139.767125,
    radiusMeters = 200f,
    trigger = trigger,
    paused = paused,
    memos = listOf(MemoItem("memo-1", "牛乳を買う", 900L)),
    createdAtEpochMs = 800L,
    updatedAtEpochMs = updated
)

private fun check(condition: Boolean, message: String) {
    if (!condition) throw AssertionError(message)
}

private fun checkClose(expected: Double, actual: Double, tolerance: Double, message: String) {
    if (abs(expected - actual) > tolerance) throw AssertionError("$message: expected=$expected actual=$actual")
}

private fun testMiniJson() {
    val source = linkedMapOf<String, Any?>(
        "text" to "line\n\"quote\"\\unicode-猫",
        "integer" to 42L,
        "floating" to 12.5,
        "truth" to true,
        "nothing" to null,
        "items" to listOf(1L, "x", false)
    )
    val encoded = MiniJson.stringify(source)
    val decoded = MiniJson.parse(encoded) as Map<*, *>
    check(decoded["text"] == source["text"], "JSON string round trip")
    check(decoded["integer"] == 42L, "JSON integer round trip")
    check((decoded["floating"] as BigDecimal).compareTo(BigDecimal("12.5")) == 0, "JSON floating round trip")
    check((decoded["items"] as List<*>)[2] == false, "JSON array round trip")
    var malformed = false
    try {
        MiniJson.parse("{\"broken\":")
    } catch (_: IllegalArgumentException) {
        malformed = true
    }
    check(malformed, "malformed JSON must be rejected")
    listOf("01", "1.", "{\"x\":\u0007}").forEach { invalidJson ->
        var rejected = false
        try {
            MiniJson.parse(invalidJson)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        check(rejected, "non-strict JSON must be rejected: $invalidJson")
    }
}

private fun testCodecRoundTrip() {
    val places = listOf(samplePlace(), samplePlace("place-2", trigger = TriggerKind.LEAVE, paused = true))
    val encoded = ReminderCodec.exportJson(places, 2000L)
    val outcome = ReminderCodec.importJson(encoded, 3000L)
    check(outcome.errors.isEmpty(), "export/import should not produce errors: ${outcome.errors}")
    check(outcome.places.size == 2, "two places should round trip")
    val first = outcome.places.first { it.id == "place-1" }
    check(first.name == "駅前", "name round trip")
    checkClose(35.681236, first.latitude, 0.0000001, "latitude round trip")
    check(first.trigger == TriggerKind.BOTH, "trigger round trip")
    check(first.memos.single().text == "牛乳を買う", "memo round trip")
}

private fun testReminderFlagRoundTrip() {
    TriggerKind.entries.forEach { trigger ->
        listOf(false, true).forEach { paused ->
            val source = samplePlace(trigger = trigger, paused = paused)
            val outcome = ReminderCodec.importJson(ReminderCodec.exportJson(listOf(source), 2000L), 3000L)
            val restored = outcome.places.singleOrNull()
            check(outcome.errors.isEmpty(), "flag round trip should not produce errors: ${outcome.errors}")
            check(restored?.trigger == trigger, "trigger flag round trip: $trigger")
            check(restored?.paused == paused, "paused flag round trip: $paused")
        }
    }

    listOf(
        "missing" to "",
        "string" to """"paused":"true",""",
        "number" to """"paused":1,""",
        "null" to """"paused":null,"""
    ).forEach { (label, pausedFragment) ->
        val json = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"p","name":"probe","latitude":35,"longitude":139,"trigger":"arrive",$pausedFragment"memos":[]}]}"""
        val outcome = ReminderCodec.importJson(json, 10L)
        check(outcome.places.isEmpty(), "paused flag must not silently default to enabled when $label")
        check(outcome.errors.any { it.contains("paused") }, "invalid paused flag is reported when $label")
    }
}

private fun testCodecValidationAndMerge() {
    val invalid = """{"format":"tsuitara-reminders","version":1,"places":[{"name":"bad","latitude":200,"longitude":10,"trigger":"arrive","paused":false},{"id":"ok","name":"ok","latitude":10,"longitude":20,"trigger":"leave","paused":false,"memos":[]}]}"""
    val outcome = ReminderCodec.importJson(invalid, 10L)
    check(outcome.places.size == 1, "valid place survives invalid sibling")
    check(outcome.errors.isNotEmpty(), "invalid place is reported")
    val unsupported = ReminderCodec.importJson("""{"format":"tsuitara-reminders","version":99,"places":[]}""")
    check(unsupported.errors.single().contains("unsupported"), "unsupported version is rejected")
    val deepNested = buildString {
        repeat(20_000) { append('[') }
        append('0')
        repeat(20_000) { append(']') }
    }
    val deepOutcome = ReminderCodec.importJson(
        """{"format":"tsuitara-reminders","version":1,"places":[],"extra":$deepNested}""",
        10L
    )
    check(deepOutcome.errors.singleOrNull()?.contains("too deep") == true, "deeply nested JSON is rejected")
    val merged = ReminderCodec.mergePlaces(listOf(samplePlace("same")), listOf(samplePlace("same", updated = 2000L)))
    check(merged.size == 2, "re-imported same ID is preserved as a copy instead of destroying local data")
}

private fun testImportDuplicateAndBlankIds() {
    val duplicate = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"dup","name":"first","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"memos":[]},{"id":"dup","name":"second","latitude":30,"longitude":40,"trigger":"leave","paused":false,"memos":[]}]}"""
    val duplicateOutcome = ReminderCodec.importJson(duplicate, 10L)
    check(duplicateOutcome.places.size == 2, "both places with a duplicated id are imported")
    check(duplicateOutcome.places.map { it.id }.toSet().size == 2, "duplicated ids are made unique on import")
    check(duplicateOutcome.places.first().id == "dup", "the first place keeps the shared id")
    check(duplicateOutcome.places.map { it.name } == listOf("first", "second"), "no place is lost to an id collision")
    check(duplicateOutcome.errors.any { it.contains("duplicate id") }, "a duplicated id is reported instead of silently corrupting identity")

    val blank = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"","name":"empty","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"memos":[]},{"id":"   ","name":"spaces","latitude":30,"longitude":40,"trigger":"leave","paused":false,"memos":[]}]}"""
    val blankOutcome = ReminderCodec.importJson(blank, 10L)
    check(blankOutcome.places.size == 2, "places with blank ids are imported")
    check(blankOutcome.places.all { it.id.isNotBlank() }, "blank ids are replaced with synthesized ids")
    check(blankOutcome.places.map { it.id }.toSet().size == 2, "synthesized ids for blank ids are unique")

    val storedOutcome = ReminderCodec.importStoredJson(duplicate, 10L)
    check(storedOutcome.places.map { it.id }.toSet().size == 2, "stored data reload also resolves duplicate ids")

    val merged = ReminderCodec.mergePlaces(duplicateOutcome.places, duplicateOutcome.places)
    check(merged.map { it.id }.toSet().size == merged.size, "ids stay unique after merging imported places")
}

private fun testImportEpochTimestampValidation() {
    val validPlace = """{"id":"ok","name":"ok","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":800,"updatedAtEpochMs":1000,"memos":[]}"""
    listOf(
        Triple("createdAtEpochMs", "800.5", "1000"),
        Triple("updatedAtEpochMs", "800", "9223372036854775808"),
        Triple("createdAtEpochMs", "\"800\"", "1000"),
        Triple("updatedAtEpochMs", "800", "null")
    ).forEach { (field, createdAt, updatedAt) ->
        val badPlace = """{"id":"bad","name":"bad","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":$createdAt,"updatedAtEpochMs":$updatedAt,"memos":[]}"""
        val json = """{"format":"tsuitara-reminders","version":1,"places":[$badPlace,$validPlace]}"""
        val outcome = ReminderCodec.importJson(json, 3000L)
        check(outcome.places.map { it.id } == listOf("ok"), "invalid place epoch milliseconds reject only the malformed place: $field")
        check(
            outcome.errors.any { it.contains("place[0]") && it.contains(field) },
            "invalid place epoch milliseconds are reported with their field: $field errors=${outcome.errors}"
        )
    }

    listOf("900.5", "9223372036854775808", "\"900\"", "null").forEach { memoTime ->
        val json = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"p","name":"probe","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":800,"updatedAtEpochMs":1000,"memos":[{"id":"bad-memo","text":"bad","createdAtEpochMs":$memoTime},{"id":"good-memo","text":"good","createdAtEpochMs":901}]}]}"""
        val outcome = ReminderCodec.importJson(json, 3000L)
        val restored = outcome.places.singleOrNull()
        check(restored != null, "a memo with invalid epoch milliseconds does not reject its whole place: $memoTime")
        check(checkNotNull(restored).memos.map { it.id } == listOf("good-memo"), "a memo with invalid epoch milliseconds is not imported with a substituted time: $memoTime")
        check(
            outcome.errors.any { it.contains("memo[0]") && it.contains("createdAtEpochMs") },
            "invalid memo epoch milliseconds are reported with their field: $memoTime errors=${outcome.errors}"
        )
    }

    val boundaryJson = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"bounds","name":"bounds","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":-9223372036854775808,"updatedAtEpochMs":9223372036854775807,"memos":[{"id":"memo-bounds","text":"bounds","createdAtEpochMs":9223372036854775807}]}]}"""
    val boundaryOutcome = ReminderCodec.importJson(boundaryJson, 3000L)
    check(boundaryOutcome.errors.isEmpty(), "in-range integer epoch milliseconds remain valid: ${boundaryOutcome.errors}")
    val boundaryPlace = boundaryOutcome.places.single()
    check(boundaryPlace.createdAtEpochMs == Long.MIN_VALUE, "minimum long timestamp round trip")
    check(boundaryPlace.updatedAtEpochMs == Long.MAX_VALUE, "maximum long timestamp round trip")
    check(boundaryPlace.memos.single().createdAtEpochMs == Long.MAX_VALUE, "maximum long memo timestamp round trip")
}

private fun testStoredDuplicateIdRepairIsStable() {
    val duplicatePlaces = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"dup-place","name":"one","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":800,"updatedAtEpochMs":1000,"memos":[]},{"id":"dup-place","name":"two","latitude":30,"longitude":40,"trigger":"leave","paused":false,"createdAtEpochMs":801,"updatedAtEpochMs":1001,"memos":[]}]}"""
    val firstOutcome = ReminderCodec.importStoredJson(duplicatePlaces, 3000L)
    val secondOutcome = ReminderCodec.importStoredJson(duplicatePlaces, 3000L)
    check(firstOutcome.places.size == 2, "duplicate stored place ids still produce two repaired places")
    check(firstOutcome.places.map { it.id }.toSet().size == 2, "duplicate stored place ids are repaired to unique ids")
    check(
        firstOutcome.places.map { it.id } == secondOutcome.places.map { it.id },
        "stored duplicate place id repair is stable across reloads: first=${firstOutcome.places.map { it.id }} second=${secondOutcome.places.map { it.id }}"
    )

    val duplicateMemos = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"p","name":"probe","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":800,"updatedAtEpochMs":1000,"memos":[{"id":"dup-memo","text":"one","createdAtEpochMs":900},{"id":"dup-memo","text":"two","createdAtEpochMs":901}]}]}"""
    val firstMemoOutcome = ReminderCodec.importStoredJson(duplicateMemos, 3000L)
    val secondMemoOutcome = ReminderCodec.importStoredJson(duplicateMemos, 3000L)
    val firstMemoIds = firstMemoOutcome.places.single().memos.map { it.id }
    val secondMemoIds = secondMemoOutcome.places.single().memos.map { it.id }
    check(firstMemoIds.toSet().size == 2, "duplicate stored memo ids are repaired to unique ids")
    check(firstMemoIds == secondMemoIds, "stored duplicate memo id repair is stable across reloads: first=$firstMemoIds second=$secondMemoIds")
}

private fun testImportResultFailureClassification() {
    val validEmpty = ReminderCodec.importJson("""{"format":"tsuitara-reminders","version":1,"places":[]}""", 10L)
    check(validEmpty.places.isEmpty() && validEmpty.errors.isEmpty(), "valid empty backup probe setup incomplete")
    check(!ImportResultFeedback.isFailure(validEmpty), "a valid empty backup is a successful no-op import, not a failure")

    val malformed = ReminderCodec.importJson("not-json", 10L)
    check(ImportResultFeedback.isFailure(malformed), "a malformed backup remains an import failure")

    val invalidOnly = ReminderCodec.importJson("""{"format":"tsuitara-reminders","version":1,"places":[{"name":"bad","latitude":200,"longitude":10,"trigger":"arrive","paused":false}]}""", 10L)
    check(ImportResultFeedback.isFailure(invalidOnly), "a backup whose places are all rejected remains an import failure")

    val partial = ReminderCodec.importJson("""{"format":"tsuitara-reminders","version":1,"places":[{"name":"bad","latitude":200,"longitude":10,"trigger":"arrive","paused":false},{"id":"ok","name":"ok","latitude":10,"longitude":20,"trigger":"leave","paused":false,"memos":[]}]}""", 10L)
    check(!ImportResultFeedback.isFailure(partial), "a partially successful import is not shown as a total failure")
}

private fun testMemoEditorPreservesIdentityAndWhitespace() {
    val first = MemoItem("memo-first", "同じ本文", 900L)
    val second = MemoItem("memo-second", "同じ本文", 901L)
    val rebuilt = MemoEdit.memosFromLines("同じ本文\n同じ本文", listOf(first, second)) { text ->
        MemoItem("created-$text", text, 999L)
    }
    check(rebuilt.map { it.id } == listOf("memo-first", "memo-second"), "duplicate memo lines reuse each existing memo identity once: ${rebuilt.map { it.id }}")
    check(rebuilt[0] == first && rebuilt[1] == second, "duplicate memo lines keep their original creation times")

    val spaced = MemoItem("memo-spaced", "  牛乳を買う  ", 902L)
    val preserved = MemoEdit.memosFromLines("  牛乳を買う  ", listOf(spaced)) { text ->
        MemoItem("created-$text", text, 999L)
    }
    check(preserved.single() == spaced, "edge whitespace in an existing memo is preserved by the memo editor")

    val multiline = MemoItem("memo-multiline", "一行目\n二行目", 903L)
    val unchanged = MemoEdit.memosFromLines("一行目\n二行目", listOf(multiline)) { text ->
        MemoItem("created-$text", text, 999L)
    }
    check(unchanged.single() == multiline, "saving an unchanged memo editor does not split an existing multiline memo")

    var createdText: String? = null
    val created = MemoEdit.memosFromLines("  新しいメモ  ", emptyList()) { text ->
        createdText = text
        MemoItem("created", text, 999L)
    }
    check(createdText == "  新しいメモ  ", "edge whitespace in a new memo is passed through without silent trimming: <$createdText>")
    check(created.single().text == "  新しいメモ  ", "new memo whitespace remains in the saved memo text")

    val withoutBlankLines = MemoEdit.memosFromLines("\n \t\n牛乳", emptyList()) { text ->
        MemoItem("created", text, 999L)
    }
    check(withoutBlankLines.map { it.text } == listOf("牛乳"), "blank memo editor lines are still removed")
}

private fun testImportDuplicateMemoIds() {
    val duplicate = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"p","name":"probe","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":800,"updatedAtEpochMs":1000,"memos":[{"id":"dup-memo","text":"one","createdAtEpochMs":900},{"id":"dup-memo","text":"two","createdAtEpochMs":901}]}]}"""
    val outcome = ReminderCodec.importJson(duplicate, 3000L)
    val memos = outcome.places.single().memos
    check(memos.size == 2, "both memos with a duplicated id are imported")
    check(memos.map { it.id }.toSet().size == 2, "duplicated memo ids are made unique on import")
    check(memos.first().id == "dup-memo", "the first memo keeps the shared id")
    check(memos.map { it.text } == listOf("one", "two"), "no memo is lost to an id collision")
    check(
        outcome.errors.any { it.contains("memo[1]") && it.contains("duplicate id") },
        "a duplicated memo id is reported instead of silently corrupting identity: ${outcome.errors}"
    )

    val acrossPlaces = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"p1","name":"one","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":800,"updatedAtEpochMs":1000,"memos":[{"id":"shared-memo","text":"one","createdAtEpochMs":900}]},{"id":"p2","name":"two","latitude":30,"longitude":40,"trigger":"leave","paused":false,"createdAtEpochMs":801,"updatedAtEpochMs":1001,"memos":[{"id":"shared-memo","text":"two","createdAtEpochMs":901}]}]}"""
    val acrossOutcome = ReminderCodec.importJson(acrossPlaces, 3000L)
    val importedMemoIds = acrossOutcome.places.flatMap { place -> place.memos.map { it.id } }
    check(importedMemoIds == listOf("shared-memo", "shared-memo"), "memo identity remains scoped to its parent place across copied-place backups")
    check(acrossOutcome.errors.isEmpty(), "same memo ids in different places do not corrupt a copied-place round trip: ${acrossOutcome.errors}")

    val storedOutcome = ReminderCodec.importStoredJson(duplicate, 3000L)
    check(
        storedOutcome.places.single().memos.map { it.id }.toSet().size == 2,
        "stored data reload also resolves duplicate memo ids"
    )
}

private fun testImportMalformedMemoEntries() {
    val json = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"p","name":"probe","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":800,"updatedAtEpochMs":1000,"memos":[{"id":"good-memo","text":"good","createdAtEpochMs":900},"broken",7,null,{"id":"number-text","text":9,"createdAtEpochMs":901},{"id":"missing-text","createdAtEpochMs":902}]}]}"""
    val outcome = ReminderCodec.importJson(json, 3000L)
    val restored = outcome.places.singleOrNull()
    check(restored != null, "malformed memo entries must not reject their whole place")
    check(checkNotNull(restored).memos.map { it.id } == listOf("good-memo"), "malformed memo entries are skipped without losing valid sibling memos")
    (1..5).forEach { memoIndex ->
        check(
            outcome.errors.any { it.contains("memo[$memoIndex]") },
            "malformed memo entry $memoIndex is reported instead of silently vanishing: ${outcome.errors}"
        )
    }

    val storedOutcome = ReminderCodec.importStoredJson(json, 3000L)
    check(
        storedOutcome.errors.any { it.contains("memo[1]") },
        "stored data reload reports malformed memo entries through the same validation path"
    )
}

private fun testImportPlaceTypeConfusion() {
    val validPlace = """{"id":"ok","name":"ok","latitude":30,"longitude":40,"radiusMeters":300,"trigger":"leave","paused":false,"createdAtEpochMs":801,"updatedAtEpochMs":1001,"memos":[{"id":"valid-sibling","text":"valid sibling","createdAtEpochMs":902}]}"""
    listOf(
        "string" to """"memos":"broken", "radiusMeters":200""",
        "object" to """"memos":{}, "radiusMeters":200""",
        "number" to """"memos":1, "radiusMeters":200""",
        "null" to """"memos":null, "radiusMeters":200"""
    ).forEach { (label, fields) ->
        val brokenPlace = """{"id":"broken","name":"broken","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":800,"updatedAtEpochMs":1000,$fields}"""
        val json = """{"format":"tsuitara-reminders","version":1,"places":[$brokenPlace,$validPlace]}"""
        val outcome = ReminderCodec.importJson(json, 3000L)
        check(outcome.places.map { it.id } == listOf("ok"), "a non-array memos container rejects only the malformed place: $label")
        check(
            outcome.errors.any { it.contains("place[0]") && it.contains("memos") },
            "a non-array memos container is reported with its field: $label errors=${outcome.errors}"
        )
        val storedOutcome = ReminderCodec.importStoredJson(json, 3000L)
        check(storedOutcome.places.map { it.id } == listOf("ok"), "stored data reload also rejects a non-array memos container: $label")
        check(storedOutcome.errors.any { it.contains("memos") }, "stored data reload reports a non-array memos container: $label")
    }

    listOf(
        "string" to """"radiusMeters":"broken"""",
        "object" to """"radiusMeters":{}""",
        "array" to """"radiusMeters":[]""",
        "boolean" to """"radiusMeters":true""",
        "null" to """"radiusMeters":null"""
    ).forEach { (label, radiusField) ->
        val brokenPlace = """{"id":"broken","name":"broken","latitude":10,"longitude":20,$radiusField,"trigger":"arrive","paused":false,"createdAtEpochMs":800,"updatedAtEpochMs":1000,"memos":[{"id":"memo","text":"memo","createdAtEpochMs":900}]}"""
        val json = """{"format":"tsuitara-reminders","version":1,"places":[$brokenPlace,$validPlace]}"""
        val outcome = ReminderCodec.importJson(json, 3000L)
        check(outcome.places.map { it.id } == listOf("ok"), "a non-numeric radius rejects only the malformed place: $label")
        check(
            outcome.errors.any { it.contains("place[0]") && it.contains("radiusMeters") },
            "a non-numeric radius is reported with its field: $label errors=${outcome.errors}"
        )
        val storedOutcome = ReminderCodec.importStoredJson(json, 3000L)
        check(storedOutcome.places.map { it.id } == listOf("ok"), "stored data reload also rejects a non-numeric radius: $label")
        check(storedOutcome.errors.any { it.contains("radiusMeters") }, "stored data reload reports a non-numeric radius: $label")
    }

    val missing = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"missing","name":"missing","latitude":10,"longitude":20,"trigger":"arrive","paused":false}]}"""
    val missingOutcome = ReminderCodec.importJson(missing, 3000L)
    check(missingOutcome.errors.isEmpty(), "absent memos and radius fields remain outside the type-confusion rejection: ${missingOutcome.errors}")
    check(missingOutcome.places.single().memos.isEmpty(), "absent memos keep the existing empty-list compatibility behavior")
    check(missingOutcome.places.single().radiusMeters == PlaceReminder.DEFAULT_RADIUS_METERS, "absent radius keeps the existing default compatibility behavior")
}

private fun testImportTypeConfusedIds() {
    val validPlace = """{"id":"ok","name":"ok","latitude":30,"longitude":40,"radiusMeters":300,"trigger":"leave","paused":false,"createdAtEpochMs":801,"updatedAtEpochMs":1001,"memos":[{"id":"valid-sibling","text":"valid sibling","createdAtEpochMs":902}]}"""
    listOf(
        "number" to """"id":7""",
        "object" to """"id":{}""",
        "array" to """"id":[]""",
        "boolean" to """"id":true""",
        "null" to """"id":null"""
    ).forEach { (label, idField) ->
        val brokenPlace = """{$idField,"name":"broken","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":800,"updatedAtEpochMs":1000,"memos":[]}"""
        val json = """{"format":"tsuitara-reminders","version":1,"places":[$brokenPlace,$validPlace]}"""
        val outcome = ReminderCodec.importJson(json, 3000L)
        check(outcome.places.size == 2, "a type-confused place id does not discard the otherwise valid place: $label")
        check(
            outcome.errors.any { it.contains("place[0]") && it.contains("id") },
            "a type-confused place id is reported instead of silently replaced: $label errors=${outcome.errors}"
        )
        val storedOutcome = ReminderCodec.importStoredJson(json, 3000L)
        check(storedOutcome.places.size == 2, "stored data reload keeps the valid place despite a type-confused id: $label")
        check(storedOutcome.errors.any { it.contains("place[0]") && it.contains("id") }, "stored data reload reports a type-confused place id: $label")
    }

    listOf(
        "number" to """"id":7""",
        "object" to """"id":{}""",
        "array" to """"id":[]""",
        "boolean" to """"id":true""",
        "null" to """"id":null"""
    ).forEach { (label, idField) ->
        val json = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"p","name":"probe","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"createdAtEpochMs":800,"updatedAtEpochMs":1000,"memos":[{$idField,"text":"bad id memo","createdAtEpochMs":900},{"id":"good-memo","text":"good","createdAtEpochMs":901}]}]}"""
        val outcome = ReminderCodec.importJson(json, 3000L)
        val restored = outcome.places.singleOrNull()
        check(restored != null, "a type-confused memo id does not reject its whole place: $label")
        check(checkNotNull(restored).memos.map { it.text } == listOf("bad id memo", "good"), "a type-confused memo id does not discard memo text: $label")
        check(
            outcome.errors.any { it.contains("memo[0]") && it.contains("id") },
            "a type-confused memo id is reported instead of silently replaced: $label errors=${outcome.errors}"
        )
    }

    val compatible = """{"format":"tsuitara-reminders","version":1,"places":[{"name":"compatible","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"memos":[{"text":"compatible memo"}]},{"id":"","name":"blank id","latitude":30,"longitude":40,"trigger":"leave","paused":false,"memos":[{"id":"","text":"blank memo id"}]}]}"""
    val compatibleOutcome = ReminderCodec.importJson(compatible, 3000L)
    check(compatibleOutcome.errors.isEmpty(), "absent and blank ids keep the existing replacement behavior without errors: ${compatibleOutcome.errors}")
    check(compatibleOutcome.places.size == 2, "compatible id forms still import both places")
    check(compatibleOutcome.places.all { it.id.isNotBlank() }, "compatible place ids are still replaced")
    check(compatibleOutcome.places.flatMap { it.memos }.all { it.id.isNotBlank() }, "compatible memo ids are still replaced")
}

private fun testImportBounds() {
    val padding = "x".repeat(ReminderCodec.MAX_BACKUP_BYTES)
    val oversized = """{"format":"tsuitara-reminders","version":1,"places":[],"padding":"$padding"}"""
    val oversizedOutcome = ReminderCodec.importJson(oversized, 10L)
    check(oversizedOutcome.errors.singleOrNull()?.contains("maximum size") == true, "oversized backup text is rejected")

    val stream = ByteArrayInputStream(ByteArray(ReminderCodec.MAX_BACKUP_BYTES + 1) { ' '.code.toByte() })
    var streamRejected = false
    try {
        ReminderCodec.readUtf8Bounded(stream)
    } catch (_: IllegalArgumentException) {
        streamRejected = true
    }
    check(streamRejected, "oversized backup stream is rejected while reading")

    val manyPlaces = buildString {
        append("""{"format":"tsuitara-reminders","version":1,"places":[""")
        repeat(ReminderCodec.MAX_PLACES + 1) { index ->
            if (index > 0) append(',')
            append("""{"name":"x","latitude":10,"longitude":20,"trigger":"arrive","paused":false}""")
        }
        append("]}")
    }
    val manyPlacesOutcome = ReminderCodec.importJson(manyPlaces, 10L)
    check(manyPlacesOutcome.places.size == ReminderCodec.MAX_PLACES, "place imports are capped")
    check(manyPlacesOutcome.errors.any { it.contains("too many places") }, "excess places are reported")

    val manyMemos = buildString {
        append("""{"format":"tsuitara-reminders","version":1,"places":[{"name":"x","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"memos":[""")
        repeat(ReminderCodec.MAX_MEMOS_PER_PLACE + 1) { index ->
            if (index > 0) append(',')
            append("""{"text":"m"}""")
        }
        append("]}]}")
    }
    val manyMemosOutcome = ReminderCodec.importJson(manyMemos, 10L)
    check(manyMemosOutcome.places.size == 1, "a place with excessive memos remains importable within the cap")
    check(manyMemosOutcome.places.single().memos.size == ReminderCodec.MAX_MEMOS_PER_PLACE, "excessive memo imports are capped")
    check(manyMemosOutcome.errors.any { it.contains("too many memos") }, "excess memos are reported")
}

private fun testMemoLimitRoundTrip() {
    val userSaved = samplePlace().copy(
        memos = (1..ReminderCodec.MAX_MEMOS_PER_PLACE + 1).map { MemoItem("memo-$it", "memo $it", it.toLong()) }
    ).normalized()
    val encoded = ReminderCodec.exportJson(listOf(userSaved), 2000L)
    val outcome = ReminderCodec.importJson(encoded, 3000L)
    check(outcome.errors.isEmpty(), "a place saved at the memo limit should re-import: ${outcome.errors}")
    val restored = outcome.places.single()
    check(restored.memos.size == ReminderCodec.MAX_MEMOS_PER_PLACE, "memo count is capped consistently before storage and import")
    check(restored.memos.first().text == "memo 1", "first memo survives memo cap round trip")
    check(restored.memos.last().text == "memo ${ReminderCodec.MAX_MEMOS_PER_PLACE}", "last in-limit memo survives memo cap round trip")
}

private fun testLegacyMemoOverflowImport() {
    val legacyMemos = (1..ReminderCodec.MAX_MEMOS_PER_PLACE + 1).joinToString(",") { index ->
        """{"id":"memo-$index","text":"memo $index","createdAtEpochMs":${900L + index}}"""
    }
    val json = """{"format":"tsuitara-reminders","version":1,"exportedAtEpochMs":2000,"places":[{"id":"legacy-many","name":"old backup place","latitude":35.681236,"longitude":139.767125,"radiusMeters":200,"trigger":"both","paused":true,"createdAtEpochMs":800,"updatedAtEpochMs":1000,"memos":[$legacyMemos]},{"id":"sibling","name":"sibling","latitude":36,"longitude":140,"radiusMeters":300,"trigger":"arrive","paused":false,"createdAtEpochMs":801,"updatedAtEpochMs":1001,"memos":[]}]}"""
    val outcome = ReminderCodec.importJson(json, 3000L)
    check(outcome.places.size == 2, "a legacy backup place over the memo cap must not drop the whole place or hide valid siblings")
    check(outcome.errors.any { it.contains("place[0]") && it.contains("too many memos") }, "legacy memo overflow is reported")
    val restored = outcome.places.first { it.id == "legacy-many" }
    check(restored.memos.size == ReminderCodec.MAX_MEMOS_PER_PLACE, "legacy memo overflow remains bounded at the memo cap")
    check(restored.memos.first().text == "memo 1", "first in-cap legacy memo survives")
    check(restored.memos.last().text == "memo ${ReminderCodec.MAX_MEMOS_PER_PLACE}", "last in-cap legacy memo survives")
    check(restored.memos.none { it.text == "memo ${ReminderCodec.MAX_MEMOS_PER_PLACE + 1}" }, "memo data beyond the cap stays excluded")
    check(restored.paused, "legacy place flags survive bounded memo import")
}

private fun testMemoWhitespaceRoundTrip() {
    val stored = samplePlace().copy(
        memos = listOf(
            MemoItem("memo-space", "  leading and trailing  ", 901L),
            MemoItem("memo-lines", "\nleading newline and trailing newline\n", 902L),
            MemoItem("memo-tab", "\tleading tab and trailing tab\t", 903L)
        )
    ).normalized()
    val encoded = ReminderCodec.exportJson(listOf(stored), 2000L)
    val outcome = ReminderCodec.importJson(encoded, 3000L)
    check(outcome.errors.isEmpty(), "whitespace-containing memos should re-import: ${outcome.errors}")
    val restored = outcome.places.single()
    check(restored.memos.size == 3, "all non-blank whitespace-containing memos survive")
    check(restored.memos.map { it.text } == stored.memos.map { it.text }, "memo edge whitespace round trip")
}

private fun testMemoLengthRoundTrip() {
    val maxMemoChars = MemoItem.MAX_MEMO_CHARS
    val backupBreakingMemo = "a".repeat(ReminderCodec.MAX_BACKUP_BYTES)
    val stored = samplePlace().copy(
        memos = listOf(MemoItem("memo-long", backupBreakingMemo, 901L))
    ).normalized()
    check(stored.memos.single().text.length == maxMemoChars, "extremely long memo text is capped before storage")
    val encoded = ReminderCodec.exportJson(listOf(stored), 2000L)
    val outcome = ReminderCodec.importJson(encoded, 3000L)
    check(outcome.errors.isEmpty(), "a memo saved at the text limit should re-import: ${outcome.errors}")
    check(outcome.places.single().memos.single().text == stored.memos.single().text, "capped memo text round trip")

    val saturated = samplePlace().copy(
        memos = (1..ReminderCodec.MAX_MEMOS_PER_PLACE).map { MemoItem("memo-$it", backupBreakingMemo, 900L + it) }
    ).normalized()
    val saturatedOutcome = ReminderCodec.importJson(ReminderCodec.exportJson(listOf(saturated), 2000L), 3000L)
    check(saturatedOutcome.errors.isEmpty(), "a place saturated at the memo count and text limits should re-import: ${saturatedOutcome.errors}")
    check(saturatedOutcome.places.single().memos.size == ReminderCodec.MAX_MEMOS_PER_PLACE, "memo count survives at the memo text limit")
    check(saturatedOutcome.places.single().memos.all { it.text.length == maxMemoChars }, "every capped memo survives at the memo text limit")

    val pairBoundaryMemo = "a".repeat(maxMemoChars - 1) + "😀"
    val truncated = samplePlace().copy(
        memos = listOf(MemoItem("memo-pair", pairBoundaryMemo, 902L))
    ).normalized().memos.single().text
    check(truncated == "a".repeat(maxMemoChars - 1), "memo length cap does not leave a split surrogate pair")
}

private fun testStoredReminderSizeBoundary() {
    val maxMemoText = "a".repeat(MemoItem.MAX_MEMO_CHARS)
    val stored = (1..10).map { placeIndex ->
        samplePlace("stored-$placeIndex").copy(
            memos = (1..ReminderCodec.MAX_MEMOS_PER_PLACE).map { memoIndex ->
                MemoItem("memo-$placeIndex-$memoIndex", maxMemoText, memoIndex.toLong())
            }
        ).normalized()
    }
    val encoded = ReminderCodec.exportJson(stored, 2000L)
    check(encoded.length > ReminderCodec.MAX_BACKUP_BYTES, "probe export exceeds the hostile-backup input limit")

    val externalOutcome = ReminderCodec.importJson(encoded, 3000L)
    check(externalOutcome.places.isEmpty(), "oversized external backup input remains rejected")
    check(externalOutcome.errors.singleOrNull()?.contains("maximum size") == true, "oversized external backup rejection is reported")

    val storedOutcome = ReminderCodec.importStoredJson(encoded, 3000L)
    check(storedOutcome.errors.isEmpty(), "app-owned oversized storage should not be rejected by the external-backup limit: ${storedOutcome.errors}")
    check(storedOutcome.places.size == stored.size, "all oversized stored places are readable")
    check(storedOutcome.places.all { it.memos.size == ReminderCodec.MAX_MEMOS_PER_PLACE }, "all oversized stored memos are readable")
    check(storedOutcome.places.first().memos.first().text == maxMemoText, "oversized stored memo text round trip")
}

private fun testUnicodeEscapeRoundTrip() {
    val memoTexts = listOf(
        "valid 😀 pair",
        "before" + '\uD800' + "after",
        "before" + '\uDC00' + "after"
    )
    val stored = samplePlace().copy(
        memos = memoTexts.mapIndexed { index, text -> MemoItem("memo-$index", text, 900L + index) }
    ).normalized()
    val encoded = ReminderCodec.exportJson(listOf(stored), 2000L)
    val transported = String(encoded.toByteArray(Charsets.UTF_8), Charsets.UTF_8)
    val outcome = ReminderCodec.importJson(transported, 3000L)
    check(outcome.errors.isEmpty(), "unicode memo round trip should not produce errors: ${outcome.errors}")
    val restored = outcome.places.single()
    check(restored.memos.map { it.text } == memoTexts, "valid and escaped unicode memo text survives UTF-8 backup transport")
    check(
        ReminderCodec.exportJson(listOf(restored), 2000L) == encoded,
        "unicode memo backup bytes remain stable across a second export"
    )
}

private fun testMalformedUtf8BackupRejected() {
    val json = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"p","name":"probe","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"memos":[{"id":"m","text":"café","createdAtEpochMs":900}]}]}"""
    val bytes = json.toByteArray(Charsets.UTF_8)
    val leadIndex = bytes.indexOfFirst { it == 0xC3.toByte() }
    check(leadIndex >= 0 && bytes[leadIndex + 1] == 0xA9.toByte(), "probe backup contains a two-byte UTF-8 sequence")
    val corrupted = bytes.copyOf()
    corrupted[leadIndex + 1] = 'X'.code.toByte()

    var rejected = false
    try {
        ReminderCodec.readUtf8Bounded(ByteArrayInputStream(corrupted))
    } catch (_: IllegalArgumentException) {
        rejected = true
    }
    check(rejected, "malformed UTF-8 is rejected instead of silently rewriting memo text")

    var storedDecodeRejected = false
    try {
        ReminderCodec.decodeUtf8Strict(corrupted)
    } catch (_: IllegalArgumentException) {
        storedDecodeRejected = true
    }
    check(storedDecodeRejected, "the stored-data decoder rejects malformed UTF-8")

    val decoded = ReminderCodec.readUtf8Bounded(ByteArrayInputStream(bytes))
    check(decoded == json, "valid UTF-8 backup bytes remain readable")
}

private fun testRestoredTransitionObservation() {
    listOf(true, false).forEach { inside ->
        val stored = samplePlace().copy(lastObservedInside = inside)
        val encoded = ReminderCodec.exportJson(listOf(stored), 2000L)
        val outcome = ReminderCodec.importJson(encoded, 3000L)
        check(outcome.errors.isEmpty(), "observed inside state round trip should not produce errors: ${outcome.errors}")
        val restored = outcome.places.single()
        check(restored.lastObservedInside == inside, "observed inside state round trip: $inside")
        check(ReminderCodec.exportJson(listOf(restored), 2000L) == encoded, "observed inside state backup bytes remain stable: $inside")
    }

    val unknownEncoded = ReminderCodec.exportJson(listOf(samplePlace()), 2000L)
    check(!unknownEncoded.contains("lastObservedInside"), "unknown observed inside state is omitted")
    val unknown = ReminderCodec.importJson(unknownEncoded, 3000L).places.single()
    check(unknown.lastObservedInside == null, "old backups without observed inside state remain importable")

    listOf(
        "string" to """"lastObservedInside":"true",""",
        "number" to """"lastObservedInside":1,""",
        "null" to """"lastObservedInside":null,"""
    ).forEach { (label, stateFragment) ->
        val json = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"p","name":"probe","latitude":35,"longitude":139,"trigger":"arrive","paused":false,$stateFragment"memos":[]}]}"""
        val outcome = ReminderCodec.importJson(json, 10L)
        check(outcome.places.isEmpty(), "invalid observed inside state is rejected when $label")
        check(outcome.errors.any { it.contains("lastObservedInside") }, "invalid observed inside state is reported when $label")
    }

    check(!TransitionObservation.isRepeatedState(null, entering = true), "unknown observed state does not suppress an enter transition")
    check(!TransitionObservation.isRepeatedState(null, entering = false), "unknown observed state does not suppress an exit transition")
    check(TransitionObservation.isRepeatedState(true, entering = true), "re-registration inside an already observed place is recognized as repeated state")
    check(!TransitionObservation.isRepeatedState(true, entering = false), "an exit after observed arrival remains a real transition")
    check(TransitionObservation.isRepeatedState(false, entering = false), "re-registration outside an already observed place is recognized as repeated state")
    check(!TransitionObservation.isRepeatedState(false, entering = true), "an enter after observed departure remains a real transition")

    val restoredInside = ReminderCodec.importJson(
        ReminderCodec.exportJson(listOf(samplePlace("restored").copy(lastObservedInside = true)), 2000L),
        3000L
    ).places.single()
    check(
        TransitionObservation.isRepeatedState(restoredInside.lastObservedInside, entering = true),
        "the first enter broadcast after restoring an already arrived place is suppressed as a duplicate initial event"
    )
}

private fun testMergedLegacyObservationState() {
    val existingInside = samplePlace("same").copy(lastObservedInside = true)
    val importedStateless = samplePlace("same", updated = 2000L)
    val merged = ReminderCodec.mergePlaces(listOf(existingInside), listOf(importedStateless))
    check(merged.size == 2, "same-ID legacy import remains a preserved copy")
    val statelessCopy = merged.single { it.id != "same" }
    check(statelessCopy.lastObservedInside == true, "same-shape legacy copy inherits the existing observed state")
    check(
        TransitionObservation.isRepeatedState(statelessCopy.lastObservedInside, entering = true),
        "the first enter broadcast for a same-shape legacy copy is suppressed as a duplicate initial event"
    )

    val importedOutside = samplePlace("same", updated = 2000L).copy(lastObservedInside = false)
    val explicitCopy = ReminderCodec.mergePlaces(listOf(existingInside), listOf(importedOutside)).single { it.id != "same" }
    check(explicitCopy.lastObservedInside == false, "an explicitly restored observed state is not overwritten")

    val resizedImport = samplePlace("same", updated = 2000L).copy(radiusMeters = 300f)
    val resizedCopy = ReminderCodec.mergePlaces(listOf(existingInside), listOf(resizedImport)).single { it.id != "same" }
    check(resizedCopy.lastObservedInside == null, "a changed-shape legacy copy does not inherit the old observed state")

    val movedImport = samplePlace("same", updated = 2000L).copy(latitude = 35.000001)
    val movedCopy = ReminderCodec.mergePlaces(listOf(existingInside), listOf(movedImport)).single { it.id != "same" }
    check(movedCopy.lastObservedInside == null, "a moved legacy copy does not inherit the old observed state")
}

private fun testPauseInvalidatesTransitionObservation() {
    val arrived = samplePlace().copy(lastObservedInside = true)
    val paused = arrived.withPaused(paused = true, updatedAtEpochMs = 2000L)
    check(paused.paused, "pause flag changes")
    check(paused.updatedAtEpochMs == 2000L, "pause updates the modification timestamp")
    check(paused.lastObservedInside == null, "pausing invalidates the last continuously observed state")

    val resumed = paused.withPaused(paused = false, updatedAtEpochMs = 3000L)
    check(!resumed.paused, "resume flag changes")
    check(resumed.lastObservedInside == null, "resuming does not resurrect stale observation state")
    check(
        !TransitionObservation.isRepeatedState(resumed.lastObservedInside, entering = true),
        "an enter after movement outside during a pause is not suppressed as a duplicate"
    )

    val departed = samplePlace().copy(lastObservedInside = false)
    val resumedAfterGapInside = departed
        .withPaused(paused = true, updatedAtEpochMs = 2000L)
        .withPaused(paused = false, updatedAtEpochMs = 3000L)
    check(
        !TransitionObservation.isRepeatedState(resumedAfterGapInside.lastObservedInside, entering = false),
        "an exit after movement inside during a pause is not suppressed as a duplicate"
    )

    val legacyPaused = samplePlace(paused = true).copy(lastObservedInside = true)
    val legacyResumed = legacyPaused.withPaused(paused = false, updatedAtEpochMs = 4000L)
    check(legacyResumed.lastObservedInside == null, "resuming a legacy paused place drops its stale observation state")

    val continuouslyMonitored = arrived.withPaused(paused = false, updatedAtEpochMs = 2500L)
    check(continuouslyMonitored.lastObservedInside == true, "rewriting the same active pause state preserves continuous observation")
}

private fun testMonitoringRestoreTriggers() {
    check(MonitoringRestore.shouldRestore(MonitoringRestore.BOOT_COMPLETED_ACTION), "device boot restores monitoring")
    check(MonitoringRestore.shouldRestore(MonitoringRestore.MY_PACKAGE_REPLACED_ACTION), "app replacement restores monitoring")
    check(MonitoringRestore.BOOT_COMPLETED_ACTION == "android.intent.action.BOOT_COMPLETED", "boot action matches the platform broadcast")
    check(MonitoringRestore.MY_PACKAGE_REPLACED_ACTION == "android.intent.action.MY_PACKAGE_REPLACED", "package replacement action matches the platform broadcast")
    check(!MonitoringRestore.shouldRestore(null), "missing action does not restore monitoring")
    check(!MonitoringRestore.shouldRestore("android.intent.action.PACKAGE_REPLACED"), "other package replacement broadcasts do not restore this app's monitoring")
    check(MonitoringRestore.LOCATION_MODE_CHANGED_ACTION == "android.location.MODE_CHANGED", "location mode action matches the platform broadcast")
    check(
        MonitoringRestore.shouldRestoreLocationMode(MonitoringRestore.LOCATION_MODE_CHANGED_ACTION, locationEnabled = true),
        "location service re-enable restores monitoring"
    )
    check(
        !MonitoringRestore.shouldRestoreLocationMode(MonitoringRestore.LOCATION_MODE_CHANGED_ACTION, locationEnabled = false),
        "location service disable does not re-register while the platform is still off"
    )
    check(!MonitoringRestore.shouldRestoreLocationMode(null, locationEnabled = true), "missing location mode action does not restore monitoring")
}

private class ProbeProximityRegistrations : ProximityRegistrationPort {
    val active = linkedSetOf<String>()
    val additions = mutableListOf<String>()
    val removals = mutableListOf<String>()
    var fatalAfterAdditions: Int? = null

    override fun add(place: PlaceReminder) {
        active += place.id
        additions += place.id
        if (additions.size == fatalAfterAdditions) throw AssertionError("simulated process termination")
    }

    override fun remove(placeId: String) {
        active -= placeId
        removals += placeId
    }

    val rotationAdditions = mutableListOf<RotationFence>()
    var rotationRemovalCount = 0
        private set
    var activeRotation: RotationFence? = null
        private set

    override fun addRotationFence(fence: RotationFence) {
        activeRotation = fence
        rotationAdditions += fence
    }

    override fun removeRotationFence() {
        activeRotation = null
        rotationRemovalCount++
    }

    fun clearActiveForReboot() {
        active.clear()
    }

    fun clearLog() {
        additions.clear()
        removals.clear()
    }
}

private class ProbeRegisteredSignatures : RegisteredSignaturePort {
    private var signatures = emptyMap<String, String>()
    val synchronousWrites = mutableListOf<Map<String, String>>()

    override fun read(): Map<String, String> = signatures

    override fun write(signatures: Map<String, String>, synchronous: Boolean) {
        this.signatures = signatures
        if (synchronous) synchronousWrites += signatures
    }

    private var rotationSignature: String? = null
    val synchronousRotationWrites = mutableListOf<String?>()

    override fun readRotationSignature(): String? = rotationSignature

    override fun writeRotationSignature(signature: String?, synchronous: Boolean) {
        rotationSignature = signature
        if (synchronous) synchronousRotationWrites += signature
    }
}

private fun testInterruptedForceRestoreRecovery() {
    val places = listOf(
        samplePlace("restore-a", updated = 3000L),
        samplePlace("restore-b", updated = 2000L),
        samplePlace("restore-c", updated = 1000L)
    )
    val ids = places.map { it.id }.toSet()
    val proximity = ProbeProximityRegistrations()
    val signatures = ProbeRegisteredSignatures()
    val controller = GeofenceRefreshController(proximity, signatures)

    controller.refresh(places)
    check(proximity.active.toSet() == ids, "initial registration probe setup incomplete")
    proximity.clearLog()
    controller.refresh(places, force = true)
    check(signatures.synchronousWrites.firstOrNull()?.isEmpty() == true, "force restore clears durable registrations before rebuilding")
    check(signatures.synchronousWrites.lastOrNull()?.keys == ids, "completed force restore durably records every registration")

    proximity.clearActiveForReboot()
    proximity.clearLog()
    proximity.fatalAfterAdditions = 1
    var interrupted = false
    try {
        controller.refresh(places, force = true)
    } catch (_: AssertionError) {
        interrupted = true
    }
    check(interrupted, "interrupted restore probe did not interrupt registration")
    check(proximity.active.size == 1, "interrupted restore probe should leave a partial system registration")
    check(signatures.read().isEmpty(), "interrupted force restore must not leave stale durable registrations")

    proximity.fatalAfterAdditions = null
    proximity.clearLog()
    controller.refresh(places)
    check(proximity.active.toSet() == ids, "a later refresh must restore places missing after interrupted force restore")
    check(signatures.read().keys == ids, "recovered refresh records every restored place")
}

private fun testStartupRegistrationReconciliation() {
    val places = listOf(
        samplePlace("startup-a", updated = 3000L),
        samplePlace("startup-b", updated = 2000L),
        samplePlace("startup-paused", updated = 4000L, paused = true)
    )
    val proximity = ProbeProximityRegistrations()
    val signatures = ProbeRegisteredSignatures()
    val controller = GeofenceRefreshController(proximity, signatures)

    controller.refresh(places)
    val expected = GeofencePlanner.build(places).monitorable.map { it.id }.toSet()
    check(proximity.active.toSet() == expected, "initial registration probe setup incomplete")

    proximity.clearActiveForReboot()
    proximity.clearLog()
    controller.refresh(places, force = true)

    check(
        proximity.active.size == GeofencePlanner.build(places).monitorable.size,
        "startup registered count matches the persisted monitorable definition count"
    )
    check(proximity.active.toSet() == expected, "startup restore re-registers every persisted monitorable definition")
    check(signatures.read().keys == expected, "startup restore records exactly the persisted monitorable definitions")
    check(proximity.additions.count { it in expected } == expected.size, "startup force restore adds each monitorable definition again")
}

private fun testRegisteredSignatureCodec() {
    val entries = setOf(
        RegisteredSignatureCodec.encode("place-1", "sig-1"),
        RegisteredSignatureCodec.encode("home|station", "sig-2"),
        RegisteredSignatureCodec.encode("a", "sigA"),
        RegisteredSignatureCodec.encode("a|b", "sigB")
    )
    val decoded = RegisteredSignatureCodec.decode(entries)
    check(decoded["place-1"] == "sig-1", "registered signature round trip")
    check(decoded["home|station"] == "sig-2", "pipe-containing ID round trip")
    check(decoded["a"] == "sigA", "prefix ID is not overwritten by pipe-containing sibling")
    check(decoded["a|b"] == "sigB", "pipe-containing ID coexists with prefix ID")
    check(decoded.size == 4, "all registered signature entries survive decoding")

    val legacy = RegisteredSignatureCodec.decode(setOf(
        "legacy-place|10:20:200:arrive",
        "legacy|pipe|10:20:200:leave"
    ))
    check(legacy["legacy-place"] == "10:20:200:arrive", "existing saved entries remain readable")
    check(legacy["legacy|pipe"] == "10:20:200:leave", "existing pipe-containing entries become unambiguous")
}

private fun testPlanner() {
    check(GeofencePlanner.shouldNotify(TriggerKind.ARRIVE, entering = true), "arrive fires on enter")
    check(!GeofencePlanner.shouldNotify(TriggerKind.ARRIVE, entering = false), "arrive does not fire on exit")
    check(GeofencePlanner.shouldNotify(TriggerKind.LEAVE, entering = false), "leave fires on exit")
    check(!GeofencePlanner.shouldNotify(TriggerKind.LEAVE, entering = true), "leave does not fire on enter")
    check(GeofencePlanner.shouldNotify(TriggerKind.BOTH, entering = true), "both fires on enter")
    check(GeofencePlanner.shouldNotify(TriggerKind.BOTH, entering = false), "both fires on exit")

    val places = (1..105).map { samplePlace("p$it", updated = it.toLong()) } + samplePlace("paused", updated = 9999L, paused = true)
    val plan = GeofencePlanner.build(places, limit = 100)
    check(plan.monitorable.size == 100, "planner respects monitoring limit")
    check(plan.overflow.size == 5, "five active places overflow")
    check(plan.monitorable.none { it.paused }, "paused places are not monitored")
    check(plan.overflow.none { it.id == "paused" }, "paused place is not counted as overflow")
    check(plan.monitorable.any { it.id == "p105" }, "newest active place is prioritized")
    check(plan.overflow.any { it.id == "p1" }, "oldest active place overflows first")
    check(plan.rotationFence == null, "planner without a location reference does not use a rotation slot")
}

private fun testNearestRotationPlanner() {
    val reference = LocationReference(35.0, 139.0)
    val near = samplePlace("near", updated = 1000L).copy(latitude = 35.001, longitude = 139.0)
    val middle = samplePlace("middle", updated = 3000L).copy(latitude = 35.010, longitude = 139.0)
    val far = samplePlace("far", updated = 4000L).copy(latitude = 35.100, longitude = 139.0)
    val places = listOf(far, middle, near)

    val withinLimit = GeofencePlanner.build(places, limit = 3, reference = reference)
    check(withinLimit.monitorable.map { it.id } == listOf("far", "middle", "near"), "at the monitoring limit the existing recency order is unchanged")
    check(withinLimit.rotationFence == null, "at the monitoring limit no slot is reserved for rotation")

    val overflowPlan = GeofencePlanner.build(places, limit = 2, reference = reference)
    check(overflowPlan.monitorable.map { it.id } == listOf("near"), "over the monitoring limit the nearest place is monitored first")
    check(overflowPlan.overflow.map { it.id } == listOf("middle", "far"), "over the monitoring limit farther places overflow even when they are newer")
    check(overflowPlan.monitorable.size == 1, "over the monitoring limit one slot is reserved for the rotation fence")
    val fence = overflowPlan.rotationFence
    check(fence != null, "over the monitoring limit a rotation fence is planned")
    check(fence?.centerLatitude == reference.latitude && fence.centerLongitude == reference.longitude, "rotation fence is centred on the reference location")
    check(fence?.radiusMeters == GeofencePlanner.ROTATION_RADIUS_METERS, "rotation fence uses the internal rotation radius")

    val noReference = GeofencePlanner.build(places, limit = 2)
    check(noReference.monitorable.map { it.id } == listOf("far", "middle"), "without a location reference overflow keeps the recency fallback")
    check(noReference.rotationFence == null, "without a location reference no rotation fence is planned")

    val closest = samplePlace("closest", updated = 1L).copy(latitude = 35.001, longitude = 139.0)
    val defaultCapPlaces = listOf(closest) + (1..100).map { index ->
        samplePlace("default-cap-$index", updated = 1000L + index).copy(
            latitude = 35.2 + index * 0.001,
            longitude = 139.0
        )
    }
    val defaultCapPlan = GeofencePlanner.build(defaultCapPlaces, reference = reference)
    check(defaultCapPlan.monitorable.size == GeofencePlanner.DEFAULT_LIMIT - 1, "over the default monitoring limit one of the 100 slots is reserved for rotation")
    check(defaultCapPlan.monitorable.first().id == "closest", "over the default monitoring limit the closest place enters the nearest-first monitor set")
    check(defaultCapPlan.overflow.size == 2, "101 active places over the default monitoring limit leave two places waiting for rotation")
    check(defaultCapPlan.rotationFence != null, "the default monitoring limit uses a rotation fence when a location reference exists")
}

private fun testRotationRegistrationController() {
    val reference = LocationReference(35.0, 139.0)
    val places = listOf(
        samplePlace("rotation-near", updated = 1000L).copy(latitude = 35.001, longitude = 139.0),
        samplePlace("rotation-middle", updated = 3000L).copy(latitude = 35.010, longitude = 139.0),
        samplePlace("rotation-far", updated = 4000L).copy(latitude = 35.100, longitude = 139.0)
    )
    val proximity = ProbeProximityRegistrations()
    val signatures = ProbeRegisteredSignatures()
    val controller = GeofenceRefreshController(proximity, signatures, limit = 2)

    val report = controller.refresh(places, reference = reference)
    check(report.plan.monitorable.map { it.id } == listOf("rotation-near"), "controller probe setup uses the nearest overflowing place")
    check(proximity.activeRotation != null, "controller registers the rotation fence when places overflow")
    check(proximity.rotationAdditions.size == 1, "controller adds the rotation fence once")
    check(signatures.readRotationSignature() == report.plan.rotationFence?.signature(), "controller records the rotation fence signature")

    controller.refresh(places, reference = reference)
    check(proximity.rotationAdditions.size == 1, "an unchanged rotation fence is not re-registered")

    val movedReference = LocationReference(36.0, 140.0)
    controller.refresh(places, reference = movedReference)
    check(proximity.rotationAdditions.size == 2, "a moved reference location re-registers the rotation fence")
    check(proximity.activeRotation?.centerLatitude == movedReference.latitude, "the moved rotation fence is centred on the new reference")

    controller.refresh(places.take(2), reference = movedReference)
    check(proximity.activeRotation == null, "the rotation fence is removed once places no longer overflow")
}

private fun testIncompleteTaskRearm() {
    val place = samplePlace("rearm-place")
    val key = TransitionRearmPolicy.key(place)
    check(key.contains(place.id), "rearm state is scoped to the place")
    check(key.contains(place.shapeSignature()), "rearm state is scoped to the place shape")

    val firstEnterAllows = TransitionRearmPolicy.allows(
        mark = null,
        hasIncompleteTasks = true,
        throttleAllows = true
    )
    check(firstEnterAllows, "first entry with an incomplete task is allowed by the ordinary throttle path")

    val notifiedWithTasks = TransitionRearmMark(notifiedWithTasks = true)
    val immediateReentryAllows = TransitionRearmPolicy.allows(
        mark = notifiedWithTasks,
        hasIncompleteTasks = true,
        throttleAllows = false
    )
    check(immediateReentryAllows, "an incomplete task re-notifies on re-entry even inside the ordinary suppression window")

    val completedReentryAllows = TransitionRearmPolicy.allows(
        mark = notifiedWithTasks,
        hasIncompleteTasks = false,
        throttleAllows = true
    )
    check(!completedReentryAllows, "a completed task does not re-notify on re-entry after its memo lines are removed")

    val notifiedWithoutTasks = TransitionRearmMark(notifiedWithTasks = false)
    check(
        TransitionRearmPolicy.allows(notifiedWithoutTasks, hasIncompleteTasks = true, throttleAllows = false),
        "a task added after a no-task notification is armed on the next entry"
    )
    check(
        TransitionRearmPolicy.allows(notifiedWithoutTasks, hasIncompleteTasks = false, throttleAllows = true),
        "a place that never had task memos keeps the ordinary no-task notification behavior"
    )

    listOf(true, false).forEach { hadTasks ->
        val mark = TransitionRearmMark(hadTasks)
        check(
            TransitionRearmMarkCodec.decode(TransitionRearmMarkCodec.encode(mark)) == mark,
            "rearm mark round trip: $hadTasks"
        )
    }
    check(TransitionRearmMarkCodec.decode("bogus") == null, "invalid rearm marks are rejected")
}

private fun testIncompleteTaskRearmSequence() {
    var monotonicNowMs = 1_000_000L
    val notificationStore = object : TransitionNotificationMarkStore {
        var marks = emptyMap<String, TransitionNotificationMark>()

        override fun read(): Map<String, TransitionNotificationMark> = marks

        override fun write(marks: Map<String, TransitionNotificationMark>) {
            this.marks = marks
        }
    }
    val rearmStore = object : TransitionRearmMarkStore {
        var marks = emptyMap<String, TransitionRearmMark>()

        override fun read(): Map<String, TransitionRearmMark> = marks

        override fun write(marks: Map<String, TransitionRearmMark>) {
            this.marks = marks
        }
    }
    val limiter = TransitionNotificationLimiter(notificationStore, { monotonicNowMs }, { 7 })
    val coordinator = TransitionRearmCoordinator(limiter, rearmStore)
    val place = samplePlace("rearm-sequence")

    check(coordinator.allows(place, entering = true), "first entry with an incomplete task notifies")
    coordinator.markNotified(place, entering = true)
    monotonicNowMs += 60_000L
    check(!limiter.allows(place, entering = true), "ordinary throttling would suppress the immediate re-entry probe")
    check(coordinator.allows(place, entering = true), "an incomplete task re-notifies on the next entry")
    coordinator.markNotified(place, entering = true)

    monotonicNowMs += TransitionThrottle.SUPPRESSION_WINDOW_MS + 1L
    val completed = place.copy(memos = emptyList())
    check(!coordinator.allows(completed, entering = true), "a completed task does not re-notify even after the ordinary suppression window")

    val neverTasked = samplePlace("never-tasked").copy(memos = emptyList())
    check(coordinator.allows(neverTasked, entering = true), "a place that never had task memos keeps the ordinary first notification")
    coordinator.markNotified(neverTasked, entering = true)
    monotonicNowMs += 60_000L
    check(!coordinator.allows(neverTasked, entering = true), "a no-task place remains inside the ordinary suppression window")

    val taskAdded = neverTasked.copy(memos = listOf(MemoItem("added-task", "追加した用事", 901L)))
    check(coordinator.allows(taskAdded, entering = true), "a task added after a no-task notification re-arms the next entry")
    coordinator.markNotified(taskAdded, entering = true)
    monotonicNowMs += 60_000L
    check(coordinator.allows(taskAdded, entering = true), "the added incomplete task re-notifies on its next entry")
}

private fun testNonFiniteRadiusValidation() {
    listOf("1e309", "-1e309", "1e39", "-1e39").forEach { radius ->
        val json = """{"format":"tsuitara-reminders","version":1,"places":[{"name":"probe","latitude":10,"longitude":20,"radiusMeters":$radius,"trigger":"arrive","paused":false}]}"""
        val outcome = ReminderCodec.importJson(json, 10L)
        check(outcome.places.isEmpty(), "non-finite radius must not be imported as a clamped finite radius: $radius")
        check(outcome.errors.isNotEmpty(), "non-finite radius import is reported: $radius")
    }
    check(!samplePlace().copy(radiusMeters = Float.POSITIVE_INFINITY).normalized().isValid(), "positive infinite radius remains invalid after normalization")
    check(!samplePlace().copy(radiusMeters = Float.NEGATIVE_INFINITY).normalized().isValid(), "negative infinite radius remains invalid after normalization")
    check(!samplePlace().copy(radiusMeters = Float.NaN).normalized().isValid(), "NaN radius remains invalid after normalization")
}

private fun testCoordinateNumericRangeValidation() {
    val validPlace = """{"id":"ok","name":"ok","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"memos":[]}"""
    val hugeCoordinate = "999999999999999999999999"
    val hugeJson = """{"format":"tsuitara-reminders","version":1,"places":[$validPlace,{"id":"bad","name":"bad","latitude":$hugeCoordinate,"longitude":20,"trigger":"arrive","paused":false,"memos":[]}]}"""
    val hugeOutcome = ReminderCodec.importJson(hugeJson, 10L)
    check(hugeOutcome.places.map { it.id } == listOf("ok"), "a huge out-of-range coordinate must not reject the valid sibling")
    check(hugeOutcome.errors.any { it.contains("place[1]") }, "a huge out-of-range coordinate is reported")

    listOf(
        "latitude" to "90.0000000000000000000000000001",
        "latitude" to "-90.0000000000000000000000000001",
        "longitude" to "180.0000000000000000000000000001",
        "longitude" to "-180.0000000000000000000000000001"
    ).forEach { (field, coordinate) ->
        val latitude = if (field == "latitude") coordinate else "10"
        val longitude = if (field == "longitude") coordinate else "20"
        val json = """{"format":"tsuitara-reminders","version":1,"places":[$validPlace,{"id":"bad","name":"bad","latitude":$latitude,"longitude":$longitude,"trigger":"arrive","paused":false,"memos":[]}]}"""
        val outcome = ReminderCodec.importJson(json, 10L)
        check(outcome.places.map { it.id } == listOf("ok"), "out-of-range $field must not round into a boundary coordinate: $coordinate")
        check(outcome.errors.any { it.contains("place[1]") }, "out-of-range $field is reported: $coordinate")
    }

    val negativeZeroJson = """{"format":"tsuitara-reminders","version":1,"places":[{"id":"zero","name":"zero","latitude":-0.0,"longitude":-0.0,"trigger":"arrive","paused":false,"memos":[]}]}"""
    val negativeZero = ReminderCodec.importJson(negativeZeroJson, 10L).places.single()
    check(negativeZero.latitude.toBits() == (-0.0).toBits(), "negative zero latitude keeps its exact bits through import")
    check(negativeZero.longitude.toBits() == (-0.0).toBits(), "negative zero longitude keeps its exact bits through import")

    check(DistanceMath.parseLatitudeInput("90") == 90.0, "latitude input accepts the upper boundary")
    check(DistanceMath.parseLongitudeInput("180") == 180.0, "longitude input accepts the upper boundary")
    listOf(
        "90.0000000000000000000000000001",
        "-90.0000000000000000000000000001"
    ).forEach { input ->
        check(DistanceMath.parseLatitudeInput(input) == null, "out-of-range latitude input does not round into a boundary: $input")
    }
    listOf(
        "180.0000000000000000000000000001",
        "-180.0000000000000000000000000001"
    ).forEach { input ->
        check(DistanceMath.parseLongitudeInput(input) == null, "out-of-range longitude input does not round into a boundary: $input")
    }
    listOf("NaN", "Infinity", "-Infinity", "abc", "0x1.0p1", "10d").forEach { input ->
        check(DistanceMath.parseLatitudeInput(input) == null, "non-decimal latitude input is rejected: $input")
        check(DistanceMath.parseLongitudeInput(input) == null, "non-decimal longitude input is rejected: $input")
    }
}

private fun testEditableCoordinateText() {
    listOf(
        35.68123612345678,
        139.76712598765432,
        0.0000001,
        90.0,
        -90.0,
        180.0,
        -180.0,
        90.0000004,
        -90.0000004,
        180.0000004,
        -180.0000004
    ).forEach { value ->
        val text = DistanceMath.editableCoordinate(value)
        val parsed = text.toDoubleOrNull()
        check(parsed != null && parsed.toBits() == value.toBits(), "editable coordinate text preserves exact value: value=$value text=$text parsed=$parsed")
        check(!text.contains('E') && !text.contains('e'), "editable coordinate text stays plain decimal: $text")
    }
    check(DistanceMath.editableCoordinate(90.0) == "90", "whole coordinates do not gain fixed-precision zero padding")
    check(!DistanceMath.validLatitude(DistanceMath.editableCoordinate(90.0000004).toDouble()), "out-of-range latitude is not rounded back into range before validation")
    check(!DistanceMath.validLatitude(DistanceMath.editableCoordinate(-90.0000004).toDouble()), "out-of-range negative latitude is not rounded back into range before validation")
    check(!DistanceMath.validLongitude(DistanceMath.editableCoordinate(180.0000004).toDouble()), "out-of-range longitude is not rounded back into range before validation")
    check(!DistanceMath.validLongitude(DistanceMath.editableCoordinate(-180.0000004).toDouble()), "out-of-range negative longitude is not rounded back into range before validation")
}

private fun testEditableRadiusTextAndNameOnlyEdit() {
    listOf(50f, 200f, 200.5f, 75.25f, 999.75f, 200.1f, 999.9f).forEach { value ->
        val text = DistanceMath.editableRadius(value)
        val parsed = text.toFloatOrNull()
        check(parsed != null && parsed.toBits() == value.toBits(), "editable radius text preserves exact value: value=$value text=$text parsed=$parsed")
        check(!text.contains('E') && !text.contains('e'), "editable radius text stays plain decimal: $text")
    }
    check(DistanceMath.editableRadius(200f) == "200", "whole radii do not gain fixed-precision zero padding")

    val original = samplePlace("fractional-radius").copy(radiusMeters = 200.5f, lastObservedInside = true)
    val rewrittenRadius = DistanceMath.editableRadius(original.radiusMeters).toFloatOrNull()
    check(rewrittenRadius != null && rewrittenRadius.toBits() == original.radiusMeters.toBits(), "name-only edit probe keeps the fractional radius bit-for-bit")
    val renamed = original.copy(name = "renamed", radiusMeters = rewrittenRadius!!)
    check(renamed.shapeSignature() == original.shapeSignature(), "name-only edit keeps the same shape signature")
    check(renamed.lastObservedInside == true, "name-only edit keeps the observed inside state")
    check(
        TransitionThrottle.key(renamed, entering = true) == TransitionThrottle.key(original, entering = true),
        "name-only edit keeps the same transition throttle key"
    )

    val proximity = ProbeProximityRegistrations()
    val signatures = ProbeRegisteredSignatures()
    val controller = GeofenceRefreshController(proximity, signatures)
    controller.refresh(listOf(original))
    proximity.clearLog()
    controller.refresh(listOf(renamed))
    check(proximity.additions.isEmpty(), "name-only edit does not re-add an unchanged proximity registration")
    check(proximity.removals.isEmpty(), "name-only edit does not remove an unchanged proximity registration")
}

private fun testRadiusInputParsing() {
    check(DistanceMath.parseRadiusInput("200") == 200f, "whole radius parses")
    check(DistanceMath.parseRadiusInput("200.5")?.toBits() == (200.5f).toBits(), "fractional radius parses bit-for-bit")
    check(DistanceMath.parseRadiusInput(" 150 ") == 150f, "radius input is trimmed")
    check(DistanceMath.parseRadiusInput("") == PlaceReminder.DEFAULT_RADIUS_METERS, "blank radius keeps the default")
    check(DistanceMath.parseRadiusInput("   ") == PlaceReminder.DEFAULT_RADIUS_METERS, "whitespace-only radius keeps the default")
    check(DistanceMath.parseRadiusInput("-5") == -5f, "finite negative radius parses and is clamped by normalization")
    check(DistanceMath.parseRadiusInput("3e38")?.isFinite() == true, "large finite radius parses")
    // The editor used to parse with toFloatOrNull, which accepts these as
    // non-finite values; a place carrying one is invalid, so saving dropped
    // it silently (deleting the existing place on an edit).
    listOf("NaN", "Infinity", "-Infinity", "1e39", "-1e39", "1e309", "9".repeat(40), "abc", "200abc", "0x1.8p3").forEach { text ->
        check(DistanceMath.parseRadiusInput(text) == null, "radius input must be rejected: $text")
    }
    // Every accepted radius must keep the place saveable.
    listOf("50", "200", "200.5", "1000", "5000", "10", "-5", "3e38").forEach { text ->
        val radius = DistanceMath.parseRadiusInput(text)
        check(radius != null && samplePlace().copy(radiusMeters = radius).normalized().isValid(), "accepted radius stays saveable: $text")
    }
}

private fun testNotificationKeys() {
    val first = samplePlace(id = "Aa")
    val second = samplePlace(id = "BB")
    check(first.id.hashCode() == second.id.hashCode(), "probe IDs exercise the former raw hash collision")

    val firstKeys = listOf(
        NotificationKeys.test(first),
        NotificationKeys.transition(first, entering = true),
        NotificationKeys.transition(first, entering = false)
    )
    val secondKeys = listOf(
        NotificationKeys.test(second),
        NotificationKeys.transition(second, entering = true),
        NotificationKeys.transition(second, entering = false)
    )
    check(firstKeys.map { it.id }.toSet().size == 3, "test, enter, and exit notification IDs remain distinct")
    check(firstKeys.map { it.id } == secondKeys.map { it.id }, "transition kind IDs remain stable across places")
    val compositeKeys = (firstKeys + secondKeys).map { it.tag to it.id }.toSet()
    check(compositeKeys.size == 6, "exact place ID tags keep simultaneous notifications distinct despite equal hashes")
}

private fun testProximityPendingIntentFlags() {
    val flags = ProximityPendingIntentFlags.forBroadcast()
    check(flags and PendingIntent.FLAG_UPDATE_CURRENT != 0, "proximity broadcasts keep update-current behavior")
    check(flags and PendingIntent.FLAG_MUTABLE != 0, "proximity broadcasts remain mutable so Android can attach the enter/exit extra")
    check(flags and PendingIntent.FLAG_IMMUTABLE == 0, "targetSdk 35 rejects immutable proximity alert pending intents")
}

private fun testTransitionThrottle() {
    check(TransitionThrottle.allows(null, 0L), "first transition notification is allowed")
    check(!TransitionThrottle.allows(0L, 10_000L), "same-direction transition inside the suppression window is rejected")
    check(!TransitionThrottle.allows(0L, TransitionThrottle.SUPPRESSION_WINDOW_MS - 1L), "suppression continues until the window boundary")
    check(TransitionThrottle.allows(0L, TransitionThrottle.SUPPRESSION_WINDOW_MS), "same-direction transition is allowed at the window boundary")
    check(!TransitionThrottle.allows(10_000L, 9_999L), "a backwards clock reading does not bypass suppression")
    check(
        TransitionThrottle.key(samplePlace("place-1"), entering = true) != TransitionThrottle.key(samplePlace("place-1"), entering = false),
        "enter and exit throttle state remain independent"
    )

    var lastEnterNotificationAtMs: Long? = null
    var lastExitNotificationAtMs: Long? = null
    fun dispatch(atMs: Long, entering: Boolean): Boolean {
        val lastAtMs = if (entering) lastEnterNotificationAtMs else lastExitNotificationAtMs
        val allowed = TransitionThrottle.allows(lastAtMs, atMs)
        if (allowed) {
            if (entering) lastEnterNotificationAtMs = atMs else lastExitNotificationAtMs = atMs
        }
        return allowed
    }

    val rapidCrossings = listOf(
        dispatch(0L, entering = true),
        dispatch(10_000L, entering = false),
        dispatch(20_000L, entering = true),
        dispatch(30_000L, entering = false)
    )
    check(
        rapidCrossings == listOf(true, true, false, false),
        "rapid boundary oscillation suppresses repeated notifications in each direction: $rapidCrossings"
    )
    check(dispatch(TransitionThrottle.SUPPRESSION_WINDOW_MS, entering = true), "enter notification recovers after the suppression window")
    check(dispatch(TransitionThrottle.SUPPRESSION_WINDOW_MS + 10_000L, entering = false), "exit notification recovers after the suppression window")
}

private fun testShapeScopedTransitionThrottle() {
    var monotonicNowMs = 1_000_000L
    val store = object : TransitionNotificationMarkStore {
        var marks = emptyMap<String, TransitionNotificationMark>()

        override fun read(): Map<String, TransitionNotificationMark> = marks

        override fun write(marks: Map<String, TransitionNotificationMark>) {
            this.marks = marks
        }
    }
    val limiter = TransitionNotificationLimiter(store, { monotonicNowMs }, { 7 })
    val original = samplePlace("shape-place")
    val sameShapeEdit = original.copy(name = "renamed", trigger = TriggerKind.ARRIVE)
    val resized = original.copy(radiusMeters = 300f)
    val moved = original.copy(latitude = original.latitude + 0.001)

    check(limiter.allows(original, entering = true), "first enter notification for a shape is allowed")
    limiter.markNotified(original, entering = true)
    monotonicNowMs += 60_000L
    check(!limiter.allows(original, entering = true), "the same shape remains throttled inside the suppression window")
    check(!limiter.allows(sameShapeEdit, entering = true), "non-shape edits do not reset transition throttling")
    check(limiter.allows(resized, entering = true), "a radius edit does not inherit the old shape's enter suppression")
    check(limiter.allows(moved, entering = true), "a center edit does not inherit the old shape's enter suppression")

    limiter.markNotified(resized, entering = true)
    monotonicNowMs += 60_000L
    check(!limiter.allows(resized, entering = true), "the edited shape has its own suppression window")
    check(!limiter.allows(original, entering = true), "shape-specific throttle marks remain independent")
}

private fun testBootScopedMonotonicTransitionThrottle() {
    var monotonicNowMs = 1_000_000L
    var bootCount = 7
    val store = object : TransitionNotificationMarkStore {
        var marks = emptyMap<String, TransitionNotificationMark>()

        override fun read(): Map<String, TransitionNotificationMark> = marks

        override fun write(marks: Map<String, TransitionNotificationMark>) {
            this.marks = marks
        }
    }
    val limiter = TransitionNotificationLimiter(store, { monotonicNowMs }, { bootCount })
    val place = samplePlace("place-1")

    check(limiter.allows(place, entering = true), "first monotonic transition notification is allowed")
    limiter.markNotified(place, entering = true)
    val markedAtMs = monotonicNowMs
    val wallClockAtMarkMs = 1_700_000_000_000L
    var wallClockAdjustmentMs = 0L
    fun wallClockNowMs(): Long = wallClockAtMarkMs + (monotonicNowMs - markedAtMs) + wallClockAdjustmentMs

    monotonicNowMs = markedAtMs + 60_000L
    wallClockAdjustmentMs = 3_600_000L
    check(
        wallClockNowMs() - wallClockAtMarkMs >= TransitionThrottle.SUPPRESSION_WINDOW_MS,
        "probe wall clock forward jump crosses the suppression window"
    )
    check(!limiter.allows(place, entering = true), "forward wall-clock jump does not shorten monotonic suppression")

    wallClockAdjustmentMs = -3_600_000L
    monotonicNowMs = markedAtMs + TransitionThrottle.SUPPRESSION_WINDOW_MS
    check(
        wallClockNowMs() - wallClockAtMarkMs < 0L,
        "probe wall clock backward jump moves the wall reading backwards"
    )
    check(limiter.allows(place, entering = true), "backward wall-clock jump does not extend monotonic suppression")

    limiter.markNotified(place, entering = true)
    monotonicNowMs += 10_000L
    check(!limiter.allows(place, entering = true), "same-boot monotonic suppression still applies")
    bootCount = 8
    monotonicNowMs = 20_000L
    check(limiter.allows(place, entering = true), "a mark from the previous boot does not suppress notifications")
    check(store.read().isEmpty(), "a mark from the previous boot is pruned")

    val mark = TransitionNotificationMark(123_456L, bootCount)
    check(
        TransitionNotificationMarkCodec.decode(TransitionNotificationMarkCodec.encode(mark)) == mark,
        "transition notification mark round trip"
    )
    check(TransitionNotificationMarkCodec.decode("not-a-mark") == null, "malformed transition notification mark is rejected")

    val migrated = TransitionThrottle.migrateLegacyWallClockMark(
        lastNotifiedAtWallClockMs = 1_700_000_000_000L,
        nowWallClockMs = 1_700_000_060_000L,
        nowElapsedRealtimeMs = 120_000L,
        bootCount = bootCount
    )
    check(migrated == TransitionNotificationMark(60_000L, bootCount), "in-window legacy wall-clock mark migrates onto the monotonic clock")
    check(
        TransitionThrottle.migrateLegacyWallClockMark(
            lastNotifiedAtWallClockMs = 1_700_000_000_000L,
            nowWallClockMs = 1_700_000_000_000L + TransitionThrottle.SUPPRESSION_WINDOW_MS,
            nowElapsedRealtimeMs = 120_000L,
            bootCount = bootCount
        ) == null,
        "expired legacy wall-clock mark is not migrated"
    )
    check(
        TransitionThrottle.migrateLegacyWallClockMark(
            lastNotifiedAtWallClockMs = 1_700_000_060_000L,
            nowWallClockMs = 1_700_000_000_000L,
            nowElapsedRealtimeMs = 120_000L,
            bootCount = bootCount
        ) == null,
        "future legacy wall-clock mark is not migrated"
    )
    check(
        TransitionThrottle.migrateLegacyWallClockMark(
            lastNotifiedAtWallClockMs = 1_700_000_000_000L,
            nowWallClockMs = 1_700_000_060_000L,
            nowElapsedRealtimeMs = 30_000L,
            bootCount = bootCount
        ) == null,
        "legacy wall-clock mark spanning a reboot is not migrated"
    )
}

private fun testExitConfirmation() {
    check(ExitConfirmation.CONFIRM_WINDOW_MS == 180_000L, "exit confirmation window remains three minutes")
    var monotonicNowMs = 500_000L
    var bootCount = 3
    val store = object : TransitionNotificationMarkStore {
        var marks = emptyMap<String, TransitionNotificationMark>()

        override fun read(): Map<String, TransitionNotificationMark> = marks

        override fun write(marks: Map<String, TransitionNotificationMark>) {
            this.marks = marks
        }
    }
    val tracker = ExitConfirmationTracker(store, { monotonicNowMs }, { bootCount })
    val place = samplePlace("place-1")
    val other = samplePlace("place-2")

    check(tracker.pendingMark(place) == null, "no pending exit before any observation")
    check(!tracker.isDue(place), "no pending exit is never due")
    check(tracker.begin(place) == ExitBeginResult.STARTED, "first exit observation starts confirmation")
    check(tracker.pendingMark(place) != null, "pending exit is recorded")
    check(
        tracker.dueAtMs(place) == 500_000L + ExitConfirmation.CONFIRM_WINDOW_MS,
        "due time is the observation time plus the confirmation window"
    )
    check(tracker.begin(place) == ExitBeginResult.ALREADY_PENDING, "second exit observation while pending does not restart the window")
    check(!tracker.isDue(place), "pending exit is not due before the window elapses")
    monotonicNowMs += ExitConfirmation.CONFIRM_WINDOW_MS - 1L
    check(!tracker.isDue(place), "pending exit is not due one millisecond before the window")
    monotonicNowMs += 1L
    check(tracker.isDue(place), "pending exit is due once the window has elapsed")

    tracker.cancel(place)
    check(tracker.pendingMark(place) == null, "an enter cancels the pending exit")
    check(!tracker.isDue(place), "cancelled exit is not due")

    check(tracker.begin(place) == ExitBeginResult.STARTED, "exit after a cancelled one starts a new confirmation")
    monotonicNowMs += ExitConfirmation.CONFIRM_WINDOW_MS + 1L
    check(tracker.begin(place) == ExitBeginResult.STARTED, "a stale pending exit past its window is replaced, not deferred forever")
    check(
        tracker.dueAtMs(place) == monotonicNowMs + ExitConfirmation.CONFIRM_WINDOW_MS,
        "replaced pending exit gets a fresh due time"
    )

    check(tracker.begin(other) == ExitBeginResult.STARTED, "pending exits are tracked per place")
    tracker.cancel(place)
    check(tracker.pendingMark(place) == null, "cancelling one place clears only its own pending exit")
    check(tracker.pendingMark(other) != null, "cancelling one place keeps the other pending exit")

    bootCount = 4
    monotonicNowMs = 10_000L
    check(tracker.pendingMark(other) == null, "a pending exit from a previous boot is discarded")
    check(store.read().isEmpty(), "pending exits from a previous boot are pruned")
}

private fun testNameLengthRoundTrip() {
    val maxNameChars = PlaceReminder.MAX_NAME_CHARS
    val backupBreakingName = "a".repeat(ReminderCodec.MAX_BACKUP_BYTES)
    val stored = samplePlace().copy(name = backupBreakingName).normalized()
    check(stored.name.length == maxNameChars, "extremely long place names are capped before storage")
    check(!samplePlace().copy(name = backupBreakingName).isValid(), "uncapped extremely long place names are invalid")
    val encoded = ReminderCodec.exportJson(listOf(stored), 2000L)
    val outcome = ReminderCodec.importJson(encoded, 3000L)
    check(outcome.errors.isEmpty(), "a place saved at the name limit should re-import: ${outcome.errors}")
    check(outcome.places.single().name == stored.name, "capped place name round trip")

    val pairBoundaryName = "a".repeat(maxNameChars - 1) + "😀"
    val truncated = samplePlace().copy(name = pairBoundaryName).normalized().name
    check(truncated == "a".repeat(maxNameChars - 1), "name length cap does not leave a split surrogate pair")
}

private fun testGeocoderCoordinateValidation() {
    val reference = DistanceMath.locationReferenceOrNull(35.681236, 139.767125)
    check(reference != null, "valid geocoder coordinates remain usable")
    checkClose(35.681236, checkNotNull(reference).latitude, 0.0000001, "valid geocoder latitude round trip")
    checkClose(139.767125, reference.longitude, 0.0000001, "valid geocoder longitude round trip")

    listOf(
        null to 139.0,
        35.0 to null,
        null to null,
        Double.NaN to 139.0,
        35.0 to Double.NaN,
        Double.POSITIVE_INFINITY to 139.0,
        35.0 to Double.NEGATIVE_INFINITY,
        90.00000000000001 to 139.0,
        35.0 to -180.0000001
    ).forEach { (latitude, longitude) ->
        check(
            DistanceMath.locationReferenceOrNull(latitude, longitude) == null,
            "missing or invalid geocoder coordinates are rejected before use: $latitude/$longitude"
        )
    }
    check(
        DistanceMath.locationReferenceOrNull(90.0, 180.0) != null,
        "boundary geocoder coordinates remain usable"
    )
}

private fun testDistanceAndNormalization() {
    val oneDegreeLatitude = DistanceMath.haversineMeters(0.0, 0.0, 1.0, 0.0)
    checkClose(111195.0, oneDegreeLatitude, 500.0, "haversine one degree latitude")
    checkClose(0.0, DistanceMath.haversineMeters(35.0, 139.0, 35.0, 139.0), 0.001, "zero distance")
    check(DistanceMath.validLatitude(90.0) && !DistanceMath.validLatitude(90.1), "latitude validation")
    check(DistanceMath.validLongitude(-180.0) && !DistanceMath.validLongitude(-180.1), "longitude validation")
    val normalized = samplePlace().copy(radiusMeters = 5000f, name = "  x  ").normalized()
    check(normalized.radiusMeters == PlaceReminder.MAX_RADIUS_METERS, "radius is clamped to maximum")
    check(normalized.name == "x", "name is trimmed")
}

private fun testExtremeCoordinateDistance() {
    val datelineDistance = DistanceMath.haversineMeters(0.0, 179.999, 0.0, -179.999)
    checkClose(222.3898532929275, datelineDistance, 0.001, "antimeridian uses the shorter longitudinal crossing")
    val poleLongitudeFlip = DistanceMath.haversineMeters(90.0, 0.0, 90.0, 180.0)
    check(poleLongitudeFlip >= 0.0 && poleLongitudeFlip < 0.000001, "longitude at the north pole does not create a material distance")
    val southPoleLongitudeFlip = DistanceMath.haversineMeters(-90.0, 0.0, -90.0, 180.0)
    check(southPoleLongitudeFlip >= 0.0 && southPoleLongitudeFlip < 0.000001, "longitude at the south pole does not create a material distance")
    val nearAntipodalDistance = DistanceMath.haversineMeters(
        -59.7028526985839,
        -129.9135258946464,
        59.70285269953127,
        50.08647410492546
    )
    check(nearAntipodalDistance.isFinite(), "near-antipodal coordinates do not overflow the haversine domain")
    checkClose(20015086.796, nearAntipodalDistance, 1.0, "near-antipodal distance stays near half the earth circumference")
}

private fun withReminderStoreDir(block: (File, File, ReminderStore) -> Unit) {
    val directory = Files.createTempDirectory("tsuitara-store").toFile()
    try {
        val target = File(directory, "tsuitara-reminders.json")
        block(target, File(directory, "tsuitara-reminders.json.unreadable"), ReminderStore(target))
    } finally {
        directory.deleteRecursively()
    }
}

private fun testUnreadableStoredDataOverwriteGuard() {
    withReminderStoreDir { target, backup, store ->
        check(store.load().isEmpty(), "an absent store starts empty")
        check(store.lastLoadErrors.isEmpty(), "an absent store is not a read failure")
        store.upsert(store.newPlace("first", 35.0, 139.0, 200f, TriggerKind.ARRIVE))
        check(target.isFile, "a write to an absent store creates the primary file")
        check(!backup.exists(), "a write to an absent store does not create an unreadable-data backup")
        val existing = store.load().single()
        store.upsert(existing.copy(name = "renamed"))
        check(!backup.exists(), "a write after a clean read does not create an unreadable-data backup")
    }

    listOf(
        "malformed JSON" to "not-json".toByteArray(Charsets.UTF_8),
        "malformed UTF-8" to byteArrayOf('{'.code.toByte(), 0xC3.toByte(), 'X'.code.toByte(), '}'.code.toByte())
    ).forEach { (label, brokenBytes) ->
        withReminderStoreDir { target, backup, store ->
            target.writeBytes(brokenBytes)
            check(store.load().isEmpty(), "$label does not load as reminders")
            check(store.lastLoadErrors.isNotEmpty(), "$label is reported as a load failure")
            store.upsert(store.newPlace("replacement", 35.0, 139.0, 200f, TriggerKind.ARRIVE))
            check(backup.readBytes().contentEquals(brokenBytes), "$label is preserved byte-for-byte before overwrite")
            check(!target.readBytes().contentEquals(brokenBytes), "$label is replaced in the primary file after preservation")
            val rewritten = ReminderCodec.importStoredJson(target.readText(Charsets.UTF_8), 0L)
            check(rewritten.places.size == 1, "$label overwrite keeps the newly saved place in the primary file")
        }
    }

    withReminderStoreDir { target, backup, store ->
        val brokenBytes = "not-json".toByteArray(Charsets.UTF_8)
        target.writeBytes(brokenBytes)
        store.updateObservedInside("missing-place", inside = true)
        check(backup.readBytes().contentEquals(brokenBytes), "an automatic observed-state write preserves unreadable bytes before overwrite")
        val rewritten = ReminderCodec.importStoredJson(target.readText(Charsets.UTF_8), 0L)
        check(rewritten.errors.isEmpty() && rewritten.places.isEmpty(), "an automatic observed-state write leaves a valid empty primary file")
    }

    withReminderStoreDir { target, backup, store ->
        val brokenBytes = "not-json".toByteArray(Charsets.UTF_8)
        target.writeBytes(brokenBytes)
        val outcome = store.importJson(ReminderCodec.exportJson(listOf(samplePlace(id = "imported")), 0L))
        check(outcome.errors.isEmpty(), "the replacement import itself remains valid")
        check(backup.readBytes().contentEquals(brokenBytes), "an import preserves unreadable stored bytes before overwrite")
        val rewritten = ReminderCodec.importStoredJson(target.readText(Charsets.UTF_8), 0L)
        check(rewritten.places.map { it.id } == listOf("imported"), "an import can still write its valid replacement data after preservation")
    }

    val partialJson = """{"format":"tsuitara-reminders","version":1,"places":[""" +
        """{"id":"good","name":"good","latitude":10,"longitude":20,"trigger":"arrive","paused":false,"memos":[]},""" +
        """{"id":"bad","name":"bad","latitude":200,"longitude":20,"trigger":"arrive","paused":false,"memos":[]}]}"""
    withReminderStoreDir { target, backup, store ->
        target.writeText(partialJson, Charsets.UTF_8)
        val loaded = store.load()
        check(loaded.map { it.id } == listOf("good"), "a partially invalid store keeps readable places")
        check(store.lastLoadErrors.isNotEmpty(), "a partially invalid store is reported as a load problem")
        val added = store.newPlace("added", 35.0, 139.0, 200f, TriggerKind.ARRIVE)
        store.upsert(added)
        check(
            backup.readBytes().contentEquals(partialJson.toByteArray(Charsets.UTF_8)),
            "partially invalid source bytes are preserved byte-for-byte before overwrite"
        )
        val rewritten = ReminderCodec.importStoredJson(target.readText(Charsets.UTF_8), 0L)
        check(rewritten.errors.isEmpty(), "the rewritten primary file is valid after a partially invalid overwrite")
        check(rewritten.places.map { it.id }.containsAll(listOf("good", added.id)), "readable existing data survives the overwrite")
    }

    withReminderStoreDir { target, backup, store ->
        target.mkdirs()
        check(store.load().isEmpty(), "an unreadable store path does not load as reminders")
        check(store.lastLoadErrors.isNotEmpty(), "an unreadable store path is reported as a load failure")
        var refused = false
        try {
            store.upsert(store.newPlace("refused", 35.0, 139.0, 200f, TriggerKind.ARRIVE))
        } catch (_: IOException) {
            refused = true
        }
        check(refused, "a store whose bytes cannot be read refuses overwrite instead of discarding them")
        check(target.isDirectory, "a refused overwrite leaves the unreadable path untouched")
        check(!backup.exists(), "a refused overwrite does not fabricate an unreadable-data backup")
    }

    withReminderStoreDir { target, backup, store ->
        val brokenBytes = "not-json".toByteArray(Charsets.UTF_8)
        target.writeBytes(brokenBytes)
        backup.mkdirs()
        var failedBeforeOverwrite = false
        try {
            store.upsert(store.newPlace("not-written", 35.0, 139.0, 200f, TriggerKind.ARRIVE))
        } catch (_: IOException) {
            failedBeforeOverwrite = true
        }
        check(failedBeforeOverwrite, "a failed preservation write stops the overwrite")
        check(target.readBytes().contentEquals(brokenBytes), "a failed preservation write leaves the primary bytes intact")
    }
}

private fun testAtomicFileWrite() {
    val directory = Files.createTempDirectory("tsuitara-atomic").toFile()
    try {
        val target = File(directory, "tsuitara-reminders.json")
        AtomicFileWrite.writeText(target, "first")
        check(target.readText(Charsets.UTF_8) == "first", "atomic write creates the target with the new content")
        AtomicFileWrite.writeText(target, "second-longer-content")
        check(target.readText(Charsets.UTF_8) == "second-longer-content", "atomic write replaces the old content")
        AtomicFileWrite.writeText(target, "x")
        check(target.readText(Charsets.UTF_8) == "x", "atomic write does not leave trailing bytes of the old content")
        check(!File(directory, target.name + ".tmp").exists(), "atomic write leaves no temporary file behind")
        // A torn temporary file from an interrupted write must not affect the target.
        File(directory, target.name + ".tmp").writeText("{\"places\":[", Charsets.UTF_8)
        check(target.readText(Charsets.UTF_8) == "x", "an interrupted write leaves the previous content intact")
        AtomicFileWrite.writeText(target, "recovered")
        check(target.readText(Charsets.UTF_8) == "recovered", "the next write recovers over a stale temporary file")
        check(!File(directory, target.name + ".tmp").exists(), "recovery write leaves no temporary file behind")
    } finally {
        directory.deleteRecursively()
    }
}

fun main() {
    val tests = listOf(
        "MiniJson" to ::testMiniJson,
        "ReminderCodec round trip" to ::testCodecRoundTrip,
        "Reminder flag round trip" to ::testReminderFlagRoundTrip,
        "ReminderCodec validation and merge" to ::testCodecValidationAndMerge,
        "Import duplicate and blank ids" to ::testImportDuplicateAndBlankIds,
        "Import epoch timestamp validation" to ::testImportEpochTimestampValidation,
        "Stored duplicate id repair is stable" to ::testStoredDuplicateIdRepairIsStable,
        "Import result failure classification" to ::testImportResultFailureClassification,
        "Memo editor preserves identity and whitespace" to ::testMemoEditorPreservesIdentityAndWhitespace,
        "Import duplicate memo ids" to ::testImportDuplicateMemoIds,
        "Import type-confused ids" to ::testImportTypeConfusedIds,
        "Geocoder coordinate validation" to ::testGeocoderCoordinateValidation,
        "Import malformed memo entries" to ::testImportMalformedMemoEntries,
        "Import place type confusion" to ::testImportPlaceTypeConfusion,
        "Import bounds" to ::testImportBounds,
        "Memo limit round trip" to ::testMemoLimitRoundTrip,
        "Legacy memo overflow import" to ::testLegacyMemoOverflowImport,
        "Memo length round trip" to ::testMemoLengthRoundTrip,
        "Memo whitespace round trip" to ::testMemoWhitespaceRoundTrip,
        "Stored reminder size boundary" to ::testStoredReminderSizeBoundary,
        "Unicode escape round trip" to ::testUnicodeEscapeRoundTrip,
        "Malformed UTF-8 backup rejection" to ::testMalformedUtf8BackupRejected,
        "Restored transition observation" to ::testRestoredTransitionObservation,
        "Merged legacy observation state" to ::testMergedLegacyObservationState,
        "Pause invalidates transition observation" to ::testPauseInvalidatesTransitionObservation,
        "Monitoring restore triggers" to ::testMonitoringRestoreTriggers,
        "Interrupted force restore recovery" to ::testInterruptedForceRestoreRecovery,
        "Startup registration reconciliation" to ::testStartupRegistrationReconciliation,
        "RegisteredSignatureCodec" to ::testRegisteredSignatureCodec,
        "GeofencePlanner" to ::testPlanner,
        "Nearest rotation planner" to ::testNearestRotationPlanner,
        "Rotation registration controller" to ::testRotationRegistrationController,
        "Incomplete task rearm" to ::testIncompleteTaskRearm,
        "Incomplete task rearm sequence" to ::testIncompleteTaskRearmSequence,
        "Non-finite radius validation" to ::testNonFiniteRadiusValidation,
        "Coordinate numeric range validation" to ::testCoordinateNumericRangeValidation,
        "Editable coordinate text" to ::testEditableCoordinateText,
        "Editable radius text and name-only edit" to ::testEditableRadiusTextAndNameOnlyEdit,
        "Radius input parsing" to ::testRadiusInputParsing,
        "Notification keys" to ::testNotificationKeys,
        "Proximity pending intent flags" to ::testProximityPendingIntentFlags,
        "Transition throttle" to ::testTransitionThrottle,
        "Shape-scoped transition throttle" to ::testShapeScopedTransitionThrottle,
        "Boot-scoped monotonic transition throttle" to ::testBootScopedMonotonicTransitionThrottle,
        "Exit confirmation" to ::testExitConfirmation,
        "Name length round trip" to ::testNameLengthRoundTrip,
        "DistanceMath and normalization" to ::testDistanceAndNormalization,
        "Extreme coordinate distance" to ::testExtremeCoordinateDistance,
        "Unreadable stored data overwrite guard" to ::testUnreadableStoredDataOverwriteGuard,
        "Atomic file write" to ::testAtomicFileWrite
    )
    var passed = 0
    tests.forEach { (name, test) ->
        test()
        passed++
        println("PASS $name")
    }
    println("ALL $passed TESTS PASSED")
}
