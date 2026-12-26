package com.qbiexyz.mypocketfinance.ai

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.qbiexyz.mypocketfinance.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

internal data class AiUiState(
    val configured: Boolean = false, val model: String = OpenAiClient.DEFAULT_MODEL,
    val busy: Boolean = false, val message: String? = null,
    val summary: JsonObject? = null, val analysis: AiAnalysis? = null, val query: AiQueryResult? = null,
    val entryDraft: AiEntryDraft? = null, val advisorIntent: AdvisorIntent? = null
)

internal class AiViewModel @JvmOverloads constructor(application: Application, private val client: OpenAiClient = OpenAiClient.create()) : AndroidViewModel(application) {
    private val credentials = AiCredentials(application)
    private val mutable = MutableStateFlow(AiUiState(credentials.configured(), credentials.model()))
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var context: LedgerSnapshot? = null
    private var cache: Pair<String, AiAnalysis>? = null
    fun save(key: String, model: String) {
        if (state.value.busy) return
        try {
            credentials.save(key.trim(), model.trim()); cache = null
            mutable.value = AiUiState(credentials.configured(), credentials.model(), message = "AI 設定已儲存。")
        } catch (_: Exception) { mutable.update { it.copy(message = "設定未儲存，請確認 API key 與模型名稱。") } }
    }
    fun clear() {
        cancel(); credentials.clear(); cache = null
        mutable.value = AiUiState(message = "API key 已移除。")
    }
    fun cancel() { job?.cancel(); job = null; mutable.update { it.copy(busy = false) } }
    fun reset() { cancel(); context = null; mutable.value = AiUiState(credentials.configured(), credentials.model()) }
    fun invalidate(snapshot: LedgerSnapshot) {
        if (context != null && context != snapshot.copy(exportedAt = "")) {
            cancel(); context = null; cache = null
            mutable.value = AiUiState(credentials.configured(), credentials.model(), message = "帳本已更新，請重新送出。")
        }
    }
    private fun run(snapshot: LedgerSnapshot?, task: suspend (String, String) -> AiUiState) {
        if (state.value.busy) return
        if (!credentials.configured()) { mutable.update { it.copy(message = "請先到 AI 設定輸入 API key。") }; return }
        context = snapshot?.copy(exportedAt = "")
        mutable.value = AiUiState(true, credentials.model(), busy = true)
        job = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { task(credentials.read(), credentials.model()) }
                ensureActive(); mutable.value = result.copy(configured = credentials.configured(), model = credentials.model())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                ensureActive()
                mutable.update { it.copy(busy = false, message = when (failure) {
                    is AiFailure, is IllegalArgumentException, is IllegalStateException -> failure.message ?: "AI 操作未完成。"
                    else -> "AI 操作未完成，請重試。"
                }) }
            }
        }
    }
    fun test() = run(null) { key, model -> client.test(key, model); AiUiState(message = "連線成功，模型可使用。") }
    fun analyze(snapshot: LedgerSnapshot, period: MonthRange, today: LocalDate) = run(snapshot) { key, model ->
        val summary = AiLedger.summary(snapshot, period, today)
        val cacheKey = model + summary.toString()
        val analysis = cache?.takeIf { it.first == cacheKey }?.second ?: client.analyze(key, model, summary).also { cache = cacheKey to it }
        AiUiState(summary = summary, analysis = analysis)
    }
    fun ask(snapshot: LedgerSnapshot, question: String, period: MonthRange, today: LocalDate) = run(snapshot) { key, model ->
        val dates = requireNotNull(period.postedWindow(today)) { "所選期間尚未開始，請選擇已入帳的日期。" }
        val query = client.query(key, model, question, AiLedger.catalog(snapshot), today, dates.start.toString(), dates.end.toString())
        AiUiState(query = AiLedger.query(snapshot, query))
    }
    fun draft(snapshot: LedgerSnapshot, description: String, today: LocalDate) = run(snapshot) { key, model ->
        val proposal = client.entry(key, model, description, AiEntry.catalog(snapshot), today)
        AiUiState(entryDraft = AiEntry.validate(snapshot, proposal, today))
    }
    fun advisor(question: String, previous: AdvisorIntent?) = run(null) { key, model ->
        AiUiState(advisorIntent = client.advisor(key, model, question, previous))
    }
}
