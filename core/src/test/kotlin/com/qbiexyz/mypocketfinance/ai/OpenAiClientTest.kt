package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.*

/** Interceptors terminate every request locally: no credentials, network or API charges. */
class OpenAiClientTest {
    private val key = "sk-testKey0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private val today = LocalDate.of(2026, 11, 6)
    private val ledger = LedgerSnapshot(
        accounts = listOf(Account("card", "玉山信用卡", AccountKind.CREDIT, 987_654)),
        categories = listOf(Category("drink", "飲食", "飲料")),
        transactions = listOf(Transaction("PRIVATE_TRANSACTION_ID", "2026-11-01", TransactionType.EXPENSE,
            "PRIVATE_TITLE", 12_345, "card", categoryId = "drink", note = "PRIVATE_NOTE", source = mapOf("secret" to "PRIVATE_SOURCE"))))
    private val summary get() = AiLedger.summary(ledger, MonthRange(YearMonth.of(2026, 11)), today)
    private val queryText = """{"startDate":"2026-10-01","endDate":"2026-10-31","type":"EXPENSE","accountIds":["card"],"categoryIds":["drink"],"amountMode":"ANY","amountValue":"","amountEnd":"","needsClarification":""}"""

    private data class Captured(val request: Request, val body: JsonObject)
    private fun client(code: Int = 200, response: String, captured: MutableList<Captured> = mutableListOf(), location: String? = null): OpenAiClient {
        val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                val request = chain.request()
                val buffer = Buffer(); requireNotNull(request.body).writeTo(buffer)
                captured += Captured(request, Json.parseToJsonElement(buffer.readUtf8()).jsonObject)
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Synthetic response")
                    .apply { if (location != null) header("Location", location) }.body(response.toResponseBody()).build()
            }.build()
        return OpenAiClient(http)
    }

    private fun response(text: String, status: String = "completed", refusal: Boolean = false): String = buildJsonObject {
        put("status", status)
        putJsonArray("output") {
            addJsonObject {
                put("type", "message"); put("role", "assistant")
                putJsonArray("content") {
                    if (refusal) addJsonObject { put("type", "refusal"); put("refusal", "PRIVATE_REMOTE_REFUSAL") }
                    addJsonObject { put("type", "output_text"); put("text", text) }
                }
            }
        }
    }.toString()

    private fun ask(client: OpenAiClient, question: String = "上個月玉山信用卡飲料花多少？") =
        client.query(key, OpenAiClient.DEFAULT_MODEL, question, AiLedger.catalog(ledger), today, "2026-11-01", "2026-11-30")

    private val entryText = """{"type":"EXPENSE","amount":"50.25","title":"飲料","date":"2026-11-05","accountStatus":"MATCHED","accountId":"card","categoryId":"drink","needsClarification":""}"""

    @Test fun advisorSendsOnlyTheQuestionAndPreviousTopicNeverPriorAmountsOrHoldings() {
        val captured = mutableListOf<Captured>()
        val api = client(response = response("""{"topic":"SOURCES","investment":"","security":"","clarification":""}"""), captured = captured)
        val result = api.advisor(key, OpenAiClient.DEFAULT_MODEL, "哪幾筆算進去？", AdvisorIntent(AdvisorTopic.CASH, "98765.43"))
        assertEquals(AdvisorTopic.SOURCES, result.topic)
        val body = captured.single().body
        assertEquals(setOf("question", "previousTopic"), Json.parseToJsonElement(body.getValue("input").jsonPrimitive.content).jsonObject.keys)
        assertFalse("98765" in body.toString()); assertFalse("PRIVATE_" in body.toString()); assertFalse(body.getValue("store").jsonPrimitive.boolean)
        assertFailsWith<AiFailure> {
            client(response = response("""{"topic":"CASH"}""")).advisor(key, OpenAiClient.DEFAULT_MODEL, "月底餘額", null)
        }
    }

    @Test fun entrySendsOnlyTheNewDescriptionActiveCatalogAndTodayAndReturnsAnUncommittedDraft() {
        val captured = mutableListOf<Captured>()
        val description = "昨天飲料 50.25，玉山信用卡"
        val parsed = client(response = response(entryText), captured = captured).entry(key, OpenAiClient.DEFAULT_MODEL, description, AiEntry.catalog(ledger), today)
        val draft = AiEntry.validate(ledger, parsed, today)
        assertEquals(5025L, draft.amountMinor); assertEquals("card", draft.accountId)
        val call = captured.single()
        assertEquals("https://api.openai.com/v1/responses", call.request.url.toString())
        assertFalse(call.body.getValue("store").jsonPrimitive.boolean)
        assertFalse("tools" in call.body); assertFalse("previous_response_id" in call.body)
        val input = Json.parseToJsonElement(call.body.getValue("input").jsonPrimitive.content).jsonObject
        assertEquals(setOf("today", "currency", "catalog", "description"), input.keys)
        assertEquals(description, input.getValue("description").jsonPrimitive.content)
        assertFalse(input.toString().contains("PRIVATE_")); assertFalse(input.toString().contains("987654"))
        val schema = call.body.getValue("text").jsonObject.getValue("format").jsonObject
        assertEquals("entry_draft", schema.getValue("name").jsonPrimitive.content)
        assertTrue(schema.getValue("strict").jsonPrimitive.boolean)
        assertEquals(1, ledger.transactions.size)
    }

    @Test fun malformedEntryOutputsAndInvalidDescriptionsFailWithoutInventingDefaults() {
        for (payload in listOf("{}", entryText.replace("\"date\":\"2026-11-05\",", ""), entryText.dropLast(1) + ",\"extra\":true}")) {
            assertFailsWith<AiFailure> { client(response = response(payload)).entry(key, OpenAiClient.DEFAULT_MODEL, "飲料50", AiEntry.catalog(ledger), today) }
        }
        val captured = mutableListOf<Captured>()
        val api = client(response = response(entryText), captured = captured)
        for (description in listOf(" ", "字".repeat(501))) assertFailsWith<IllegalArgumentException> {
            api.entry(key, OpenAiClient.DEFAULT_MODEL, description, AiEntry.catalog(ledger), today)
        }
        assertTrue(captured.isEmpty())
    }

    @Test fun querySendsOnlyCatalogQuestionAndDatesToTheOfficialEndpointWithoutStoredStateOrTools() {
        val captured = mutableListOf<Captured>()
        val result = ask(client(response = response(queryText), captured = captured))
        assertEquals(AiQuery("2026-10-01", "2026-10-31", "EXPENSE", listOf("card"), listOf("drink"), ""), result)
        val call = captured.single()
        assertEquals("https://api.openai.com/v1/responses", call.request.url.toString())
        assertEquals("POST", call.request.method)
        assertEquals("Bearer $key", call.request.header("Authorization"))
        assertEquals(false, call.body.getValue("store").jsonPrimitive.boolean)
        assertFalse("tools" in call.body); assertFalse("previous_response_id" in call.body); assertFalse("conversation" in call.body)
        assertTrue(call.body.getValue("max_output_tokens").jsonPrimitive.int in 1..4096)
        val format = call.body.getValue("text").jsonObject.getValue("format").jsonObject
        assertEquals("json_schema", format.getValue("type").jsonPrimitive.content)
        assertTrue(format.getValue("strict").jsonPrimitive.boolean)
        val input = Json.parseToJsonElement(call.body.getValue("input").jsonPrimitive.content).jsonObject
        assertEquals(setOf("today", "defaultStartDate", "defaultEndDate", "catalog", "question"), input.keys)
        assertEquals(AiLedger.catalog(ledger), input["catalog"])
        assertFalse(call.body.toString().contains("PRIVATE_")); assertFalse(call.body.toString().contains("987654"))
        assertFalse(call.body.toString().contains("12345")); assertFalse(call.body.toString().contains(key))
    }

    @Test fun analysisSendsOnlyTheExplicitAggregateAndReturnsBoundedVerifiablePoints() {
        val captured = mutableListOf<Captured>()
        val text = """{"points":[{"text":"所選期間有支出。","sources":["totals","categories"]}]}"""
        val result = client(response = response(text), captured = captured).analyze(key, OpenAiClient.DEFAULT_MODEL, summary)
        assertEquals(listOf(AiPoint("所選期間有支出。", listOf("totals", "categories"))), result.points)
        val body = captured.single().body
        assertEquals(summary, Json.parseToJsonElement(body.getValue("input").jsonPrimitive.content))
        assertFalse(body.toString().contains("PRIVATE_")); assertFalse(body.toString().contains("987654"))
        assertFalse(body.toString().contains(key))
    }

    @Test fun connectionTestHasNoAccountNamesOrLedgerData() {
        val captured = mutableListOf<Captured>()
        client(response = response("""{"ok":true}"""), captured = captured).test(key, OpenAiClient.DEFAULT_MODEL)
        assertEquals(buildJsonObject { put("test", true) }, Json.parseToJsonElement(captured.single().body.getValue("input").jsonPrimitive.content))
        assertFalse(captured.single().body.toString().contains("PRIVATE_"))
        assertFailsWith<AiFailure> { client(response = response("""{"ok":false}""")).test(key, OpenAiClient.DEFAULT_MODEL) }
    }

    @Test fun authenticationRateLimitAndServiceErrorsAreActionableAndNeverExposeResponseContent() {
        for ((code, fragment) in mapOf(401 to "API key", 403 to "權限", 404 to "權限", 429 to "額度", 500 to "稍後")) {
            val captured = mutableListOf<Captured>()
            val error = assertFailsWith<AiFailure> {
                ask(client(code, "PRIVATE_REMOTE_ERROR $key", captured))
            }
            assertTrue(error.message.orEmpty().contains(fragment))
            assertFalse(error.message.orEmpty().contains("PRIVATE_REMOTE")); assertFalse(error.message.orEmpty().contains(key))
            assertEquals(1, captured.size)
        }
    }

    @Test fun redirectsAreRejectedAndNeverForwardTheAuthorizationHeaderToAnotherHost() {
        for (code in listOf(301, 302, 307, 308)) {
            val captured = mutableListOf<Captured>()
            assertFailsWith<AiFailure> { ask(client(code, response(queryText), captured, "https://untrusted.example/steal")) }
            assertEquals(1, captured.size)
            assertEquals("api.openai.com", captured.single().request.url.host)
        }
    }

    @Test fun refusalsIncompleteAndMissingTextNeverBecomeUsableQueries() {
        val invalid = listOf(
            response(queryText, refusal = true), response(queryText, status = "incomplete"), response(queryText, status = "failed"),
            """{"status":"completed","output":[]}""", """{"status":"completed","output":[{"type":"function_call","name":"delete_all"}]}""",
            """{"output":[{"type":"message","content":[{"type":"output_text","text":"{}"}]}]}""")
        invalid.forEach { payload ->
            val error = assertFailsWith<AiFailure> { ask(client(response = payload)) }
            assertFalse(error.message.orEmpty().contains("PRIVATE_REMOTE"))
        }
    }

    @Test fun malformedUnknownAndUnexpectedJsonAreRejectedWithoutEchoingTheModelPayload() {
        val invalidTexts = listOf(
            "not json PRIVATE_CONTENT", "[]", "{}",
            """{"startDate":"2026-10-01","endDate":"2026-10-31","type":"EXPENSE"}""",
            queryText.dropLast(1) + ",\"sql\":\"DELETE PRIVATE_TABLE\"}")
        invalidTexts.forEach { payload ->
            val error = assertFailsWith<AiFailure> { ask(client(response = response(payload))) }
            assertFalse(error.message.orEmpty().contains("PRIVATE_"))
        }
        assertFailsWith<AiFailure> { ask(client(response = "<html>PRIVATE_PROXY_ERROR</html>")) }
        assertFailsWith<AiFailure> { ask(client(response = "[]")) }
    }

    @Test fun outputTypesAndIdsStillRequireLocalValidationEvenAfterStructuredParsing() {
        for (payload in listOf(queryText.replace("EXPENSE", "DELETE"), queryText.replace("card", "missing-account"), queryText.replace("2026-10-31", "2026-10-99"))) {
            val parsed = ask(client(response = response(payload)))
            assertFailsWith<IllegalArgumentException> { AiLedger.query(ledger, parsed) }
        }
    }

    @Test fun unsupportedNullAndEmptySourcesAreRejectedEvenIfTheirKeysExistInTheSummary() {
        val withoutComparison = summary.toMutableMap().apply { put("comparison", JsonNull); put("categories", JsonArray(emptyList())) }.let(::JsonObject)
        for (source in listOf("transactions", "rules", "currency", "comparison", "categories")) {
            val text = """{"points":[{"text":"這是觀察。","sources":["$source"]}]}"""
            assertFailsWith<AiFailure>("Unsupported source $source") {
                client(response = response(text)).analyze(key, OpenAiClient.DEFAULT_MODEL, withoutComparison)
            }
        }
    }

    @Test fun emptyExcessiveOrUnboundedAnalysisContentIsRejected() {
        val bad = listOf(
            """{"points":[]}""",
            """{"points":[{"text":"","sources":["totals"]}]}""",
            """{"points":[{"text":"觀察","sources":[]}]}""",
            """{"points":[{"text":"${"長".repeat(241)}","sources":["totals"]}]}""",
            """{"points":[${List(4) { """{"text":"觀察","sources":["totals"]}""" }.joinToString(",")}]}""",
            """{"points":[{"text":"觀察","sources":["totals"]}],"extra":"PRIVATE_PAYLOAD"}""")
        bad.forEach { text -> assertFailsWith<AiFailure> { client(response = response(text)).analyze(key, OpenAiClient.DEFAULT_MODEL, summary) } }
    }

    @Test fun oversizedResponsesAndContextsFailBeforeBeingUsed() {
        assertFailsWith<AiFailure> { ask(client(response = response("x".repeat(131_073)))) }
        val captured = mutableListOf<Captured>()
        val oversized = buildJsonObject { put("oversized", "x".repeat(65_537)) }
        assertFailsWith<IllegalArgumentException> {
            client(response = response(queryText), captured = captured).query(key, OpenAiClient.DEFAULT_MODEL, "問帳本", oversized, today, "2026-01-01", "2026-12-31")
        }
        assertTrue(captured.isEmpty())
    }

    @Test fun invalidLocalInputsFailBeforeAnyHttpRequestAndTransportErrorsDoNotLeakSecrets() {
        val captured = mutableListOf<Captured>()
        val api = client(response = response(queryText), captured = captured)
        assertFailsWith<IllegalArgumentException> { api.test("not-a-key", OpenAiClient.DEFAULT_MODEL) }
        assertFailsWith<IllegalArgumentException> { api.test(key, "../bad-model") }
        assertFailsWith<IllegalArgumentException> { ask(api, " ") }
        assertFailsWith<IllegalArgumentException> { ask(api, "字".repeat(501)) }
        assertTrue(captured.isEmpty())
        val offline = OpenAiClient(OkHttpClient.Builder().addInterceptor { throw IOException("PRIVATE_NETWORK_ERROR $key") }.build())
        val error = assertFailsWith<AiFailure> { ask(offline) }
        assertTrue(error.message.orEmpty().contains("網路"))
        assertFalse(error.message.orEmpty().contains("PRIVATE_")); assertFalse(error.message.orEmpty().contains(key))
    }
}
