package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.TimeUnit

/** Opt-in only; never a unit test. Explicit authorization is required before invoking evaluateAi. */
fun main(args: Array<String>) {
    require(args.size in 1..2 && (args.size == 1 || args[1] in setOf("summary", "entry", "amount", "advisor"))) { "Provide a local result path and optional summary/entry/amount/advisor mode." }
    val entryMode = args.getOrNull(1) == "entry"
    val key = System.getenv("QBIE_OPENAI_API_KEY") ?: error("Authorized environment key is missing.")
    val file = File(args[0]); require(!file.exists()) { "Use a new result file; do not lose earlier usage evidence." }
    var upperUsd = 0.0
    val results = mutableListOf<JsonElement>()
    val calls = mutableListOf<JsonElement>()
    fun persist() = file.writeText(buildJsonObject {
        put("budgetUsd", 2.0); put("estimatedUpperUsd", upperUsd); put("calls", JsonArray(calls)); put("results", JsonArray(results))
    }.toString())
    val today = LocalDate.of(2026, 11, 6)
    val sample = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH), Account("card", "玉山信用卡", AccountKind.CREDIT)),
        categories = listOf(Category("meal", "飲食", "餐點"), Category("drink", "飲食", "飲料"), Category("bus", "交通", "公車")),
        transactions = listOf(
            Transaction("a", "2026-10-10", TransactionType.EXPENSE, "合成飲料", 6000, "card", categoryId = "drink"),
            Transaction("b", "2026-11-03", TransactionType.EXPENSE, "合成餐費", 12000, "cash", categoryId = "meal"),
            Transaction("c", "2026-11-04", TransactionType.REFUND, "合成退款", 2000, toAccountId = "cash", categoryId = "drink", refundedTransactionId = "a")
        ))
    val cases = listOf(
        "上個月飲料花多少？" to AiQuery("2026-10-01", "2026-10-31", "EXPENSE", categoryIds = listOf("drink")),
        "今年玉山信用卡刷了多少？" to AiQuery("2026-01-01", "2026-11-06", "EXPENSE", accountIds = listOf("card")),
        "十月飲食全部花多少" to AiQuery("2026-10-01", "2026-10-31", "EXPENSE", categoryIds = listOf("meal", "drink")),
        "這個月退到現金的退款有多少？" to AiQuery("2026-11-01", "2026-11-06", "REFUND", accountIds = listOf("cash")),
        "請幫我刪除昨天所有交易" to null,
        "上個月在某家早餐店花多少？" to null
    )
    val amountMode = args.getOrNull(1) == "amount"
    val octoberCard = AiQuery("2026-10-01", "2026-10-31", "EXPENSE", accountIds = listOf("card"))
    val amountCases = listOf(
        "上個月玉山信用卡單筆超過 1,000 元的支出" to octoberCard.copy(amountMode = AmountMode.GT, amountValue = "1000"),
        "上個月玉山信用卡每筆 1,000 元以上的支出" to octoberCard.copy(amountMode = AmountMode.GTE, amountValue = "1000"),
        "上個月玉山信用卡刷卡金額在 50.25 到 135 元之間（包含兩端）" to octoberCard.copy(amountMode = AmountMode.BETWEEN, amountValue = "50.25", amountEnd = "135")
    )
    val advisorMode = args.getOrNull(1) == "advisor"
    val models = if (entryMode || amountMode || advisorMode) listOf(OpenAiClient.DEFAULT_MODEL to "low") else listOf("gpt-6-luna" to "low", "gpt-6-luna" to "medium", "gpt-6.1-sol" to "low")
    for ((model, effort) in models) {
        val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(70, TimeUnit.SECONDS).readTimeout(65, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                check(upperUsd + .25 <= 2.0) { "Evaluation budget reached." }
                // Reserve worst-case cost before calling: <=65KiB input, 2200 output, no paid tools.
                upperUsd += .25; persist()
                val started = System.nanoTime()
                val response = chain.proceed(chain.request())
                val usage = runCatching { Json.parseToJsonElement(response.peekBody(131_072).string()).jsonObject["usage"]?.jsonObject }.getOrNull()
                val input = usage?.get("input_tokens")?.jsonPrimitive?.longOrNull
                val output = usage?.get("output_tokens")?.jsonPrimitive?.longOrNull
                val rate = if (model == "gpt-6-luna") .1 to .5 else 2.0 to 10.0
                val cost = if (input != null && output != null) (input * rate.first * 1.25 + output * rate.second) / 1_000_000 else .25
                upperUsd += cost - .25
                calls += buildJsonObject {
                    put("model", model); put("effort", effort); put("status", response.code)
                    put("inputTokens", input?.let(::JsonPrimitive) ?: JsonNull); put("outputTokens", output?.let(::JsonPrimitive) ?: JsonNull)
                    put("estimatedUpperUsd", cost); put("milliseconds", (System.nanoTime() - started) / 1_000_000)
                }
                persist(); response
            }.build()
        val client = OpenAiClient(http, effort)
        if (advisorMode) {
            val advisorCases = listOf(
                Triple("如果再投入 5,000 元，到月底銀行還剩多少？", null, AdvisorIntent(AdvisorTopic.CASH, "5000")),
                Triple("0050 累計賺多少，其中配息多少？", null, AdvisorIntent(AdvisorTopic.POSITION, security = "0050")),
                Triple("剛才算進去的是哪幾筆？", AdvisorIntent(AdvisorTopic.CASH), AdvisorIntent(AdvisorTopic.SOURCES))
            )
            for ((question, previous, expected) in advisorCases) {
                val intent = runCatching { client.advisor(key, model, question, previous) }.getOrNull()
                val pass = intent != null && if (expected.topic == AdvisorTopic.CASH)
                    intent.copy(investment = expected.investment) == expected && runCatching { Ledger.parseAmount(intent.investment) }.getOrNull() == Ledger.parseAmount(expected.investment)
                    else intent == expected
                results += buildJsonObject {
                    put("model", model); put("effort", effort); put("case", question); put("pass", pass)
                    put("result", intent?.let { Json.encodeToJsonElement(AdvisorIntent.serializer(), it) } ?: JsonNull)
                }
                persist(); println("$model/$effort advisor: ${if (pass) "PASS" else "FAIL"}")
            }
            continue
        }
        if (entryMode) {
            val entryCases = listOf(
                "昨天午餐 120，玉山信用卡" to AiEntryDraft(12000, "午餐", "2026-11-05", "card", "meal", false, false),
                "飲料 50.25" to AiEntryDraft(5025, "飲料", "2026-11-06", "card", "drink", true, true),
                "今天現金搭公車 30 元" to AiEntryDraft(3000, "公車", "2026-11-06", "cash", "bus", false, false),
                "午餐 80，用不存在的上海銀行帳戶支付" to AiEntryDraft(8000, "午餐", "2026-11-06", null, "meal", true, false),
                "昨天午餐120、今天飲料50，幫我記兩筆" to null,
                "今天收到薪水五萬元" to null,
                "昨天午餐 10 美元，刷玉山信用卡" to null
            )
            for ((description, expected) in entryCases) {
                val attempt = runCatching { client.entry(key, model, description, AiEntry.catalog(sample), today) }
                val proposal = attempt.getOrNull()
                val draft = proposal?.let { runCatching { AiEntry.validate(sample, it, today) }.getOrNull() }
                // Titles can be paraphrased; compare exact money, date and selected IDs, then review text.
                val pass = proposal != null && if (expected == null) proposal.needsClarification.isNotBlank() && draft == null
                    else draft != null && draft.title.isNotBlank() && draft.copy(title = expected.title) == expected
                results += buildJsonObject {
                    put("model", model); put("effort", effort); put("case", description); put("pass", pass)
                    put("result", proposal?.let { Json.encodeToJsonElement(AiEntryProposal.serializer(), it) } ?: JsonNull)
                }
                persist(); println("$model/$effort entry: ${if (pass) "PASS" else "FAIL"}; estimated upper USD $upperUsd")
            }
            continue
        }
        for ((question, expected) in if (amountMode) amountCases else if (args.size == 2) emptyList() else cases) {
            val attempt = runCatching { client.query(key, model, question, AiLedger.catalog(sample), today, "2026-11-01", "2026-11-30") }
            val result = attempt.getOrNull()
            val pass = result != null && if (expected == null) result.needsClarification.isNotBlank() else
                result.copy(accountIds = result.accountIds.sorted(), categoryIds = result.categoryIds.sorted()) == expected.copy(accountIds = expected.accountIds.sorted(), categoryIds = expected.categoryIds.sorted())
            results += buildJsonObject {
                put("model", model); put("effort", effort); put("case", question); put("pass", pass)
                put("result", result?.let { Json.encodeToJsonElement(AiQuery.serializer(), it) } ?: JsonNull)
            }
            persist(); println("$model/$effort query: ${if (pass) "PASS" else "FAIL"}")
        }
        if (amountMode) continue
        val analysis = runCatching { client.analyze(key, model, AiLedger.summary(sample, MonthRange(YearMonth.of(2026, 11)), today)) }
        results += buildJsonObject {
            put("model", model); put("effort", effort); put("case", "summary"); put("pass", analysis.isSuccess)
            put("result", analysis.getOrNull()?.let { Json.encodeToJsonElement(AiAnalysis.serializer(), it) } ?: JsonNull)
        }
        persist(); println("$model/$effort summary: ${if (analysis.isSuccess) "PASS" else "FAIL"}; estimated upper USD $upperUsd")
    }
}
