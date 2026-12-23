package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

/** Untrusted extraction. Empty date/amount/title mean omitted; account ambiguity is explicit. */
@Serializable
data class AiEntryProposal(
    val type: String, val amount: String, val title: String, val date: String,
    val accountStatus: String, val accountId: String, val categoryId: String,
    val needsClarification: String
)

/** A form value, never a transaction. Only the normal editor can validate and save it. */
data class AiEntryDraft(
    val amountMinor: Long?, val title: String, val date: String,
    val accountId: String?, val categoryId: String?,
    val defaultDate: Boolean, val defaultAccount: Boolean,
    val foreignCard: ForeignCardCharge? = null
) : java.io.Serializable

object AiEntry {
    fun catalog(snapshot: LedgerSnapshot): JsonObject = AiLedger.catalog(LedgerSnapshot(
        accounts = snapshot.accounts.filterNot { it.archived }, categories = snapshot.categories.filterNot { it.archived }
    ))

    fun validate(snapshot: LedgerSnapshot, proposal: AiEntryProposal, today: LocalDate): AiEntryDraft {
        require(proposal.needsClarification.length <= 300) { "AI 草稿說明過長，請重新描述。" }
        require(proposal.needsClarification.isBlank()) { "需要釐清：${proposal.needsClarification.trim()}" }
        require(proposal.type == "EXPENSE") { "AI 填寫目前只支援單筆支出或信用卡刷卡。" }
        require(proposal.title.length <= 200 && proposal.title.none { it.isISOControl() }) { "AI 回傳的項目名稱無效，請重新描述。" }
        val amount = if (proposal.amount.isEmpty()) null else {
            require(Regex("[0-9]{1,17}(\\.[0-9]{1,2})?").matches(proposal.amount)) { "AI 回傳的金額無效，請指定新台幣金額。" }
            runCatching { Ledger.parseAmount(proposal.amount) }.getOrNull()?.takeIf { it > 0 }
                ?: throw IllegalArgumentException("AI 回傳的金額無效，請指定大於 0 的金額。")
        }
        val date = if (proposal.date.isEmpty()) today else {
            require(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(proposal.date)) { "AI 回傳的日期無效，請指定明確日期。" }
            runCatching { LocalDate.parse(proposal.date) }.getOrNull()?.takeIf { it.year in 1..9999 }
                ?: throw IllegalArgumentException("AI 回傳的日期無效，請指定明確日期。")
        }
        val accounts = snapshot.accounts.filterNot { it.archived }
        val account = when (proposal.accountStatus) {
            "UNSPECIFIED" -> {
                require(proposal.accountId.isEmpty()) { "AI 回傳的帳戶條件不一致，請重新描述。" }
                LedgerInsights.defaultExpenseAccount(accounts)?.id
            }
            "MATCHED" -> {
                require(accounts.any { it.id == proposal.accountId }) { "AI 選取的帳戶無法使用，請重新描述。" }
                proposal.accountId
            }
            "UNRESOLVED" -> {
                require(proposal.accountId.isEmpty()) { "AI 回傳的帳戶條件不一致，請重新描述。" }
                null
            }
            else -> throw IllegalArgumentException("AI 回傳的帳戶條件無效，請重新描述。")
        }
        val category = proposal.categoryId.takeUnless { it.isEmpty() }
        require(category == null || snapshot.categories.any { it.id == category && !it.archived }) { "AI 選取的分類無法使用，請重新描述。" }
        return AiEntryDraft(amount, proposal.title.trim(), date.toString(), account, category,
            defaultDate = proposal.date.isEmpty(), defaultAccount = proposal.accountStatus == "UNSPECIFIED" && account != null)
    }
}
